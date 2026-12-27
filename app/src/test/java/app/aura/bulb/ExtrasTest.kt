package app.aura.bulb

import android.app.Application
import android.view.View
import android.widget.FrameLayout
import android.widget.TextView
import androidx.compose.ui.graphics.luminance
import androidx.test.core.app.ApplicationProvider
import app.aura.bulb.aura.BulbImage
import app.aura.bulb.aura.Demo
import app.aura.bulb.aura.Microphone
import app.aura.bulb.aura.MusicLight
import app.aura.bulb.aura.paletteOf
import app.aura.bulb.tuya.Hsv
import app.aura.bulb.tuya.Scene
import app.aura.bulb.ui.Motion
import app.aura.bulb.ui.Preview
import app.aura.bulb.ui.daysOf
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import kotlin.math.PI
import kotlin.math.exp
import kotlin.math.pow
import kotlin.math.sin
import kotlin.random.Random

/** A bass drum [perMinute] times a minute with some hiss on top. */
internal fun beat(at: Int, perMinute: Int = 120, loud: Float = 0.7f): Short {
    val since = at % (Microphone.RATE * 60 / perMinute) / Microphone.RATE.toFloat()
    val drum = loud * exp(-since * 18) * sin(2 * PI.toFloat() * 65 * since)
    val hiss = 0.03f * loud * (Random(at).nextFloat() - 0.5f)
    return ((drum + hiss) * 32767).toInt().toShort()
}

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w411dp-h891dp-xhdpi")
class ExtrasTest {
    private val app = ApplicationProvider.getApplicationContext<Application>()

    /** Most flashes in any second: pairs of opposing changes of at least a tenth of full brightness. */
    private fun worstFlashes(levels: List<Pair<Long, Float>>): Float {
        val turns = mutableListOf<Long>()
        var low = 9f
        var high = -1f
        var going = 0
        for ((ms, v) in levels) {
            if (going >= 0) high = maxOf(high, v)
            if (going <= 0) low = minOf(low, v)
            if (going <= 0 && v - low >= 0.1f) { going = 1; high = v; turns += ms }
            else if (going >= 0 && high - v >= 0.1f) { going = -1; low = v; turns += ms }
        }
        return turns.indices.maxOfOrNull { a -> turns.count { it >= turns[a] && it - turns[a] < 1000 } }.let { (it ?: 0) / 2f }
    }

    private fun play(seconds: Int, sensitivity: Float, sound: (Int) -> Short): List<Pair<Long, Float>> {
        val light = MusicLight(Microphone.RATE).also { it.sensitivity = sensitivity }
        return (0 until seconds * Microphone.RATE / 1024).map { n ->
            n * 1024L * 1000 / Microphone.RATE to light.feed(ShortArray(1024) { sound(n * 1024 + it) }, 1024).v.pow(2.2f)
        }
    }

    @Test fun musicFollowsTheBeat() {
        for (perMinute in listOf(70, 100, 128)) {
            val levels = play(20, 0.5f) { beat(it, perMinute) }.filter { it.first > 4_000 }
            val rises = levels.zipWithNext().count { (a, b) -> a.second < 0.4f && b.second >= 0.4f }
            assertEquals("beats at $perMinute", perMinute * 16 / 60f, rises.toFloat(), 3f)
        }
    }

    @Test fun musicNeverFlashesTooFastWhateverPlays() {
        val noise = Random(5)
        val sounds = mapOf<String, (Int) -> Short>(
            "very fast beat" to { beat(it, 400) }, "double beat" to { beat(it, 230) },
            "noise" to { noise.nextInt(-32768, 32767).toShort() },
            "chopped noise" to { if (it / 4000 % 2 == 0) noise.nextInt(-32768, 32767).toShort() else 0 },
        )
        for ((name, sound) in sounds) for (sensitivity in listOf(0f, 0.5f, 1f)) {
            val worst = worstFlashes(play(12, sensitivity, sound))
            assertTrue("$name at $sensitivity: $worst flashes a second", worst <= 3f)
        }
    }

    @Test fun silenceStaysCalm() {
        assertEquals(0f, worstFlashes(play(6, 1f) { 0 }), 0f)
        assertEquals(0f, worstFlashes(play(6, 0.5f) { (Random(it).nextInt(-40, 40)).toShort() }), 0f)
    }

    @Test fun previewsOnThePhoneNeverFlashTooFast() {
        val harsh = listOf(Hsv(0f, 0f, 1f), Hsv(0f, 0f, 0f))
        val scenes = Demo.start(app).scenes + Motion.entries.flatMap { m -> listOf(harsh, harsh.reversed()).map { Scene("", m.id, it, 200, m.id) } }
        for (scene in scenes) for (speed in listOf(0.01f, 0.5f, 1f)) {
            val preview = Preview(scene, speed)
            val worst = worstFlashes((0L until 40_000L step 16).map { it to preview.at(it).luminance() })
            assertTrue("${scene.name} at $speed: $worst flashes a second", worst <= 3f)
        }
    }

    @Test fun photoColours() {
        fun picture(vararg parts: Pair<Int, Int>) = parts.flatMap { (rgb, count) -> List(count) { rgb } }.toIntArray()
        val sunset = paletteOf(picture(0xE86A17 to 500, 0x3A1C71 to 400, 0x222222 to 300))
        assertEquals(listOf(24f, 261f), sunset.map { it.h }.map { h -> listOf(24f, 261f).minBy { kotlin.math.abs(it - h) } })
        assertTrue(sunset.all { it.s > 0.5f && it.v >= 0.35f })
        assertEquals(listOf(Hsv(0f, 0f, 1f)), paletteOf(picture(0x101010 to 900)))
        assertEquals(6, paletteOf(IntArray(3600) { Hsv(it / 10f, 1f, 1f).toRgb() }).size)
        assertTrue(paletteOf(IntArray(0)).isNotEmpty())
    }

    @Test fun carriesTheBulbSoftware() {
        val image = BulbImage.load(app)
        assertEquals("1.3.0", image.version)
        assertTrue(image.newerThan("1.0.0") && image.newerThan("1.0.12") && image.newerThan("0.9"))
        assertFalse(image.newerThan("1.3.0") || image.newerThan("1.4.0") || image.newerThan("1.10.0"))
        assertTrue("too big for a first install: ${image.bytes.size}", image.bytes.size in 100_000..524_288)
    }

    @Test fun namesFitIntoTheBulb() {
        assertEquals("Evening", fitting("Evening", 23))
        assertEquals("abc", fitting("abcdef", 3))
        assertEquals("a\uD83D\uDCA1", fitting("a\uD83D\uDCA1\uD83D\uDCA1", 8))
        assertEquals("Weekdays, Weekends, Every day, Once, Mon, Sun", listOf(31, 96, 127, 0, 65).joinToString { daysOf(it) })
    }

    @Test fun widget() {
        val frame = FrameLayout(app)
        val view = BulbWidget.views(app, true, "On").apply(app, frame)
        assertEquals("On", view.findViewById<TextView>(R.id.widget_state).text)
        assertTrue(listOf(R.id.widget_switch, R.id.widget_bright, R.id.widget_cosy, R.id.widget_night).all { view.findViewById<View>(it).hasOnClickListeners() })
        frame.addView(view)
        fun px(dp: Int) = View.MeasureSpec.makeMeasureSpec(dp * 2, View.MeasureSpec.EXACTLY)
        frame.measure(px(330), px(72))
        frame.layout(0, 0, frame.measuredWidth, frame.measuredHeight)
        savePicture(frame, "widget")
    }
}
