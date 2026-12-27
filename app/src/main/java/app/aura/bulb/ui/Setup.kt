package app.aura.bulb.ui

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import app.aura.bulb.MainViewModel
import app.aura.bulb.Screen
import app.aura.bulb.UiState
import app.aura.bulb.tuya.FoundBulb
import app.aura.bulb.tuya.Region
import app.aura.bulb.tuya.SavedBulb

internal val Accent = Color(0xFFFFC98A)
internal val Problem = Color(0xFFFF9A8F)

@Composable
internal fun Page(title: String, onBack: (() -> Unit)?, content: @Composable ColumnScope.() -> Unit) {
    Box(Modifier.fillMaxSize().systemBarsPadding().imePadding(), Alignment.TopCenter) {
        Wall(Modifier.widthIn(max = 520.dp).fillMaxSize().verticalScroll(rememberScrollState())) {
            Column(Modifier.padding(20.dp), Arrangement.spacedBy(16.dp)) {
                if (onBack != null) PressText("Back", onBack, fill = Surface)
                Title(title)
                content()
            }
        }
    }
}

@Composable
internal fun Card(content: @Composable ColumnScope.() -> Unit) =
    Wall(Modifier.fillMaxWidth().lit(Surface, 20)) { Column(Modifier.padding(18.dp), Arrangement.spacedBy(8.dp), content = content) }

@Composable
fun FindBulb(ui: UiState, vm: MainViewModel) = Page("Find your bulb", if (ui.bulb != null || ui.demo) ({ vm.open(Screen.HOME) }) else null) {
    Txt("Switch the bulb on at the wall and keep this phone on the same Wi-Fi. It announces itself every few seconds.", colour = Soft)
    if (ui.found.isEmpty()) Searching("Listening for your bulb")
    for (bulb in ui.found) Card {
        Txt(if (bulb.ours) "Aura bulb ${bulb.id}" else "Smart bulb", size = 18, weight = FontWeight.Medium)
        Txt(if (bulb.ours) "${bulb.ip}, runs Aura's own software" else "${bulb.ip}, Tuya protocol ${bulb.version}", colour = Soft, size = 14)
        if (bulb.supported) PressText("Use this bulb", { vm.choose(bulb) }, fill = Accent)
        else Txt("Aura can't control this protocol version yet.", colour = Soft, size = 14)
    }

    PressText("Set up a new Aura bulb", { vm.open(Screen.NEW_BULB) }, Modifier.fillMaxWidth(), fill = Surface)

    var manual by rememberSaveable { mutableStateOf(false) }
    PressText(if (manual) "Hide manual setup" else "Enter details myself", { manual = !manual }, Modifier.fillMaxWidth(), fill = Surface)
    AnimatedVisibility(manual) {
        var ip by rememberSaveable { mutableStateOf("") }
        var id by rememberSaveable { mutableStateOf("") }
        var version by rememberSaveable { mutableIntStateOf(0) }
        Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
            val versions = listOf(SavedBulb.OURS, "3.1", "3.3")
            val ours = versions[version] == SavedBulb.OURS
            Segments(listOf("Aura", "Tuya 3.1", "Tuya 3.3"), version, { version = it })
            Field("Bulb address", ip, { ip = it }, hint = "192.168.1.20")
            if (!ours) Field("Device ID", id, { id = it })
            PressText(
                "Connect", { vm.choose(FoundBulb(if (ours) "" else id.trim(), ip.trim(), versions[version])) },
                Modifier.fillMaxWidth(), enabled = ip.isNotBlank() && (ours || id.isNotBlank()), fill = Accent,
            )
            ui.findError?.let { Txt(it, colour = Problem) }
        }
    }
    if (ui.bulb == null && !ui.demo) PressText("Try the demo", vm::demo, Modifier.fillMaxWidth(), fill = Surface)
}

@Composable
internal fun Searching(text: String) {
    val wave by rememberInfiniteTransition(label = "search")
        .animateFloat(0f, 1f, infiniteRepeatable(tween(2800, easing = LinearEasing)), label = "wave")
    Box(Modifier.fillMaxWidth().height(200.dp), Alignment.Center) {
        Canvas(Modifier.fillMaxSize()) {
            for (i in 0..2) {
                val t = (wave + i / 3f) % 1f
                drawCircle(Accent.copy(alpha = (1f - t) * 0.5f), 16.dp.toPx() + t * 84.dp.toPx(), style = Stroke(2.dp.toPx()))
            }
            drawCircle(Accent, 9.dp.toPx())
        }
    }
    Txt(text, Modifier.fillMaxWidth(), align = TextAlign.Center)
}

