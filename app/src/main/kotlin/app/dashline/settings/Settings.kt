package app.dashline.settings

import android.content.Context
import android.content.SharedPreferences
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

enum class NightMode { AUTO, DAY, NIGHT }

/** Every tunable in one place, persisted, and observable by the UI and the ride alike. */
object Settings {
    const val SCALE_MIN = 100
    const val SCALE_MAX = 400
    const val SCALE_STEP = 10
    const val SCALE_DEFAULT = 220
    const val CROP_MIN = 0
    const val CROP_MAX = 240
    const val CROP_STEP = 4
    const val CROP_DEFAULT = 0
    const val FPS_MIN = 5
    const val FPS_MAX = 20
    const val FPS_DEFAULT = 15
    const val QUALITY_MIN = 40
    const val QUALITY_MAX = 90
    const val QUALITY_DEFAULT = 70

    private lateinit var prefs: SharedPreferences

    class Pref<T>(
        private val key: String,
        private val default: T,
        private val read: SharedPreferences.(String, T) -> T,
        private val write: SharedPreferences.Editor.(String, T) -> Unit,
        private val normalize: (T) -> T = { it },
    ) {
        private val flow = MutableStateFlow(default)
        val state: StateFlow<T> = flow.asStateFlow()
        val value: T get() = flow.value

        internal fun load() { flow.value = normalize(prefs.read(key, default)) }

        fun set(value: T) {
            val v = normalize(value)
            if (v == flow.value) return
            flow.value = v
            prefs.edit().apply { write(key, v) }.apply()
        }
    }

    private fun int(key: String, default: Int, min: Int, max: Int, step: Int = 1) = Pref(
        key, default, { k, d -> getInt(k, d) }, { k, v -> putInt(k, v) },
        { v -> (min + Math.round((v - min).toFloat() / step) * step).coerceIn(min, max) },
    )

    private fun bool(key: String, default: Boolean) = Pref(key, default, { k, d -> getBoolean(k, d) }, { k, v -> putBoolean(k, v) })

    val scale = int("aa_scale", SCALE_DEFAULT, SCALE_MIN, SCALE_MAX, SCALE_STEP)
    val cropRight = int("aa_crop_right", CROP_DEFAULT, CROP_MIN, CROP_MAX, CROP_STEP)
    val maxFps = int("max_fps", FPS_DEFAULT, FPS_MIN, FPS_MAX)
    val quality = int("jpeg_quality", QUALITY_DEFAULT, QUALITY_MIN, QUALITY_MAX, 5)
    val night = Pref(
        "night_mode", NightMode.AUTO,
        { k, d -> runCatching { NightMode.valueOf(getString(k, d.name)!!) }.getOrDefault(d) },
        { k, v -> putString(k, v.name) },
    )
    val autoStart = bool("auto_start", false)
    val autoStop = bool("auto_stop", true)
    /** Ease the frame rate (never picture quality) as the phone heats up. */
    val thermalEase = bool("thermal_ease", true)
    /** Experimental: two frames on the Bluetooth link at once. Falls back to one by itself. */
    val pipelining = bool("experimental_pipelining", false)

    fun init(context: Context) {
        if (::prefs.isInitialized) return
        prefs = context.applicationContext.getSharedPreferences("dashline", Context.MODE_PRIVATE)
        listOf(scale, cropRight, maxFps, quality, night, autoStart, autoStop, thermalEase, pipelining).forEach { it.load() }
    }
}
