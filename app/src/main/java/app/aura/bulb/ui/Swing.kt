package app.aura.bulb.ui

import android.animation.ValueAnimator
import android.content.Context
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.view.Surface as Turned
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.platform.LocalView
import androidx.lifecycle.compose.LifecycleResumeEffect
import kotlinx.coroutines.channels.Channel
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.tanh

/**
 * The lamp as a weight on a slightly springy cord. The phone's movement, a finger or a push set it swinging.
 * Angles are in degrees, clockwise, so a positive angle is to the left. Lengths are in dp.
 */
@Stable
class Swing {
    var angle by mutableFloatStateOf(0f)
        private set
    /** How far the cord is stretched. */
    var pull by mutableFloatStateOf(0f)
        private set
    /** Degrees per second. */
    var turning by mutableFloatStateOf(0f)
        private set
    private var falling = 0f
    private var rest = 0f
    private var jolt = 0f
    private var usual = Float.NaN
    private var held = false
    private val wake = Channel<Unit>(Channel.CONFLATED)

    /** What the phone's accelerometer feels along the screen's own directions, in m/s². At rest it points up. */
    fun feel(right: Float, up: Float, out: Float) {
        // A phone lying flat has no "down" on its screen, so part of the depth counts as down.
        val lean = Math.toDegrees(atan2(right, maxOf(up + 0.6f * abs(out), 2f)).toDouble()).toFloat()
        rest = LEAN * tanh(lean / LEAN)
        if (usual.isNaN()) usual = up
        usual += (up - usual) * 0.08f
        jolt = up - usual
        if (!held && (abs(rest - angle) > 0.6f || abs(jolt) > 0.6f)) wake.trySend(Unit)
    }

    /** The phone's movement is no longer felt, so the lamp hangs straight again. */
    fun calm() { rest = 0f; jolt = 0f; usual = Float.NaN; wake.trySend(Unit) }

    fun hold() { held = true; turning = 0f; falling = 0f }

    fun drag(degrees: Float, down: Float, seconds: Float) {
        val before = angle
        angle = (angle + degrees).coerceIn(-MOST, MOST)
        pull = (pull + down).coerceIn(0f, LONGEST)
        if (seconds > 0f) turning += (((angle - before) / seconds).coerceIn(-FASTEST, FASTEST) - turning) * 0.4f
    }

    fun release() { held = false; wake.trySend(Unit) }

    fun push(degreesPerSecond: Float) { turning += degreesPerSecond; wake.trySend(Unit) }

    internal val still get() = held || (abs(turning) < 0.4f && abs(rest - angle) < 0.2f && abs(falling) < 1.5f && abs(pull) < 0.3f && abs(jolt) < 0.6f)

    internal fun step(seconds: Float) {
        if (held) return
        var a = angle; var t = turning; var p = pull
        var left = seconds.coerceIn(0f, 0.05f) // After a hiccup it carries on instead of jumping.
        while (left > 0f) {
            val dt = minOf(left, 0.004f)
            t += (34f * (rest - a) - 1.9f * t) * dt
            a += t * dt
            if (abs(a) > MOST) { a = a.coerceIn(-MOST, MOST); t *= -0.4f }
            falling += (-260f * p - 10.3f * falling + 700f * jolt) * dt
            p += falling * dt
            if (p < SHORTEST || p > LONGEST) { p = p.coerceIn(SHORTEST, LONGEST); falling *= -0.3f }
            left -= dt
        }
        angle = a; turning = t; pull = p
    }

    /** Moves the lamp only while something is moving it. Once it hangs still, no frames are asked for. */
    suspend fun run() {
        for (nudge in wake) {
            var last = 0L
            while (!still) withFrameNanos { now ->
                if (last != 0L) step((now - last) / 1e9f)
                last = now
            }
        }
    }

    companion object {
        /** The furthest it leans by itself, and the furthest it can be thrown. */
        const val LEAN = 30f
        const val MOST = 40f
        const val LONGEST = 90f
        private const val SHORTEST = -14f
        private const val FASTEST = 400f
    }
}

/** Lets the phone's movement swing the lamp while the app is in front, unless animations are switched off in Android. */
@Composable
fun FeelMovement(swing: Swing) {
    val view = LocalView.current
    LaunchedEffect(swing) { swing.run() }
    LifecycleResumeEffect(swing) {
        val sensors = view.context.getSystemService(Context.SENSOR_SERVICE) as? SensorManager
        val accelerometer = sensors?.getDefaultSensor(Sensor.TYPE_ACCELEROMETER)?.takeIf { ValueAnimator.areAnimatorsEnabled() }
        val listener = object : SensorEventListener {
            override fun onSensorChanged(event: SensorEvent) {
                val (x, y, z) = event.values
                when (view.display?.rotation) {
                    Turned.ROTATION_90 -> swing.feel(-y, x, z)
                    Turned.ROTATION_180 -> swing.feel(-x, -y, z)
                    Turned.ROTATION_270 -> swing.feel(y, -x, z)
                    else -> swing.feel(x, y, z)
                }
            }
            override fun onAccuracyChanged(sensor: Sensor, accuracy: Int) = Unit
        }
        if (accelerometer != null) sensors.registerListener(listener, accelerometer, SensorManager.SENSOR_DELAY_GAME)
        onPauseOrDispose {
            if (accelerometer != null) { sensors.unregisterListener(listener); swing.calm() }
        }
    }
}
