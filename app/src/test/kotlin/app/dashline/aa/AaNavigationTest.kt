package app.dashline.aa

import app.dashline.nav.NavigationSnapshot
import app.dashline.nav.NavigationState
import app.dashline.testing.Golden
import app.dashline.testing.hex
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** Fingerprints the hand-rolled protobuf and Android Auto's instrument-cluster feed -> turn panel. */
@RunWith(RobolectricTestRunner::class)
class AaNavigationTest {
    @Before fun setUp() { AaNavigationBridge.reset(); NavigationState.clear() }
    @After fun tearDown() { AaNavigationBridge.reset(); NavigationState.clear() }

    private fun message(id: Int, body: ProtoWriter): AaTransport.Message {
        val b = body.toByteArray()
        val payload = byteArrayOf((id shr 8).toByte(), id.toByte()) + b
        return AaTransport.Message(AaHeadUnit.CH_NAVIGATION, 0, id, payload, 2)
    }

    @Test
    fun protoWriter_bytesAreStable_andReaderRoundTrips() {
        val w = ProtoWriter()
            .int(1, 3).varint(2, 1L shl 40).bool(3, true).string(4, "Dashline")
            .message(5) { int(1, 800); int(2, 480) }
            .message(5) { int(1, 1) }
        val bytes = w.toByteArray()
        val r = ProtoReader(bytes)
        assertEquals(3, r.int(1))
        assertEquals(1L shl 40, r.long(2))
        assertEquals(1, r.int(3))
        assertEquals("Dashline", r.string(4))
        assertEquals(listOf(800, 1), r.messages(5).map { it.int(1) })
        assertEquals(480, r.message(5)?.int(2))
        Golden.check("proto-writer", bytes.hex())
    }

    @Test
    fun clusterFeed_buildsTheTurnPanel() {
        AaNavigationBridge.onNavigation(AaNavigation.parse(message(0x8006, ProtoWriter()
            .message(1) {
                message(1) { int(1, 8) } // turn right
                message(2) { string(1, "King Street") }
                message(4) { string(1, "Turn right onto King Street") }
            }))!!)
        AaNavigationBridge.onNavigation(AaNavigation.parse(message(0x8007, ProtoWriter()
            .message(1) { message(1) { int(1, 350); string(2, "350"); int(3, 1) }; varint(2, 30) }
            .message(2) { message(1) { int(1, 12_400); string(2, "12.4"); int(3, 2) } } // no arrival time
            .message(3) { string(1, "Main Road") }))!!)

        val s = NavigationState.snapshot.value
        assertTrue(s.active)
        assertTrue(AaNavigationBridge.isFresh())
        Golden.check("aa-nav-snapshot", s.toString())
    }

    @Test
    fun arrivalTime_comesFromSecondsToDestination() {
        AaNavigationBridge.onNavigation(AaNavigation.Step(30, null, "Roundabout", null))
        AaNavigationBridge.onNavigation(AaNavigation.Position(1500, null, null, 60, 5000, null, null, null, 600L, null))
        val s = NavigationState.snapshot.value
        assertEquals(NavigationSnapshot.TURN_ICON_ROUNDABOUT, s.turnIcon)
        assertEquals(1.5f, s.nextTurnDistance); assertEquals("km", s.nextTurnUnit)
        assertEquals(10, s.remainingTimeMinutes)
        val cal = java.util.Calendar.getInstance().apply { add(java.util.Calendar.SECOND, 600) }
        assertEquals(cal.get(java.util.Calendar.HOUR_OF_DAY) * 60 + cal.get(java.util.Calendar.MINUTE), s.etaMinutesAfterMidnight)
    }

    @Test
    fun manoeuvreIcons_mapToStreetCrossIcons() {
        val icons = (0..45).joinToString("\n") { type ->
            AaNavigationBridge.reset()
            AaNavigationBridge.onNavigation(AaNavigation.Step(type, null, "R", null))
            "$type -> ${NavigationState.snapshot.value.turnIcon}"
        }
        Golden.check("aa-maneuver-icons", icons)
    }

    @Test
    fun legacyFeed_andStatusInactive() {
        AaNavigationBridge.onNavigation(AaNavigation.LegacyTurn("Old Road", side = 1, event = 4, angle = null, number = null))
        AaNavigationBridge.onNavigation(AaNavigation.LegacyDistance(80, 10, null, null))
        val s = NavigationState.snapshot.value
        assertEquals(NavigationSnapshot.TURN_ICON_LEFT, s.turnIcon)
        assertEquals(80f, s.nextTurnDistance)
        assertEquals("Old Road", s.nextRoadName)

        AaNavigationBridge.onNavigation(AaNavigation.Status(2)) // inactive
        assertFalse(NavigationState.snapshot.value.active)
    }
}
