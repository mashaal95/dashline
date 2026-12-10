package app.dashline.dash

import app.dashline.nav.NavigationSnapshot
import app.dashline.nav.NavigationState
import app.dashline.testing.Golden
import app.dashline.testing.awaitTrue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.util.concurrent.CopyOnWriteArrayList

/**
 * Fingerprints the v1 dash session (DashEngine) against a scripted dash: what goes on the wire, in
 * what order, and how it paces, pauses, times out and reconnects. Real time; each test is short.
 */
@RunWith(RobolectricTestRunner::class)
class DashEngineTest {
    private class FakeSource(@Volatile var frame: ByteArray?) : FrameSource {
        val resizes = CopyOnWriteArrayList<Pair<Int, Int>>()
        @Volatile var starts = 0
        @Volatile var stops = 0
        override fun start() { starts++ }
        override fun latestFrame(): ByteArray? = frame
        override fun stop() { stops++ }
        override fun resizeOutput(width: Int, height: Int) { resizes += width to height }
    }

    private val jpegA = byteArrayOf(-1, -40, 0x0a, 0x0a, -1, -39)
    private val jpegB = byteArrayOf(-1, -40, 0x0b, 0x0b, 0x0b, -1, -39)
    private lateinit var scope: CoroutineScope
    private var engine: DashEngine? = null

    private val route = NavigationSnapshot(
        active = true,
        turnIcon = NavigationSnapshot.TURN_ICON_RIGHT,
        nextTurnDistance = 300f,
        nextTurnUnit = "m",
        nextRoadName = "King Street",
        remainingDistance = 12.5f,
        remainingUnit = "km",
        remainingTimeMinutes = 18,
        etaMinutesAfterMidnight = 8 * 60 + 9,
        bannerText = "12.5 km · 18 min · ETA 8:09am",
    )

    @Before fun setUp() {
        NavigationState.clear()
        scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    }

    @After fun tearDown() {
        engine?.stop()
        scope.cancel()
        NavigationState.clear()
    }

    private fun start(dash: FakeDash, source: FrameSource, fps: Int = 30, pipelining: () -> Boolean = { false }): DashEngine =
        DashEngine(dash, source, maxFps = { fps }, pipelining = pipelining).also { engine = it; it.start(scope) }

    private fun transcriptUntilImage(dash: FakeDash, n: Int): String {
        val out = StringBuilder()
        var images = 0
        for (f in dash.sent) {
            out.append(f).append('\n')
            if (f.service == ServiceType.IMAGE && ++images == n) break
        }
        return out.toString()
    }

    @Test
    fun idle_streamsFullScreenImagesWithRisingSeq() {
        val dash = FakeDash()
        val source = FakeSource(jpegA)
        val e = start(dash, source)
        awaitTrue(message = "6 images") { dash.images.size >= 6 }
        e.stop()

        val images = dash.images.take(6)
        assertEquals((1..6).toList(), images.map { it.imageSeq })
        assertTrue(images.all { it.imageType == 3 })
        images.forEach { assertArrayEquals(jpegA, it.jpeg) }
        assertEquals(listOf(480 to 240), source.resizes.toList())
        assertEquals(1, source.starts)
        Golden.check("engine-idle", transcriptUntilImage(dash, 6))
    }

    /** A source that hands out a new picture every time, like a moving map. */
    private class MovingSource(private val base: ByteArray) : FrameSource {
        override fun start() = Unit
        override fun latestFrame(): ByteArray = base.copyOf()
        override fun stop() = Unit
    }

    /** v1 re-sent an unchanged picture at the full rate; now it drops to a 5 fps keepalive (LTPO-style). */
    @Test
    fun unchangedPicture_dropsToKeepaliveRate() {
        val dash = FakeDash()
        start(dash, FakeSource(jpegA), fps = 20)
        awaitTrue(message = "first image") { dash.images.isNotEmpty() }
        Thread.sleep(1_000)
        val first = dash.images.first().atMs
        val inWindow = dash.images.count { it.atMs - first < 1_000 }
        assertTrue("expected ~5 keepalive frames in 1 s, got $inWindow", inWindow in 4..6)
        val gaps = dash.images.zipWithNext { a, b -> b.atMs - a.atMs }
        assertTrue("keepalive gaps should be ~200 ms: $gaps", gaps.all { it >= 190 })
    }

