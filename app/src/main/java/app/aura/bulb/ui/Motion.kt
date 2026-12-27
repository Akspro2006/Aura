package app.aura.bulb.ui

import androidx.compose.animation.core.withInfiniteAnimationFrameMillis
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import app.aura.bulb.tuya.Scene
import kotlin.math.abs
import kotlin.math.pow

/** How an effect can move, in the bulb's own words and in plain ones. */
enum class Motion(val id: String, val label: String, val about: String, val shortest: Int) {
    DRIFT("drift", "Drift", "Flows slowly from colour to colour.", 400),
    JUMP("jump", "Jump", "Changes from one colour to the next at once.", 400),
    BREATHE("breathe", "Breathe", "Rises and falls like breathing, one colour per breath.", 1200),
    FLICKER("flicker", "Flicker", "Flows between the colours and flickers like a flame.", 400),
    PULSE("pulse", "Heartbeat", "Two beats and a pause, one colour per heartbeat.", 900),
    STORM("storm", "Lightning", "The first colours are the clouds and the last one is the lightning.", 3000),
    BURST("burst", "Fireworks", "The first colour is the night sky and the others burst over it.", 1000),
    SCREEN("screen", "TV", "Changes like the light of a TV in a dark room.", 600);

    companion object { fun of(scene: Scene) = entries.firstOrNull { it.id == scene.motion } ?: DRIFT }
}

/** Shows on the phone what an effect does. It follows bulb/lib/brain/light.cpp, including its limits on fast changes. */
internal class Preview(scene: Scene, speed: Float) {
    private val shades = scene.shades.map { it.toRgb().asColour() }.ifEmpty { listOf(Color.White) }
    private val motion = Motion.of(scene)
    private val step = maxOf(scene.step, motion.shortest)
    private val pace = minOf(2f.pow((speed * 100 - 50) / 31.5f), step.toFloat() / motion.shortest)

    fun at(ms: Long): Color {
        val t = (ms * pace).toLong()
        val n = (t / step).toInt()
        val inStep = (t % step).toFloat()
        val part = inStep / step
        fun shade(i: Int) = shades[i % shades.size]
        fun drift() = lerp(shade(n), shade(n + 1), smooth(part))
        return when (motion) {
            Motion.DRIFT -> drift()
            Motion.JUMP -> lerp(shade(n + shades.size - 1), shade(n), smooth((inStep / 160).coerceIn(0f, 1f)))
            Motion.BREATHE -> shade(n).dim(0.15f + 0.85f * smooth(1 - abs(2 * part - 1)))
            Motion.FLICKER -> drift().dim(0.78f + 0.22f * noise(ms))
            Motion.PULSE -> {
                val first = 1 - abs(part - 0.12f) / 0.12f
                val second = (1 - abs(part - 0.40f) / 0.16f) * 0.8f
                shade(n).dim(0.3f + 0.7f * smooth(maxOf(first, second).coerceIn(0f, 1f)))
            }
            Motion.STORM -> {
                val since = inStep - step * (0.1f + 0.5f * dice(n * 2))
                val again = if (dice(n * 2 + 1) > 0.4f) 0.8f * flash(since - 420, 40f, 450f) else 0f
                lerp(if (shades.size > 2) lerp(shade(0), shade(1), noise(t / 12)) else shade(0), shades.last(), maxOf(flash(since, 40f, 300f), again))
            }
            Motion.BURST -> {
                val which = if (shades.size > 1) 1 + (dice(n) * 997).toInt() % (shades.size - 1) else 0
                lerp(shade(0), shade(which), flash(inStep - step * 0.2f * dice(n + 77), 80f, step * 0.7f))
            }
            Motion.SCREEN -> {
                fun picture(i: Int) = shade((dice(i) * 997).toInt()).dim(0.45f + 0.55f * dice(i + 5000))
                lerp(picture(n), picture(n + 1), smooth(((inStep - step + 250) / 250).coerceIn(0f, 1f)))
            }
        }
    }

    private companion object {
        fun smooth(t: Float) = t * t * (3 - 2 * t)
        fun Color.dim(by: Float) = Color(red * by, green * by, blue * by)

        fun dice(seed: Int): Float {
            var n = (seed xor 61) xor (seed ushr 16)
            n *= 9
            n = n xor (n ushr 4)
            n *= 0x27d4eb2d
            return ((n xor (n ushr 15)) and 0xFFFF) / 65535f
        }

        fun noise(ms: Long): Float {
            val a = dice((ms / 170).toInt())
            return a + (dice((ms / 170).toInt() + 1) - a) * smooth((ms % 170) / 170f)
        }

        fun flash(ms: Float, rise: Float, fall: Float): Float = when {
            ms <= 0 || ms >= rise + fall -> 0f
            ms < rise -> ms / rise
            else -> (1 - (ms - rise) / fall).let { it * it }
        }
    }
}

@Composable
fun sceneColour(scene: Scene, speed: Float): State<Color> {
    val clock = remember { mutableLongStateOf(0L) }
    LaunchedEffect(Unit) {
        val start = withInfiniteAnimationFrameMillis { it }
        while (true) withInfiniteAnimationFrameMillis { clock.longValue = it - start }
    }
    return remember(scene, speed) { Preview(scene, speed).let { p -> derivedStateOf { p.at(clock.longValue) } } }
}
