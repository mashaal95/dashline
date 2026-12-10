package app.dashline.ui

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material.icons.rounded.LocationOn
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.dashline.aa.AaState
import app.dashline.dash.BikeState
import app.dashline.nav.NavigationSnapshot
import app.dashline.ride.TurnCardSource
import kotlin.math.roundToInt

class HomeModel(
    val running: Boolean,
    val bike: BikeState,
    val aa: AaState,
    val nav: NavigationSnapshot,
    val frame: ByteArray?,
    val setup: SetupStatus,
    val serverUp: Boolean?,
)

class HomeActions(
    val toggleRide: () -> Unit,
    val openSettings: () -> Unit,
    val grantPermissions: () -> Unit,
    val openBluetooth: () -> Unit,
    val openAndroidAuto: () -> Unit,
    val openNotificationAccess: () -> Unit,
)

@Composable
fun HomeScreen(m: HomeModel, a: HomeActions) {
    val live = m.bike is BikeState.Live && m.aa == AaState.PROJECTING
    val ambient by animateColorAsState(
        when {
            !m.running -> Palette.Ignition.copy(alpha = 0.10f)
            m.aa == AaState.NO_SERVER -> Palette.Ignition.copy(alpha = 0.18f)
            live -> Palette.Signal.copy(alpha = 0.12f)
            else -> Palette.Amber.copy(alpha = 0.12f)
        },
        tween(900), label = "ambient",
    )
    Box(
        Modifier
            .fillMaxSize()
            .background(Palette.Ink)
            .drawBehind {
                drawRect(Brush.radialGradient(listOf(ambient, Color.Transparent), center = Offset(size.width * 0.5f, 0f), radius = size.width * 1.1f))
            },
    ) {
        Column(
            Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .statusBarsPadding()
                .navigationBarsPadding()
                .padding(horizontal = 20.dp),
        ) {
            TopBar(a.openSettings, Modifier.entrance(0))
            Spacer(Modifier.height(18.dp))

            val (mood, badge, caption) = previewText(m)
            DashPreview(m.frame, mood, badge, caption, Modifier.entrance(1))
            Spacer(Modifier.height(28.dp))

            Pipeline(pipelineNodes(m), listOf(m.aa == AaState.PROJECTING, m.bike is BikeState.Live), Modifier.entrance(2))
            Spacer(Modifier.height(30.dp))

            RideButton(m.running, a.toggleRide, Modifier.entrance(3))
            Spacer(Modifier.height(18.dp))

            Column(Modifier.entrance(4), verticalArrangement = Arrangement.spacedBy(14.dp)) {
                Reveal(m.running && m.aa == AaState.NO_SERVER) { HeadUnitServerCard(a.openAndroidAuto) }
                Reveal(m.running && (m.bike as? BikeState.Searching)?.reason != null) {
                    InfoCard(Palette.Amber, "Can't reach the bike", (m.bike as? BikeState.Searching)?.reason.orEmpty(), "Bluetooth", a.openBluetooth)
                }
                Reveal(m.bike is BikeState.Paused) {
                    InfoCard(Palette.Cool, "Dash is on another screen", "Switch the dash back to navigation and the map resumes on its own.")
                }
                Reveal(m.nav.active) { NextTurnCard(m.nav) }
                Reveal(m.bike is BikeState.Live) { (m.bike as? BikeState.Live)?.let { StatsCard(it) } }
                SetupCard(m, a)
                Spacer(Modifier.height(24.dp))
            }
        }
    }
}

@Composable
private fun Reveal(visible: Boolean, content: @Composable () -> Unit) {
    AnimatedVisibility(
        visible,
        enter = expandVertically(spring(dampingRatio = 0.8f, stiffness = Spring.StiffnessMediumLow)) + fadeIn(tween(300)),
        exit = shrinkVertically(tween(250)) + fadeOut(tween(200)),
    ) { content() }
}

@Composable
private fun TopBar(openSettings: () -> Unit, modifier: Modifier) {
    Row(modifier.fillMaxWidth().padding(top = 12.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(
                buildAnnotatedString {
                    append("DASH")
                    withStyle(SpanStyle(color = Palette.Ignition)) { append("LINE") }
                },
                style = MaterialTheme.typography.headlineSmall.copy(fontWeight = FontWeight.Black, letterSpacing = 4.sp),
                color = Palette.Text,
            )
            Text("Google Maps on your bike's dash", style = MaterialTheme.typography.bodySmall, color = Palette.Muted)
        }
        IconButton(onClick = openSettings, modifier = Modifier.clip(CircleShape).background(Palette.Surface2)) {
            Icon(Icons.Rounded.Settings, contentDescription = "Settings", tint = Palette.Text)
        }
    }
}

