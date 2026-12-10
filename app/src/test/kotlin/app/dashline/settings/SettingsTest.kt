package app.dashline.settings

import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment

/** Pins the tunables' defaults and how out-of-range or off-step values are normalised. */
@RunWith(RobolectricTestRunner::class)
class SettingsTest {
    @Before fun setUp() = Settings.init(RuntimeEnvironment.getApplication())

    @Test
    fun defaults() {
        assertEquals(220, Settings.SCALE_DEFAULT)
        assertEquals(0, Settings.CROP_DEFAULT)
        assertEquals(15, Settings.FPS_DEFAULT)
        assertEquals(70, Settings.QUALITY_DEFAULT)
        assertEquals("thermal easing is on out of the box", true, Settings.thermalEase.value)
        assertEquals("pipelining is an opt-in experiment", false, Settings.pipelining.value)
    }

    @Test
    fun normalisation() {
        Settings.scale.set(233); assertEquals(230, Settings.scale.value)
        Settings.scale.set(1_000); assertEquals(400, Settings.scale.value)
        Settings.cropRight.set(7); assertEquals(8, Settings.cropRight.value)
        Settings.maxFps.set(99); assertEquals(20, Settings.maxFps.value)
        Settings.maxFps.set(1); assertEquals(5, Settings.maxFps.value)
        Settings.quality.set(72); assertEquals(70, Settings.quality.value)
        Settings.quality.set(73); assertEquals(75, Settings.quality.value)
        Settings.night.set(NightMode.NIGHT); assertEquals(NightMode.NIGHT, Settings.night.value)
    }
}
