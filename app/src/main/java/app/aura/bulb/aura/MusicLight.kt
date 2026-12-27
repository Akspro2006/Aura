package app.aura.bulb.aura

import app.aura.bulb.tuya.Hsv
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.max

/**
 * Turns sound into light. Brightness only jumps up on a beat, at most once every 350 ms, and otherwise sinks slowly,
 * so whatever plays, the bulb stays under three flashes a second.
 */
class MusicLight(private val rate: Int) {
    /** 0 reacts to loud beats only, 1 to nearly everything. */
    var sensitivity = 0.5f

    private var low = 0f
    private var bassAverage = 0f
    private var loudest = MIN_LOUD
    private var bright = FLOOR
    private var goal = FLOOR
    private var hue = 270f
    private var time = 0L
    private var beatAt = -1_000L

    fun feed(samples: ShortArray, count: Int): Hsv {
        val ms = count * 1000f / rate
        time += ms.toLong()
        var bass = 0f
        var all = 0f
        val follow = 1 - exp(-2 * Math.PI.toFloat() * 160 / rate) // Keeps what is below about 160 Hz.
        for (i in 0 until count) {
            val s = samples[i] / 32768f
            low += (s - low) * follow
            bass += abs(low)
            all += abs(s)
        }
        bass /= count
        all /= count
        loudest = max(max(all, bass), loudest * exp(-ms / 6_000)).coerceAtLeast(MIN_LOUD)
        val strength = (bass / loudest).coerceIn(0f, 1f)
        val isBeat = strength > bassAverage * (1.9f - 0.8f * sensitivity) + 0.04f && all > MIN_LOUD * 0.5f
        bassAverage += (strength - bassAverage) * (1 - exp(-ms / 350))
        if (isBeat && time - beatAt >= 350) {
            beatAt = time
            goal = (0.55f + 0.45f * strength + 0.2f * sensitivity).coerceAtMost(1f)
            hue = (hue + 47) % 360
        }
        bright = if (goal > bright) (bright + ms / 60).coerceAtMost(goal) else (bright - ms / 1_100).coerceAtLeast(FLOOR)
        if (bright >= goal) goal = FLOOR
        hue = (hue + ms * 0.006f) % 360
        return Hsv(hue, 1f, bright)
    }

    private companion object {
        const val FLOOR = 0.18f
        const val MIN_LOUD = 0.004f
    }
}
