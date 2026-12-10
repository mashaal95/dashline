package app.dashline.ride

import android.content.Context
import android.os.PowerManager
import app.dashline.core.Logger
import app.dashline.settings.Settings
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * How far to ease the frame rate as the phone heats up. A phone on the bars in the sun, charging,
 * decoding video and running Bluetooth is a prime candidate for the OS's own (much harsher)
 * throttling. Only the frame rate eases; picture quality never does, so the map stays legible.
 */
object ThermalPolicy {
    /** The frame rate to use for the rider's [fps] setting at Android thermal [status]. */
    fun cap(fps: Int, status: Int, enabled: Boolean): Int {
        if (!enabled) return fps
        val percent = when {
            status >= PowerManager.THERMAL_STATUS_CRITICAL -> 50
            status == PowerManager.THERMAL_STATUS_SEVERE -> 60
            status == PowerManager.THERMAL_STATUS_MODERATE -> 80
            else -> 100 // NONE, LIGHT
        }
        return maxOf(fps * percent / 100, minOf(fps, Settings.FPS_MIN))
    }

    fun describe(status: Int): String = when (status) {
        PowerManager.THERMAL_STATUS_NONE -> "cool"
        PowerManager.THERMAL_STATUS_LIGHT -> "warm"
        PowerManager.THERMAL_STATUS_MODERATE -> "hot"
        PowerManager.THERMAL_STATUS_SEVERE -> "very hot"
        else -> "critical"
    }
}

/** Follows the phone's thermal status (Android 10+) for the length of a ride. */
class ThermalMonitor(context: Context) {
    private val power = context.getSystemService(PowerManager::class.java)
    private val _status = MutableStateFlow(power.currentThermalStatus)
    val status: StateFlow<Int> = _status.asStateFlow()

    private val listener = PowerManager.OnThermalStatusChangedListener { s ->
        if (s != _status.value) {
            _status.value = s
            val fps = Settings.maxFps.value
            Logger.i("thermal: phone ${ThermalPolicy.describe(s)} (status $s); frame rate ${ThermalPolicy.cap(fps, s, Settings.thermalEase.value)}/$fps fps")
        }
    }

    fun start() = power.addThermalStatusListener(listener)

    fun stop() = runCatching { power.removeThermalStatusListener(listener) }

    /** The frame rate to send at right now. */
    fun fps(): Int = ThermalPolicy.cap(Settings.maxFps.value, status.value, Settings.thermalEase.value)
}
