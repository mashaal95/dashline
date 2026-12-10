package app.dashline.ui

import android.graphics.BitmapFactory
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.dashline.nav.NavigationSnapshot
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlin.math.hypot

// ---------------------------------------------------------------------------------------------
// Motion helpers
// ---------------------------------------------------------------------------------------------

/** Rises and fades in on first show, [index] steps after the screen appears. */
@Composable
fun Modifier.entrance(index: Int): Modifier {
    var shown by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) {
        delay(60L * index)
        shown = true
    }
    val p by animateFloatAsState(if (shown) 1f else 0f, spring(dampingRatio = 0.8f, stiffness = Spring.StiffnessLow), label = "entrance")
    return this.graphicsLayer {
        alpha = p
        translationY = (1f - p) * 36.dp.toPx()
    }
}

/** A soft scale-down while pressed, springing back on release. */
@Composable
fun pressScale(interaction: MutableInteractionSource): Float {
    val pressed by interaction.collectIsPressedAsState()
    val s by animateFloatAsState(if (pressed) 0.96f else 1f, spring(dampingRatio = 0.5f, stiffness = Spring.StiffnessMedium), label = "press")
    return s
}

// ---------------------------------------------------------------------------------------------
// Dash preview
// ---------------------------------------------------------------------------------------------

enum class PreviewMood { OFF, WORKING, LIVE, WARN }

/**
 * The dash as a glass bezel: shows exactly what the bike receives, with a light that sweeps around
 * the edge while live and breathes while connecting.
 */
@Composable
fun DashPreview(
    frame: ByteArray?,
    mood: PreviewMood,
    badge: String,
    caption: String,
    modifier: Modifier = Modifier,
) {
    val image by produceState<ImageBitmap?>(null, frame) {
        value = frame?.let { bytes ->
            withContext(Dispatchers.Default) {
                runCatching { BitmapFactory.decodeByteArray(bytes, 0, bytes.size)?.asImageBitmap() }.getOrNull()
            }
        } ?: if (frame == null) null else value
    }
    val accent by animateColorAsState(
        when (mood) {
            PreviewMood.OFF -> Palette.Line
            PreviewMood.WORKING -> Palette.Amber
            PreviewMood.LIVE -> Palette.Signal
            PreviewMood.WARN -> Palette.Ignition
        },
        tween(600), label = "bezel",
    )
    val infinite = rememberInfiniteTransition(label = "bezel")
    val angle by infinite.animateFloat(0f, 360f, infiniteRepeatable(tween(3600, easing = LinearEasing)), label = "sweep")
    val breathe by infinite.animateFloat(0.35f, 1f, infiniteRepeatable(tween(1100), RepeatMode.Reverse), label = "breathe")
    val shape = RoundedCornerShape(24.dp)

    Box(
        modifier
            .fillMaxWidth()
            .aspectRatio(2f)
            .drawBehind {
                // Ambient glow under the glass.
                drawRoundRect(
                    Brush.radialGradient(listOf(accent.copy(alpha = 0.28f), Color.Transparent), center = center, radius = size.maxDimension * 0.7f),
                    topLeft = Offset(-24.dp.toPx(), -24.dp.toPx()),
                    size = Size(size.width + 48.dp.toPx(), size.height + 48.dp.toPx()),
                )
            }
            .clip(shape)
            .drawBehind {
                when (mood) {
                    PreviewMood.LIVE -> rotate(angle) {
                        drawCircle(
                            Brush.sweepGradient(listOf(Color.Transparent, accent.copy(alpha = 0.2f), accent, Color.Transparent)),
                            radius = size.maxDimension,
                        )
                    }
                    else -> drawRect(accent.copy(alpha = if (mood == PreviewMood.OFF) 1f else breathe))
                }
            }
            .padding(2.dp)
            .clip(RoundedCornerShape(22.dp))
            .background(Color.Black),
    ) {
        AnimatedVisibility(image != null, enter = fadeIn(tween(500)), exit = fadeOut(tween(300))) {
            image?.let {
                Image(it, contentDescription = "What your dash shows", Modifier.fillMaxSize(), contentScale = ContentScale.FillBounds)
            }
        }
        AnimatedVisibility(image == null, enter = fadeIn(tween(500)), exit = fadeOut(tween(300))) {
            IdleRoad(caption, mood)
        }
        // Gloss
        Box(
            Modifier
                .fillMaxSize()
                .background(Brush.linearGradient(listOf(Color.White.copy(alpha = 0.07f), Color.Transparent), end = Offset(400f, 300f))),
        )
        StatusBadge(badge, accent, pulsing = mood == PreviewMood.LIVE || mood == PreviewMood.WORKING, modifier = Modifier.align(Alignment.TopStart).padding(12.dp))
    }
}

