package app.dashline.aa

import android.content.Context
import android.util.Base64
import java.io.ByteArrayOutputStream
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
    private val partial = HashMap<Int, ByteArrayOutputStream>()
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
        val plain = ByteArray(2 + body.size)
        plain[0] = (id shr 8).toByte()
        plain[1] = id.toByte()
        System.arraycopy(body, 0, plain, 2, body.size)
        synchronized(sendLock) {
            val wire = if (encrypted) encrypt(plain) else plain
            val flags = FLAG_FIRST or FLAG_LAST or (if (encrypted) FLAG_ENCRYPTED else 0) or (if (control) FLAG_CONTROL else 0)
            writeFrame(channel, flags, wire)
        }
    }

    private fun sendPlain(channel: Int, id: Int, body: ByteArray) {
        val plain = ByteArray(2 + body.size)
        plain[0] = (id shr 8).toByte()
        plain[1] = id.toByte()
        System.arraycopy(body, 0, plain, 2, body.size)
        synchronized(sendLock) { writeFrame(channel, FLAG_FIRST or FLAG_LAST, plain) }
    }

    private fun writeFrame(channel: Int, flags: Int, payload: ByteArray) {
        check(payload.size <= 0xffff) { "message too large for one frame" }
        val frame = ByteArray(4 + payload.size)
        frame[0] = channel.toByte()
        frame[1] = flags.toByte()
        frame[2] = (payload.size shr 8).toByte()
        frame[3] = payload.size.toByte()
        System.arraycopy(payload, 0, frame, 4, payload.size)
        output.write(frame) // one write: header and body in a single TCP segment (Nagle is off)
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
            val raw = ByteArray(size).also { input.readFully(it) }
            val data = if (flags and FLAG_ENCRYPTED != 0) decrypt(raw) else raw
            if (first && last) return message(channel, flags, data)
            val buffer = if (first) ByteArrayOutputStream().also { partial[channel] = it }
            else partial[channel] ?: throw IOException("continuation without a first frame on channel $channel")
            buffer.write(data)
            if (last) {
                partial.remove(channel)
                return message(channel, flags, buffer.toByteArray())
            }
        }
    }

    private fun message(channel: Int, flags: Int, data: ByteArray): Message {
        check(data.size >= 2) { "short message on channel $channel" }
        val id = ((data[0].toInt() and 0xff) shl 8) or (data[1].toInt() and 0xff)
        return Message(channel, flags, id, data, 2)
    }

    // Reused across messages: video arrives at up to 30 messages a second, each several TLS
    // records, and fresh 16 KB buffers per record were pure garbage-collector churn.
    private var netOut: ByteBuffer? = null
    private var appIn: ByteBuffer? = null
    private val encOut = ByteArrayOutputStream(1024)
    private val decOut = ByteArrayOutputStream(64 * 1024)

    /** Called with [sendLock] held. */
    private fun encrypt(plain: ByteArray): ByteArray {
        val src = ByteBuffer.wrap(plain)
        val net = netOut ?: ByteBuffer.allocate(engine.session.packetBufferSize).also { netOut = it }
        encOut.reset()
        while (src.hasRemaining()) {
            net.clear()
            val result = engine.wrap(src, net)
            check(result.status == SSLEngineResult.Status.OK) { "TLS wrap ${result.status}" }
            encOut.write(net.array(), 0, net.position())
        }
        return encOut.toByteArray()
    }

    /** Only the single receive thread decrypts. */
    private fun decrypt(record: ByteArray): ByteArray {
        val src = ByteBuffer.wrap(record)
        val app = appIn ?: ByteBuffer.allocate(engine.session.applicationBufferSize + 64).also { appIn = it }
        decOut.reset()
        while (src.hasRemaining()) {
            app.clear()
            val result = engine.unwrap(src, app)
            if (result.status == SSLEngineResult.Status.BUFFER_UNDERFLOW) throw IOException("partial TLS record in a frame")
            check(result.status == SSLEngineResult.Status.OK) { "TLS unwrap ${result.status}" }
            decOut.write(app.array(), 0, app.position())
        }
        return decOut.toByteArray()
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
