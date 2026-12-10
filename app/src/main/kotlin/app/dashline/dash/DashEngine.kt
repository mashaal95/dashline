package app.dashline.dash

import app.dashline.core.Logger
import app.dashline.nav.NavigationSnapshot
import app.dashline.nav.NavigationState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.channels.ReceiveChannel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/** Produces dash-sized JPEGs; pulled by the engine at its own pace. */
interface FrameSource {
    fun start()
    fun latestFrame(): ByteArray?
    fun stop()
    fun resizeOutput(width: Int, height: Int) {}
}

/** What the bike link is doing, for the UI. */
sealed interface BikeState {
    data object Off : BikeState
    data class Searching(val reason: String?) : BikeState
    data class Handshaking(val dash: String) : BikeState
    data class Live(val dash: String, val fps: Float, val kbPerFrame: Int, val ackMs: Int) : BikeState
    /** The rider switched the dash to another screen; no map is sent until it asks again. */
    data class Paused(val dash: String) : BikeState
}

/**
 * Runs the NaviLite session with the bike: connect -> handshake -> stream frames and turn info,
 * reconnecting forever until [stop]. Stop-and-wait: one frame on the link at a time, the freshest.
 *
 * Experimental [pipelining]: up to [PIPELINE_DEPTH] frames on the link, so the next frame crosses
 * Bluetooth while the dash decodes the last. No public source says the dash accepts this, so the
 * engine watches for any sign it doesn't (an ack out of order, a missing ack, or the link dropping
 * soon after pipelining began) and falls back to stop-and-wait for the rest of the ride.
 */
