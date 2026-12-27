package app.aura.bulb.ui

import android.graphics.Bitmap
import android.graphics.Paint
import android.graphics.PorterDuff
import android.graphics.PorterDuffColorFilter
import android.graphics.RectF
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.State
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.unit.toSize
import androidx.compose.ui.util.lerp
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.roundToInt
import kotlin.math.sin

/** From the end of the cord to the middle of the light, in dp. */
internal const val DROP = 112f

/**
 * The light of the bulb on the screen. Everything drawn with [lit] is brightened by it and throws a shadow away from it.
 * It hangs in one place for the whole app: on the home screen in view, on other screens just above the top edge.
 */
@Stable
class RoomLight(val swing: Swing = Swing()) {
    var colour: State<Color> by mutableStateOf(mutableStateOf(Color(0xFFFFF1DA)))
    var glow: State<Float> by mutableStateOf(mutableStateOf(0.8f))
    /** Length of the cord in dp. */
    var cord by mutableFloatStateOf(96f)
    var room by mutableStateOf(Size.Zero)
    /** 0 when the lamp hangs in view and 1 when it is drawn up out of it. */
    var away: State<Float> by mutableStateOf(mutableStateOf(0f))
    /** How far the home screen is scrolled, in pixels. */
    var scrolled: () -> Int by mutableStateOf({ 0 })

    /** How far the lamp is drawn up, in pixels. It moves more slowly than what is scrolled in front of it. */
    fun raised(d: Density) = with(d) { lerp(scrolled() * 0.7f, (cord + DROP + 80).dp.toPx(), away.value) }

    /** The middle of the light, in pixels on the screen. Out of view it stays just above the top, so shadows don't run away. */
    fun at(d: Density): Offset = with(d) {
        val length = (cord + swing.pull + DROP).dp.toPx()
        val turn = Math.toRadians(swing.angle.toDouble())
        Offset(room.width / 2 - length * sin(turn).toFloat(), (length * cos(turn).toFloat() - raised(d)).coerceAtLeast(-60.dp.toPx()))
    }
}

/** Tests and previews without a lamp get a plain light from above. */
val LocalLight = compositionLocalOf { RoomLight().apply { away = mutableStateOf(1f) } }

/** Something that throws a shadow. [box] is where it is on the screen. */
internal class Caster {
    var box by mutableStateOf(Rect.Zero)
    var corner by mutableIntStateOf(16)
    var lift: () -> Float by mutableStateOf({ 1f })
    var halo: (() -> Color)? by mutableStateOf(null)
}

/** A surface that shadows fall on. */
internal class WallState {
    val casters = mutableStateListOf<Caster>()
    var origin by mutableStateOf(Offset.Zero)
}

private val LocalWall = compositionLocalOf<WallState?> { null }

/** Shadows of everything inside fall on this surface, underneath all of it, so neighbours never darken each other. */
@Composable
internal fun Wall(modifier: Modifier = Modifier, content: @Composable () -> Unit) {
    val wall = remember { WallState() }
    val light = LocalLight.current
    Box(modifier.onGloballyPositioned { wall.origin = it.positionInRoot() }, propagateMinConstraints = true) {
        Spacer(Modifier.matchParentSize().graphicsLayer().drawBehind {
            val glow = light.glow.value
            val at = light.at(this)
            for (caster in wall.casters) {
                val box = caster.box
                if (box.isEmpty || box.bottom < -80f || light.room.height > 0f && box.top > light.room.height + 80f) continue
                caster.halo?.let { halo(box.translate(-wall.origin), caster.corner, it()) }
                if (glow > 0.01f) shadow(box.translate(-wall.origin), caster.corner, at - wall.origin, caster.lift(), glow)
            }
        })
        CompositionLocalProvider(LocalWall provides wall, content = content)
    }
}

/** How far a shadow fades out on either side of its edge, in dp. */
private const val SOFT = 10f

/**
 * Soft shapes for shadows and glows. The corner of a blurred rounded piece is painted once per roundness, and stretched
 * to any size after that. It takes a phone about an eighth of the work of layering or blurring every shadow in every frame.
 */
private class SoftShapes(private val density: Float) {
    private val shapes = HashMap<Int, Bitmap>()
    private val paint = Paint(Paint.FILTER_BITMAP_FLAG)
    private val from = android.graphics.Rect()
    private val to = RectF()

    private fun shape(corner: Int) = shapes.getOrPut(corner) {
        val soft = SOFT * density
        val round = corner * density
        val edge = ceil(round + 2 * soft).toInt()
        val side = 2 * edge + 1
        val pixels = IntArray(side * side) { i ->
            // Distance from the edge of the piece, which lies [soft] inside this picture.
            val x = abs(i % side - edge) - (edge - soft - round)
            val y = abs(i / side - edge) - (edge - soft - round)
            val out = hypot(maxOf(x, 0f), maxOf(y, 0f)) + minOf(maxOf(x, y), 0f) - round
            val t = (0.5f - out / (2 * soft)).coerceIn(0f, 1f)
            (t * t * (3 - 2 * t) * 255).roundToInt() shl 24
        }
        Bitmap.createBitmap(pixels, side, side, Bitmap.Config.ARGB_8888)
    }

