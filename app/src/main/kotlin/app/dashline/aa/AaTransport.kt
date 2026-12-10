package app.dashline.aa

import android.content.Context
import android.util.Base64
import java.io.DataInputStream
import java.io.IOException
import java.io.OutputStream
import java.net.InetSocketAddress
import java.net.Socket
import java.nio.ByteBuffer
import java.security.KeyFactory
import java.security.KeyStore
import java.security.cert.CertificateFactory
import java.security.cert.X509Certificate
import java.security.spec.PKCS8EncodedKeySpec
import javax.net.ssl.KeyManagerFactory
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLEngine
import javax.net.ssl.SSLEngineResult
import javax.net.ssl.X509TrustManager

/**
 * Android Auto's wire format over the phone's own "head unit server" (127.0.0.1:5277):
 * `[channel][flags][u16 length]([u32 total] on a first-of-many frame)[payload]`, where a message
 * is `[u16 id][protobuf or media]` and everything after the version exchange is TLS, with us as
 * the TLS client presenting a head unit certificate.
 */
class AaTransport(private val context: Context) {
    class Message(val channel: Int, val flags: Int, val id: Int, val payload: ByteArray, val payloadOffset: Int = 0) {
        val isControlType: Boolean get() = flags and FLAG_CONTROL != 0
        fun proto() = ProtoReader(payload, payloadOffset)
    }

    private lateinit var socket: Socket
    private lateinit var input: DataInputStream
    private lateinit var output: OutputStream
    private lateinit var engine: SSLEngine
    private var encrypted = false
    private val sendLock = Any()

    fun connect(timeoutMs: Int) {
        socket = Socket().apply {
            tcpNoDelay = true
            connect(InetSocketAddress(HOST, PORT), timeoutMs)
        }
        input = DataInputStream(socket.getInputStream().buffered(64 * 1024))
        output = socket.getOutputStream()
    }

    fun close() {
        runCatching { socket.close() }
    }

    /** VERSION_REQUEST/RESPONSE in the clear, then the TLS handshake tunnelled in SSL messages. */
    fun handshake() {
        sendPlain(0, CONTROL_VERSION_REQUEST, byteArrayOf(0, VERSION_MAJOR.toByte(), 0, VERSION_MINOR.toByte()))
        socket.soTimeout = HANDSHAKE_TIMEOUT_MS
        val version = receive()
        check(version.channel == 0 && version.id == CONTROL_VERSION_RESPONSE) { "expected VERSION_RESPONSE, got ${version.id}" }
        val p = version.payload
        // [u16 id][u16 major][u16 minor][u16 status]
        val status = if (p.size >= 8) ((p[6].toInt() shl 8) or (p[7].toInt() and 0xff)).toShort().toInt() else 0
        check(status == 0) { "phone rejected protocol version (status $status)" }

        engine = sslContext().createSSLEngine().apply { useClientMode = true; beginHandshake() }
        val net = ByteBuffer.allocate(engine.session.packetBufferSize)
        val app = ByteBuffer.allocate(engine.session.applicationBufferSize)
        var pending = ByteArray(0)
        while (true) {
            when (engine.handshakeStatus) {
                SSLEngineResult.HandshakeStatus.NEED_WRAP -> {
                    net.clear()
                    engine.wrap(ByteBuffer.allocate(0), net)
                    net.flip()
                    sendPlain(0, CONTROL_ENCAPSULATED_SSL, ByteArray(net.remaining()).also { net.get(it) })
                }
                SSLEngineResult.HandshakeStatus.NEED_UNWRAP -> {
                    if (pending.isEmpty()) pending = receiveSsl()
                    val src = ByteBuffer.wrap(pending)
                    app.clear()
                    val result = engine.unwrap(src, app)
                    pending = if (src.hasRemaining()) ByteArray(src.remaining()).also { src.get(it) } else ByteArray(0)
                    if (result.status == SSLEngineResult.Status.BUFFER_UNDERFLOW) pending += receiveSsl()
                    else check(result.status == SSLEngineResult.Status.OK) { "TLS unwrap ${result.status}" }
                }
                SSLEngineResult.HandshakeStatus.NEED_TASK -> while (true) engine.delegatedTask?.run() ?: break
                else -> break
            }
        }
        // AUTH_COMPLETE (status OK) goes in the clear; from here on everything is encrypted.
        sendPlain(0, CONTROL_AUTH_COMPLETE, ProtoWriter().int(1, 0).toByteArray())
        encrypted = true
        socket.soTimeout = 0 // the phone pings; a silent but healthy session must not time out
    }

