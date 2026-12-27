package app.aura.bulb.ui

import android.view.HapticFeedbackConstants
import android.view.View
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateDp
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.updateTransition
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.PressInteraction
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.geometry.isSpecified
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.setProgress
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlin.math.roundToInt

val Room = Color(0xFF0C0D11)
val Ink = Color(0xFFF2F0EA)
val Soft = Color(0xFFC2C4CE)
val Surface = Color(0xFF1B1D24)
val Raised = Color(0xFF2A2D37)

fun Int.asColour() = Color(0xFF000000 or toLong())
fun inkOn(fill: Color) = if (fill.luminance() > 0.35f) Color(0xFF14151A) else Color.White

@Composable
fun Txt(
    text: String,
    modifier: Modifier = Modifier,
    size: Int = 15,
    weight: FontWeight = FontWeight.Normal,
    colour: Color = Ink,
    align: TextAlign = TextAlign.Start,
    oneLine: Boolean = false,
) = BasicText(
    text, modifier,
    TextStyle(color = colour, fontSize = size.sp, lineHeight = (size * 1.4f).sp, fontWeight = weight, textAlign = align),
    softWrap = !oneLine,
)

@Composable
fun Title(text: String, modifier: Modifier = Modifier) = Headline(text, 28, modifier)

@Composable
fun Press(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    fill: Color = Raised,
    corner: Int = 16,
    halo: (() -> Color)? = null,
    content: @Composable () -> Unit,
) {
    val touches = remember { MutableInteractionSource() }
    val pressed by touches.collectIsPressedAsState()
    // Pressing pushes it towards the wall, so its shadow closes in under it, and light spreads from the finger.
    val lift by animateFloatAsState(if (pressed) 0f else 1f, spring(0.45f, Spring.StiffnessMediumLow), label = "press")
    var finger by remember { mutableStateOf(Offset.Unspecified) }
    LaunchedEffect(touches) { touches.interactions.collect { if (it is PressInteraction.Press) finger = it.pressPosition } }
    Box(
        modifier
            .graphicsLayer { scaleX = 0.94f + 0.06f * lift; scaleY = scaleX; alpha = if (enabled) 1f else 0.45f }
            .lit(fill, corner, { if (enabled) lift.coerceIn(0f, 1.3f) else 0.3f }, halo)
            .drawBehind {
                val down = (1 - lift).coerceIn(0f, 1f)
                if (down > 0.01f && finger.isSpecified) {
                    val reach = (40 + 130 * down).dp.toPx()
                    drawCircle(Brush.radialGradient(listOf(inkOn(fill).copy(alpha = 0.22f * down), Color.Transparent), finger, reach), reach, finger)
                }
            }
            .clickable(touches, null, enabled, role = Role.Button, onClick = onClick)
            .defaultMinSize(48.dp, 48.dp),
        contentAlignment = Alignment.Center,
    ) { content() }
}

@Composable
fun PressText(text: String, onClick: () -> Unit, modifier: Modifier = Modifier, enabled: Boolean = true, fill: Color = Raised) =
    Press(onClick, modifier, enabled, fill) {
        Txt(text, Modifier.padding(horizontal = 18.dp, vertical = 12.dp), weight = FontWeight.Medium, colour = inkOn(fill), align = TextAlign.Center)
    }

@Composable
fun Segments(options: List<String>, chosen: Int, onChoose: (Int) -> Unit, modifier: Modifier = Modifier) {
    val view = LocalView.current
    Wall(modifier.fillMaxWidth().height(52.dp).lit(Surface, 18).padding(4.dp)) { BoxWithConstraints {
        val slot = maxWidth / options.size
        // The edge in front runs ahead and the other one catches up, so the piece stretches on its way.
        val move = updateTransition(chosen, label = "segment")
        val start by move.animateDp({ spring(0.8f, if (targetState > initialState) 260f else 1100f) }, "start") { slot * it }
        val end by move.animateDp({ spring(0.8f, if (targetState > initialState) 1100f else 260f) }, "end") { slot * (it + 1) }
        Box(
            Modifier.offset { IntOffset(start.roundToPx(), 0) }.layout { piece, room ->
                val wide = (end - start).roundToPx().coerceAtLeast(0)
                piece.measure(Constraints.fixed(wide, room.maxHeight)).run { layout(width, height) { place(0, 0) } }
            }.lit(Raised, 14, { 0.6f })
        )
        Row(Modifier.selectableGroup()) {
            options.forEachIndexed { i, name ->
                val colour by animateColorAsState(if (i == chosen) Ink else Soft, label = "segmentText")
                Box(
                    Modifier.weight(1f).fillMaxHeight()
                        .selectable(i == chosen, remember { MutableInteractionSource() }, null, role = Role.Tab) { if (i != chosen) view.tick(); onChoose(i) },
                    contentAlignment = Alignment.Center,
                ) { Txt(name, weight = FontWeight.Medium, colour = colour) }
            }
        }
    } }
}