@Composable
fun AddKey(ui: UiState, vm: MainViewModel) = Page("Add the bulb's key", { vm.open(Screen.HOME) }) {
    Txt("The bulb only obeys commands sealed with its own 16-character local key. You need to do this once.", colour = Soft)
    var way by rememberSaveable { mutableIntStateOf(0) }
    Segments(listOf("Get it from Tuya", "I have the key"), way, { way = it })
    if (way == 0) {
        val context = LocalContext.current
        var region by rememberSaveable { mutableIntStateOf(0) }
        var id by remember { mutableStateOf("") }
        var secret by remember { mutableStateOf("") }
        Card {
            Txt("1. Add the bulb to the Smart Life app.")
            Txt("2. On Tuya's developer site, create a cloud project in the region you choose below. Under Devices, link your Smart Life account to it.")
            Txt("3. Copy the project's Access ID and Access Secret here.")
            PressText("Open Tuya's developer site", { context.openLink("https://platform.tuya.com") })
        }
        Segments(Region.entries.map { it.label }, region, { region = it })
        Field("Access ID", id, { id = it })
        Field("Access Secret", secret, { secret = it }, secret = true)
        Txt("These are used once to look up the key and are not saved.", size = 14, colour = Soft)
        PressText(
            if (ui.keyBusy) "Getting the key" else "Get key", { vm.fetchKey(Region.entries[region], id, secret) },
            Modifier.fillMaxWidth(), enabled = !ui.keyBusy && id.isNotBlank() && secret.isNotBlank(), fill = Accent,
        )
    } else {
        var key by remember { mutableStateOf("") }
        Field("Local key", key, { key = it }, hint = "16 characters")
        PressText("Save key", { vm.useKey(key) }, Modifier.fillMaxWidth(), enabled = key.isNotBlank(), fill = Accent)
    }
    ui.keyError?.let { Txt(it, colour = Problem) }
    PressText("View only for now", { vm.open(Screen.HOME) }, Modifier.fillMaxWidth(), fill = Surface)
}

@Composable
fun Voice(ui: UiState, vm: MainViewModel) = Page("Voice and other apps", { vm.open(Screen.HOME) }) {
    if (ui.bulb?.ours == true) return@Page RelayPage(ui, vm)
    Txt("Google Home and SmartThings reach this bulb through Smart Life, the current app for Tuya bulbs like yours. Link it once and it works alongside Aura.", colour = Soft)
    AppStep("1. Smart Life", "Reset the bulb until it blinks fast, then add it in Smart Life. Pairing gives the bulb a new key, so do this before adding the key to Aura.", "com.tuya.smartlife", "Smart Life")
    AppStep("2. Google Home", "Add a device, choose the option for services that work with Google Home, then search for Smart Life and sign in.", "com.google.android.apps.chromecast.app", "Google Home")
    AppStep("3. SmartThings", "Add a device, search the partner brands for Smart Life and sign in. Some Tuya bulbs don't offer SmartThings: Smart Life lists what yours supports on the bulb's settings page.", "com.samsung.android.oneconnect", "SmartThings")
    PressText("Add the new key", { vm.open(Screen.KEY) }, Modifier.fillMaxWidth(), fill = Accent)
}

@Composable
internal fun AppStep(title: String, text: String, app: String, name: String) {
    val context = LocalContext.current
    val launch = remember(app) { context.packageManager.getLaunchIntentForPackage(app) }
    Card {
        Txt(title, size = 18, weight = FontWeight.Medium)
        Txt(text, colour = Soft)
        Row {
            PressText(if (launch != null) "Open $name" else "Get $name", {
                if (launch != null) context.startActivity(launch) else context.openLink("https://play.google.com/store/apps/details?id=$app")
            })
        }
    }
}

internal fun Context.openLink(url: String) = try {
    startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
} catch (_: ActivityNotFoundException) {
    // No browser or store on this device, so there is nothing to open.
}