    private fun receiveSsl(): ByteArray {
        val m = receive()
        check(m.channel == 0 && m.id == CONTROL_ENCAPSULATED_SSL) { "expected SSL data, got ${m.id}" }
        return m.payload.copyOfRange(m.payloadOffset, m.payload.size)
    }

    /** Sends one message; [control] marks a control-type id (1..26) sent on a service channel. */
    fun send(channel: Int, id: Int, body: ByteArray, control: Boolean = false) {
        synchronized(sendLock) {
            val flags = FLAG_FIRST or FLAG_LAST or (if (encrypted) FLAG_ENCRYPTED else 0) or (if (control) FLAG_CONTROL else 0)
            writeFrame(channel, flags, id, body, seal = encrypted)
        }
    }

    private fun sendPlain(channel: Int, id: Int, body: ByteArray) {
        synchronized(sendLock) { writeFrame(channel, FLAG_FIRST or FLAG_LAST, id, body, seal = false) }
    }

    // Send side, touched only with [sendLock] held: the frame is built (and encrypted) in place in
    // one reused buffer, behind room for its 4-byte header, then written with a single call.
    private val frameOut = Assembly(4 * 1024)
    private val idOut = ByteBuffer.allocate(2)

    private fun writeFrame(channel: Int, flags: Int, id: Int, body: ByteArray, seal: Boolean) {
        val out = frameOut
        out.length = HEADER
        if (seal) {
            idOut.clear(); idOut.put((id shr 8).toByte()).put(id.toByte()); idOut.flip()
            val srcs = arrayOf(idOut, ByteBuffer.wrap(body))
            while (srcs[0].hasRemaining() || srcs[1].hasRemaining()) {
                val dst = out.room(engine.session.packetBufferSize)
                val result = engine.wrap(srcs, dst)
                check(result.status == SSLEngineResult.Status.OK) { "TLS wrap ${result.status}" }
                out.length = dst.position()
            }
        } else {
            out.ensure(2 + body.size)
            out.bytes[out.length] = (id shr 8).toByte()
            out.bytes[out.length + 1] = id.toByte()
            System.arraycopy(body, 0, out.bytes, out.length + 2, body.size)
            out.length += 2 + body.size
        }
        val size = out.length - HEADER
        check(size <= 0xffff) { "message too large for one frame" }
        out.bytes[0] = channel.toByte()
        out.bytes[1] = flags.toByte()
        out.bytes[2] = (size shr 8).toByte()
        out.bytes[3] = size.toByte()
        output.write(out.bytes, 0, out.length) // one write: header and body in a single TCP segment (Nagle is off)
    }

    /** Blocks for the next complete message, reassembling multi-frame ones per channel. */
    fun receive(): Message {
        while (true) {
            val channel = input.readUnsignedByte()
            val flags = input.readUnsignedByte()
            val size = input.readUnsignedShort()
            val first = flags and FLAG_FIRST != 0
            val last = flags and FLAG_LAST != 0
            if (first && !last) input.readInt() // total length; we just append until LAST
            if (raw.size < size) raw = ByteArray(maxOf(size, raw.size * 2))
            input.readFully(raw, 0, size)
            val target = when {
                first && last -> single
                first -> (spare.remove(channel) ?: Assembly(INITIAL_ASSEMBLY)).also { partial[channel]?.let { old -> spare[channel] = old }; partial[channel] = it }
                else -> partial[channel] ?: throw IOException("continuation without a first frame on channel $channel")
            }
            if (first) target.length = 0
            if (flags and FLAG_ENCRYPTED != 0) decryptInto(target, size) else target.append(raw, size)
            if (last) {
                if (!first) partial.remove(channel)?.let { spare[channel] = it }
                return message(channel, flags, target.bytes.copyOf(target.length))
            }
        }
    }