    @Test
    fun changingPicture_streamsAtFullRate() {
        val dash = FakeDash()
        start(dash, MovingSource(jpegA), fps = 20)
        awaitTrue(message = "first image") { dash.images.isNotEmpty() }
        Thread.sleep(1_000)
        val first = dash.images.first().atMs
        val inWindow = dash.images.count { it.atMs - first < 1_000 }
        assertTrue("expected ~20 frames in 1 s, got $inWindow", inWindow in 16..21)
    }

    @Test
    fun newPicture_duringKeepalive_goesOutPromptly() {
        val dash = FakeDash()
        val source = FakeSource(jpegA)
        start(dash, source, fps = 20)
        awaitTrue(message = "2 images") { dash.images.size >= 2 }
        val lastIdle = dash.images.last().atMs
        Thread.sleep(20) // well inside the 200 ms keepalive gap
        val changedAt = System.currentTimeMillis()
        source.frame = jpegB
        awaitTrue(message = "picture B") { dash.images.any { it.jpeg.contentEquals(jpegB) } }
        val sentAt = dash.images.first { it.jpeg.contentEquals(jpegB) }.atMs
        assertTrue("new picture waited ${sentAt - changedAt} ms", sentAt - changedAt <= 60)
        assertTrue("respects the full-rate spacing", sentAt - lastIdle >= 45)
    }

    @Test
    fun backOnTheMap_repaintsImmediately() {
        val dash = FakeDash()
        start(dash, FakeSource(jpegA), fps = 20)
        awaitTrue(message = "2 images") { dash.images.size >= 2 }
        dash.push(ServiceType.STOP_CONTENT_REQUEST, byteArrayOf(1))
        awaitTrue(message = "IMAGE_STOPPED") { dash.sent.any { it.service == ServiceType.IMAGE_STOPPED } }
        Thread.sleep(300)
        val n = dash.images.size
        val resumedAt = System.currentTimeMillis()
        dash.push(ServiceType.START_CONTENT_REQUEST, byteArrayOf(1))
        awaitTrue(message = "repaint") { dash.images.size > n }
        assertTrue("repaint took ${dash.images[n].atMs - resumedAt} ms", dash.images[n].atMs - resumedAt <= 120)
    }

    @Test
    fun maxFps_capsTheSendRate() {
        val dash = FakeDash()
        start(dash, FakeSource(jpegA), fps = 5)
        awaitTrue(message = "first image") { dash.images.isNotEmpty() }
        val first = dash.images.first().atMs
        Thread.sleep(1_100)
        val inWindow = dash.images.count { it.atMs - first < 1_000 }
        assertTrue("expected ~5 frames in 1 s at 5 fps, got $inWindow", inWindow in 4..6)
        val gaps = dash.images.zipWithNext { a, b -> b.atMs - a.atMs }
        assertTrue("frames closer than 1/fps: $gaps", gaps.all { it >= 190 })
    }

    @Test
    fun navigating_announcesRouteThenSendsTurnInfoBeforeEveryImage() {
        NavigationState.update(route)
        val dash = FakeDash()
        start(dash, FakeSource(jpegA))
        awaitTrue(message = "4 images") { dash.images.size >= 4 }

        val afterHandshake = dash.sent.dropWhile { it.service != ServiceType.ROUTE_CALC_PROGRESS }
        afterHandshake.forEachIndexed { i, f ->
            if (f.service == ServiceType.IMAGE) {
                assertEquals(0, f.imageType)
                assertEquals(ServiceType.NAVIGATION_INFO, afterHandshake[i - 1].service)
            }
        }
        Golden.check("engine-navigating", transcriptUntilImage(dash, 4))
    }

