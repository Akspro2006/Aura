package app.aura.bulb.ui

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts.PickVisualMedia
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import app.aura.bulb.MainViewModel
import app.aura.bulb.UiState
import app.aura.bulb.fitting
import app.aura.bulb.tuya.Hsv
import app.aura.bulb.tuya.Scene
import kotlin.math.ln
import kotlin.math.pow
import kotlin.math.roundToInt

private const val MOST_COLOURS = 6
private const val LONGEST_STEP = 30_000f

/** Opens Android's photo picker, which hands over only the picture that was chosen. */
@Composable
fun rememberPhotoColours(vm: MainViewModel): () -> Unit {
    val picker = rememberLauncherForActivityResult(PickVisualMedia()) { if (it != null) vm.coloursFrom(it) }
    return { picker.launch(PickVisualMediaRequest(PickVisualMedia.ImageOnly)) }
}

/** Makes or changes an effect of the person's own. The bulb plays it live meanwhile. */
@Composable
fun Maker(ui: UiState, vm: MainViewModel) = Page(if (ui.draft?.slot == null) "New effect" else "Change effect", vm::back) {
    val draft = ui.draft ?: return@Page
    val effect = draft.effect
    var chosen by rememberSaveable { mutableIntStateOf(0) }
    val at = chosen.coerceIn(effect.shades.indices)
    val shade = effect.shades[at]
    fun paint(next: Hsv) = vm.editEffect { it.copy(shades = it.shades.toMutableList().also { list -> list[at] = next.whole() }) }

    val live = sceneColour(effect, 0.5f)
    Box(Modifier.fillMaxWidth().height(96.dp).lit(Surface, 24, halo = { live.value }).drawBehind { drawRect(live.value) })
    Txt("The bulb plays this while you change it.", size = 14, colour = Soft)

    SideRow(gap = 8) {
        effect.shades.forEachIndexed { i, c ->
            Press(
                { chosen = i },
                Modifier.border(2.dp, if (i == at) Ink else Color.Transparent, RoundedCornerShape(16.dp))
                    .semantics { contentDescription = "Colour ${i + 1}, ${nameOf(c)}"; selected = i == at },
                fill = Surface,
            ) { Dot(c.copy(v = c.v.coerceAtLeast(0.25f)), 30) }
        }
        if (effect.shades.size < MOST_COLOURS) PressText("Add", {
            chosen = effect.shades.size
            vm.editEffect { it.copy(shades = it.shades + Hsv((it.shades.last().h + 50) % 360, 1f, 1f)) }
        }, fill = Surface)
        if (effect.shades.size > 1) PressText("Remove", { vm.editEffect { it.copy(shades = it.shades.filterIndexed { i, _ -> i != at }) } }, fill = Surface)
    }
    ColourPad(shade, "Colour picker, now ${nameOf(shade)}") { h, s -> paint(shade.copy(h = h, s = s)) }
    val full = shade.copy(v = 1f).toRgb().asColour()
    LightBar("Brightness of this colour", shade.v, { paint(shade.copy(v = it)) }, Brush.horizontalGradient(listOf(lerp(full, Room, 0.65f), full)))
    PressText("Take colours from a photo", rememberPhotoColours(vm), Modifier.fillMaxWidth(), fill = Surface)

    val motion = Motion.of(effect)
    Txt("Movement", colour = Soft)
    Choices(Motion.entries.map { it.label }, motion.ordinal, { i -> vm.editEffect { it.copy(motion = Motion.entries[i].id) } })
    Txt(motion.about, size = 14, colour = Soft)
    LightBar(
        "Pace", paceOf(effect, motion), { p -> vm.editEffect { it.copy(step = stepFor(p, motion)) } },
        Brush.horizontalGradient(listOf(Raised, Accent)), shown = "${seconds(maxOf(effect.step, motion.shortest))} per colour",
    )

    Field("Name", effect.name, { text -> vm.editEffect { it.copy(name = fitting(text, 23)) } }, words = true, hint = "Evening glow")
    ui.problem?.let { Txt(it, colour = Problem) }
    PressText("Save to the bulb", vm::saveEffect, Modifier.fillMaxWidth(), enabled = effect.name.isNotBlank(), fill = Accent)
    if (draft.slot != null) SureText("Delete this effect", vm::deleteEffect)
}

private fun Hsv.whole() = Hsv((h.roundToInt() % 360).toFloat(), (s * 100).roundToInt() / 100f, (v * 100).roundToInt().coerceAtLeast(2) / 100f)

/** 0 is the slowest and 1 the fastest pace, in even steps to the eye. */
private fun paceOf(effect: Scene, motion: Motion) =
    (1 - ln(effect.step.coerceAtLeast(motion.shortest).toFloat() / motion.shortest) / ln(LONGEST_STEP / motion.shortest)).coerceIn(0f, 1f)

private fun stepFor(pace: Float, motion: Motion) = (motion.shortest * (LONGEST_STEP / motion.shortest).pow(1 - pace)).roundToInt()

private fun seconds(ms: Int) = if (ms < 10_000) "${(ms / 100f).roundToInt() / 10f} s" else "${(ms / 1000f).roundToInt()} s"
