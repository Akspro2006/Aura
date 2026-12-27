package app.aura.bulb.tuya

import org.json.JSONObject
import kotlin.math.abs
import kotlin.math.roundToInt

/** Hue 0..360, saturation and value 0..1. */
data class Hsv(val h: Float, val s: Float, val v: Float) {
    fun toRgb(): Int {
        val c = v * s
        val x = c * (1 - abs((h / 60f) % 2 - 1))
        val m = v - c
        val (r, g, b) = when ((h / 60f).toInt() % 6) {
            0 -> Triple(c, x, 0f)
            1 -> Triple(x, c, 0f)
            2 -> Triple(0f, c, x)
            3 -> Triple(0f, x, c)
            4 -> Triple(x, 0f, c)
            else -> Triple(c, 0f, x)
        }
        fun ch(f: Float) = ((f + m) * 255).roundToInt().coerceIn(0, 255)
        return (ch(r) shl 16) or (ch(g) shl 8) or ch(b)
    }

    /** The bulb's own colour format: rrggbb, then hue (4 hex digits), saturation and value (2 each). */
    fun toDp(): String =
        "%06x%04x%02x%02x".format(toRgb(), h.roundToInt() % 360, (s * 255).roundToInt(), (v * 255).roundToInt())

    companion object {
        fun fromRgb(rgb: Int): Hsv {
            val r = (rgb shr 16 and 255) / 255f
            val g = (rgb shr 8 and 255) / 255f
            val b = (rgb and 255) / 255f
            val v = maxOf(r, g, b)
            val c = v - minOf(r, g, b)
            val h = when {
                c == 0f -> 0f
                v == r -> 60 * ((g - b) / c)
                v == g -> 60 * ((b - r) / c + 2)
                else -> 60 * ((r - g) / c + 4)
            }
            return Hsv((h + 360) % 360, if (v == 0f) 0f else c / v, v)
        }

        fun fromDp(dp: String): Hsv? {
            if (dp.length != 14) return null
            val h = dp.substring(6, 10).toIntOrNull(16) ?: return null
            val s = dp.substring(10, 12).toIntOrNull(16) ?: return null
            val v = dp.substring(12, 14).toIntOrNull(16) ?: return null
            return Hsv((h % 360).toFloat(), s / 255f, v / 255f)
        }
    }
}

enum class Mode { WHITE, COLOUR, SCENE }

/** An effect that runs inside the bulb. [step] is the time per colour in milliseconds. */
data class Scene(
    val id: String,
    val name: String,
    val shades: List<Hsv>,
    val step: Int,
    val motion: String = "drift",
    val group: String = "",
) {
    val colours get() = shades.map { it.toRgb() }

    /** 1 to 8 for effects the person made. */
    val ownSlot get() = if (group == "own") id.removePrefix("own").toIntOrNull() else null
}

/** What only Aura's own bulb software offers. */
data class Extras(
    val version: String = "",
    val name: String = "",
    val wake: String = "last",
    val flick: Boolean = false,
    /** Tenths of a second that switching takes. */
    val fade: Int = 4,
    val speed: Float = 0.5f,
    val followsDay: Boolean = false,
    val rest: Rest? = null,
    val alarms: List<Alarm> = emptyList(),
)

/** Something that ends by itself: "sunrise" while waking, "off" while a sleep timer runs. [endsAt] is System.nanoTime. */
data class Rest(val kind: String, val endsAt: Long) {
    val minutesLeft get() = ((endsAt - System.nanoTime()) / 60_000_000_000.0).let { kotlin.math.ceil(it).toInt().coerceAtLeast(1) }
}

/** [days] has one bit per weekday from Monday, or 0 for just once. [does] is on, off, sunrise or effect. */
data class Alarm(
    val slot: Int,
    val on: Boolean = true,
    val hour: Int = 7,
    val minute: Int = 0,
    val days: Int = 0,
    val does: String = "sunrise",
    val minutes: Int = 20,
    val level: Int = 100,
    val effect: String = "fireside",
)

/** Something the person changed, before it is put into words for a particular kind of bulb. */
sealed interface Change {
    data class Power(val on: Boolean) : Change
    data class White(val level: Float, val warmth: Float?) : Change
    data class Colour(val colour: Hsv) : Change
    data class PlayScene(val id: String, val level: Float) : Change
    data class Speed(val speed: Float) : Change
    data class FollowDay(val on: Boolean) : Change

    fun applyTo(s: BulbState): BulbState = when (this) {
        is Power -> s.copy(on = on)
        is White -> s.copy(mode = Mode.WHITE, sceneId = null, brightness = level, warmth = warmth)
        is Colour -> s.copy(mode = Mode.COLOUR, sceneId = null, colour = colour)
        is PlayScene -> s.copy(mode = Mode.SCENE, sceneId = id, brightness = level)
        is Speed -> s.copy(extras = s.extras?.copy(speed = speed))
        is FollowDay -> s.copy(mode = Mode.WHITE, sceneId = null, extras = s.extras?.copy(followsDay = on))
    }