    @Test
    fun newManoeuvre_advancesTheTurnList() {
        NavigationState.update(route)
        val dash = FakeDash()
        start(dash, FakeSource(jpegA))
        awaitTrue(message = "2 images") { dash.images.size >= 2 }
        val mark = dash.sent.size
        NavigationState.update(route.copy(turnIcon = NavigationSnapshot.TURN_ICON_LEFT, nextRoadName = "Queen Street", nextTurnDistance = 1.2f, nextTurnUnit = "km"))
        awaitTrue(message = "turn index 1") {
            dash.sent.drop(mark).any { it.service == ServiceType.ACTIVE_TBT_INDEX && it.payload.contentEquals(byteArrayOf(1, 0)) }
        }
        val tail = dash.sent.drop(mark).map { it.service }
        val list = tail.indexOf(ServiceType.TBT_LIST)
        assertEquals(listOf(ServiceType.TBT_LIST, ServiceType.TBT_LIST_DATA, ServiceType.ACTIVE_TBT_INDEX), tail.subList(list, list + 3))
        val row = dash.sent.drop(mark).first { it.service == ServiceType.TBT_LIST_DATA }.payload
        assertEquals(1, row[0].toInt()) // index 1
        assertEquals(NavigationSnapshot.TURN_ICON_LEFT, row[2])
    }

    @Test
    fun routeEnding_sendsNavStatusOff_andSwitchesToFullScreen() {
        NavigationState.update(route)
        val dash = FakeDash()
        start(dash, FakeSource(jpegA))
        awaitTrue(message = "2 images") { dash.images.size >= 2 }
        val mark = dash.sent.size
        NavigationState.clear()
        awaitTrue(message = "full-screen image") { dash.sent.drop(mark).any { it.service == ServiceType.IMAGE && it.imageType == 3 } }
        assertTrue(dash.sent.drop(mark).any { it.service == ServiceType.NAV_STATUS && it.payload.contentEquals(byteArrayOf(0, 0)) })
    }

    @Test
    fun newPicture_isSentAsSoonAsItIsLatest() {
        val dash = FakeDash()
        val source = FakeSource(jpegA)
        start(dash, source)
        awaitTrue(message = "first image") { dash.images.isNotEmpty() }
        source.frame = jpegB
        awaitTrue(message = "picture B") { dash.images.any { it.jpeg.contentEquals(jpegB) } }
    }

    @Test
    fun noPicture_sendsNothingUntilOneExists() {
        val dash = FakeDash()
        val source = FakeSource(null)
        val e = start(dash, source)
        awaitTrue(message = "live") { e.state.value is BikeState.Live }
        Thread.sleep(300)
        assertEquals(0, dash.images.size)
        source.frame = jpegA
        awaitTrue(message = "first image") { dash.images.isNotEmpty() }
    }

    @Test
    fun dashSwitchingScreens_pausesAndResumesTheMap() {
        val dash = FakeDash()
        val e = start(dash, FakeSource(jpegA))
        awaitTrue(message = "3 images") { dash.images.size >= 3 }
        dash.push(ServiceType.STOP_CONTENT_REQUEST, byteArrayOf(1))
        awaitTrue(message = "IMAGE_STOPPED") { dash.sent.any { it.service == ServiceType.IMAGE_STOPPED } }
        awaitTrue(message = "paused state") { e.state.value is BikeState.Paused }
        val pausedAt = dash.images.size
        Thread.sleep(300)
        assertEquals("no map while the dash shows another screen", pausedAt, dash.images.size)

        dash.push(ServiceType.START_CONTENT_REQUEST, byteArrayOf(1))
        awaitTrue(message = "resumed images") { dash.images.size > pausedAt }
        awaitTrue(message = "live state") { e.state.value is BikeState.Live }
    }

    @Test
    fun missingOrWrongAck_waitsTheFullTimeoutBeforeTheNextFrame() {
        val dash = FakeDash()
        dash.ackSeqOverride = 999 // acks arrive, but for the wrong frame
        start(dash, FakeSource(jpegA))
        awaitTrue(message = "2 images", timeoutMs = 6_000) { dash.images.size >= 2 }
        val gap = dash.images[1].atMs - dash.images[0].atMs
        assertTrue("v1 is stop-and-wait with a 2 s ack timeout; gap was $gap ms", gap in 1_900..3_000)
        assertEquals(2, dash.images[1].imageSeq)
    }

