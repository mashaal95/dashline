package app.dashline.ui

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp

/**
 * Night-cockpit palette: near-black glass, one hot accent for action, and a signal green that only
 * ever means "live". Status colours are reserved for status, so a glance is enough.
 */
object Palette {
    val Ink = Color(0xFF07080B)
    val Surface = Color(0xFF10131A)
    val Surface2 = Color(0xFF171B24)
    val Surface3 = Color(0xFF1F2430)
    val Line = Color(0xFF262C38)
    val Text = Color(0xFFF2F4F8)
    val Muted = Color(0xFF8A93A6)
    val Faint = Color(0xFF5A6273)
    val Ignition = Color(0xFFFF6A1A)
    val Amber = Color(0xFFFFB238)
    val Signal = Color(0xFF34E3A0)
    val Cool = Color(0xFF5AB8FF)
    val Alert = Color(0xFFFF4D5E)
}

private val Sans = FontFamily.SansSerif

val DashTypography = Typography(
    displayLarge = TextStyle(fontFamily = Sans, fontWeight = FontWeight.Black, fontSize = 44.sp, letterSpacing = (-1.5).sp),
    displaySmall = TextStyle(fontFamily = Sans, fontWeight = FontWeight.Black, fontSize = 32.sp, letterSpacing = (-1).sp),
    headlineSmall = TextStyle(fontFamily = Sans, fontWeight = FontWeight.Bold, fontSize = 22.sp, letterSpacing = (-0.4).sp),
    titleMedium = TextStyle(fontFamily = Sans, fontWeight = FontWeight.SemiBold, fontSize = 16.sp, letterSpacing = 0.sp),
    titleSmall = TextStyle(fontFamily = Sans, fontWeight = FontWeight.SemiBold, fontSize = 14.sp),
    bodyMedium = TextStyle(fontFamily = Sans, fontWeight = FontWeight.Normal, fontSize = 14.sp, lineHeight = 20.sp),
    bodySmall = TextStyle(fontFamily = Sans, fontWeight = FontWeight.Normal, fontSize = 12.sp, lineHeight = 16.sp),
    labelLarge = TextStyle(fontFamily = Sans, fontWeight = FontWeight.Bold, fontSize = 16.sp, letterSpacing = 0.3.sp),
    labelSmall = TextStyle(fontFamily = Sans, fontWeight = FontWeight.Bold, fontSize = 11.sp, letterSpacing = 1.6.sp),
)

@Composable
fun DashlineTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = darkColorScheme(
            primary = Palette.Ignition,
            onPrimary = Color.Black,
            secondary = Palette.Signal,
            background = Palette.Ink,
            onBackground = Palette.Text,
            surface = Palette.Surface,
            onSurface = Palette.Text,
            surfaceVariant = Palette.Surface2,
            onSurfaceVariant = Palette.Muted,
            outline = Palette.Line,
            error = Palette.Alert,
        ),
        typography = DashTypography,
        content = content,
    )
}