    /** As data points for a bulb with Tuya's software. */
    fun toDps(): Map<String, Any> = when (this) {
        is Power -> mapOf(BulbState.POWER to on)
        is White -> buildMap {
            put(BulbState.MODE, "white")
            put(BulbState.BRIGHTNESS, BulbState.toLevel(level))
            if (warmth != null) put(BulbState.WARMTH, BulbState.toWarmthLevel(warmth))
        }
        is Colour -> mapOf(BulbState.MODE to "colour", BulbState.COLOUR to colour.toDp())
        is PlayScene -> mapOf(BulbState.MODE to id)
        is Speed, is FollowDay -> emptyMap()
    }
}

data class BulbState(
    val on: Boolean = false,
    val mode: Mode = Mode.WHITE,
    val sceneId: String? = null,
    val brightness: Float = 1f,
    /** Null when the bulb has no adjustable white temperature. */
    val warmth: Float? = null,
    val colour: Hsv = Hsv(30f, 1f, 1f),
    val scenes: List<Scene> = emptyList(),
    /** Null for bulbs with other software. */
    val extras: Extras? = null,
) {
    /** Applies a full or partial report; data points that are missing keep their value. */
    fun merge(dps: JSONObject): BulbState {
        var next = this
        if (dps.has(POWER)) next = next.copy(on = dps.getBoolean(POWER))
        dps.optString(MODE).takeIf { it.isNotEmpty() }?.let { m ->
            next = when {
                m == "white" -> next.copy(mode = Mode.WHITE, sceneId = null)
                m == "colour" -> next.copy(mode = Mode.COLOUR, sceneId = null)
                m.startsWith("scene") -> next.copy(mode = Mode.SCENE, sceneId = m)
                else -> next
            }
        }
        if (dps.has(BRIGHTNESS)) next = next.copy(brightness = fromLevel(dps.getInt(BRIGHTNESS)))
        if (dps.has(WARMTH)) next = next.copy(warmth = 1f - dps.getInt(WARMTH) / 255f)
        Hsv.fromDp(dps.optString(COLOUR))?.let { next = next.copy(colour = it) }
        val found = SCENE_DPS.mapNotNull { (dp, id, name) ->
            dps.optString(dp).takeIf { it.isNotEmpty() }?.let { parseScene(id, name, it) }
        }
        if (found.isNotEmpty()) {
            val byId = next.scenes.associateBy { it.id } + found.associateBy { it.id }
            next = next.copy(scenes = SCENE_DPS.mapNotNull { byId[it.second] })
        }
        return next
    }

    companion object {
        const val POWER = "1"
        const val MODE = "2"
        const val BRIGHTNESS = "3"
        const val WARMTH = "4"
        const val COLOUR = "5"
        private const val MIN_LEVEL = 25

        private val SCENE_DPS = listOf(
            Triple("6", "scene", "Steady"),
            Triple("7", "scene_1", "Scene 1"),
            Triple("8", "scene_2", "Scene 2"),
            Triple("9", "scene_3", "Scene 3"),
            Triple("10", "scene_4", "Scene 4"),
        )

        fun toLevel(f: Float) = (MIN_LEVEL + f.coerceIn(0f, 1f) * (255 - MIN_LEVEL)).roundToInt()
        fun fromLevel(level: Int) = ((level - MIN_LEVEL) / (255f - MIN_LEVEL)).coerceIn(0f, 1f)
        fun toWarmthLevel(f: Float) = ((1f - f.coerceIn(0f, 1f)) * 255).roundToInt()

        /** Steady: one 14-digit colour. Others: brightness, temperature, speed, count, then colours. */
        fun parseScene(id: String, name: String, dp: String): Scene? {
            if (dp.length == 14 && id == "scene") {
                val rgb = dp.take(6).toIntOrNull(16) ?: return null
                return Scene(id, name, listOf(Hsv.fromRgb(rgb)), 60_000)
            }
            if (dp.length < 14) return null
            val speed = dp.substring(4, 6).toIntOrNull(16) ?: return null
            val count = dp.substring(6, 8).toIntOrNull(16) ?: return null
            val colours = dp.substring(8).chunked(6).filter { it.length == 6 }.take(count).mapNotNull { it.toIntOrNull(16) }
            if (colours.isEmpty()) return null
            return Scene(id, name, colours.map(Hsv::fromRgb), 2600 - 1900 * speed / 255, if (colours.size == 1) "breathe" else "drift")
        }
    }
}