/** Buttons in as few rows as fit. The space left over is shared equally, so no word is ever cut. */
@Composable
fun Buttons(modifier: Modifier = Modifier, content: @Composable () -> Unit) = Layout(content, modifier.fillMaxWidth()) { items, limits ->
    val gap = 8.dp.roundToPx()
    val full = limits.maxWidth
    val wanted = items.map { it.maxIntrinsicWidth(Constraints.Infinity).coerceAtMost(full) }
    val rows = mutableListOf<MutableList<Int>>()
    var used = 0
    for (i in items.indices) {
        if (rows.isEmpty() || used + gap + wanted[i] > full) { rows += mutableListOf(i); used = wanted[i] }
        else { rows.last() += i; used += gap + wanted[i] }
    }
    val placed = rows.map { row ->
        val spare = (full - gap * (row.size - 1) - row.sumOf { wanted[it] }) / row.size
        row.map { items[it].measure(Constraints.fixedWidth(wanted[it] + spare)) }
    }
    layout(full, placed.sumOf { row -> row.maxOf { it.height } } + gap * (placed.size - 1).coerceAtLeast(0)) {
        var y = 0
        for (row in placed) {
            var x = 0
            for (item in row) { item.placeRelative(x, y); x += item.width + gap }
            y += row.maxOf { it.height } + gap
        }
    }
}

/** A row that scrolls sideways when it doesn't fit. */
@Composable
fun SideRow(modifier: Modifier = Modifier, gap: Int = 10, content: @Composable RowScope.() -> Unit) =
    Wall(modifier.bleed(18).horizontalScroll(rememberScrollState())) { Row(Modifier.padding(horizontal = 18.dp), Arrangement.spacedBy(gap.dp), content = content) }

/** Reaches over the margins at both sides, so a scrolling row and its shadows aren't cut off in the middle of nowhere. */
private fun Modifier.bleed(margin: Int) = layout { row, limits ->
    val extra = margin.dp.roundToPx()
    val wide = limits.maxWidth + 2 * extra
    row.measure(limits.copy(minWidth = wide, maxWidth = wide)).run { layout(limits.maxWidth, height) { placeRelative(-extra, 0) } }
}

/** A small click in the hand. */
fun View.tick() { performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK) }

/** A row of small options to pick from. It scrolls sideways when they don't fit. */
@Composable
fun Choices(options: List<String>, chosen: Int, onChoose: (Int) -> Unit, modifier: Modifier = Modifier, fill: Color = Surface) =
    SideRow(modifier.selectableGroup(), 8) {
        options.forEachIndexed { i, name ->
            val back by animateColorAsState(if (i == chosen) Accent else fill, label = "choice")
            Box(
                Modifier.lit(back)
                    .selectable(i == chosen, role = Role.RadioButton) { onChoose(i) }
                    .defaultMinSize(48.dp, 48.dp).padding(horizontal = 16.dp),
                Alignment.Center,
            ) { Txt(name, weight = FontWeight.Medium, colour = if (i == chosen) inkOn(back) else Ink) }
        }
    }

/** One line in a list where only one can be chosen. */
@Composable
fun Choice(text: String, chosen: Boolean, onChoose: () -> Unit) = Row(
    Modifier.fillMaxWidth().lit(Surface)
        .selectable(chosen, role = Role.RadioButton, onClick = onChoose).defaultMinSize(minHeight = 52.dp).padding(horizontal = 18.dp),
    Arrangement.spacedBy(14.dp), Alignment.CenterVertically,
) {
    Box(Modifier.size(20.dp).border(2.dp, if (chosen) Accent else Soft, RoundedCornerShape(50)), Alignment.Center) {
        val dot by animateFloatAsState(if (chosen) 1f else 0f, spring(0.5f, Spring.StiffnessMedium), label = "dot")
        Box(Modifier.size(10.dp).graphicsLayer { scaleX = dot; scaleY = dot }.clip(RoundedCornerShape(50)).background(Accent))
    }
    Txt(text)
}

/** An on/off switch with its label. [bare] shows only the switch and leaves the label to screen readers. */
@Composable
fun Toggle(label: String, on: Boolean, onChange: (Boolean) -> Unit, modifier: Modifier = Modifier, bare: Boolean = false) {
    val view = LocalView.current
    val x by animateDpAsState(if (on) 22.dp else 0.dp, spring(0.6f, Spring.StiffnessMediumLow), label = "knob")
    val track by animateColorAsState(if (on) Accent else Raised, label = "track")
    Row(
        (if (bare) modifier else modifier.fillMaxWidth()).toggleable(on, remember { MutableInteractionSource() }, null, role = Role.Switch) { view.tick(); onChange(it) }
            .semantics { if (bare) contentDescription = label }.defaultMinSize(minHeight = 48.dp),
        Arrangement.spacedBy(12.dp), Alignment.CenterVertically,
    ) {
        if (!bare) Txt(label, Modifier.weight(1f))
        Wall(Modifier.size(52.dp, 30.dp).lit(track, 15, { 0.5f }).padding(4.dp)) { Box {
            Box(Modifier.offset { IntOffset(x.roundToPx(), 0) }.size(22.dp).lit(if (on) Room else Soft, 11, { 0.5f }))
        } }
    }
}

