package app.aura.bulb.ui

import android.Manifest
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts.RequestPermission
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import app.aura.bulb.MainViewModel
import app.aura.bulb.Screen
import app.aura.bulb.UiState
import app.aura.bulb.fitting
import app.aura.bulb.tuya.Extras
import app.aura.bulb.tuya.Rest
import kotlinx.coroutines.delay

/** Shortcuts to what bulbs with Aura's own software can also do. They sit above the tabs, so they are always near. */
@Composable
internal fun Shortcuts(extras: Extras, vm: MainViewModel) = Column {
    var timer by rememberSaveable { mutableStateOf(false) }
    Buttons {
        @Composable
        fun Shortcut(text: String, open: Boolean = false, sign: DrawScope.(Color) -> Unit, onClick: () -> Unit) =
            Press(onClick, fill = if (open) Raised else Surface, corner = 20) {
                Column(Modifier.padding(horizontal = 8.dp, vertical = 12.dp), Arrangement.spacedBy(6.dp), Alignment.CenterHorizontally) {
                    val ink by animateColorAsState(if (open) Accent else Ink, label = "sign")
                    Canvas(Modifier.size(24.dp)) { sign(ink) }
                    Txt(text, weight = FontWeight.Medium, size = 14, oneLine = true)
                }
            }
        // The hand of the timer goes round once when it opens.
        val hand by animateFloatAsState(if (timer || extras.rest != null) 420f else 60f, spring(0.7f, 60f), label = "hand")
        Shortcut("Timer", timer || extras.rest != null, { timerSign(it, hand) }) { timer = !timer }
        Shortcut("Schedule", sign = { calendarSign(it) }) { vm.open(Screen.SCHEDULE) }
        Shortcut("Music", sign = { noteSign(it) }) { vm.open(Screen.MUSIC) }
        Shortcut("Settings", sign = { slidersSign(it) }, onClick = vm::openSettings)
    }
    AnimatedVisibility(timer || extras.rest != null) {
        Column(Modifier.padding(top = 12.dp)) { SleepTimer(extras.rest, vm) }
    }
}

// Small signs, drawn in a square of 24.

private fun DrawScope.at(x: Float, y: Float) = Offset(x * size.width / 24, y * size.height / 24)
private fun DrawScope.line(ink: Color, x1: Float, y1: Float, x2: Float, y2: Float) = drawLine(ink, at(x1, y1), at(x2, y2), at(1.8f, 0f).x, StrokeCap.Round)
private fun DrawScope.ring(ink: Color, x: Float, y: Float, r: Float) = drawCircle(ink, at(r, 0f).x, at(x, y), style = Stroke(at(1.8f, 0f).x))

private fun DrawScope.timerSign(ink: Color, hand: Float) {
    ring(ink, 12f, 13.5f, 8f)
    line(ink, 10f, 2f, 14f, 2f)
    rotate(hand, at(12f, 13.5f)) { line(ink, 12f, 13.5f, 12f, 9f) }
}

private fun DrawScope.calendarSign(ink: Color) {
    drawRoundRect(ink, at(3.5f, 5f), Size(at(17f, 0f).x, at(0f, 15.5f).y), CornerRadius(at(3.5f, 0f).x), Stroke(at(1.8f, 0f).x))
    line(ink, 8f, 2.8f, 8f, 6.5f)
    line(ink, 16f, 2.8f, 16f, 6.5f)
    line(ink, 4f, 10f, 20f, 10f)
    drawCircle(ink, at(1.5f, 0f).x, at(15f, 15.2f))
}

private fun DrawScope.noteSign(ink: Color) {
    ring(ink, 7f, 17.5f, 2.8f)
    ring(ink, 17f, 15.5f, 2.8f)
    line(ink, 9.8f, 17.5f, 9.8f, 5.5f)
    line(ink, 19.8f, 15.5f, 19.8f, 3.5f)
    line(ink, 9.8f, 5.5f, 19.8f, 3.5f)
}

private fun DrawScope.slidersSign(ink: Color) {
    for ((y, knob) in listOf(6f to 15.5f, 12f to 8f, 18f to 13.5f)) {
        line(ink, 3.5f, y, knob - 2.4f, y)
        line(ink, knob + 2.4f, y, 20.5f, y)
        ring(ink, knob, y, 2.3f)
    }
}

@Composable
internal fun MoreCard(title: String, text: String, modifier: Modifier, onClick: () -> Unit) = Press(onClick, modifier, fill = Surface, corner = 20) {
    Column(Modifier.fillMaxWidth().padding(18.dp)) {
        Txt(title, weight = FontWeight.Medium, size = 16)
        Txt(text, size = 14, colour = Soft)
    }
}

