package app.aura.bulb.ui

import android.view.HapticFeedbackConstants
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.selection.toggleable
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.State
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.toSize
import app.aura.bulb.tuya.BulbState
import app.aura.bulb.tuya.Mode
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin

private val WarmWhite = Color(0xFFFFD9A0)
private val CoolWhite = Color(0xFFEAF2FF)
private val PlainWhite = Color(0xFFFFF1DA)

/** The colour the bulb is showing at full strength; brightness is handled separately. */
@Composable
fun liveColour(light: BulbState): State<Color> {
    val scene = light.scenes.firstOrNull { it.id == light.sceneId }
    if (light.mode == Mode.SCENE && scene != null) return key(scene) { sceneColour(scene, light.extras?.speed ?: 0.5f) }
    val still = when {
        light.mode == Mode.COLOUR -> light.colour.copy(v = 1f).toRgb().asColour()
        light.warmth != null -> lerp(CoolWhite, WarmWhite, light.warmth)
        else -> PlainWhite
    }
    return animateColorAsState(still, tween(220), label = "light")
}

/** 0 when off, otherwise how strongly the bulb should appear to glow. */
@Composable
fun glowOf(light: BulbState): State<Float> {
    val level = when (light.mode) {
        Mode.WHITE -> light.brightness
        Mode.COLOUR -> light.colour.v
        Mode.SCENE -> if (light.extras != null) light.brightness else 0.9f
    }
    return animateFloatAsState(if (light.on) 0.35f + 0.65f * level else 0f, tween(420), label = "glow")
}

/** The dark room behind every screen, with the lamp in it and its light on the wall. */
@Composable
fun Room(light: RoomLight, content: @Composable () -> Unit) {
    val breathing = rememberInfiniteTransition(label = "breath")
        .animateFloat(0.93f, 1f, infiniteRepeatable(tween(2600, easing = FastOutSlowInEasing), RepeatMode.Reverse), label = "breath")
    // In steps too small to see. A lamp that hangs still is then drawn about ten times a second instead of 120.
    val breath = remember { derivedStateOf { (breathing.value * 400).roundToInt() / 400f } }
    Box(Modifier.fillMaxSize().onSizeChanged { light.room = it.toSize() }) {
        Canvas(Modifier.fillMaxSize()) {
            drawRect(Room)
            val swing = light.swing
            val colour = light.colour.value
            val glow = light.glow.value
            if (glow > 0.01f) {
                // The bulb shines downwards, so the pool of light on the wall sits below it and sweeps when it swings.
                val turn = Math.toRadians(swing.angle * 1.6)
                val pool = light.at(this) + Offset(-sin(turn).toFloat(), cos(turn).toFloat()) * 60.dp.toPx()
                drawRect(Brush.radialGradient(
                    0f to colour.copy(alpha = 0.40f * glow), 0.15f to colour.copy(alpha = 0.29f * glow), 0.35f to colour.copy(alpha = 0.19f * glow),
                    0.65f to colour.copy(alpha = 0.13f * glow), 1f to colour.copy(alpha = 0.07f * glow), center = pool, radius = 940.dp.toPx(),
                ))
            }
            val raised = light.raised(this)
            if (raised < (light.cord + DROP + 70).dp.toPx()) translate(top = -raised) {
                rotate(swing.angle, Offset(center.x, 0f)) { drawLamp((light.cord + swing.pull).dp.toPx(), colour, glow, breath.value, swing.turning) }
            }
        }
        CompositionLocalProvider(LocalLight provides light, content = content)
    }
}

/** The part of the lamp that can be touched. Tap it or pull it down to switch; it follows the finger and swings when let go. */
@Composable
fun LampTouch(on: Boolean, light: RoomLight, onToggle: (Boolean) -> Unit, modifier: Modifier = Modifier) {
    val view = LocalView.current
    val swing = light.swing
    val toggle by rememberUpdatedState {
        view.performHapticFeedback(HapticFeedbackConstants.CONTEXT_CLICK)
        onToggle(!on)
    }
    Box(modifier.fillMaxWidth(), contentAlignment = Alignment.TopCenter) {
        Box(
            Modifier.offset(y = light.cord.dp - 12.dp).size(150.dp, 170.dp)
                .semantics { contentDescription = "Bulb" }
                .pointerInput(swing) {
                    var before = 0L
                    fun release(switch: Boolean) {
                        if (switch) toggle()
                        swing.release()
                    }
                    detectDragGestures(
                        onDragStart = { before = 0L; swing.hold() },
                        onDragEnd = { release(swing.pull > SWITCHES) },
                        onDragCancel = { release(false) },
                    ) { touch, drag ->
                        touch.consume()
                        val seconds = if (before == 0L) 0f else (touch.uptimeMillis - before) / 1000f
                        before = touch.uptimeMillis
                        val reach = (light.cord + DROP + swing.pull).dp.toPx()
                        val loose = swing.pull <= SWITCHES
                        swing.drag(-Math.toDegrees((drag.x / reach).toDouble()).toFloat(), drag.y.toDp().value * 0.7f, seconds)
                        // A click in the hand tells that letting go now will switch it.
                        if (loose && swing.pull > SWITCHES) view.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                    }
                }
                .toggleable(on, remember { MutableInteractionSource() }, null, role = Role.Switch) {
                    toggle()
                    swing.push(34f)
                }
        )
    }
}

