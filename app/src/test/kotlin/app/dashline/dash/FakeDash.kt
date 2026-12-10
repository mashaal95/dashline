package app.dashline.dash

import app.dashline.testing.hex
import java.io.IOException
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executors
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit

/**
 * A scripted NaviLite dash behind a [ByteChannel]: it greets with ESN_UPDATE, answers AUTH_REQUEST
 * with obfuscated SEC_DATA, and (optionally) acks every IMAGE. Everything the phone writes is
 * checked (magic, CRC) and recorded in [sent].
 */
class FakeDash(
    private val partNumber: String = "B7N-H3580-00",
    private val nonce: ByteArray = byteArrayOf(0x11, 0x22, 0x33, 0x44),
) : ByteChannel {
    class Sent(val frameType: Int, val service: Int, val pdt: Int, val payload: ByteArray, val atMs: Long) {
        /** Image payload: [type][seq lo][seq hi][jpeg]. */
        val imageType: Int get() = payload[0].toInt() and 0xff
        val imageSeq: Int get() = (payload[1].toInt() and 0xff) or ((payload[2].toInt() and 0xff) shl 8)
        val jpeg: ByteArray get() = payload.copyOfRange(3, payload.size)

        override fun toString(): String = when (service) {
            ServiceType.IMAGE -> "IMAGE type=$imageType seq=$imageSeq jpeg=${payload.size - 3}B"
            else -> "svc=$service pdt=$pdt ${payload.hex()}"
        }
    }

    @Volatile var autoAck = true
    @Volatile var ackDelayMs = 0L
    /** Acks reply with this seq instead of the image's own, when set. */
    @Volatile var ackSeqOverride: Int? = null
    /** Images whose ack never comes. */
    @Volatile var dropAcksFor: Set<Int> = emptySet()
    /** Holds each odd image's ack until the next image's, so acks arrive in swapped pairs. */
    @Volatile var swapAckPairs = false
    /** Most images the dash has had waiting for their acks at once ("frames on the link"). */
    @Volatile var peakInFlight = 0
        private set
    private var inFlight = 0
    private var heldAck: ByteArray? = null
    @Volatile var opens = 0
        private set

    val sent = CopyOnWriteArrayList<Sent>()
    private val inbound = LinkedBlockingQueue<ByteArray>()
    private var chunk: ByteArray? = null
    private var chunkPos = 0
    @Volatile private var closed = true
    private val scheduler = Executors.newSingleThreadScheduledExecutor { r -> Thread(r, "fake-dash").apply { isDaemon = true } }

    val images: List<Sent> get() = sent.filter { it.service == ServiceType.IMAGE }

    override fun open() {
        inbound.clear()
        chunk = null
        synchronized(this) { inFlight = 0; heldAck = null }
        closed = false
        opens++
        push(ServiceType.ESN_UPDATE, byteArrayOf(1, 2, 3, 4))
    }

    override fun write(bytes: ByteArray) {
        if (closed) throw IOException("fake dash closed")
        check(NaviLiteCodec.hasMagicAt(bytes, 0)) { "phone frame without magic" }
        val size = NaviLiteCodec.payloadSizeAt(bytes, 0)
        check(bytes.size == NaviLiteCodec.HEADER_SIZE + NaviLiteCodec.CRC_SIZE + size) { "one write must be exactly one frame" }
        var crc = Crc32Mpeg2.update(Crc32Mpeg2.INIT, bytes, 0, NaviLiteCodec.HEADER_SIZE)
        crc = Crc32Mpeg2.update(crc, bytes, NaviLiteCodec.HEADER_SIZE + NaviLiteCodec.CRC_SIZE, size)
        val wireCrc = (bytes[12].toInt() and 0xff) or ((bytes[13].toInt() and 0xff) shl 8) or
            ((bytes[14].toInt() and 0xff) shl 16) or ((bytes[15].toInt() and 0xff) shl 24)
        check(crc == wireCrc) { "bad CRC from phone" }
        val f = Sent(
            frameType = bytes[5].toInt() and 0xff,
            service = NaviLiteCodec.serviceTypeAt(bytes, 0),
            pdt = bytes[11].toInt() and 0xff,
            payload = bytes.copyOfRange(16, bytes.size),
            atMs = System.currentTimeMillis(),
        )
        sent += f
        when (f.service) {
            ServiceType.AUTH_REQUEST -> {
                val clear = partNumber.encodeToByteArray() + nonce
                push(ServiceType.SEC_DATA, ByteArray(clear.size) { (clear[it].toInt() xor 0x0a).toByte() })
            }
            ServiceType.IMAGE -> {
                synchronized(this) { inFlight++; peakInFlight = maxOf(peakInFlight, inFlight) }
                if (autoAck && f.imageSeq !in dropAcksFor) {
                    val seq = ackSeqOverride ?: f.imageSeq
                    val ack = byteArrayOf((seq and 0xff).toByte(), ((seq ushr 8) and 0xff).toByte())
                    if (ackDelayMs > 0) scheduler.schedule({ ack(ack) }, ackDelayMs, TimeUnit.MILLISECONDS)
                    else ack(ack)
                }
            }
        }
    }

    private fun ack(ack: ByteArray) {
        val toSend = synchronized(this) {
            inFlight--
            if (!swapAckPairs) return@synchronized listOf(ack)
            val held = heldAck
            if (held == null) { heldAck = ack; emptyList() } else { heldAck = null; listOf(ack, held) }
        }
        toSend.forEach { push(ServiceType.IMAGE_ACK, it) }
    }

    /** Clears [peakInFlight], e.g. after a reconnect. */
    fun resetPeak() = synchronized(this) { peakInFlight = inFlight }

    /** Queues a dash -> phone frame. */
    fun push(service: Int, payload: ByteArray) {
        inbound.put(NaviLiteCodec.build(DASH_FRAME_TYPE, service, PDT_POINTER, payload))
    }

    /** Queues raw bytes (e.g. line noise) for the phone to read. */
    fun pushRaw(bytes: ByteArray) = inbound.put(bytes)

    override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
        while (true) {
            if (closed) return -1
            val c = chunk ?: inbound.poll(10, TimeUnit.MILLISECONDS)?.also { chunk = it; chunkPos = 0 } ?: continue
            val n = minOf(length, c.size - chunkPos)
            c.copyInto(buffer, offset, chunkPos, chunkPos + n)
            chunkPos += n
            if (chunkPos == c.size) chunk = null
            return n
        }
    }

    override fun close() {
        closed = true
    }

    companion object {
        const val DASH_FRAME_TYPE = 7
    }
}