/** Placeholder art: a road rushing toward the horizon. */
@Composable
private fun IdleRoad(caption: String, mood: PreviewMood) {
    val infinite = rememberInfiniteTransition(label = "road")
    val t by infinite.animateFloat(0f, 1f, infiniteRepeatable(tween(if (mood == PreviewMood.OFF) 2600 else 1300, easing = LinearEasing)), label = "road")
    Box(Modifier.fillMaxSize().background(Brush.verticalGradient(listOf(Palette.Ink, Palette.Surface2)))) {
        Canvas(Modifier.fillMaxSize()) {
            val horizon = size.height * 0.38f
            val vanish = Offset(size.width / 2f, horizon)
            val roadHalf = size.width * 0.36f
            val edge = Palette.Line
            drawLine(edge, vanish, Offset(size.width / 2f - roadHalf, size.height), 3f)
            drawLine(edge, vanish, Offset(size.width / 2f + roadHalf, size.height), 3f)
            // Centre dashes accelerate toward the viewer.
            for (i in 0 until 6) {
                val p = ((i + t) / 6f)
                val z1 = p * p
                val z2 = ((p + 0.06f).coerceAtMost(1f)).let { it * it }
                val y1 = horizon + (size.height - horizon) * z1
                val y2 = horizon + (size.height - horizon) * z2
                drawLine(Palette.Ignition.copy(alpha = 0.25f + 0.6f * p), Offset(size.width / 2f, y1), Offset(size.width / 2f, y2), 2f + 6f * p, StrokeCap.Round)
            }
        }
        Text(
            caption,
            Modifier.align(Alignment.Center).padding(horizontal = 24.dp).padding(bottom = 8.dp),
            style = MaterialTheme.typography.titleMedium,
            color = Palette.Text,
            textAlign = TextAlign.Center,
        )
    }
}

@Composable
fun StatusBadge(text: String, color: Color, pulsing: Boolean, modifier: Modifier = Modifier) {
    val infinite = rememberInfiniteTransition(label = "dot")
    val pulse by infinite.animateFloat(1f, 0.25f, infiniteRepeatable(tween(700), RepeatMode.Reverse), label = "dot")
    Row(
        modifier
            .clip(RoundedCornerShape(50))
            .background(Color.Black.copy(alpha = 0.55f))
            .padding(horizontal = 10.dp, vertical = 5.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.size(7.dp).graphicsLayer { alpha = if (pulsing) pulse else 1f }.clip(CircleShape).background(color))
        Spacer(Modifier.width(7.dp))
        AnimatedContent(text, transitionSpec = { fadeIn(tween(200)) togetherWith fadeOut(tween(200)) }, label = "badge") {
            Text(it, style = MaterialTheme.typography.labelSmall, color = Palette.Text)
        }
    }
}

// ---------------------------------------------------------------------------------------------
// Pipeline: Maps -> Android Auto -> Bike
// ---------------------------------------------------------------------------------------------

enum class NodeTone { OFF, WORKING, OK, WARN, INFO }

fun NodeTone.color(): Color = when (this) {
    NodeTone.OFF -> Palette.Faint
    NodeTone.WORKING -> Palette.Amber
    NodeTone.OK -> Palette.Signal
    NodeTone.WARN -> Palette.Ignition
    NodeTone.INFO -> Palette.Cool
}

class PipelineNode(val label: String, val status: String, val tone: NodeTone, val icon: @Composable (Color) -> Unit)

@Composable
fun Pipeline(nodes: List<PipelineNode>, flowing: List<Boolean>, modifier: Modifier = Modifier) {
    Row(modifier.fillMaxWidth(), verticalAlignment = Alignment.Top) {
        nodes.forEachIndexed { i, node ->
            NodeView(node, Modifier.weight(1f))
            if (i < nodes.lastIndex) {
                Connector(
                    flowing = flowing.getOrElse(i) { false },
                    color = if (flowing.getOrElse(i) { false }) Palette.Signal else Palette.Line,
                    modifier = Modifier.weight(0.55f).padding(top = 27.dp),
                )
            }
        }
    }
}