    private fun message(channel: Int, flags: Int, data: ByteArray): Message {
        check(data.size >= 2) { "short message on channel $channel" }
        val id = ((data[0].toInt() and 0xff) shl 8) or (data[1].toInt() and 0xff)
        return Message(channel, flags, id, data, 2)
    }

    // Receive side, touched only by the single receive thread. Video arrives at up to 30 messages a
    // second, each several TLS records: a frame is read into one reused buffer and decrypted straight
    // into a reused assembly buffer, so the only allocation per message is its exact-size payload.
    private var raw = ByteArray(16 * 1024)
    private val single = Assembly(INITIAL_ASSEMBLY)
    private val partial = HashMap<Int, Assembly>()
    private val spare = HashMap<Int, Assembly>()

    private fun decryptInto(target: Assembly, size: Int) {
        val src = ByteBuffer.wrap(raw, 0, size)
        while (src.hasRemaining()) {
            val dst = target.room(engine.session.applicationBufferSize + 64)
            val result = engine.unwrap(src, dst)
            if (result.status == SSLEngineResult.Status.BUFFER_UNDERFLOW) throw IOException("partial TLS record in a frame")
            check(result.status == SSLEngineResult.Status.OK) { "TLS unwrap ${result.status}" }
            target.length = dst.position()
        }
    }

    /** A growable byte array with a fill level, reused message after message. */
    private class Assembly(initial: Int) {
        var bytes = ByteArray(initial)
        var length = 0

        fun ensure(extra: Int) {
            if (length + extra > bytes.size) bytes = bytes.copyOf(maxOf(bytes.size * 2, length + extra))
        }

        fun append(src: ByteArray, n: Int) {
            ensure(n)
            System.arraycopy(src, 0, bytes, length, n)
            length += n
        }

        /** The free space after [length] as a ByteBuffer whose position is the absolute fill level. */
        fun room(atLeast: Int): ByteBuffer {
            ensure(atLeast)
            return ByteBuffer.wrap(bytes, length, bytes.size - length)
        }
    }

    private fun sslContext(): SSLContext {
        val cert = context.assets.open(CERT_ASSET).use {
            CertificateFactory.getInstance("X.509").generateCertificate(it) as X509Certificate
        }
        val keyPem = context.assets.open(KEY_ASSET).bufferedReader().use { it.readText() }
            .replace(Regex("-----[A-Z ]+-----"), "").replace(Regex("\\s"), "")
        val key = KeyFactory.getInstance("RSA").generatePrivate(PKCS8EncodedKeySpec(Base64.decode(keyPem, Base64.DEFAULT)))
        val store = KeyStore.getInstance(KeyStore.getDefaultType()).apply {
            load(null)
            setKeyEntry("hu", key, CharArray(0), arrayOf(cert))
        }
        val kmf = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm()).apply { init(store, CharArray(0)) }
        // The phone's certificate is Google's own; we only talk to 127.0.0.1, so we don't pin it.
        val trustAll = object : X509TrustManager {
            override fun checkClientTrusted(chain: Array<out X509Certificate>?, authType: String?) = Unit
            override fun checkServerTrusted(chain: Array<out X509Certificate>?, authType: String?) = Unit
            override fun getAcceptedIssuers(): Array<X509Certificate> = emptyArray()
        }
        return SSLContext.getInstance("TLS").apply { init(kmf.keyManagers, arrayOf(trustAll), null) }
    }

    companion object {
        const val HOST = "127.0.0.1"
        const val PORT = 5277
        const val HANDSHAKE_TIMEOUT_MS = 5_000
        private const val HEADER = 4
        private const val INITIAL_ASSEMBLY = 64 * 1024
        const val CERT_ASSET = "aa/cert.pem"
        const val KEY_ASSET = "aa/key.pem"

        const val FLAG_FIRST = 1
        const val FLAG_LAST = 2
        const val FLAG_CONTROL = 4
        const val FLAG_ENCRYPTED = 8

        const val VERSION_MAJOR = 1
        const val VERSION_MINOR = 2

        const val CONTROL_VERSION_REQUEST = 1
        const val CONTROL_VERSION_RESPONSE = 2
        const val CONTROL_ENCAPSULATED_SSL = 3
        const val CONTROL_AUTH_COMPLETE = 4
    }
}
