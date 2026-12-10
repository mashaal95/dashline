package app.dashline.aa

import app.dashline.testing.Golden
import app.dashline.testing.hex
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import java.net.BindException
import kotlin.concurrent.thread

/**
 * Fingerprints the Android Auto transport against a fake head unit server: version exchange, TLS,
 * single/multi-frame/interleaved reassembly and what the head unit puts on the wire.
 *
 * Needs the local AA certificate in assets (not in git) and port 5277 free; skipped otherwise.
 */
@RunWith(RobolectricTestRunner::class)
class AaTransportTest {
    private val context = RuntimeEnvironment.getApplication()
    private var server: FakeAaServer? = null
    private var client: AaTransport? = null

    @Before fun requireCertificate() {
        assumeTrue("AA certificate not in assets", runCatching { context.assets.open(AaTransport.CERT_ASSET).close() }.isSuccess)
    }

    @After fun tearDown() {
        client?.close()
        server?.close()
    }

    private fun startServer(status: Int = 0): FakeAaServer = try {
        FakeAaServer(status).also { server = it }
    } catch (e: BindException) {
        assumeTrue("port 5277 busy", false); throw e
    }

    /** Connects and handshakes; the server side runs on its own thread. */
    private fun connected(): Pair<FakeAaServer, AaTransport> {
        val s = startServer()
        var failure: Throwable? = null
        val serverSide = thread { try { s.acceptAndHandshake() } catch (t: Throwable) { failure = t } }
        val t = AaTransport(context).also { client = it }
        t.connect(2_000)
        t.handshake()
        serverSide.join(10_000)
        failure?.let { throw AssertionError("fake AA server failed", it) }
        return s to t
    }

    @Test
    fun handshake_thenEncryptedMessagesBothWays() {
        val (s, t) = connected()
        val transcript = StringBuilder()
        s.clearFromClient.forEach { transcript.append("clear ch=${it.channel} flags=${it.flags} ${it.payload.hex()}\n") }

        // Phone -> head unit: a control message, a big one (several TLS records in one frame).
        s.sendEncrypted(0, AaHeadUnit.CONTROL_SERVICE_DISCOVERY_REQUEST, ProtoWriter().string(5, "Pixel").toByteArray())
        val big = ByteArray(40_000) { (it * 31).toByte() }
        s.sendEncrypted(AaHeadUnit.CH_VIDEO, AaHeadUnit.MEDIA_DATA, big)

        val m1 = t.receive()
        assertEquals(0, m1.channel); assertEquals(AaHeadUnit.CONTROL_SERVICE_DISCOVERY_REQUEST, m1.id)
        assertEquals("Pixel", m1.proto().string(5))
        val m2 = t.receive()
        assertEquals(AaHeadUnit.CH_VIDEO, m2.channel); assertEquals(AaHeadUnit.MEDIA_DATA, m2.id)
        assertArrayEquals(big, m2.payload.copyOfRange(m2.payloadOffset, m2.payload.size))

        // Head unit -> phone.
        t.send(0, AaHeadUnit.CONTROL_PING_RESPONSE, ProtoWriter().varint(1, 1234).toByteArray())
        t.send(3, AaHeadUnit.CONTROL_CHANNEL_OPEN_RESPONSE, ProtoWriter().int(1, 0).toByteArray(), control = true)
        repeat(2) {
            val f = s.readDecrypted()
            transcript.append("enc ch=${f.channel} flags=${f.flags} ${f.payload.hex()}\n")
        }
        Golden.check("aa-transport-transcript", transcript.toString())
    }

    @Test
    fun multiFrameMessages_reassemblePerChannel_evenWhenInterleaved() {
        val (s, t) = connected()
        val video = ByteArray(150_000) { (it % 253).toByte() }
        val plainVideo = s.idBody(AaHeadUnit.MEDIA_DATA, video)
        val parts = s.sendFragments(AaHeadUnit.CH_VIDEO, plainVideo, frames = 4)
        parts[0](); parts[1]()
        s.sendEncrypted(AaHeadUnit.CH_SENSOR, AaHeadUnit.SENSOR_REQUEST, ProtoWriter().int(1, 13).toByteArray())
        parts[2](); parts[3]()

        val sensor = t.receive()
        assertEquals(AaHeadUnit.CH_SENSOR, sensor.channel)
        assertEquals(13, sensor.proto().int(1))
        val m = t.receive()
        assertEquals(AaHeadUnit.CH_VIDEO, m.channel)
        assertEquals(AaHeadUnit.MEDIA_DATA, m.id)
        assertArrayEquals(video, m.payload.copyOfRange(m.payloadOffset, m.payload.size))
    }

    @Test
    fun manySmallMessages_keepOrder() {
        val (s, t) = connected()
        repeat(200) { i -> s.sendEncrypted(AaHeadUnit.CH_VIDEO, AaHeadUnit.MEDIA_DATA, ByteArray(100 + i) { i.toByte() }) }
        repeat(200) { i ->
            val m = t.receive()
            assertEquals(100 + i, m.payload.size - m.payloadOffset)
            assertEquals(i.toByte(), m.payload[m.payloadOffset])
        }
    }

    @Test
    fun rejectedVersion_failsTheHandshake() {
        val s = startServer(status = -1)
        val serverSide = thread { s.acceptAndHandshake() }
        val t = AaTransport(context).also { client = it }
        t.connect(2_000)
        assertThrows(IllegalStateException::class.java) { t.handshake() }
        serverSide.join(5_000)
    }
}