@Composable
private fun NodeView(node: PipelineNode, modifier: Modifier) {
    val color by animateColorAsState(node.tone.color(), tween(500), label = "node")
    val infinite = rememberInfiniteTransition(label = "halo")
    val halo by infinite.animateFloat(0f, 1f, infiniteRepeatable(tween(1400, easing = LinearEasing)), label = "halo")
    val working = node.tone == NodeTone.WORKING || node.tone == NodeTone.WARN
    Column(modifier, horizontalAlignment = Alignment.CenterHorizontally) {
        Box(Modifier.size(56.dp), contentAlignment = Alignment.Center) {
            Canvas(Modifier.fillMaxSize()) {
                if (working) {
                    drawCircle(color.copy(alpha = (1f - halo) * 0.45f), radius = size.minDimension / 2f * (0.75f + 0.5f * halo))
                }
                if (node.tone == NodeTone.OK) drawCircle(color.copy(alpha = 0.14f), radius = size.minDimension / 2f)
            }
            Box(
                Modifier.size(46.dp).clip(CircleShape).background(Palette.Surface2).border(1.5.dp, color, CircleShape),
                contentAlignment = Alignment.Center,
            ) { node.icon(color) }
        }
        Spacer(Modifier.height(8.dp))
        Text(node.label, style = MaterialTheme.typography.titleSmall, color = Palette.Text, maxLines = 1, overflow = TextOverflow.Ellipsis)
        AnimatedContent(
            node.status,
            transitionSpec = { (slideInVertically { it / 2 } + fadeIn()) togetherWith (slideOutVertically { -it / 2 } + fadeOut()) },
            label = "nodeStatus",
        ) {
            Text(it, style = MaterialTheme.typography.bodySmall, color = color, maxLines = 1, overflow = TextOverflow.Ellipsis, textAlign = TextAlign.Center)
        }
    }
}

@Composable
private fun Connector(flowing: Boolean, color: Color, modifier: Modifier) {
    val c by animateColorAsState(color, tween(500), label = "link")
    val infinite = rememberInfiniteTransition(label = "flow")
    val phase by infinite.animateFloat(0f, -36f, infiniteRepeatable(tween(700, easing = LinearEasing)), label = "flow")
    Canvas(modifier.height(4.dp)) {
        val y = size.height / 2f
        if (flowing) {
            drawLine(c.copy(alpha = 0.25f), Offset(0f, y), Offset(size.width, y), size.height, StrokeCap.Round)
            drawLine(
                c, Offset(0f, y), Offset(size.width, y), size.height, StrokeCap.Round,
                pathEffect = PathEffect.dashPathEffect(floatArrayOf(10f, 26f), phase),
            )
        } else {
            drawLine(c, Offset(0f, y), Offset(size.width, y), 2.dp.toPx(), StrokeCap.Round,
                pathEffect = PathEffect.dashPathEffect(floatArrayOf(4f, 10f)))
        }
    }
}

// ---------------------------------------------------------------------------------------------
// The big button
// ---------------------------------------------------------------------------------------------

@Composable
fun RideButton(running: Boolean, onClick: () -> Unit, modifier: Modifier = Modifier) {
    val haptics = LocalHapticFeedback.current
    val interaction = remember { MutableInteractionSource() }
    val scale = pressScale(interaction)
    val progress by animateFloatAsState(if (running) 1f else 0f, spring(dampingRatio = 0.75f, stiffness = Spring.StiffnessMediumLow), label = "ride")
    val infinite = rememberInfiniteTransition(label = "shine")
    val shine by infinite.animateFloat(-0.4f, 1.4f, infiniteRepeatable(tween(2600, easing = LinearEasing)), label = "shine")
    val shape = RoundedCornerShape(50)
    Box(
        modifier
            .fillMaxWidth()
            .height(68.dp)
            .graphicsLayer { scaleX = scale; scaleY = scale }
            .clip(shape)
            .drawBehind {
                // Ignition gradient fades into a dark "armed" surface as the ride starts.
                drawRect(Brush.horizontalGradient(listOf(Palette.Ignition, Palette.Amber)), alpha = 1f - progress)
                drawRect(Palette.Surface2, alpha = progress)
                if (!running) {
                    val x = size.width * shine
                    drawRect(
                        Brush.linearGradient(
                            listOf(Color.Transparent, Color.White.copy(alpha = 0.28f), Color.Transparent),
                            start = Offset(x - size.height, 0f), end = Offset(x + size.height, size.height),
                        ),
                    )
                }
            }
            .border(1.5.dp, Palette.Alert.copy(alpha = progress * 0.8f), shape)
            .clickable(interaction, indication = null) {
                haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                onClick()
            },
        contentAlignment = Alignment.Center,
    ) {
        AnimatedContent(
            running,
            transitionSpec = {
                (slideInVertically(spring(dampingRatio = 0.7f)) { it } + fadeIn()) togetherWith (slideOutVertically { -it } + fadeOut())
            },
            label = "rideLabel",
        ) { on ->
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.Center) {
                if (on) {
                    Box(Modifier.size(14.dp).clip(RoundedCornerShape(3.dp)).background(Palette.Alert))
                    Spacer(Modifier.width(12.dp))
                    Text("End ride", style = MaterialTheme.typography.labelLarge.copy(fontSize = 18.sp), color = Palette.Text)
                } else {
                    Canvas(Modifier.size(16.dp)) {
                        val p = Path().apply { moveTo(2f, 0f); lineTo(size.width, size.height / 2f); lineTo(2f, size.height); close() }
                        drawPath(p, Color.Black)
                    }
                    Spacer(Modifier.width(12.dp))
                    Text("Start ride", style = MaterialTheme.typography.labelLarge.copy(fontSize = 18.sp), color = Color.Black)
                }
            }
        }
    }
}