private fun previewText(m: HomeModel): Triple<PreviewMood, String, String> = when {
    !m.running -> Triple(PreviewMood.OFF, "OFFLINE", "Start a ride and your dash shows Google Maps")
    m.aa == AaState.NO_SERVER -> Triple(PreviewMood.WARN, "ANDROID AUTO OFF", "Start Android Auto's head unit server")
    m.bike is BikeState.Live && m.aa == AaState.PROJECTING -> Triple(PreviewMood.LIVE, "LIVE · ${m.bike.fps.roundToInt()} FPS", "")
    m.bike is BikeState.Live -> Triple(PreviewMood.WORKING, "ON DASH · WAITING FOR MAPS", "")
    m.bike is BikeState.Paused -> Triple(PreviewMood.WORKING, "DASH PAUSED", "")
    m.aa == AaState.PROJECTING -> Triple(PreviewMood.WORKING, "PREVIEW · LOOKING FOR BIKE", "")
    else -> Triple(PreviewMood.WORKING, "CONNECTING", "Connecting…")
}

private fun pipelineNodes(m: HomeModel): List<PipelineNode> {
    val maps = when {
        m.nav.active -> "Navigating" to NodeTone.OK
        m.aa == AaState.PROJECTING -> "Ready" to NodeTone.INFO
        else -> "Idle" to NodeTone.OFF
    }
    val aa = when (m.aa) {
        AaState.OFF -> (if (m.serverUp == false) "Server off" else "Off") to NodeTone.OFF
        AaState.NO_SERVER -> "Server off" to NodeTone.WARN
        AaState.CONNECTING -> "Connecting" to NodeTone.WORKING
        AaState.WAITING_FOR_VIDEO -> "Starting" to NodeTone.WORKING
        AaState.PROJECTING -> "Projecting" to NodeTone.OK
    }
    val bike = when (val b = m.bike) {
        BikeState.Off -> "Off" to NodeTone.OFF
        is BikeState.Searching -> "Searching" to NodeTone.WORKING
        is BikeState.Handshaking -> "Pairing" to NodeTone.WORKING
        is BikeState.Live -> "Live" to NodeTone.OK
        is BikeState.Paused -> "Paused" to NodeTone.INFO
    }
    return listOf(
        PipelineNode("Maps", maps.first, maps.second) { VectorIcon(Icons.Rounded.LocationOn, it) },
        PipelineNode("Android Auto", aa.first, aa.second) { ProjectionIcon(it) },
        PipelineNode("Dash", bike.first, bike.second) { GaugeIcon(it) },
    )
}

@Composable
private fun HeadUnitServerCard(openAndroidAuto: () -> Unit) {
    GlassCard(accent = Palette.Ignition) {
        Column {
            Text("Turn on Android Auto's head unit server", style = MaterialTheme.typography.titleMedium, color = Palette.Text)
            Spacer(Modifier.height(6.dp))
            Text(
                "Android Auto  ›  ⋮ menu  ›  Start head unit server. Needed once after every phone restart; Dashline connects by itself the moment it's on.",
                style = MaterialTheme.typography.bodyMedium, color = Palette.Muted,
            )
            Spacer(Modifier.height(14.dp))
            Chip("Open Android Auto", onClick = openAndroidAuto)
        }
    }
}

@Composable
private fun InfoCard(accent: Color, title: String, body: String, action: String? = null, onAction: () -> Unit = {}) {
    GlassCard(accent = accent) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(title, style = MaterialTheme.typography.titleMedium, color = Palette.Text)
                Spacer(Modifier.height(4.dp))
                Text(body, style = MaterialTheme.typography.bodyMedium, color = Palette.Muted)
            }
            if (action != null) {
                Spacer(Modifier.width(12.dp))
                Chip(action, accent, filled = false, onClick = onAction)
            }
        }
    }
}

@Composable
private fun NextTurnCard(nav: NavigationSnapshot) {
    GlassCard(accent = Palette.Signal) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(72.dp).clip(RoundedCornerShape(18.dp)).background(Palette.Surface2), contentAlignment = Alignment.Center) {
                AnimatedContent(
                    nav.turnIcon,
                    transitionSpec = { (slideInHorizontally { it } + fadeIn()) togetherWith (slideOutHorizontally { -it } + fadeOut()) },
                    label = "arrow",
                ) { icon -> TurnArrow(icon, Palette.Ignition, Modifier.size(52.dp)) }
            }
            Spacer(Modifier.width(16.dp))
            Column(Modifier.weight(1f)) {
                AnimatedContent(
                    TurnCardSource.formatDistance(nav.turnDistanceAt(System.currentTimeMillis()), nav.nextTurnUnit),
                    transitionSpec = { (slideInVertically { it / 2 } + fadeIn()) togetherWith (slideOutVertically { -it / 2 } + fadeOut()) },
                    label = "distance",
                ) { Text(it, style = MaterialTheme.typography.displaySmall, color = Palette.Text) }
                Text(nav.nextRoadName.ifBlank { "Continue" }, style = MaterialTheme.typography.titleMedium, color = Palette.Text, maxLines = 1, overflow = TextOverflow.Ellipsis)
                if (nav.bannerText.isNotBlank()) {
                    Spacer(Modifier.height(4.dp))
                    Text(nav.bannerText, style = MaterialTheme.typography.bodySmall, color = Palette.Muted, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
        }
    }
}