@Composable
private fun SleepTimer(rest: Rest?, vm: MainViewModel) {
    var dim by rememberSaveable { mutableStateOf(true) }
    Column(Modifier.animateContentSize()) {
        Card {
            if (rest == null) {
                Txt("Sleep timer", weight = FontWeight.Medium, size = 16)
                val times = listOf(10, 20, 30, 45, 60, 90)
                Choices(times.map { "$it min" }, -1, { vm.sleep(times[it], dim) }, fill = Raised)
                Toggle("Dim slowly until then", dim, { dim = it })
            } else {
                var left by remember(rest) { mutableIntStateOf(rest.minutesLeft) }
                LaunchedEffect(rest) { while (true) { left = rest.minutesLeft; delay(5_000) } }
                val time = if (left == 1) "1 minute" else "$left minutes"
                val sunrise = rest.kind == "sunrise"
                Txt(if (sunrise) "Sunrise, full light in $time" else "Switches off in $time", weight = FontWeight.Medium, size = 16)
                PressText(if (sunrise) "Full light now" else "Cancel the timer", { vm.sleep(0, false) })
            }
        }
    }
}

@Composable
fun Music(ui: UiState, vm: MainViewModel) = Page("Music", vm::back) {
    val ask = rememberLauncherForActivityResult(RequestPermission()) { if (it) vm.startMusic() else vm.noMicrophone() }
    val colour by vm.music.collectAsState()
    val view = LocalView.current
    DisposableEffect(ui.music.on) {
        view.keepScreenOn = ui.music.on
        onDispose { view.keepScreenOn = false }
    }
    Txt("Put your phone near the speaker. Its microphone listens for the beat, and nothing is recorded.", colour = Soft)
    Canvas(Modifier.fillMaxWidth().height(260.dp)) {
        val now = colour
        val shown = now?.copy(v = 1f)?.toRgb()?.asColour() ?: Raised
        val strength = now?.v ?: 0.2f
        val reach = (70 + 60 * strength).dp.toPx()
        drawCircle(Brush.radialGradient(listOf(shown.copy(alpha = strength), Color.Transparent), center, reach), reach)
        drawCircle(shown, (30 + 24 * strength).dp.toPx())
    }
    LightBar("Sensitivity", ui.music.sensitivity, vm::sensitivity, Brush.horizontalGradient(listOf(Raised, Accent)))
    ui.music.error?.let { Txt(it, colour = Problem) }
    PressText(
        if (ui.music.on) "Stop" else "Start", { if (ui.music.on) vm.stopMusic() else ask.launch(Manifest.permission.RECORD_AUDIO) },
        Modifier.fillMaxWidth(), fill = if (ui.music.on) Raised else Accent,
    )
    Txt("When you stop, the bulb goes back to its own light.", size = 14, colour = Soft)
}

private val Wakes = listOf(
    "last" to "On, with the last light", "same" to "As it was, even if that was off", "bright" to "On, always bright white",
)
private val Fades = listOf(1 to "Instant", 4 to "Quick", 10 to "Soft", 25 to "Slow", 50 to "Very slow")

@Composable
fun BulbSettings(ui: UiState, vm: MainViewModel) = Page("Bulb settings", vm::back) {
    val extras = ui.light.extras ?: return@Page Txt("The bulb isn't connected.", colour = Soft)
    ui.problem?.let { Txt(it, colour = Problem) }

    var name by rememberSaveable(extras.name) { mutableStateOf(extras.name) }
    Field("Name", name, { name = fitting(it, 32) }, words = true, hint = "Bedroom")
    if (name.trim() != extras.name) PressText("Save the name", { vm.options { it.copy(name = name.trim()) } }, fill = Accent)

    Txt("After switching on at the wall", colour = Soft)
    for ((id, text) in Wakes) Choice(text, extras.wake == id) { vm.options { it.copy(wake = id) } }

    Card {
        Toggle("Wall switch shortcuts", extras.flick, { on -> vm.options { it.copy(flick = on) } })
        Txt("Switch off and on twice, quickly, for full white light. Three times gives a dim night light.", size = 14, colour = Soft)
    }

    Txt("Fading when the light changes", colour = Soft)
    Choices(Fades.map { it.second }, Fades.indexOfFirst { it.first == extras.fade }, { i -> vm.options { it.copy(fade = Fades[i].first) } })

    Card {
        val update = ui.update
        Txt("Bulb software ${extras.version}", weight = FontWeight.Medium, size = 16)
        when {
            update.progress != null -> {
                Txt(if (update.progress < 1f) "Updating, ${(update.progress * 100).toInt()}%. Leave the bulb switched on." else "The bulb is checking the update and restarting.", colour = Soft)
                Canvas(Modifier.fillMaxWidth().height(8.dp)) {
                    drawRoundRect(Raised, cornerRadius = CornerRadius(size.height))
                    drawRoundRect(Accent, size = size.copy(width = size.width * update.progress), cornerRadius = CornerRadius(size.height))
                }
            }
            update.done -> Txt("The update is installed.", colour = Soft)
            update.newer != null -> {
                Txt("Version ${update.newer} came with this app.", colour = Soft)
                PressText("Update the bulb", vm::updateBulb, fill = Accent)
            }
            else -> Txt("Up to date.", colour = Soft)
        }
        update.error?.let { Txt(it, colour = Problem) }
    }
    if (!ui.demo) PressText("Check the bulb's colours", vm::checkWires, Modifier.fillMaxWidth(), fill = Surface)
}