    @Test
    fun slowAck_holdsTheNextFrame() {
        val dash = FakeDash()
        dash.ackDelayMs = 250
        start(dash, FakeSource(jpegA))
        awaitTrue(message = "3 images") { dash.images.size >= 3 }
        val gaps = dash.images.take(3).zipWithNext { a, b -> b.atMs - a.atMs }
        assertTrue("one frame in flight at a time: $gaps", gaps.all { it >= 240 })
        assertEquals(1, dash.peakInFlight)
    }

    @Test
    fun droppedLink_reconnectsAndRestartsSeq() {
        val dash = FakeDash()
        val e = start(dash, FakeSource(jpegA))
        awaitTrue(message = "3 images") { dash.images.size >= 3 }
        val mark = dash.sent.size
        dash.close()
        awaitTrue(message = "reconnect", timeoutMs = 6_000) { dash.opens >= 2 && dash.sent.drop(mark).any { it.service == ServiceType.IMAGE } }
        assertEquals(1, dash.sent.drop(mark).first { it.service == ServiceType.IMAGE }.imageSeq)
        assertTrue(dash.sent.drop(mark).any { it.service == ServiceType.ESN_ACK })
        awaitTrue(message = "live") { e.state.value is BikeState.Live }
    }

    @Test
    fun stop_endsTheSession() {
        val dash = FakeDash()
        val source = FakeSource(jpegA)
        val e = start(dash, source)
        awaitTrue(message = "image") { dash.images.isNotEmpty() }
        e.stop()
        awaitTrue(message = "off") { e.state.value == BikeState.Off }
        awaitTrue(message = "source stopped") { source.stops == 1 }
        val n = dash.sent.size
        Thread.sleep(200)
        assertEquals(n, dash.sent.size)
    }

    @Test
    fun liveState_reportsRateAndAckTime() {
        val dash = FakeDash()
        dash.ackDelayMs = 20
        val e = start(dash, MovingSource(jpegA), fps = 10)
        awaitTrue(message = "measured fps", timeoutMs = 4_000) { (e.state.value as? BikeState.Live)?.fps?.let { it > 0f } == true }
        val live = e.state.value as BikeState.Live
        assertTrue("fps ${live.fps}", live.fps in 6f..12f)
        assertTrue("ack ${live.ackMs}", live.ackMs in 15..200)
    }

    // --- Experimental pipelining (off by default; every test above runs with it off) ---

    @Test
    fun pipelining_keepsTwoFramesOnTheLink_andRoughlyDoublesTheRateOnASlowDash() {
        val dash = FakeDash()
        dash.ackDelayMs = 150 // stop-and-wait would manage ~6.7 fps
        val e = start(dash, MovingSource(jpegA), fps = 30, pipelining = { true })
        awaitTrue(message = "first image") { dash.images.isNotEmpty() }
        Thread.sleep(1_500)
        assertTrue(e.isPipelining)
        assertEquals("never more than two frames on the link", 2, dash.peakInFlight)
        val first = dash.images.first().atMs
        val inWindow = dash.images.count { it.atMs - first in 300 until 1_300 }
        assertTrue("expected ~13 fps pipelined, got $inWindow", inWindow in 11..15)
        assertEquals((1..dash.images.size).toList(), dash.images.map { it.imageSeq })
    }

    @Test
    fun pipelining_respectsMaxFps() {
        val dash = FakeDash()
        start(dash, MovingSource(jpegA), fps = 10, pipelining = { true })
        awaitTrue(message = "first image") { dash.images.isNotEmpty() }
        Thread.sleep(1_100)
        val first = dash.images.first().atMs
        val inWindow = dash.images.count { it.atMs - first < 1_000 }
        assertTrue("expected ~10 frames in 1 s, got $inWindow", inWindow in 9..11)
    }

    @Test
    fun pipelining_outOfOrderAck_fallsBackToStopAndWait() {
        val dash = FakeDash()
        dash.ackDelayMs = 60
        dash.swapAckPairs = true
        val e = start(dash, MovingSource(jpegA), fps = 30, pipelining = { true })
        awaitTrue(message = "fallback") { !e.isPipelining }
        dash.swapAckPairs = false
        Thread.sleep(300) // late acks drain
        dash.resetPeak()
        val n = dash.images.size
        awaitTrue(message = "more images") { dash.images.size >= n + 4 }
        assertEquals("stop-and-wait after the fallback", 1, dash.peakInFlight)
        val gaps = dash.images.drop(n).zipWithNext { a, b -> b.atMs - a.atMs }
        assertTrue("one frame at a time: $gaps", gaps.all { it >= 55 })
    }