@Composable
private fun StatsCard(live: BikeState.Live) {
    GlassCard {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly) {
            Stat("${live.fps.roundToInt()}", "fps", Modifier.weight(1f))
            Stat("${live.kbPerFrame}", "KB / frame", Modifier.weight(1f))
            Stat("${live.ackMs}", "ms / ack", Modifier.weight(1f))
        }
    }
}

@Composable
private fun SetupCard(m: HomeModel, a: HomeActions) {
    val s = m.setup
    val allGood = s.ready && s.notifications && (m.serverUp != false || m.running)
    var expanded by rememberSaveable { mutableStateOf(false) }
    val open = expanded || !allGood
    GlassCard {
        Column {
            Row(
                Modifier.fillMaxWidth().clickable(enabled = allGood) { expanded = !expanded },
                verticalAlignment = Alignment.CenterVertically,
            ) {
                CheckDot(allGood)
                Spacer(Modifier.width(12.dp))
                Column(Modifier.weight(1f)) {
                    Text(if (allGood) "Ready to ride" else "Finish setting up", style = MaterialTheme.typography.titleMedium, color = Palette.Text)
                    Text(
                        if (allGood) "${s.bikeName ?: "Bike"} paired · Android Auto ready" else "A few things before the first ride",
                        style = MaterialTheme.typography.bodySmall, color = Palette.Muted,
                    )
                }
                if (allGood) {
                    val turn by androidx.compose.animation.core.animateFloatAsState(if (expanded) 180f else 0f, label = "chevron")
                    Icon(Icons.Rounded.KeyboardArrowDown, null, tint = Palette.Muted, modifier = Modifier.rotate(turn))
                }
            }
            AnimatedVisibility(open, enter = expandVertically() + fadeIn(), exit = shrinkVertically() + fadeOut()) {
                Column(Modifier.padding(top = 10.dp)) {
                    Step(s.bluetoothPermission, "Bluetooth access", "To talk to your bike's dash", "Allow", a.grantPermissions)
                    Step(s.bluetoothOn, "Bluetooth on", "Turn Bluetooth on", "Open", a.openBluetooth)
                    Step(s.bikePaired, "Bike paired", s.bikeName ?: "Pair the dash (YCCU…) like you did for StreetCross", "Pair", a.openBluetooth)
                    Step(s.notifications, "Notifications", "Shows the ride status and a Stop button", "Allow", a.grantPermissions)
                    Step(s.androidAutoInstalled, "Android Auto", "Install Android Auto from the Play Store", "Open", a.openAndroidAuto)
                    Step(
                        m.serverUp == true || m.aa != AaState.OFF && m.aa != AaState.NO_SERVER,
                        "Head unit server",
                        "Android Auto › ⋮ › Start head unit server (after each restart). First time: tap Version 10× in Android Auto settings to unlock developer mode.",
                        "Open", a.openAndroidAuto,
                    )
                    Step(s.turnBackup, "Turn info backup", "Optional: reads Maps' notification if Android Auto's turn feed is missing", "Allow", a.openNotificationAccess, optional = true)
                }
            }
        }
    }
}

@Composable
private fun Step(done: Boolean, title: String, body: String, action: String, onAction: () -> Unit, optional: Boolean = false) {
    Row(Modifier.fillMaxWidth().padding(vertical = 9.dp), verticalAlignment = Alignment.CenterVertically) {
        CheckDot(done, optional)
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.titleSmall, color = if (done) Palette.Muted else Palette.Text)
            if (!done) Text(body, style = MaterialTheme.typography.bodySmall, color = Palette.Muted)
        }
        AnimatedVisibility(!done, enter = fadeIn(), exit = fadeOut()) {
            Row {
                Spacer(Modifier.width(8.dp))
                Chip(action, if (optional) Palette.Muted else Palette.Ignition, filled = !optional, onClick = onAction)
            }
        }
    }
}
