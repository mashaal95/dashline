package app.dashline.ui

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import app.dashline.BuildConfig
import app.dashline.settings.NightMode
import app.dashline.settings.Settings
import kotlin.math.roundToInt

class SettingsActions(
    val back: () -> Unit,
    val enableAutoStart: (Boolean) -> Unit,
    val openAndroidAuto: () -> Unit,
    val openNotificationAccess: () -> Unit,
    val openBatterySettings: () -> Unit,
    val shareLogs: () -> Unit,
)

@Composable
fun SettingsScreen(frame: ByteArray?, running: Boolean, setup: SetupStatus, a: SettingsActions) {
    val scale by Settings.scale.state.collectAsState()
    val crop by Settings.cropRight.state.collectAsState()
    val fps by Settings.maxFps.state.collectAsState()
    val quality by Settings.quality.state.collectAsState()
    val night by Settings.night.state.collectAsState()
    val autoStart by Settings.autoStart.state.collectAsState()
    val autoStop by Settings.autoStop.state.collectAsState()
    val thermalEase by Settings.thermalEase.state.collectAsState()
    val pipelining by Settings.pipelining.state.collectAsState()

    Column(
        Modifier
            .fillMaxSize()
            .background(Palette.Ink)
            .verticalScroll(rememberScrollState())
            .statusBarsPadding()
            .navigationBarsPadding()
            .padding(horizontal = 20.dp),
    ) {
        Row(Modifier.padding(top = 12.dp, bottom = 16.dp), verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = a.back, modifier = Modifier.clip(CircleShape).background(Palette.Surface2)) {
                Icon(Icons.AutoMirrored.Rounded.ArrowBack, contentDescription = "Back", tint = Palette.Text)
            }
            Spacer(Modifier.width(14.dp))
            Text("Settings", style = MaterialTheme.typography.headlineSmall, color = Palette.Text)
        }

        // Live preview right above the sliders: tune while you watch.
        DashPreview(
            frame, if (frame != null) PreviewMood.LIVE else PreviewMood.OFF,
            if (frame != null) "LIVE PREVIEW" else "PREVIEW",
            "Start a ride to see changes live",
            Modifier.entrance(0),
        )
        Spacer(Modifier.height(24.dp))

        Column(Modifier.entrance(1)) {
            SectionLabel("Dash picture")
            GlassCard {
                Column {
                    TuneSlider(
                        "Text & button size", "$scale", scale, Settings.SCALE_MIN, Settings.SCALE_MAX, Settings.SCALE_STEP,
                        "Android Auto reconnects a moment after you let go.", Settings.scale::set,
                    )
                    Spacer(Modifier.height(18.dp))
                    TuneSlider(
                        "Hide right edge", "$crop px", crop, Settings.CROP_MIN, Settings.CROP_MAX, Settings.CROP_STEP,
                        "Trims Android Auto's app bar. Applies on the next map update.", Settings.cropRight::set,
                    )
                    Spacer(Modifier.height(14.dp))
                    Row(horizontalArrangement = Arrangement.End, modifier = Modifier.fillMaxWidth()) {
                        Chip("Reset", Palette.Muted, filled = false) {
                            Settings.scale.set(Settings.SCALE_DEFAULT)
                            Settings.cropRight.set(Settings.CROP_DEFAULT)
                        }
                    }
                }
            }
        }
        Spacer(Modifier.height(24.dp))

        Column(Modifier.entrance(2)) {
            SectionLabel("Map theme")
            GlassCard {
                Column {
                    Segmented(
                        listOf("Auto", "Day", "Night"),
                        NightMode.entries.indexOf(night),
                    ) { Settings.night.set(NightMode.entries[it]) }
                    Spacer(Modifier.height(10.dp))
                    Text(
                        "Auto follows your phone's dark theme. Night gives Maps its dark map, easier on the eyes after sunset.",
                        style = MaterialTheme.typography.bodySmall, color = Palette.Muted,
                    )
                }
            }
        }
        Spacer(Modifier.height(24.dp))

        Column(Modifier.entrance(3)) {
            SectionLabel("Smoothness")
            GlassCard {
                Column {
                    TuneSlider("Frame rate", "$fps fps", fps, Settings.FPS_MIN, Settings.FPS_MAX, 1,
                        "Higher is smoother; lower saves battery. The dash itself tops out around 15.", Settings.maxFps::set)
                    Spacer(Modifier.height(18.dp))
                    TuneSlider("Picture quality", "$quality", quality, Settings.QUALITY_MIN, Settings.QUALITY_MAX, 5,
                        "Sharper text costs bigger frames over Bluetooth.", Settings.quality::set)
                    Spacer(Modifier.height(14.dp))
                    ToggleRow(
                        "Ease off when the phone is hot",
                        "Lowers the frame rate as the phone heats up (to 80%, 60%, then 50%, never below 5 fps). Picture quality stays as set.",
                        thermalEase, Settings.thermalEase::set,
                    )
                    Spacer(Modifier.height(14.dp))
                    ToggleRow(
                        "Experimental: pipelined frames",
                        "Sends the next frame while the dash is still showing the last, for a smoother map. Untested on most dashes: if yours objects, Dashline goes back to one frame at a time for the rest of the ride.",
                        pipelining, Settings.pipelining::set,
                    )
                }
            }
        }
        Spacer(Modifier.height(24.dp))

        Column(Modifier.entrance(4)) {
            SectionLabel("Automation")
            GlassCard {
                Column {
                    ToggleRow(
                        "Start when the bike connects",
                        if (autoStart && !setup.batteryUnrestricted) "Needs battery use set to Unrestricted — tap to fix"
                        else "Switch on the ignition and the map appears",
                        autoStart,
                        a.enableAutoStart,
                        onTextClick = if (autoStart && !setup.batteryUnrestricted) a.openBatterySettings else null,
                    )
                    Spacer(Modifier.height(14.dp))
                    ToggleRow("End when the bike is off", "After 90 seconds without the bike (auto-started rides)", autoStop, Settings.autoStop::set)
                }
            }
        }
        Spacer(Modifier.height(24.dp))

        Column(Modifier.entrance(5)) {
            SectionLabel("Help")
            GlassCard {
                Column {
                    LinkRow("Android Auto", "Developer mode and the head unit server", a.openAndroidAuto)
                    LinkRow("Turn info backup", if (setup.turnBackup) "On" else "Off · reads Maps' notification", a.openNotificationAccess)
                    LinkRow("Share logs", "Send a log zip when something misbehaves", a.shareLogs)
                }
            }
        }
        Spacer(Modifier.height(24.dp))

        Text(
            "Dashline ${BuildConfig.VERSION_NAME}${if (running) " · ride active" else ""}\nBuilt on Pillion · PolyForm Noncommercial 1.0.0",
            Modifier.fillMaxWidth().padding(bottom = 32.dp),
            style = MaterialTheme.typography.bodySmall, color = Palette.Faint,
        )
    }
}

