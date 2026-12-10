package app.dashline.ride

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Typeface
import android.text.TextUtils
import android.text.TextPaint
import app.dashline.nav.NavigationSnapshot
import app.dashline.nav.NavigationState
import app.dashline.dash.FrameSource
import java.io.ByteArrayOutputStream
import kotlin.math.roundToInt

/**
 * Draws the next turn ourselves, the way StreetCross does when it has no map: arrow, distance,
 * street and trip line, from the Google Maps notification. Needs no ADB helper, no Wi-Fi and no
 * screen lock, so the dash always has something useful even when the mirrored map is unavailable.
 */
class TurnCardSource(
    private val snapshot: () -> NavigationSnapshot = { NavigationState.snapshot.value },
    private val clock: () -> Long = System::currentTimeMillis,
    /** What the dash says when there is no route, e.g. why the map isn't showing yet. */
    private val idleMessage: () -> String = { IDLE_MESSAGE },
) : FrameSource {
    private var width = 480
    private var height = 240
    private var cachedKey: String? = null
    private var cachedFrame: ByteArray? = null

    override fun start() = Unit

    fun reset() = synchronized(this) {
        cachedKey = null
        cachedFrame = null
    }

    override fun resizeOutput(width: Int, height: Int) = synchronized(this) {
        this.width = width
        this.height = height
        cachedKey = null
    }

    override fun latestFrame(): ByteArray {
        val nav = snapshot()
        val distance = formatDistance(nav.turnDistanceAt(clock()), nav.nextTurnUnit)
        val idle = if (nav.active) "" else idleMessage()
        val key = "${nav.active}|${nav.turnIcon}|$distance|${nav.nextRoadName}|${nav.bannerText}|$idle"
        synchronized(this) {
            if (key != cachedKey || cachedFrame == null) {
                cachedKey = key
                cachedFrame = render(nav, distance, idle)
            }
            return cachedFrame!!
        }
    }

    override fun stop() = reset()

    private fun render(nav: NavigationSnapshot, distance: String, idle: String): ByteArray {
        val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        canvas.drawColor(BACKGROUND)
        if (nav.active) drawTurn(canvas, nav, distance) else drawIdle(canvas, idle)
        val out = ByteArrayOutputStream()
        bitmap.compress(Bitmap.CompressFormat.JPEG, JPEG_QUALITY, out)
        bitmap.recycle()
        return out.toByteArray()
    }

    private fun drawTurn(canvas: Canvas, nav: NavigationSnapshot, distance: String) {
        val h = height.toFloat()
        val w = width.toFloat()
        val tripH = if (nav.bannerText.isBlank()) 0f else h * 0.2f
        val bodyH = h - tripH
        val arrowSize = minOf(bodyH * 0.8f, w * 0.38f)
        val arrowLeft = w * 0.04f
        val arrowTop = (bodyH - arrowSize) / 2f
        drawArrow(canvas, nav.turnIcon, arrowLeft, arrowTop, arrowSize)

        val textLeft = arrowLeft + arrowSize + w * 0.05f
        val textWidth = w - textLeft - w * 0.04f
        val big = text(bodyH * 0.34f, bold = true)
        val small = text(bodyH * 0.17f, bold = false)
        val street = TextUtils.ellipsize(nav.nextRoadName, small, textWidth, TextUtils.TruncateAt.END).toString()
        val blockH = big.textSize + small.textSize * 1.3f
        val top = (bodyH - blockH) / 2f
        canvas.drawText(distance, textLeft, top + big.textSize * 0.85f, big)
        canvas.drawText(street, textLeft, top + big.textSize + small.textSize * 1.1f, small)

        if (tripH > 0f) {
            val paint = Paint().apply { color = TRIP_BACKGROUND }
            canvas.drawRect(0f, bodyH, w, h, paint)
            val trip = text(tripH * 0.55f, bold = false).apply { textAlign = Paint.Align.CENTER }
            val line = TextUtils.ellipsize(nav.bannerText, trip, w * 0.94f, TextUtils.TruncateAt.END).toString()
            canvas.drawText(line, w / 2f, bodyH + tripH / 2f - (trip.ascent() + trip.descent()) / 2f, trip)
        }
    }

    private fun drawIdle(canvas: Canvas, message: String) {
        val title = text(height * 0.16f, bold = true).apply { textAlign = Paint.Align.CENTER; letterSpacing = 0.12f }
        val body = text(height * 0.075f, bold = false).apply { textAlign = Paint.Align.CENTER; color = Color.rgb(160, 168, 184) }
        val accent = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = ARROW }
        val cy = height / 2f
        canvas.drawText("DASHLINE", width / 2f, cy - height * 0.04f, title)
        canvas.drawRoundRect(width / 2f - width * 0.05f, cy + height * 0.03f, width / 2f + width * 0.05f, cy + height * 0.045f, 4f, 4f, accent)
        val line = TextUtils.ellipsize(message, body, width * 0.9f, TextUtils.TruncateAt.END).toString()
        canvas.drawText(line, width / 2f, cy + height * 0.2f, body)
    }

    private fun text(size: Float, bold: Boolean) = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        textSize = size
        typeface = Typeface.create(Typeface.SANS_SERIF, if (bold) Typeface.BOLD else Typeface.NORMAL)
    }

    /** A thick arrow in a unit box, rotated for the manoeuvre; roundabouts get a ring. */
    private fun drawArrow(canvas: Canvas, icon: Byte, left: Float, top: Float, size: Float) {
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = ARROW
            style = Paint.Style.STROKE
            strokeWidth = size * 0.11f
            strokeCap = Paint.Cap.ROUND
            strokeJoin = Paint.Join.ROUND
        }
        val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = ARROW; style = Paint.Style.FILL }
        fun x(f: Float) = left + f * size
        fun y(f: Float) = top + f * size
        // Stem from the bottom middle, then a bend to (endX, endY); the head points along the bend.
        val (endX, endY, uTurn) = when (icon) {
            NavigationSnapshot.TURN_ICON_LEFT -> Triple(0.12f, 0.35f, false)
            NavigationSnapshot.TURN_ICON_RIGHT -> Triple(0.88f, 0.35f, false)
            NavigationSnapshot.TURN_ICON_SHARP_LEFT -> Triple(0.15f, 0.65f, false)
            NavigationSnapshot.TURN_ICON_SHARP_RIGHT -> Triple(0.85f, 0.65f, false)
            NavigationSnapshot.TURN_ICON_KEEP_LEFT, NavigationSnapshot.TURN_ICON_EXIT_LEFT -> Triple(0.25f, 0.1f, false)
            NavigationSnapshot.TURN_ICON_KEEP_RIGHT, NavigationSnapshot.TURN_ICON_EXIT_RIGHT -> Triple(0.75f, 0.1f, false)
            NavigationSnapshot.TURN_ICON_UTURN_LEFT -> Triple(0.2f, 0.7f, true)
            NavigationSnapshot.TURN_ICON_UTURN_RIGHT -> Triple(0.8f, 0.7f, true)
            else -> Triple(0.5f, 0.1f, false)
        }
        if (icon == NavigationSnapshot.TURN_ICON_ROUNDABOUT) {
            canvas.drawCircle(x(0.5f), y(0.45f), size * 0.2f, paint)
        }
        if (icon == NavigationSnapshot.TURN_ICON_ARRIVING) {
            canvas.drawCircle(x(0.5f), y(0.4f), size * 0.18f, fill)
            canvas.drawLine(x(0.5f), y(0.55f), x(0.5f), y(0.95f), paint)
            return
        }
        val path = Path().apply {
            moveTo(x(0.5f), y(0.95f))
            if (uTurn) {
                lineTo(x(0.5f), y(0.3f))
                quadTo(x(0.5f), y(0.08f), x((0.5f + endX) / 2f), y(0.08f))
                quadTo(x(endX), y(0.08f), x(endX), y(0.3f))
                lineTo(x(endX), y(endY - 0.1f))
            } else {
                lineTo(x(0.5f), y(0.55f))
                quadTo(x(0.5f), y(endY), x(endX), y(endY))
            }
        }
        canvas.drawPath(path, paint)
        // Arrow head at the end, pointing away from the curve's control point.
        val fromX = if (uTurn) x(endX) else x(0.5f)
        val fromY = if (uTurn) y(0.3f) else y(endY)
        val tipX = x(endX)
        val tipY = if (uTurn) y(endY + 0.05f) else y(endY)
        val dx = tipX - fromX
        val dy = tipY - fromY
        val len = kotlin.math.hypot(dx, dy)
        // Straight ahead ends where its control point is: point the head up.
        val ux = if (len > 0f) dx / len else 0f
        val uy = if (len > 0f) dy / len else -1f
        val head = size * 0.22f
        val tipOutX = tipX + ux * head * 0.4f
        val tipOutY = tipY + uy * head * 0.4f
        val head2 = Path().apply {
            moveTo(tipOutX, tipOutY)
            lineTo(tipOutX - ux * head - uy * head * 0.7f, tipOutY - uy * head + ux * head * 0.7f)
            lineTo(tipOutX - ux * head + uy * head * 0.7f, tipOutY - uy * head - ux * head * 0.7f)
            close()
        }
        canvas.drawPath(head2, fill)
    }

    companion object {
        const val IDLE_MESSAGE = "Dashline ready · start a route in Google Maps"
        private val BACKGROUND = Color.rgb(7, 8, 11)
        private val TRIP_BACKGROUND = Color.BLACK
        private val ARROW = Color.rgb(255, 106, 26)
        private const val JPEG_QUALITY = 70

        /** Same steps the dash panel uses: metres under 1 km, one decimal of km above. */
        fun formatDistance(value: Float, unit: String): String {
            if (unit == "m" && value >= 1000f) return formatDistance(value / 1000f, "km")
            return when (unit) {
                "m" -> "${value.roundToInt()} m"
                else -> {
                    val rounded = (value * 10f).roundToInt() / 10f
                    val text = if (rounded >= 10f || rounded % 1f == 0f) rounded.roundToInt().toString() else rounded.toString()
                    "$text $unit"
                }
            }
        }
    }
}
