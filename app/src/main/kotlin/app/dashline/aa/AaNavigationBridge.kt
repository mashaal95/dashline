package app.dashline.aa

import android.os.SystemClock
import android.util.Log
import app.dashline.nav.NavBanner
import app.dashline.nav.NavigationSnapshot
import app.dashline.nav.NavigationState
import java.util.Calendar
import kotlin.math.roundToInt

/**
 * Feeds the dash's turn panel from Android Auto's instrument-cluster channel. While Android Auto
 * projects, Maps sends its turns here instead of to the phone notification, and with exact
 * distances, distance to destination and arrival time, which the notification never had.
 */
object AaNavigationBridge {
    private const val TAG = "Dashline"
    private const val FRESH_MS = 15_000L

    @Volatile private var lastUpdateMs = 0L
    private var step: AaNavigation.Step? = null
    private var position: AaNavigation.Position? = null
    private var legacyTurn: AaNavigation.LegacyTurn? = null
    private var legacyDistance: AaNavigation.LegacyDistance? = null

    /** Android Auto is driving the panel; the notification listener should stand back. */
    fun isFresh(): Boolean = lastUpdateMs != 0L && SystemClock.elapsedRealtime() - lastUpdateMs < FRESH_MS

    @Synchronized
    fun reset() {
        lastUpdateMs = 0L
        step = null; position = null; legacyTurn = null; legacyDistance = null
    }

    @Synchronized
    fun onNavigation(nav: AaNavigation) {
        when (nav) {
            is AaNavigation.Status -> {
                Log.i(TAG, "aa nav: status ${nav.status}")
                if (nav.status == STATUS_INACTIVE || nav.status == STATUS_UNAVAILABLE) {
                    reset()
                    lastUpdateMs = SystemClock.elapsedRealtime()
                    NavigationState.clear()
                }
                return
            }
            is AaNavigation.Step -> step = nav
            is AaNavigation.Position -> position = nav
            is AaNavigation.LegacyTurn -> legacyTurn = nav
            is AaNavigation.LegacyDistance -> legacyDistance = nav
        }
        lastUpdateMs = SystemClock.elapsedRealtime()
        val snapshot = snapshot() ?: return
        if (snapshot != NavigationState.snapshot.value) {
            Log.i(TAG, "aa nav: icon=${snapshot.turnIcon} ${snapshot.nextTurnDistance}${snapshot.nextTurnUnit} '${snapshot.nextRoadName}' banner='${snapshot.bannerText}'")
            NavigationState.update(snapshot)
        }
    }

    private fun snapshot(): NavigationSnapshot? {
        val s = step
        val p = position
        val icon = s?.maneuverType?.let(::iconForManeuver)
            ?: legacyTurn?.let { iconForLegacy(it.event, it.side) }
            ?: return null
        val road = s?.road?.takeIf { it.isNotBlank() } ?: s?.cue?.let(NavBanner::street)
            ?: legacyTurn?.road.orEmpty()
        val (turnValue, turnUnit) = distance(p?.stepDisplay, p?.stepUnits, p?.stepMeters ?: legacyDistance?.meters)
        val (remValue, remUnit) = distance(p?.destinationDisplay, p?.destinationUnits, p?.destinationMeters)
        val remMinutes = p?.destinationSeconds?.let { ((it + 30) / 60).toInt() } ?: 0
        val eta = if (p?.destinationSeconds != null) {
            val c = Calendar.getInstance().apply { add(Calendar.SECOND, p.destinationSeconds.toInt()) }
            c.get(Calendar.HOUR_OF_DAY) * 60 + c.get(Calendar.MINUTE)
        } else -1
        val remText = if (remValue > 0f) "${trim(remValue)} $remUnit" else ""
        return NavigationSnapshot(
            active = true,
            turnIcon = icon,
            nextTurnDistance = turnValue,
            nextTurnUnit = turnUnit,
            nextRoadName = road,
            remainingDistance = remValue,
            remainingUnit = remUnit,
            remainingTimeMinutes = remMinutes,
            etaMinutesAfterMidnight = eta,
            bannerText = NavBanner.format(remText, remMinutes, eta),
        )
    }

    /** Prefer the phone's own display value/unit ("1.2 km"); fall back to raw metres. */
    private fun distance(display: String?, units: Int?, meters: Int?): Pair<Float, String> {
        val value = display?.replace(',', '.')?.toFloatOrNull()
        val unit = when (units) {
            1 -> "m"; 2, 3 -> "km"; 4, 5 -> "mi"; 6 -> "ft"; 7 -> "yd"; else -> null
        }
        if (value != null && unit != null) return value to unit
        val m = meters ?: return 0f to "m"
        return if (m >= 1000) ((m / 100f).roundToInt() / 10f) to "km" else ((m / 10) * 10f) to "m"
    }

    private fun trim(v: Float): String = if (v % 1f == 0f) v.toInt().toString() else v.toString()

    private fun iconForManeuver(type: Int): Byte = when (type) {
        3, 5, 13, 25, 27 -> NavigationSnapshot.TURN_ICON_KEEP_LEFT
        4, 6, 14, 26, 28 -> NavigationSnapshot.TURN_ICON_KEEP_RIGHT
        7, 15 -> NavigationSnapshot.TURN_ICON_LEFT
        8, 16 -> NavigationSnapshot.TURN_ICON_RIGHT
        9, 17 -> NavigationSnapshot.TURN_ICON_SHARP_LEFT
        10, 18 -> NavigationSnapshot.TURN_ICON_SHARP_RIGHT
        11, 19 -> NavigationSnapshot.TURN_ICON_UTURN_LEFT
        12, 20 -> NavigationSnapshot.TURN_ICON_UTURN_RIGHT
        21, 23 -> NavigationSnapshot.TURN_ICON_EXIT_LEFT
        22, 24 -> NavigationSnapshot.TURN_ICON_EXIT_RIGHT
        in 30..35 -> NavigationSnapshot.TURN_ICON_ROUNDABOUT
        in 39..42 -> NavigationSnapshot.TURN_ICON_ARRIVING
        else -> NavigationSnapshot.TURN_ICON_CONTINUE
    }

    private fun iconForLegacy(event: Int?, side: Int?): Byte {
        val left = side == 1
        return when (event) {
            3, 9, 10 -> if (left) NavigationSnapshot.TURN_ICON_KEEP_LEFT else NavigationSnapshot.TURN_ICON_KEEP_RIGHT
            4 -> if (left) NavigationSnapshot.TURN_ICON_LEFT else NavigationSnapshot.TURN_ICON_RIGHT
            5 -> if (left) NavigationSnapshot.TURN_ICON_SHARP_LEFT else NavigationSnapshot.TURN_ICON_SHARP_RIGHT
            6 -> if (left) NavigationSnapshot.TURN_ICON_UTURN_LEFT else NavigationSnapshot.TURN_ICON_UTURN_RIGHT
            7, 8 -> if (left) NavigationSnapshot.TURN_ICON_EXIT_LEFT else NavigationSnapshot.TURN_ICON_EXIT_RIGHT
            11, 12, 13 -> NavigationSnapshot.TURN_ICON_ROUNDABOUT
            19 -> NavigationSnapshot.TURN_ICON_ARRIVING
            else -> NavigationSnapshot.TURN_ICON_CONTINUE
        }
    }

    private const val STATUS_UNAVAILABLE = 0
    private const val STATUS_INACTIVE = 2
}
