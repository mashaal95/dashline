package app.dashline.aa

import java.io.Closeable
import java.io.DataInputStream
import java.io.DataOutputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.nio.ByteBuffer
import java.security.KeyStore
import java.security.cert.X509Certificate
import javax.net.ssl.KeyManagerFactory
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLEngine
import javax.net.ssl.SSLEngineResult.HandshakeStatus
import javax.net.ssl.X509TrustManager

/**
 * Plays the phone's Android Auto "head unit server" on 127.0.0.1:5277: version exchange, TLS 1.2
 * tunnelled in ENCAPSULATED_SSL messages (as the server), then encrypted frames both ways.
 */
class FakeAaServer(private val versionStatus: Int = 0) : Closeable {
    class Frame(val channel: Int, val flags: Int, val payload: ByteArray) {
        val id: Int get() = ((payload[0].toInt() and 0xff) shl 8) or (payload[1].toInt() and 0xff)
        val body: ByteArray get() = payload.copyOfRange(2, payload.size)
    }

    private val server = ServerSocket(AaTransport.PORT, 1, InetAddress.getByName(AaTransport.HOST))
    private lateinit var socket: Socket
    private lateinit var input: DataInputStream
    private lateinit var output: DataOutputStream
    lateinit var engine: SSLEngine
        private set
    /** Plaintext of what the head unit sent before TLS (version request) and right after (auth complete). */
    val clearFromClient = mutableListOf<Frame>()

    /** Accepts the client and runs the version exchange and TLS handshake. Call on a background thread. */
    fun acceptAndHandshake() {
        socket = server.accept().apply { soTimeout = 10_000 }
        input = DataInputStream(socket.getInputStream())
        output = DataOutputStream(socket.getOutputStream())

        val version = readRaw()
        clearFromClient += version
        check(version.id == AaTransport.CONTROL_VERSION_REQUEST)
        writeRaw(0, FIRST or LAST, idBody(AaTransport.CONTROL_VERSION_RESPONSE, byteArrayOf(0, 1, 0, 2, (versionStatus shr 8).toByte(), versionStatus.toByte())))
        if (versionStatus != 0) return

        engine = serverContext().createSSLEngine().apply {
            useClientMode = false
            enabledProtocols = arrayOf("TLSv1.2")
            wantClientAuth = true
            beginHandshake()
        }
        val net = ByteBuffer.allocate(engine.session.packetBufferSize)
        val app = ByteBuffer.allocate(engine.session.applicationBufferSize)
        loop@ while (true) {
            when (engine.handshakeStatus) {
                HandshakeStatus.NEED_UNWRAP -> {
                    val f = readRaw()
                    check(f.id == AaTransport.CONTROL_ENCAPSULATED_SSL) { "expected SSL, got ${f.id}" }
                    val src = ByteBuffer.wrap(f.body)
                    while (src.hasRemaining() && engine.handshakeStatus == HandshakeStatus.NEED_UNWRAP) {
                        app.clear(); engine.unwrap(src, app)
                        while (engine.handshakeStatus == HandshakeStatus.NEED_TASK) engine.delegatedTask?.run()
                    }
                }
                HandshakeStatus.NEED_WRAP -> {
                    net.clear(); engine.wrap(ByteBuffer.allocate(0), net); net.flip()
                    writeRaw(0, FIRST or LAST, idBody(AaTransport.CONTROL_ENCAPSULATED_SSL, ByteArray(net.remaining()).also { net.get(it) }))
                }
                HandshakeStatus.NEED_TASK -> while (true) engine.delegatedTask?.run() ?: break
                else -> break@loop
            }
        }
        // v1 sends one empty ENCAPSULATED_SSL after the TLS handshake; record whatever comes first.
        var auth = readRaw()
        while (auth.id == AaTransport.CONTROL_ENCAPSULATED_SSL && auth.body.isEmpty()) {
            clearFromClient += auth
            auth = readRaw()
        }
        clearFromClient += auth
        check(auth.id == AaTransport.CONTROL_AUTH_COMPLETE) { "expected AUTH_COMPLETE, got ${auth.id}" }
    }

