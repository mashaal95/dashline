package app.dashline.ride

import android.graphics.BitmapFactory
import app.dashline.nav.NavigationSnapshot
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertSame
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.GraphicsMode

/**
 * The drawn fallback card. Pixels depend on host fonts, so this pins the contract instead: a JPEG at
 * the dash's size, the same array while nothing visible changes, a new one when something does.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class TurnCardSourceTest {
    private var nav = NavigationSnapshot()
    private var now = 0L
    private var idle = "Connecting to Android Auto…"
    private val card = TurnCardSource(snapshot = { nav }, clock = { now }, idleMessage = { idle })

    @Test
    fun rendersJpegAtTheDashSize() {
        for ((w, h) in listOf(480 to 240, 480 to 234)) {
            card.resizeOutput(w, h)
            val jpeg = card.latestFrame()
            val opts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeByteArray(jpeg, 0, jpeg.size, opts)
            assertEquals("image/jpeg", opts.outMimeType)
            assertEquals(w, opts.outWidth)
            assertEquals(h, opts.outHeight)
        }
    }

    @Test
    fun sameArray_whileNothingVisibleChanges_newArrayWhenItDoes() {
        val a = card.latestFrame()
        assertSame(a, card.latestFrame())
        idle = "Start a route in Google Maps"
        val b = card.latestFrame()
        assertNotSame(a, b)

        nav = NavigationSnapshot(active = true, turnIcon = NavigationSnapshot.TURN_ICON_LEFT, nextTurnDistance = 120f, nextRoadName = "King St")
        val c = card.latestFrame()
        assertNotSame(b, c)
        now = 5_000L // no countdown running, so time alone changes nothing
        assertSame(c, card.latestFrame())
        nav = nav.copy(nextTurnDistance = 110f)
        assertNotSame(c, card.latestFrame())
    }

    @Test
    fun countdown_redrawsAsTimePasses() {
        nav = NavigationSnapshot(active = true, nextTurnDistance = 50f, countdownFromMs = 1L, approachMetersPerSecond = 10f)
        now = 1L
        val a = card.latestFrame()
        now = 2_001L
        assertNotSame(a, card.latestFrame())
    }

    @Test
    fun distanceFormatting() {
        val cases = listOf(0f to "m", 999f to "m", 1000f to "m", 1049f to "m", 1.25f to "km", 12.34f to "km", 3f to "mi", 0.5f to "mi")
        assertEquals(
            listOf("0 m", "999 m", "1 km", "1 km", "1.3 km", "12 km", "3 mi", "0.5 mi"),
            cases.map { (v, u) -> TurnCardSource.formatDistance(v, u) },
        )
    }
}