class DashEngine(
    private val channel: ByteChannel,
    private val screen: FrameSource,
    private val maxFps: () -> Int,
    private val onFrameSent: (ByteArray) -> Unit = {},
    private val pipelining: () -> Boolean = { false },
) {
    private val _state = MutableStateFlow<BikeState>(BikeState.Off)
    val state: StateFlow<BikeState> = _state.asStateFlow()

    private var job: Job? = null
    @Volatile private var running = false
    @Volatile var dashName: String = "Bike"
    private var seq = 1

    fun start(scope: CoroutineScope) {
        if (job != null) return
        running = true
        _state.value = BikeState.Searching(null)
        job = scope.launch(Dispatchers.IO) {
            try {
                screen.start()
                var connectedOnce = false
                var failures = 0
                while (running) {
                    try {
                        channel.open()
                        if (!running) break
                        _state.value = BikeState.Handshaking(dashName)
                        val reader = FrameReader(channel)
                        val size = handshakeWithTimeout(reader)
                        if (!running) break
                        Logger.d("session: dash size ${size.width}x${size.height}")
                        screen.resizeOutput(size.width, size.height)
                        connectedOnce = true
                        failures = 0
                        seq = 1
                        streamLoop(reader)
                    } catch (t: Throwable) {
                        if (!running) break
                        val pipelinedFor = pipelineStartedAt.let { if (it == 0L) null else now() - it }
                        if (pipelinedFor != null && pipelinedFor < PIPELINE_PROBATION_MS) {
                            fallBack("the link dropped $pipelinedFor ms after pipelining began")
                        }
                        pipelineStartedAt = 0L
                        failures++
                        val reason = friendly(t)
                        if (connectedOnce && failures == 1) Logger.e("session dropped; reconnecting", t)
                        else if (failures == 1 || failures % 10 == 0) Logger.d("session: waiting for the bike ($failures: ${t.message})")
                        _state.value = BikeState.Searching(reason)
                        runCatching { channel.close() }
                        var remaining = RECONNECT_DELAY_MS
                        while (running && remaining > 0) {
                            delay(100)
                            remaining -= 100
                        }
                    }
                }
            } finally {
                running = false
                runCatching { screen.stop() }
                runCatching { channel.close() }
                _state.value = BikeState.Off
            }
        }
    }

    fun stop() {
        running = false
        runCatching { channel.close() } // unblocks the blocking reader
        job = null
    }

    private fun friendly(t: Throwable): String? {
        val m = t.message.orEmpty()
        return when {
            "not paired" in m -> "Pair the bike in Bluetooth settings"
            "Bluetooth is off" in m -> "Turn Bluetooth on"
            else -> null
        }
    }

    /** Blocking reads ignore coroutine timeouts, so a missed reply is unblocked by closing the link. */
    private suspend fun handshakeWithTimeout(reader: FrameReader): DashSize = coroutineScope {
        val watchdog = launch {
            delay(HANDSHAKE_TIMEOUT_MS)
            if (running) {
                Logger.e("session: handshake timed out; reconnecting")
                runCatching { channel.close() }
            }
        }
        try {
            Handshake(channel, reader).perform()
        } finally {
            watchdog.cancel()
        }
    }

    @Volatile private var dashRequestedContent = false
    @Volatile private var mapPaused = false
    /** The last picture put on the link (by identity), to tell a new picture from a repeat. */
    @Volatile private var lastSentFrame: ByteArray? = null

    /** A frame on the link awaiting its IMAGE_ACK (pipelined mode). */
    private class InFlight(val seq: Int, val sentAt: Long)
    private val inFlight = ArrayDeque<InFlight>()
    /** Cleared for the rest of the ride the first time the dash shows it can't take pipelining. */
    @Volatile private var pipelineAllowed = true
    /** When this session first had more than one frame on the link (0 = not yet). */
    @Volatile private var pipelineStartedAt = 0L

    /** Whether frames are pipelined right now: the setting is on and the dash hasn't objected. */
    val isPipelining: Boolean get() = pipelineAllowed && pipelining()

    private fun fallBack(reason: String) {
        if (pipelineAllowed) Logger.e("pipelining: $reason; stop-and-wait for the rest of this ride")
        pipelineAllowed = false
        inFlight.clear()
    }

    private suspend fun streamLoop(reader: FrameReader) = coroutineScope {
        val incoming = Channel<NaviFrameView>(Channel.BUFFERED)
        val receiver = launch(Dispatchers.IO) {
            try {
                while (running && isActive) incoming.send(reader.next())
            } catch (t: Throwable) {
                if (running) incoming.close(t)
            } finally {
                incoming.close()
            }
        }
        try {
            var lastSend = 0L
            var acks = 0
            var windowStart = now()
            var ackMsTotal = 0L
            var lastKb = 0
            var timeouts = 0
            var lastSnapshot = NavigationSnapshot()
            var lastNavSyncMs = 0L
            var lastManoeuvreKey: String? = null
            var manoeuvreIndex = 0
            dashRequestedContent = false
            mapPaused = false
            lastSentFrame = null
            inFlight.clear()
            pipelineStartedAt = 0L
            _state.value = BikeState.Live(dashName, 0f, 0, 0)

            fun recordAck(ms: Long) {
                timeouts = 0
                ackMsTotal += ms
                acks++
                val elapsed = now() - windowStart
                if (elapsed >= 1000) {
                    _state.value = BikeState.Live(dashName, acks * 1000f / elapsed, lastKb, (ackMsTotal / acks).toInt())
                    acks = 0
                    ackMsTotal = 0L
                    windowStart = now()
                }
            }

            /** Pipelined mode: acks must come back in send order; anything else ends the experiment. */
            fun onPipelinedFrame(f: NaviFrameView) {
                if (f.serviceType != ServiceType.IMAGE_ACK) return onDashMessage(f)
                val acked = ackSeq(f) ?: return
                val i = inFlight.indexOfFirst { it.seq == acked }
                when {
                    i == 0 -> recordAck(now() - inFlight.removeFirst().sentAt)
                    i > 0 -> fallBack("IMAGE_ACK $acked arrived before ${inFlight.first().seq}'s")
                    else -> Unit // a frame already given up on
                }
            }

            while (running) {
                val nav = NavigationState.snapshot.value
                val nowMs = now()
                val navChanged = nav != lastSnapshot
                val periodic = nav.active && nowMs - lastNavSyncMs >= 2000L
                val dashAsked = dashRequestedContent
                dashRequestedContent = false
                if (nav.active && (!lastSnapshot.active || dashAsked)) {
                    // The dash only fills its left turn panel for a route it has seen start.
                    for (p in intArrayOf(0, 100, 0xff)) send(ServiceType.ROUTE_CALC_PROGRESS, PDT_VALUE, byteArrayOf(p.toByte(), 0))
                    send(ServiceType.NAV_STATUS, PDT_VALUE, byteArrayOf(1, 0))
                    send(ServiceType.VIA_POINT_COUNT, PDT_VALUE, NavigationSnapshot.u16(0))
                    lastManoeuvreKey = null
                }
                if (nav.active && nav.manoeuvreKey != lastManoeuvreKey) {
                    if (lastManoeuvreKey != null) manoeuvreIndex++
                    lastManoeuvreKey = nav.manoeuvreKey
                    send(ServiceType.TBT_LIST, PDT_POINTER, NavigationSnapshot.u16(1) + byteArrayOf(0))
                    send(ServiceType.TBT_LIST_DATA, PDT_POINTER, nav.packTurnListItem(manoeuvreIndex))
                    send(ServiceType.ACTIVE_TBT_INDEX, PDT_VALUE, NavigationSnapshot.u16(manoeuvreIndex))
                }
                if (!nav.active) {
                    lastManoeuvreKey = null
                    manoeuvreIndex = 0
                }
                if (navChanged || periodic) {
                    if (nav.active != lastSnapshot.active || periodic) {
                        send(ServiceType.NAV_STATUS, PDT_VALUE, if (nav.active) byteArrayOf(1, 0) else byteArrayOf(0, 0))
                        if (nav.active) send(ServiceType.VIA_POINT_COUNT, PDT_VALUE, byteArrayOf(0, 0))
                    }
                    if (nav.active) {
                        val road = nav.bannerText.ifEmpty { nav.nextRoadName }
                        if (road.isNotEmpty()) send(ServiceType.CUR_ROAD_NAME, PDT_POINTER, road.encodeToByteArray().take(64).toByteArray())
                        nav.packEta()?.let { send(ServiceType.ETA, PDT_POINTER, it) }
                        send(ServiceType.NAVIGATION_INFO, PDT_POINTER, nav.packNavigationInfo(nowMs))
                        lastNavSyncMs = nowMs
                    }
                    lastSnapshot = nav
                }

                if (mapPaused) {
                    inFlight.clear()
                    while (true) onDashMessage(incoming.tryReceive().getOrNull() ?: break)
                    if (incoming.isClosedForReceive) incoming.receive() // surfaces the link error
                    _state.value = BikeState.Paused(dashName)
                    delay(50)
                    continue
                }

                val pipelined = isPipelining
                if (!pipelined) {
                    inFlight.clear() // switched off mid-ride: late acks are ignored like any stale ack
                } else {
                    while (true) onPipelinedFrame(incoming.tryReceive().getOrNull() ?: break)
                    if (incoming.isClosedForReceive) incoming.receive() // surfaces the link error
                    val oldest = inFlight.firstOrNull()
                    if (oldest != null && now() - oldest.sentAt >= ACK_TIMEOUT_MS) {
                        fallBack("no IMAGE_ACK for ${oldest.seq} in $ACK_TIMEOUT_MS ms")
                        continue
                    }
                    if (oldest != null && inFlight.size >= PIPELINE_DEPTH) {
                        // Window full: wait for the oldest frame's ack (or its deadline).
                        val f = withTimeoutOrNull(oldest.sentAt + ACK_TIMEOUT_MS - now()) { incoming.receiveCatching().getOrThrow() }
                        if (f != null) onPipelinedFrame(f)
                        continue
                    }
                }

                val jpeg = screen.latestFrame()
                if (jpeg == null) {
                    delay(15)
                    continue
                }
                // Like an LTPO screen: full rate while the picture changes, a keepalive trickle while
                // it doesn't. Sources hand back the same array until the picture changes, and an idle
                // wait is taken in short steps so a new picture still goes out within ~15 ms.
                val fps = maxFps().coerceIn(1, 30)
                val unchanged = jpeg === lastSentFrame
                val interval = 1000L / (if (unchanged) minOf(fps, KEEPALIVE_FPS) else fps)
                val wait = interval - (now() - lastSend)
                if (wait > 0L) {
                    if (unchanged) {
                        delay(minOf(wait, IDLE_POLL_MS))
                        continue
                    }
                    delay(wait)
                }
                lastSentFrame = jpeg
                val sentAt = now()
                lastSend = sentAt
                val sentSeq = seq and 0xffff
                sendImage(jpeg)
                onFrameSent(jpeg)
                lastKb = jpeg.size / 1024
                if (pipelined) {
                    inFlight.addLast(InFlight(sentSeq, sentAt))
                    if (inFlight.size > 1 && pipelineStartedAt == 0L) {
                        pipelineStartedAt = sentAt
                        Logger.d("pipelining: ${inFlight.size} frames on the link")
                    }
                    continue
                }
                val acked = awaitImageAck(incoming, sentSeq, ACK_TIMEOUT_MS, onOtherFrame = ::onDashMessage)
                if (!running) break
                if (!acked) {
                    timeouts++
                    if (timeouts == 1 || timeouts % 10 == 0) Logger.e("session: no IMAGE_ACK for $sentSeq ($timeouts in a row)")
                    continue
                }
                recordAck(now() - sentAt)
            }
        } finally {
            runCatching { channel.close() }
            receiver.cancel()
            incoming.cancel()
        }
    }

    private fun onDashMessage(frame: NaviFrameView) {
        val contentType = frame.payload.firstOrNull()?.toInt()?.and(0xff)
        when (frame.serviceType) {
            ServiceType.START_CONTENT_REQUEST -> {
                Logger.d("session: dash requests content type=$contentType")
                if (contentType == 1 || contentType == 2) dashRequestedContent = true
                if (contentType == 1 && mapPaused) {
                    mapPaused = false
                    lastSentFrame = null // the dash is back on the map: repaint now, not at keepalive pace
                    _state.value = BikeState.Live(dashName, 0f, 0, 0)
                }
            }
            ServiceType.STOP_CONTENT_REQUEST -> {
                Logger.d("session: dash stops content type=$contentType")
                if (contentType == 1 && !mapPaused) {
                    mapPaused = true
                    send(ServiceType.IMAGE_STOPPED, PDT_VALUE, ByteArray(0))
                }
            }
            VEHICLE_SPEED -> Unit
            ServiceType.IMAGE_ACK -> Unit // late, for a frame already given up on
            else -> Logger.d("session: dash message service=${frame.serviceType} size=${frame.payload.size}")
        }
    }

    private fun send(service: Int, pdt: Int, payload: ByteArray) =
        channel.write(NaviLiteCodec.build(FRAME_TYPE_PHONE, service, pdt, payload))

    private fun sendImage(jpeg: ByteArray) {
        val nav = NavigationState.snapshot.value
        // IMAGE_NAVIGATION (0) while navigating makes the dash open its left turn panel and shift
        // the map right; Expanded (3) fills the screen otherwise. The turn info goes before every
        // frame, as StreetCross does, or the panel stays blank on this dash generation.
        val imageType = if (nav.active) 0 else 3
        if (nav.active) send(ServiceType.NAVIGATION_INFO, PDT_POINTER, nav.packNavigationInfo(now()))
        val s = seq++
        channel.write(NaviLiteCodec.build(FRAME_TYPE_PHONE, ServiceType.IMAGE, PDT_POINTER, 3 + jpeg.size) { out, at ->
            out[at] = imageType.toByte()
            out[at + 1] = (s and 0xff).toByte()
            out[at + 2] = ((s ushr 8) and 0xff).toByte()
            jpeg.copyInto(out, at + 3)
        })
    }

    private fun now() = System.currentTimeMillis()

    private companion object {
        const val RECONNECT_DELAY_MS = 1500L
        const val HANDSHAKE_TIMEOUT_MS = 5000L
        const val ACK_TIMEOUT_MS = 2000L
        const val VEHICLE_SPEED = 65
        /** Repeat rate for an unchanged picture, so the dash never thinks the phone has gone. */
        const val KEEPALIVE_FPS = 5
        const val IDLE_POLL_MS = 15L
        /** Frames on the link at once when pipelining. */
        const val PIPELINE_DEPTH = 2
        /** A link drop this soon after pipelining began is blamed on pipelining. */
        const val PIPELINE_PROBATION_MS = 10_000L
    }
}

/** Returns only for the expected IMAGE_ACK or its deadline; a closed link propagates to reconnect. */
internal suspend fun awaitImageAck(
    incoming: ReceiveChannel<NaviFrameView>,
    expectedSeq: Int,
    timeoutMs: Long,
    onOtherFrame: (NaviFrameView) -> Unit = {},
): Boolean = withTimeoutOrNull(timeoutMs) {
    while (true) {
        val f = incoming.receiveCatching().getOrThrow()
        if (f.serviceType == ServiceType.IMAGE_ACK) {
            if (ackSeq(f) == expectedSeq) break
        } else {
            onOtherFrame(f)
        }
    }
    true
} == true

/** The frame seq an IMAGE_ACK acknowledges (u16 LE), or null if it carries none. */
internal fun ackSeq(f: NaviFrameView): Int? {
    val p = f.payload
    return if (p.size >= 2) (p[0].toInt() and 0xff) or ((p[1].toInt() and 0xff) shl 8) else null
}
