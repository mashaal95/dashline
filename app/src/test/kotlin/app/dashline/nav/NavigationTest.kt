package app.dashline.nav

import app.dashline.testing.Golden
import app.dashline.testing.hex
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** Fingerprints the turn-panel payloads and the text/countdown logic that feed them. */
class NavigationTest {
    private val snap = NavigationSnapshot(
        active = true,
        turnIcon = NavigationSnapshot.TURN_ICON_ROUNDABOUT,
        nextTurnDistance = 1.2f,
        nextTurnUnit = "km",
        nextRoadName = "Sheikh Zayed Road",
        remainingDistance = 807f,
        remainingUnit = "km",
        remainingTimeMinutes = 512,
        etaMinutesAfterMidnight = 8 * 60 + 9,
        bannerText = "807 km · 8 h 32 min · ETA 8:09am",
    )

    @Test
    fun payloads_areStable() {
        val long = snap.copy(nextRoadName = "Ü".repeat(200), turnIcon = NavigationSnapshot.TURN_ICON_UTURN_RIGHT)
        val lines = listOf(
            "navinfo ${snap.packNavigationInfo().hex()}",
            "navinfo-long-road ${long.packNavigationInfo().hex()}",
            "tbt-row-0 ${snap.packTurnListItem(0).hex()}",
            "tbt-row-300 ${snap.packTurnListItem(300).hex()}",
            "eta ${snap.packEta()?.hex()}",
            "default-navinfo ${NavigationSnapshot().packNavigationInfo().hex()}",
            "manoeuvre-key ${snap.manoeuvreKey}",
        )
        Golden.check("nav-payloads", lines.joinToString("\n"))
    }

    @Test
    fun eta_isOmittedWhenUnknown() {
        assertNull(snap.copy(etaMinutesAfterMidnight = -1).packEta())
        assertNull(snap.copy(etaMinutesAfterMidnight = 24 * 60).packEta())
    }

    @Test
    fun countdown_fallsAt10mStepsAndStopsAtZero() {
        val s = snap.copy(nextTurnDistance = 47f, nextTurnUnit = "m", countdownFromMs = 1_000L, approachMetersPerSecond = 10f)
        assertEquals(40f, s.turnDistanceAt(1_000L))
        assertEquals(40f, s.turnDistanceAt(1_500L)) // 42 m -> 40
        assertEquals(20f, s.turnDistanceAt(3_000L)) // 27 m -> 20
        assertEquals(0f, s.turnDistanceAt(60_000L))
        assertEquals(47f, s.copy(countdownFromMs = 0L).turnDistanceAt(3_000L))
    }

    @Test
    fun banner_formatsTripLine() {
        val cases = listOf(
            NavBanner.format("807 km", 512, 8 * 60 + 9),
            NavBanner.format("", 45, -1),
            NavBanner.format("2.4 km", 0, 0),
            NavBanner.format("1 km", 60, 12 * 60),
            NavBanner.format("", 0, -1),
            NavBanner.street("Turn right onto King Street"),
            NavBanner.street("Head towards Dubai Marina"),
            NavBanner.street("Continue straight"),
        )
        Golden.check("nav-banner", cases.joinToString("\n") { "'$it'" })
    }

    @Test
    fun approach_estimatesSpeedAndCountsDownWhenMapsGoesQuiet() {
        val a = TurnApproach()
        assertNull(a.observe("right|King St", 200f, 0L))
        assertNull(a.observe("right|King St", 150f, 5_000L)) // 10 m/s
        assertNull(a.observe("right|King St", 50f, 15_000L)) // 10 m/s
        val c = a.observe("right|King St", null, 16_000L)!!
        assertEquals(TurnApproach.Countdown(50f, 15_000L, 10f), c)
        assertEquals(c, a.observe("right|King St", null, 17_000L)) // same countdown while quiet
        assertNull(a.observe("left|Queen St", null, 18_000L)) // new turn, nothing known yet
        assertNull(a.observe("left|Queen St", 400f, 19_000L))
        assertEquals(8f, a.observe("left|Queen St", null, 20_000L)!!.metersPerSecond) // default speed
    }
}