// ---------------------------------------------------------------------------------------------
// Cards
// ---------------------------------------------------------------------------------------------

@Composable
fun GlassCard(modifier: Modifier = Modifier, accent: Color? = null, content: @Composable () -> Unit) {
    val shape = RoundedCornerShape(22.dp)
    Box(
        modifier
            .fillMaxWidth()
            .clip(shape)
            .background(Palette.Surface)
            .border(1.dp, accent?.copy(alpha = 0.55f) ?: Palette.Line, shape)
            .drawBehind {
                if (accent != null) drawRect(Brush.verticalGradient(listOf(accent.copy(alpha = 0.10f), Color.Transparent)))
            }
            .padding(18.dp),
    ) { content() }
}

@Composable
fun SectionLabel(text: String, modifier: Modifier = Modifier) {
    Text(text.uppercase(), modifier.padding(start = 4.dp, bottom = 10.dp), style = MaterialTheme.typography.labelSmall, color = Palette.Muted)
}

/** A small pill button. */
@Composable
fun Chip(text: String, color: Color = Palette.Ignition, filled: Boolean = true, onClick: () -> Unit) {
    val interaction = remember { MutableInteractionSource() }
    val scale = pressScale(interaction)
    Box(
        Modifier
            .graphicsLayer { scaleX = scale; scaleY = scale }
            .clip(RoundedCornerShape(50))
            .background(if (filled) color else Color.Transparent)
            .border(1.dp, color, RoundedCornerShape(50))
            .clickable(interaction, indication = null, onClick = onClick)
            .padding(horizontal = 14.dp, vertical = 8.dp),
    ) {
        Text(text, style = MaterialTheme.typography.titleSmall, color = if (filled) Color.Black else color)
    }
}

/** A check that pops in when done; a hollow ring while pending. */
@Composable
fun CheckDot(done: Boolean, optional: Boolean = false) {
    val color by animateColorAsState(if (done) Palette.Signal else if (optional) Palette.Faint else Palette.Amber, label = "check")
    Box(Modifier.size(26.dp).clip(CircleShape).border(2.dp, color, CircleShape), contentAlignment = Alignment.Center) {
        AnimatedVisibility(done, enter = scaleIn(spring(dampingRatio = 0.45f, stiffness = Spring.StiffnessMedium)) + fadeIn(), exit = scaleOut() + fadeOut()) {
            Box(Modifier.size(26.dp).clip(CircleShape).background(Palette.Signal), contentAlignment = Alignment.Center) {
                Icon(Icons.Rounded.Check, null, tint = Color.Black, modifier = Modifier.size(16.dp))
            }
        }
    }
}

@Composable
fun Stat(value: String, label: String, modifier: Modifier = Modifier) {
    Column(modifier, horizontalAlignment = Alignment.CenterHorizontally) {
        AnimatedContent(
            value,
            transitionSpec = { (slideInVertically { it / 3 } + fadeIn(tween(180))) togetherWith (slideOutVertically { -it / 3 } + fadeOut(tween(180))) },
            label = "stat",
        ) {
            Text(it, style = MaterialTheme.typography.headlineSmall.copy(fontWeight = FontWeight.Black), color = Palette.Text)
        }
        Text(label.uppercase(), style = MaterialTheme.typography.labelSmall, color = Palette.Muted)
    }
}

// ---------------------------------------------------------------------------------------------
// Icons
// ---------------------------------------------------------------------------------------------