    /** Draws it around [box], fading from [out] pixels outside of it. */
    fun draw(scope: DrawScope, box: Rect, corner: Int, out: Float, alpha: Float, tint: Color? = null) {
        val picture = shape(corner)
        val edge = picture.width / 2
        val all = box.inflate(out)
        val wide = minOf(out + (corner + SOFT) * density, all.width / 2)
        val high = minOf(out + (corner + SOFT) * density, all.height / 2)
        paint.alpha = (alpha * 255).roundToInt().coerceIn(0, 255)
        paint.colorFilter = tint?.let { PorterDuffColorFilter(it.toArgb(), PorterDuff.Mode.SRC_IN) }
        val canvas = scope.drawContext.canvas.nativeCanvas
        for (row in 0..2) for (column in 0..2) {
            when (column) { 0 -> { from.left = 0; from.right = edge } 1 -> { from.left = edge; from.right = edge + 1 } else -> { from.left = edge + 1; from.right = 2 * edge + 1 } }
            when (row) { 0 -> { from.top = 0; from.bottom = edge } 1 -> { from.top = edge; from.bottom = edge + 1 } else -> { from.top = edge + 1; from.bottom = 2 * edge + 1 } }
            to.left = when (column) { 0 -> all.left; 1 -> all.left + wide; else -> all.right - wide }
            to.right = when (column) { 0 -> all.left + wide; 1 -> all.right - wide; else -> all.right }
            to.top = when (row) { 0 -> all.top; 1 -> all.top + high; else -> all.bottom - high }
            to.bottom = when (row) { 0 -> all.top + high; 1 -> all.bottom - high; else -> all.bottom }
            if (!to.isEmpty) canvas.drawBitmap(picture, from, to, paint)
        }
    }
}

private var softShapes: Pair<Float, SoftShapes>? = null

/** They are the same for the whole app. All drawing happens on one thread. */
private fun softShapes(density: Float) = softShapes?.takeIf { it.first == density }?.second ?: SoftShapes(density).also { softShapes = density to it }

/** Seen from the light, a shadow is the thing itself, a little larger. Its edge is soft because the bulb isn't a point. */
private fun DrawScope.shadow(box: Rect, corner: Int, at: Offset, lift: Float, glow: Float) {
    val away = (box.center - at).getDistance().coerceAtLeast(1f)
    val grow = 1 + lift * minOf(0.075f, 15.dp.toPx() / away)
    softShapes(density).draw(this, Rect(at + (box.topLeft - at) * grow, box.size * grow), corner, (3 + 7 * lift).dp.toPx(), 0.62f * glow)
}

/** The glow around something that gives light itself. */
private fun DrawScope.halo(box: Rect, corner: Int, colour: Color) = softShapes(density).draw(this, box.inflate(5.dp.toPx()), corner, 14.dp.toPx(), 0.5f, colour)

/**
 * The look of everything that can be touched: a rounded piece that the bulb shines on. The side towards the bulb has a
 * bright edge, and its shadow falls on the [Wall] it is on. [lift] is how far it stands out, from 0 to 1.
 */
@Composable
internal fun Modifier.lit(fill: Color, corner: Int = 16, lift: () -> Float = { 1f }, halo: (() -> Color)? = null): Modifier {
    val light = LocalLight.current
    val wall = LocalWall.current
    val caster = remember { Caster() }
    caster.corner = corner
    caster.lift = lift
    caster.halo = halo
    DisposableEffect(wall) {
        wall?.casters?.add(caster)
        onDispose { wall?.casters?.remove(caster) }
    }
    return onGloballyPositioned { caster.box = Rect(it.positionInRoot(), it.size.toSize()) }
        .drawBehind {
            val round = CornerRadius(corner.dp.toPx())
            val glow = light.glow.value
            val at = light.at(this) - caster.box.topLeft
            val colour = light.colour.value
            drawRoundRect(fill, cornerRadius = round)
            if (glow > 0.01f) drawRoundRect(
                Brush.radialGradient(0f to colour.copy(alpha = 0.26f * glow), 0.4f to colour.copy(alpha = 0.11f * glow), 1f to colour.copy(alpha = 0.03f * glow), center = at, radius = 720.dp.toPx()),
                cornerRadius = round,
            )
            val towards = (at - center).let { it / it.getDistance().coerceAtLeast(1f) }
            val reach = Offset(towards.x * size.width / 2, towards.y * size.height / 2)
            val line = 1.dp.toPx()
            drawRoundRect(
                Brush.linearGradient(
                    0f to lerp(Color.White.copy(alpha = 0.10f), lerp(colour, Color.White, 0.45f).copy(alpha = 0.62f), glow),
                    0.55f to Color.White.copy(alpha = 0.05f), 1f to Color.Transparent, start = center + reach, end = center - reach,
                ),
                Offset(line / 2, line / 2), Size(size.width - line, size.height - line), round, style = Stroke(line),
            )
        }
        .clip(RoundedCornerShape(corner.dp))
}

/** Large words that stand off the wall and throw a shadow like everything else. */
@Composable
internal fun Headline(text: String, size: Int, modifier: Modifier = Modifier, weight: FontWeight = FontWeight.SemiBold) {
    val light = LocalLight.current
    var laid by remember { mutableStateOf<TextLayoutResult?>(null) }
    var place by remember { mutableStateOf(Offset.Zero) }
    BasicText(
        text,
        modifier.onGloballyPositioned { place = it.positionInRoot() }.drawBehind {
            val words = laid ?: return@drawBehind
            val glow = light.glow.value
            if (glow < 0.01f) return@drawBehind
            val from = place + center - light.at(this)
            val shift = from * minOf(0.05f, 6.dp.toPx() / from.getDistance().coerceAtLeast(1f))
            // Only the soft part is seen: the words themselves are painted without colour.
            val ink = Color.Black.copy(alpha = 0.85f * glow)
            drawText(words, Color.Black.copy(alpha = 0.02f), shift, shadow = Shadow(ink, Offset.Zero, 9.dp.toPx()))
        },
        TextStyle(color = Ink, fontSize = size.sp, lineHeight = (size * 1.3f).sp, fontWeight = weight),
        onTextLayout = { laid = it },
    )
}