/** How far the cord has to be pulled to switch, in dp. */
private const val SWITCHES = 44f

private fun DrawScope.drawLamp(length: Float, colour: Color, glow: Float, breath: Float, turning: Float) {
    val x = center.x
    val u = 1.dp.toPx()
    val shine = 0.38f + 0.62f * glow
    fun lit(c: Long) = lerp(Room, Color(c), shine)

    val heart = Offset(x, length + 112 * u)
    if (glow > 0f) {
        val reach = (150 + 90 * glow) * u * breath
        drawCircle(
            Brush.radialGradient(
                0f to colour.copy(alpha = 0.66f * glow), 0.3f to colour.copy(alpha = 0.32f * glow),
                0.62f to colour.copy(alpha = 0.08f * glow), 1f to Color.Transparent, center = heart, radius = reach,
            ), reach, heart,
        )
    }

    // The cord bends a little behind the weight that pulls it along.
    val bend = (turning * 0.16f).coerceIn(-22f, 22f) * u
    val line = Path().apply { moveTo(x, -40 * u); quadraticTo(x + bend, length * 0.55f, x, length) }
    drawPath(line, lit(0xFF6E717C), style = Stroke(2.5f * u, cap = StrokeCap.Round))

    // Holder, then the bayonet cap with its two pins.
    drawRoundRect(lit(0xFF3B3E49), Offset(x - 15 * u, length - 4 * u), Size(30 * u, 24 * u), CornerRadius(5 * u))
    val metal = Brush.horizontalGradient(listOf(lit(0xFF7D808B), lit(0xFFD5D7DE), lit(0xFF6C6F7A)), x - 13 * u, x + 13 * u)
    drawRoundRect(lit(0xFF9A9DA8), Offset(x - 17 * u, length + 24 * u), Size(34 * u, 4 * u), CornerRadius(2 * u))
    drawRect(metal, Offset(x - 13 * u, length + 20 * u), Size(26 * u, 16 * u))

    val top = length + 36 * u
    val rim = top + 56 * u
    val body = Path().apply {
        moveTo(x - 15 * u, top)
        lineTo(x + 15 * u, top)
        cubicTo(x + 18 * u, top + 24 * u, x + 38 * u, top + 30 * u, x + 41 * u, rim)
        lineTo(x - 41 * u, rim)
        cubicTo(x - 38 * u, top + 30 * u, x - 18 * u, top + 24 * u, x - 15 * u, top)
        close()
    }
    drawPath(body, Brush.horizontalGradient(listOf(lit(0xFFA6A8B1), lit(0xFFF6F4EF), lit(0xFFE2E1DE), lit(0xFF8E909A)), x - 41 * u, x + 41 * u))
    drawPath(body, Brush.verticalGradient(0.3f to Color.Transparent, 1f to colour.copy(alpha = 0.45f * glow), startY = top, endY = rim))

    val dome = Path().apply { arcTo(Rect(x - 41 * u, rim - 41 * u, x + 41 * u, rim + 43 * u), 0f, 180f, true); close() }
    drawPath(dome, Brush.verticalGradient(listOf(Color(0xFF42454F), Color(0xFF24262E)), rim, rim + 43 * u))
    if (glow > 0f) {
        drawPath(
            dome,
            Brush.radialGradient(
                listOf(lerp(colour, Color.White, 0.85f), lerp(colour, Color.White, 0.35f), colour),
                Offset(x, rim + 4 * u), 48 * u,
            ),
            alpha = (0.7f + 0.3f * glow).coerceAtMost(1f) * (glow * 4).coerceAtMost(1f),
        )
    }
    drawLine(lit(0xFF7B7E89).copy(alpha = 0.5f), Offset(x - 41 * u, rim), Offset(x + 41 * u, rim), u)
}