/** A button for something that can't be undone: it needs a second tap. */
@Composable
fun SureText(text: String, onClick: () -> Unit) {
    var sure by remember { mutableStateOf(false) }
    PressText(if (sure) "Tap again to delete" else text, { if (sure) onClick() else sure = true }, Modifier.fillMaxWidth(), fill = if (sure) Problem else Surface)
}

/** A thick bar that fills with light. Works by tap, drag and accessibility services. */
@Composable
fun LightBar(label: String, value: Float, onChange: (Float) -> Unit, brush: Brush, modifier: Modifier = Modifier, filled: Boolean = true, shown: String = "${(value * 100).roundToInt()}%") {
    val change by rememberUpdatedState(onChange)
    var held by remember { mutableStateOf(false) }
    val grab by animateFloatAsState(if (held) 1f else 0f, spring(0.5f, Spring.StiffnessMedium), label = "grab")
    // Under a finger it follows at once. When something else changes it, it glides there.
    val level = remember { Animatable(value) }
    LaunchedEffect(value, held) { if (held) level.snapTo(value) else level.animateTo(value, spring(0.8f, Spring.StiffnessMediumLow)) }
    Column(modifier.fillMaxWidth()) {
        Row {
            Txt(label, Modifier.weight(1f), colour = Soft)
            if (filled) Txt(shown, weight = FontWeight.Medium)
        }
        Spacer(Modifier.height(8.dp))
        Box(
            Modifier.fillMaxWidth().height(48.dp).lit(Surface, 16, { 1f - 0.4f * grab })
                .semantics {
                    contentDescription = label
                    progressBarRangeInfo = ProgressBarRangeInfo(value, 0f..1f)
                    setProgress { change(it.coerceIn(0f, 1f)); true }
                }
                .pointerInput(Unit) { detectTapGestures { change((it.x / size.width).coerceIn(0f, 1f)) } }
                .pointerInput(Unit) {
                    detectHorizontalDragGestures({ held = true }, { held = false }, { held = false }) { touch, _ ->
                        touch.consume()
                        change((touch.position.x / size.width).coerceIn(0f, 1f))
                    }
                }
                .drawBehind {
                    val round = CornerRadius(16.dp.toPx())
                    val grip = (5 + 3 * grab).dp.toPx()
                    val end = (size.width * level.value).coerceIn(32.dp.toPx(), size.width)
                    if (filled) {
                        drawRoundRect(brush, size = Size(end, size.height), cornerRadius = round)
                    } else {
                        drawRoundRect(brush, cornerRadius = round)
                    }
                    drawRoundRect(
                        Room.copy(alpha = 0.55f), Offset(end - 13.5f.dp.toPx() - grip / 2, size.height * (0.28f - 0.08f * grab)),
                        Size(grip, size.height * (0.44f + 0.16f * grab)), CornerRadius(grip),
                    )
                }
        )
    }
}

@Composable
fun Field(label: String, value: String, onChange: (String) -> Unit, modifier: Modifier = Modifier, secret: Boolean = false, words: Boolean = false, hint: String = "") {
    Column(modifier.fillMaxWidth()) {
        Txt(label, colour = Soft, size = 14)
        Spacer(Modifier.height(6.dp))
        BasicTextField(
            value, onChange,
            Modifier.fillMaxWidth().semantics { contentDescription = label },
            textStyle = TextStyle(color = Ink, fontSize = 16.sp),
            singleLine = true,
            cursorBrush = SolidColor(Ink),
            keyboardOptions = KeyboardOptions(autoCorrectEnabled = words, keyboardType = if (secret) KeyboardType.Password else if (words) KeyboardType.Text else KeyboardType.Ascii),
            visualTransformation = if (secret) PasswordVisualTransformation() else VisualTransformation.None,
        ) { inner ->
            Box(
                Modifier.fillMaxWidth().lit(Surface, 14, { 0.5f }).defaultMinSize(minHeight = 52.dp).padding(horizontal = 16.dp),
                contentAlignment = Alignment.CenterStart,
            ) {
                if (value.isEmpty() && hint.isNotEmpty()) Txt(hint, colour = Soft.copy(alpha = 0.7f), size = 16)
                inner()
            }
        }
    }
}