    /** Sends one message encrypted, split across [frames] frames (each frame its own TLS records). */
    fun sendEncrypted(channel: Int, id: Int, body: ByteArray, frames: Int = 1, control: Boolean = false) {
        val plain = idBody(id, body)
        val ctl = if (control) CONTROL else 0
        if (frames == 1) {
            writeRaw(channel, FIRST or LAST or ENCRYPTED or ctl, encrypt(plain))
            return
        }
        sendFragments(channel, plain, frames, ctl).forEach { it() }
    }

    /** The frames of a multi-frame message as deferred writes, so a test can interleave them. */
    fun sendFragments(channel: Int, plain: ByteArray, frames: Int, ctl: Int = 0): List<() -> Unit> {
        val size = (plain.size + frames - 1) / frames
        return plain.toList().chunked(size).mapIndexed { i, chunk ->
            val first = i == 0
            val last = (i + 1) * size >= plain.size
            val flags = (if (first) FIRST else 0) or (if (last) LAST else 0) or ENCRYPTED or ctl
            // Encrypt at send time: TLS records carry sequence numbers, so encryption order = wire order.
            { writeRaw(channel, flags, encrypt(chunk.toByteArray()), total = if (first) plain.size else null) }
        }
    }

    fun idBody(id: Int, body: ByteArray) = byteArrayOf((id shr 8).toByte(), id.toByte()) + body

    /** Reads one frame from the head unit, decrypting it if flagged. */
    fun readDecrypted(): Frame {
        val f = readRaw()
        if (f.flags and ENCRYPTED == 0) return f
        val src = ByteBuffer.wrap(f.payload)
        val out = java.io.ByteArrayOutputStream()
        val app = ByteBuffer.allocate(engine.session.applicationBufferSize)
        while (src.hasRemaining()) {
            app.clear(); engine.unwrap(src, app)
            out.write(app.array(), 0, app.position())
        }
        return Frame(f.channel, f.flags, out.toByteArray())
    }

    private fun encrypt(plain: ByteArray): ByteArray {
        val src = ByteBuffer.wrap(plain)
        val out = java.io.ByteArrayOutputStream()
        val net = ByteBuffer.allocate(engine.session.packetBufferSize)
        while (src.hasRemaining()) {
            net.clear(); engine.wrap(src, net)
            out.write(net.array(), 0, net.position())
        }
        return out.toByteArray()
    }

    private fun readRaw(): Frame {
        val channel = input.readUnsignedByte()
        val flags = input.readUnsignedByte()
        val size = input.readUnsignedShort()
        if (flags and FIRST != 0 && flags and LAST == 0) input.readInt()
        return Frame(channel, flags, ByteArray(size).also { input.readFully(it) })
    }

    @Synchronized
    private fun writeRaw(channel: Int, flags: Int, payload: ByteArray, total: Int? = null) {
        output.writeByte(channel); output.writeByte(flags); output.writeShort(payload.size)
        if (total != null) output.writeInt(total)
        output.write(payload)
        output.flush()
    }

    private fun serverContext(): SSLContext {
        val store = KeyStore.getInstance("PKCS12").apply {
            FakeAaServer::class.java.getResourceAsStream("/fake-aa-server.p12")!!.use { load(it, PASSWORD) }
        }
        val kmf = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm()).apply { init(store, PASSWORD) }
        val trustAll = object : X509TrustManager {
            override fun checkClientTrusted(chain: Array<out X509Certificate>?, authType: String?) = Unit
            override fun checkServerTrusted(chain: Array<out X509Certificate>?, authType: String?) = Unit
            override fun getAcceptedIssuers(): Array<X509Certificate> = emptyArray()
        }
        return SSLContext.getInstance("TLS").apply { init(kmf.keyManagers, arrayOf(trustAll), null) }
    }

    override fun close() {
        runCatching { socket.close() }
        runCatching { server.close() }
    }

    companion object {
        const val FIRST = AaTransport.FLAG_FIRST
        const val LAST = AaTransport.FLAG_LAST
        const val CONTROL = AaTransport.FLAG_CONTROL
        const val ENCRYPTED = AaTransport.FLAG_ENCRYPTED
        private val PASSWORD = "testonly".toCharArray()
    }
}