@Composable
private fun TuneSlider(
    title: String, valueText: String, value: Int, min: Int, max: Int, step: Int, help: String, onChange: (Int) -> Unit,
) {
    Column {
        Row(verticalAlignment = Alignment.Bottom) {
            Text(title, style = MaterialTheme.typography.titleMedium, color = Palette.Text, modifier = Modifier.weight(1f))
            Text(valueText, style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Black), color = Palette.Ignition)
        }
        Slider(
            value = value.toFloat(),
            onValueChange = { onChange(it.roundToInt()) },
            valueRange = min.toFloat()..max.toFloat(),
            steps = ((max - min) / step - 1).coerceAtLeast(0),
            colors = SliderDefaults.colors(
                thumbColor = Palette.Ignition,
                activeTrackColor = Palette.Ignition,
                inactiveTrackColor = Palette.Surface3,
                activeTickColor = Color.Transparent,
                inactiveTickColor = Color.Transparent,
            ),
        )
        Text(help, style = MaterialTheme.typography.bodySmall, color = Palette.Muted)
    }
}

/** A segmented control whose highlight slides between options on a spring. */
@Composable
private fun Segmented(options: List<String>, selected: Int, onSelect: (Int) -> Unit) {
    BoxWithConstraints(
        Modifier.fillMaxWidth().height(44.dp).clip(RoundedCornerShape(50)).background(Palette.Surface2),
    ) {
        val w = maxWidth / options.size
        val x by animateDpAsState(w * selected, spring(dampingRatio = 0.7f, stiffness = Spring.StiffnessMediumLow), label = "seg")
        Box(Modifier.offset(x = x).width(w).fillMaxHeight().padding(4.dp).clip(RoundedCornerShape(50)).background(Palette.Ignition))
        Row(Modifier.fillMaxSize()) {
            options.forEachIndexed { i, label ->
                val color by animateColorAsState(if (i == selected) Color.Black else Palette.Muted, label = "segText")
                Box(
                    Modifier.weight(1f).fillMaxHeight().clip(RoundedCornerShape(50)).clickable { onSelect(i) },
                    contentAlignment = Alignment.Center,
                ) { Text(label, style = MaterialTheme.typography.titleSmall, color = color) }
            }
        }
    }
}

@Composable
private fun ToggleRow(title: String, body: String, checked: Boolean, onChange: (Boolean) -> Unit, onTextClick: (() -> Unit)? = null) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f).then(if (onTextClick != null) Modifier.clickable(onClick = onTextClick) else Modifier)) {
            Text(title, style = MaterialTheme.typography.titleMedium, color = Palette.Text)
            Text(body, style = MaterialTheme.typography.bodySmall, color = if (onTextClick != null) Palette.Amber else Palette.Muted)
        }
        Spacer(Modifier.width(12.dp))
        Switch(
            checked, onChange,
            colors = SwitchDefaults.colors(
                checkedThumbColor = Color.Black,
                checkedTrackColor = Palette.Ignition,
                uncheckedThumbColor = Palette.Muted,
                uncheckedTrackColor = Palette.Surface2,
                uncheckedBorderColor = Palette.Line,
            ),
        )
    }
}

@Composable
private fun LinkRow(title: String, body: String, onClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).clickable(onClick = onClick).padding(vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.titleMedium, color = Palette.Text)
            Text(body, style = MaterialTheme.typography.bodySmall, color = Palette.Muted)
        }
        Icon(Icons.AutoMirrored.Rounded.KeyboardArrowRight, null, tint = Palette.Muted)
    }
}
