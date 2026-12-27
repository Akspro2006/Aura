package app.aura.bulb.ui

import android.app.TimePickerDialog
import android.content.Context
import android.text.format.DateFormat
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import app.aura.bulb.ALARMS
import app.aura.bulb.MainViewModel
import app.aura.bulb.UiState
import app.aura.bulb.tuya.Alarm
import app.aura.bulb.tuya.Scene
import java.util.Calendar

private val Days = listOf("Monday", "Tuesday", "Wednesday", "Thursday", "Friday", "Saturday", "Sunday")
private val Kinds = listOf("sunrise" to "Sunrise", "on" to "On", "effect" to "Effect", "off" to "Off")

internal fun clock(context: Context, minuteOfDay: Int): String {
    val time = Calendar.getInstance().apply { set(Calendar.HOUR_OF_DAY, minuteOfDay / 60 % 24); set(Calendar.MINUTE, minuteOfDay % 60) }
    return DateFormat.getTimeFormat(context).format(time.time)
}

internal fun daysOf(bits: Int) = when (bits) {
    0 -> "Once"
    0b0011111 -> "Weekdays"
    0b1100000 -> "Weekends"
    0b1111111 -> "Every day"
    else -> Days.filterIndexed { i, _ -> bits shr i and 1 == 1 }.joinToString { it.take(3) }
}

private fun what(alarm: Alarm, scenes: List<Scene>) = when (alarm.does) {
    "sunrise" -> "${alarm.minutes} minute sunrise"
    "on" -> "Switch on"
    "off" -> "Switch off"
    else -> scenes.firstOrNull { it.id == alarm.effect }?.name ?: "Effect"
}

@Composable
fun Schedule(ui: UiState, vm: MainViewModel) = Page("Schedule", vm::back) {
    val alarms = ui.light.extras?.alarms.orEmpty()
    val context = LocalContext.current
    Txt("The bulb keeps these itself, so your phone doesn't need to be near. After a power cut it takes the time from the internet or from this app. If the wall switch is off, nothing happens.", colour = Soft)
    ui.problem?.let { Txt(it, colour = Problem) }
    for (alarm in alarms.sortedBy { it.hour * 60 + it.minute }) Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Press({ vm.editAlarm(alarm) }, Modifier.weight(1f), fill = Surface, corner = 20) {
            Column(Modifier.fillMaxWidth().padding(horizontal = 18.dp, vertical = 14.dp)) {
                val ink = if (alarm.on) Ink else Soft
                Txt(clock(context, alarm.hour * 60 + alarm.minute), size = 26, weight = FontWeight.SemiBold, colour = ink)
                Txt("${what(alarm, ui.light.scenes)}, ${daysOf(alarm.days).replaceFirstChar { it.lowercase() }.ifCapitalDays()}", size = 14, colour = Soft)
            }
        }
        Toggle("${clock(context, alarm.hour * 60 + alarm.minute)} active", alarm.on, { vm.saveAlarm(alarm.copy(on = it)) }, bare = true)
    }
    if (alarms.size < ALARMS) PressText(if (alarms.isEmpty()) "Add the first one" else "Add another", { vm.editAlarm() }, Modifier.fillMaxWidth(), fill = Accent)
    else Txt("The bulb has room for $ALARMS. Delete one to add another.", size = 14, colour = Soft)
}

/** "Mon, Wed" keeps its capitals in the middle of a line, while "Weekdays" does not. */
private fun String.ifCapitalDays() = if (length >= 3 && Days.any { it.take(3).equals(take(3), true) } && !startsWith("week")) replaceFirstChar { it.uppercase() } else this

@Composable
fun EditAlarm(ui: UiState, vm: MainViewModel) = Page(if (ui.light.extras?.alarms?.any { it.slot == ui.alarm?.slot } == true) "Change schedule" else "New schedule", vm::back) {
    val alarm = ui.alarm ?: return@Page
    val context = LocalContext.current
    val start = alarm.hour * 60 + alarm.minute
    Press({
        val picked = TimePickerDialog.OnTimeSetListener { _, h, m -> vm.editingAlarm(alarm.copy(hour = h, minute = m)) }
        TimePickerDialog(context, picked, alarm.hour, alarm.minute, DateFormat.is24HourFormat(context)).show()
    }, Modifier.fillMaxWidth(), fill = Surface, corner = 24) {
        Column(Modifier.padding(20.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            Txt(clock(context, start), size = 44, weight = FontWeight.SemiBold)
            Txt("Tap to change the time", size = 14, colour = Soft)
        }
    }

    Row(Modifier.fillMaxWidth(), Arrangement.spacedBy(6.dp)) {
        Days.forEachIndexed { i, day ->
            val on = alarm.days shr i and 1 == 1
            Press(
                { vm.editingAlarm(alarm.copy(days = alarm.days xor (1 shl i))) },
                Modifier.weight(1f).semantics { contentDescription = day; selected = on }, fill = if (on) Accent else Surface,
            ) { Txt(day.take(1), weight = FontWeight.Medium, colour = if (on) inkOn(Accent) else Soft) }
        }
    }
    Txt(if (alarm.days == 0) "Runs once. Pick days to repeat it." else daysOf(alarm.days), size = 14, colour = Soft)

    Segments(Kinds.map { it.second }, Kinds.indexOfFirst { it.first == alarm.does }.coerceAtLeast(0), { vm.editingAlarm(alarm.copy(does = Kinds[it].first)) })
    when (alarm.does) {
        "sunrise" -> {
            Txt("Starts as a deep red glow and reaches full light at ${clock(context, start + alarm.minutes)}. It does nothing if the light is already on.", colour = Soft)
            val lengths = listOf(5, 10, 20, 30, 45, 60)
            Choices(lengths.map { "$it min" }, lengths.indexOf(alarm.minutes), { vm.editingAlarm(alarm.copy(minutes = lengths[it])) })
        }
        "effect" -> {
            val scenes = ui.light.scenes
            Choices(scenes.map { it.name }, scenes.indexOfFirst { it.id == alarm.effect }, { vm.editingAlarm(alarm.copy(effect = scenes[it].id)) })
        }
        "on" -> Txt("Switches on with the last light you used.", colour = Soft)
        else -> Txt("Switches the light off.", colour = Soft)
    }
    if (alarm.does == "sunrise" || alarm.does == "effect") LightBar(
        "Brightness", alarm.level / 100f, { vm.editingAlarm(alarm.copy(level = (it * 100).toInt().coerceIn(1, 100))) },
        Brush.horizontalGradient(listOf(Color(0xFF6B6250), Color(0xFFFFF1DA))),
    )
    ui.problem?.let { Txt(it, colour = Problem) }
    PressText("Save", { vm.saveAlarm(alarm.copy(on = true)) }, Modifier.fillMaxWidth(), fill = Accent)
    if (ui.light.extras?.alarms?.any { it.slot == alarm.slot } == true) SureText("Delete", { vm.deleteAlarm(alarm) })
}
