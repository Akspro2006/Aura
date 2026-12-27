package app.aura.bulb.ui

import android.content.Intent
import android.provider.Settings
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import app.aura.bulb.MainViewModel
import app.aura.bulb.NOTHING
import app.aura.bulb.Screen
import app.aura.bulb.Step
import app.aura.bulb.UiState
import app.aura.bulb.aura.BulbSetup

/** Gives a bulb that runs Aura's own software its Wi-Fi details. */
@Composable
fun NewBulb(ui: UiState, vm: MainViewModel) = Page("Set up a new bulb", { vm.open(Screen.FIND) }) {
    val now = ui.newBulb
    when (now.step) {
        Step.START -> {
            Txt("For a bulb that already runs Aura's own software. A new one opens its own Wi-Fi network by itself. For any other, switch it off and on at the wall five times, about a second apart.", colour = Soft)
            if (!BulbSetup.joinsByItself) Card {
                val context = LocalContext.current
                Txt("First join the network that starts with \"${BulbSetup.NETWORK_PREFIX.trim()}\" in your Wi-Fi settings. Its password is ${BulbSetup.NETWORK_PASSWORD}.")
                PressText("Open Wi-Fi settings", { context.startActivity(Intent(Settings.ACTION_WIFI_SETTINGS)) })
            }
            now.error?.let { Txt(it, colour = Problem) }
            PressText(if (now.error == null) "Connect to the bulb" else "Try again", vm::setUpNewBulb, Modifier.fillMaxWidth(), fill = Accent)
        }
        Step.JOINING -> Searching("Looking for the bulb's own network")
        Step.SCANNING -> Searching("The bulb is looking for Wi-Fi")
        Step.TRYING -> Searching("The bulb is joining your Wi-Fi")
        Step.FINDING -> Searching("Waiting for the bulb on your Wi-Fi")
        Step.CHOOSE -> {
            var picked by rememberSaveable { mutableStateOf<String?>(null) }
            var password by remember { mutableStateOf("") }
            Txt("Which Wi-Fi should the bulb use? It only sees 2.4 GHz networks. The password goes straight to the bulb and isn't kept in this app.", colour = Soft)
            now.error?.let { Txt(it, colour = Problem) }
            if (now.networks.isEmpty()) Txt("The bulb didn't find any networks.")
            for (network in now.networks) Press({ picked = network.ssid }, Modifier.fillMaxWidth(), fill = if (picked == network.ssid) Raised else Surface, corner = 18) {
                Column(Modifier.fillMaxWidth().padding(horizontal = 18.dp, vertical = 12.dp)) {
                    Txt(network.ssid, weight = FontWeight.Medium, size = 16)
                    Txt((if (network.rssi > -60) "Strong" else if (network.rssi > -75) "Fair" else "Weak") + if (network.open) ", no password" else "", size = 14, colour = Soft)
                }
            }
            now.networks.firstOrNull { it.ssid == picked }?.let { network ->
                if (!network.open) Field("Password for ${network.ssid}", password, { password = it }, secret = true)
                PressText(
                    "Use this Wi-Fi", { vm.joinWifi(network.ssid, if (network.open) "" else password) },
                    Modifier.fillMaxWidth(), enabled = network.open || password.length >= 8, fill = Accent,
                )
            }
        }
    }
}

/** Finds out which wire in the bulb lights which colour, because that differs between models. */
@Composable
fun ColourCheck(ui: UiState, vm: MainViewModel) = Page("Check the colours", { vm.open(Screen.HOME) }) {
    val now = ui.wires
    val wire = now.wire
    when {
        now.error != null -> {
            Txt(now.error, colour = Problem)
            PressText("Try again", vm::checkWires, Modifier.fillMaxWidth(), fill = Accent)
        }
        wire == null -> Searching("Getting the bulb ready")
        else -> {
            Txt("Bulbs are wired differently inside, so Aura lights one part at a time. Look at the bulb: which colour is it now?", colour = Soft)
            Txt("Part ${wire + 1} of ${BulbSetup.WIRES}", weight = FontWeight.Medium)
            for ((id, name) in listOf("red" to "Red", "green" to "Green", "blue" to "Blue", "white" to "White", "warm" to "Warm white")) {
                if (id !in now.known) PressText(name, { vm.wireIs(id) }, Modifier.fillMaxWidth(), fill = Surface)
            }
            PressText("It's dark", { vm.wireIs(NOTHING) }, Modifier.fillMaxWidth(), fill = Surface)
        }
    }
    PressText("Skip this", { vm.open(Screen.HOME) }, Modifier.fillMaxWidth(), fill = Room)
}