@Composable
fun VectorIcon(vector: ImageVector, tint: Color, size: Dp = 22.dp) = Icon(vector, null, tint = tint, modifier = Modifier.size(size))

/** A speedometer: the bike's dash. */
@Composable
fun GaugeIcon(tint: Color, size: Dp = 24.dp) {
    Canvas(Modifier.size(size)) {
        val stroke = size.toPx() * 0.11f
        drawArc(tint, 150f, 240f, false, topLeft = Offset(stroke, stroke), size = Size(this.size.width - 2 * stroke, this.size.height - 2 * stroke), style = Stroke(stroke, cap = StrokeCap.Round))
        val c = center
        drawLine(tint, c, Offset(c.x + this.size.width * 0.26f, c.y - this.size.height * 0.18f), stroke, StrokeCap.Round)
        drawCircle(tint, stroke * 0.9f, c)
    }
}

/** A phone casting to a screen: the Android Auto projection. */
@Composable
fun ProjectionIcon(tint: Color, size: Dp = 24.dp) {
    Canvas(Modifier.size(size)) {
        val w = this.size.width
        val h = this.size.height
        val s = w * 0.09f
        drawRoundRect(tint, Offset(w * 0.12f, h * 0.18f), Size(w * 0.42f, h * 0.66f), androidx.compose.ui.geometry.CornerRadius(w * 0.08f), style = Stroke(s))
        for (i in 1..2) {
            val r = w * (0.18f + 0.16f * i)
            drawArc(tint, -50f, 100f, false, topLeft = Offset(w * 0.33f - r, h * 0.5f - r), size = Size(2 * r, 2 * r), style = Stroke(s, cap = StrokeCap.Round))
        }
    }
}

// ---------------------------------------------------------------------------------------------
// Turn arrow (same shapes the dash's turn card uses)
// ---------------------------------------------------------------------------------------------

@Composable
fun TurnArrow(icon: Byte, color: Color, modifier: Modifier = Modifier) {
    Canvas(modifier) { drawTurnArrow(icon, color) }
}

private fun DrawScope.drawTurnArrow(icon: Byte, color: Color) {
    val s = size.minDimension
    val left = (size.width - s) / 2f
    val top = (size.height - s) / 2f
    fun x(f: Float) = left + f * s
    fun y(f: Float) = top + f * s
    val stroke = Stroke(s * 0.11f, cap = StrokeCap.Round, join = StrokeJoin.Round)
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
    if (icon == NavigationSnapshot.TURN_ICON_ROUNDABOUT) drawCircle(color, s * 0.2f, Offset(x(0.5f), y(0.45f)), style = stroke)
    if (icon == NavigationSnapshot.TURN_ICON_ARRIVING) {
        drawCircle(color, s * 0.18f, Offset(x(0.5f), y(0.4f)))
        drawLine(color, Offset(x(0.5f), y(0.55f)), Offset(x(0.5f), y(0.95f)), s * 0.11f, StrokeCap.Round)
        return
    }
    val path = Path().apply {
        moveTo(x(0.5f), y(0.95f))
        if (uTurn) {
            lineTo(x(0.5f), y(0.3f))
            quadraticTo(x(0.5f), y(0.08f), x((0.5f + endX) / 2f), y(0.08f))
            quadraticTo(x(endX), y(0.08f), x(endX), y(0.3f))
            lineTo(x(endX), y(endY - 0.1f))
        } else {
            lineTo(x(0.5f), y(0.55f))
            quadraticTo(x(0.5f), y(endY), x(endX), y(endY))
        }
    }
    drawPath(path, color, style = stroke)
    val fromX = if (uTurn) x(endX) else x(0.5f)
    val fromY = if (uTurn) y(0.3f) else y(endY)
    val tipX = x(endX)
    val tipY = if (uTurn) y(endY + 0.05f) else y(endY)
    val dx = tipX - fromX
    val dy = tipY - fromY
    val len = hypot(dx, dy)
    val ux = if (len > 0f) dx / len else 0f
    val uy = if (len > 0f) dy / len else -1f
    val head = s * 0.22f
    val ox = tipX + ux * head * 0.4f
    val oy = tipY + uy * head * 0.4f
    drawPath(
        Path().apply {
            moveTo(ox, oy)
            lineTo(ox - ux * head - uy * head * 0.7f, oy - uy * head + ux * head * 0.7f)
            lineTo(ox - ux * head + uy * head * 0.7f, oy - uy * head - ux * head * 0.7f)
            close()
        },
        color,
    )
}
