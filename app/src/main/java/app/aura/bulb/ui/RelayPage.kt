package app.aura.bulb.ui

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import app.aura.bulb.MainViewModel
import app.aura.bulb.UiState
import kotlinx.coroutines.delay

/** The first bulb software that can keep a line to the relay. */
internal fun canLink(version: String) = version.split('.').mapNotNull { it.toIntOrNull() }.let { v -> v.size > 1 && (v[0] > 1 || v[0] == 1 && v[1] >= 2) }

/** Links an Aura bulb to Google Home and SmartThings, one step at a time: only the next step is shown. */
@Composable
internal fun RelayPage(ui: UiState, vm: MainViewModel) {
    val relay = ui.relay
    Txt("Your bulb keeps an encrypted line to your own private relay, and Google Home and SmartThings talk to that. Aura itself keeps working on your Wi-Fi without it.", colour = Soft)
    relay.error?.let { Txt(it, colour = Problem) }
    val version = ui.light.extras?.version
    when {
        version == null -> Txt("The bulb isn't connected right now.", colour = Soft)
        !canLink(version) -> Card {
            Txt("First, update the bulb", weight = FontWeight.Medium, size = 18)
            Txt("It has software $version, which can't be linked yet.", colour = Soft)
            PressText("Open bulb settings", vm::openSettings, fill = Accent)
        }
        !relay.joined -> Card {
            var address by remember { mutableStateOf(vm.relayHost) }
            var code by remember { mutableStateOf("") }
            Txt("1. Connect this phone", weight = FontWeight.Medium, size = 18)
            Txt("Type the address and setup code of your relay. The project's page explains how to make one. On a second phone, use a code from the first one instead.", colour = Soft)
            Field("Relay address", address, { address = it }, hint = "aura-relay.example.workers.dev")
            Field("Code", code, { code = it.uppercase() }, hint = "ABCD-EFGH")
            PressText(if (relay.busy) "Connecting" else "Connect", { vm.joinRelay(address, code) }, Modifier.fillMaxWidth(), enabled = !relay.busy && address.isNotBlank() && code.length >= 8, fill = Accent)
        }
        relay.online == null && relay.error == null -> Searching("Asking your relay")
        relay.online != true -> Card {
            Txt(if (relay.known) "The relay can't hear the bulb" else "2. Connect the bulb", weight = FontWeight.Medium, size = 18)
            Txt(if (relay.known) "If it was just switched on, give it a minute. Otherwise connect it again." else "Aura gives it the address of your relay and a key of its own, over your Wi-Fi.", colour = Soft)
            PressText(if (relay.busy) "Connecting the bulb" else if (relay.known) "Connect it again" else "Connect the bulb", vm::linkBulb, Modifier.fillMaxWidth(), enabled = !relay.busy, fill = Accent)
        }
        else -> Ready(ui, vm, vm.relayHost)
    }
}

@Composable
private fun Ready(ui: UiState, vm: MainViewModel, address: String) {
    val relay = ui.relay
    Card {
        Txt("Your bulb is online", weight = FontWeight.Medium, size = 18)
        Txt("When Google Home, SmartThings or https://$address asks for a code, get one here. Each code works once.", colour = Soft)
        var left by remember(relay.codeUntil) { mutableLongStateOf(1) }
        LaunchedEffect(relay.codeUntil) { while (left > 0) { left = (relay.codeUntil - System.nanoTime()) / 1_000_000_000; delay(1_000) } }
        if (relay.code != null && left > 0) {
            Txt(relay.code, Modifier.fillMaxWidth(), size = 34, weight = FontWeight.SemiBold, align = TextAlign.Center)
            Txt("Valid for ${(left + 59) / 60} more minutes", Modifier.fillMaxWidth(), size = 14, colour = Soft, align = TextAlign.Center)
        }
        PressText(if (relay.code == null) "Get a code" else "Get a new code", vm::relayCode, Modifier.fillMaxWidth(), enabled = !relay.busy, fill = Accent)
    }
    fun linked(service: String) = relay.services.filter { it.service == service }
    val google = linked("google")
    val things = linked("smartthings")
    if (google.isEmpty()) AppStep("Google Home", "Tap Add, then Device, then Works with Google Home. Search for the name you gave your integration, and enter a code from above.", "com.google.android.apps.chromecast.app", "Google Home")
    if (things.isEmpty()) AppStep("SmartThings", "With developer mode on, tap Add device, then My Testing Devices. Pick your integration and enter a code from above.", "com.samsung.android.oneconnect", "SmartThings")
    for (service in google + things) Card {
        Txt("${service.name} is linked", weight = FontWeight.Medium, size = 18)
        PressText("Disconnect ${service.name}", { vm.endService(service) }, enabled = !relay.busy)
    }
    PressText("Take this bulb off the relay", vm::unlinkBulb, Modifier.fillMaxWidth(), enabled = !relay.busy, fill = Surface)
}
