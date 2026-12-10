package app.dashline.ride

import android.os.PowerManager.THERMAL_STATUS_CRITICAL
import android.os.PowerManager.THERMAL_STATUS_EMERGENCY
import android.os.PowerManager.THERMAL_STATUS_LIGHT
import android.os.PowerManager.THERMAL_STATUS_MODERATE
import android.os.PowerManager.THERMAL_STATUS_NONE
import android.os.PowerManager.THERMAL_STATUS_SEVERE
import android.os.PowerManager.THERMAL_STATUS_SHUTDOWN
import app.dashline.settings.Settings
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment

@RunWith(RobolectricTestRunner::class)
class ThermalPolicyTest {
    @Test
    fun easesOnlyTheFrameRate_stepByStep() {
        val at15 = listOf(THERMAL_STATUS_NONE, THERMAL_STATUS_LIGHT, THERMAL_STATUS_MODERATE, THERMAL_STATUS_SEVERE,
            THERMAL_STATUS_CRITICAL, THERMAL_STATUS_EMERGENCY, THERMAL_STATUS_SHUTDOWN).map { ThermalPolicy.cap(15, it, enabled = true) }
        assertEquals(listOf(15, 15, 12, 9, 7, 7, 7), at15)
        assertEquals(listOf(20, 20, 16, 12, 10), (0..4).map { ThermalPolicy.cap(20, it, enabled = true) })
    }

    @Test
    fun neverBelowTheMinimum_orAboveTheSetting() {
        for (fps in Settings.FPS_MIN..Settings.FPS_MAX) for (status in 0..6) {
            val capped = ThermalPolicy.cap(fps, status, enabled = true)
            assertTrue("$fps fps at $status -> $capped", capped in Settings.FPS_MIN..fps)
        }
    }

    @Test
    fun offMeansOff() {
        assertEquals(15, ThermalPolicy.cap(15, THERMAL_STATUS_SHUTDOWN, enabled = false))
    }

    @Test
    fun settingDefaultsToOn() {
        Settings.init(RuntimeEnvironment.getApplication())
        assertTrue(Settings.thermalEase.value)
    }
}
