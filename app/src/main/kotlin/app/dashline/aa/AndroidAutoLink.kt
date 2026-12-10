package app.dashline.aa

import android.content.Context
import android.content.res.Configuration
import app.dashline.core.Logger
import app.dashline.settings.NightMode
import app.dashline.settings.Settings
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.net.ConnectException

/** What the Android Auto side is doing, for the UI. */
enum class AaState { OFF, NO_SERVER, CONNECTING, WAITING_FOR_VIDEO, PROJECTING }

/**
 * Keeps an Android Auto projection running against the phone's own head unit server, so Google
 * Maps renders for the dash with the phone locked or in use, with no ADB or Wi-Fi. Needs Android
 * Auto's developer option "Start head unit server" (switched on again after each reboot).
 */
class AndroidAutoLink(context: Context, private val maxFps: () -> Int = { Settings.maxFps.value }) {
    private val appContext = context.applicationContext
    private val decoder = AaVideoDecoder()
    @Volatile private var running = false
    @Volatile private var restartRequested = false
    @Volatile private var headUnit: AaHeadUnit? = null
    @Volatile private var sessionScale = 0
    private var thread: Thread? = null
    private var scope: CoroutineScope? = null

    private val _state = MutableStateFlow(AaState.OFF)
    val state: StateFlow<AaState> = _state.asStateFlow()

    fun latestFrame(): ByteArray? = decoder.latestFrame()

    fun resizeOutput(width: Int, height: Int) {
        decoder.outputWidth = width
        decoder.outputHeight = height
    }

    @Synchronized
    fun start() {
        if (running) return
        running = true
        val s = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        scope = s
        s.launch { Settings.cropRight.state.collect { decoder.cropRight = it } }
        s.launch { Settings.quality.state.collect { decoder.jpegQuality = it } }
        // Convert no faster than the dash is sent to (the setting, eased when the phone is hot).
        s.launch {
            while (isActive) {
                decoder.convertIntervalMs = 1000L / maxFps().coerceAtLeast(1)
                delay(500)
            }
        }
        // Scale is part of Android Auto's session setup, so a new one needs a fresh session. Wait
        // for the slider to settle so dragging it doesn't reconnect at every step.
        @OptIn(FlowPreview::class)
        s.launch {
            Settings.scale.state.drop(1).debounce(SCALE_SETTLE_MS).collect { scale ->
                if (running && scale != sessionScale) {
                    Logger.i("aa: scale $sessionScale -> $scale; reconnecting Android Auto")
                    restartRequested = true
                    headUnit?.stop()
                }
            }
        }
        s.launch { Settings.night.state.collect { headUnit?.refreshNight() } }
        // AUTO follows the phone's dark theme, which may flip at sunset; check it now and then.
        s.launch {
            while (isActive) {
                delay(30_000)
                headUnit?.refreshNight()
            }
        }
        // Video can start a moment after the session; surface that as its own state.
        s.launch {
            while (isActive) {
                delay(250)
                val unit = headUnit
                if (unit != null && unit.connected) {
                    _state.value = if (unit.videoStarted && decoder.latestFrame() != null) AaState.PROJECTING else AaState.WAITING_FOR_VIDEO
                }
            }
        }
        thread = Thread(::loop, "aa-session").apply { isDaemon = true; start() }
    }

    @Synchronized
    fun stop() {
        running = false
        scope?.cancel()
        scope = null
        headUnit?.stop()
        thread?.interrupt()
        thread = null
        _state.value = AaState.OFF
    }

    private fun isNight(): Boolean = when (Settings.night.value) {
        NightMode.DAY -> false
        NightMode.NIGHT -> true
        NightMode.AUTO -> (appContext.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) ==
            Configuration.UI_MODE_NIGHT_YES
    }

    private fun loop() {
        var lastError: String? = null
        while (running) {
            sessionScale = Settings.scale.value
            val unit = AaHeadUnit(appContext, decoder, sessionScale, ::isNight) { nav ->
                Logger.d("aa nav raw: $nav")
                AaNavigationBridge.onNavigation(nav)
            }
            headUnit = unit
            if (_state.value != AaState.NO_SERVER) _state.value = AaState.CONNECTING
            try {
                Logger.i("aa: connecting (scale $sessionScale)")
                unit.run()
                Logger.i("aa: session ended")
                lastError = null
            } catch (e: ConnectException) {
                _state.value = AaState.NO_SERVER
                val message = "head unit server not running (Android Auto > developer settings > Start head unit server)"
                if (message != lastError) Logger.w("aa: $message")
                lastError = message
            } catch (t: Throwable) {
                if (running && !restartRequested) {
                    val message = "${t.javaClass.simpleName}: ${t.message}"
                    if (message != lastError) Logger.w("aa: session failed: $message", t)
                    lastError = message
                }
            } finally {
                headUnit = null
                AaNavigationBridge.reset() // the notification listener may take the panel back
            }
            if (!running) break
            if (_state.value != AaState.NO_SERVER) _state.value = AaState.CONNECTING
            val wait = if (restartRequested) RESTART_MS else RETRY_MS
            restartRequested = false
            try {
                Thread.sleep(wait)
            } catch (_: InterruptedException) {
                break
            }
        }
    }

    private companion object {
        const val RETRY_MS = 2_000L
        const val RESTART_MS = 500L
        const val SCALE_SETTLE_MS = 1_200L
    }
}