    @Test
    fun pipelining_droppedAck_fallsBackAsSoonAsTheNextAckOvertakesIt() {
        val dash = FakeDash()
        dash.ackDelayMs = 40
        dash.dropAcksFor = setOf(3)
        val e = start(dash, MovingSource(jpegA), fps = 30, pipelining = { true })
        awaitTrue(message = "fallback") { !e.isPipelining }
        val sent3 = dash.images[2].atMs
        assertTrue("no 2 s stall", System.currentTimeMillis() - sent3 < 500)
        val n = dash.images.size
        awaitTrue(message = "streaming resumes") { dash.images.size >= n + 3 }
    }

    @Test
    fun pipelining_silentDash_fallsBackAfterTheAckTimeout() {
        val dash = FakeDash()
        dash.ackDelayMs = 40
        val e = start(dash, MovingSource(jpegA), fps = 30, pipelining = { true })
        awaitTrue(message = "two on the link") { dash.peakInFlight == 2 }
        dash.autoAck = false
        val silentAt = System.currentTimeMillis()
        Thread.sleep(1_500)
        assertTrue("still waiting out the ack timeout", e.isPipelining)
        awaitTrue(message = "fallback", timeoutMs = 2_000) { !e.isPipelining }
        assertTrue("gave up after ~2 s", System.currentTimeMillis() - silentAt in 1_800..2_700)
        dash.autoAck = true
        val n = dash.images.size
        awaitTrue(message = "streaming resumes", timeoutMs = 4_000) { dash.images.size >= n + 3 }
    }

    @Test
    fun pipelining_linkDroppingSoonAfterItBegan_disablesItForTheRide() {
        val dash = FakeDash()
        dash.ackDelayMs = 40
        val e = start(dash, MovingSource(jpegA), fps = 30, pipelining = { true })
        awaitTrue(message = "two on the link") { dash.peakInFlight == 2 }
        dash.close()
        awaitTrue(message = "fallback") { !e.isPipelining }
        val mark = dash.sent.size
        awaitTrue(message = "reconnect", timeoutMs = 6_000) { dash.opens >= 2 && dash.sent.drop(mark).count { it.service == ServiceType.IMAGE } >= 4 }
        dash.resetPeak()
        val n = dash.images.size
        awaitTrue(message = "more images") { dash.images.size >= n + 4 }
        assertEquals("stop-and-wait after reconnecting", 1, dash.peakInFlight)
    }

    @Test
    fun pipelining_switchedOffMidRide_goesBackToStopAndWait() {
        val dash = FakeDash()
        dash.ackDelayMs = 60
        var on = true
        val e = start(dash, MovingSource(jpegA), fps = 30, pipelining = { on })
        awaitTrue(message = "two on the link") { dash.peakInFlight == 2 }
        on = false
        assertTrue(!e.isPipelining)
        Thread.sleep(300)
        dash.resetPeak()
        val n = dash.images.size
        awaitTrue(message = "more images") { dash.images.size >= n + 4 }
        assertEquals(1, dash.peakInFlight)
    }

    @Test
    fun pipelining_pausesAndResumesWithTheDash() {
        val dash = FakeDash()
        dash.ackDelayMs = 40
        val e = start(dash, MovingSource(jpegA), fps = 30, pipelining = { true })
        awaitTrue(message = "two on the link") { dash.peakInFlight == 2 }
        dash.push(ServiceType.STOP_CONTENT_REQUEST, byteArrayOf(1))
        awaitTrue(message = "paused") { e.state.value is BikeState.Paused }
        Thread.sleep(300)
        val pausedAt = dash.images.size
        Thread.sleep(200)
        assertEquals(pausedAt, dash.images.size)
        dash.push(ServiceType.START_CONTENT_REQUEST, byteArrayOf(1))
        awaitTrue(message = "resumed") { dash.images.size >= pausedAt + 4 }
        assertTrue("late acks across the pause aren't held against the dash", e.isPipelining)
    }
}
