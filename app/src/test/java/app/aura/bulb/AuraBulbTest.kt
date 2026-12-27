package app.aura.bulb

import android.app.Application
import androidx.compose.ui.platform.ViewRootForTest
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.test.core.app.ApplicationProvider
import app.aura.bulb.aura.AuraLink
import app.aura.bulb.aura.AuraWire
import app.aura.bulb.aura.BulbSetup
import app.aura.bulb.aura.Locked
import app.aura.bulb.aura.mergeAura
import app.aura.bulb.tuya.Alarm
import app.aura.bulb.tuya.BulbState
import app.aura.bulb.tuya.Change
import app.aura.bulb.tuya.Discovery
import app.aura.bulb.tuya.FoundBulb
import app.aura.bulb.tuya.Hsv
import app.aura.bulb.tuya.Link
import app.aura.bulb.tuya.Mode
import app.aura.bulb.tuya.SavedBulb
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File
import java.net.ServerSocket
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.concurrent.thread

/**
 * Aura against the bulb's real logic, running as a program on this PC. Build it with bulb/host/build.ps1 and point
 * AURA_SIM at sim.exe; without that these tests are skipped.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w411dp-h1300dp-xhdpi")
class AuraBulbTest {
    @get:Rule val rule = createComposeRule()
    private val port = ServerSocket(0).use { it.localPort }
    private val flash = File.createTempFile("bulb", ".flash").apply { delete() }
    private val log = CopyOnWriteArrayList<String>()
    private var sim: Process? = null
    @Volatile private var state = BulbState()
    private val links = CopyOnWriteArrayList<Link>()

    @Before fun needsTheSimulator() = assumeTrue("AURA_SIM is not set", System.getenv("AURA_SIM") != null)
    @After fun stop() { power(false); flash.delete() }

    private fun power(on: Boolean, vararg extra: String) {
        sim?.destroyForcibly()?.waitFor()
        sim = null
        if (!on) return
        log.clear()
        val process = ProcessBuilder(System.getenv("AURA_SIM"), "--port", "$port", "--flash", flash.path, *extra).redirectErrorStream(true).start()
        sim = process
        thread(isDaemon = true) { process.inputStream.bufferedReader().forEachLine { log += it } }
        waitFor { log.any { "ready" in it } }
    }

    private fun waitFor(ms: Long = 6_000, check: () -> Boolean) {
        val end = System.nanoTime() + ms * 1_000_000
        while (!check()) { assertTrue("Timed out. Bulb said:\n${log.takeLast(12).joinToString("\n")}", System.nanoTime() < end); Thread.sleep(15) }
    }

    private fun setup() = BulbSetup(AuraWire("127.0.0.1", port, timeout = 40_000))

    private fun withLink(body: suspend (AuraLink) -> Unit) = runBlocking {
        val link = AuraLink(SavedBulb("0051A1", "127.0.0.1", SavedBulb.OURS), port, { lines -> lines.forEach { state = state.mergeAura(it) } }, { links += it })
        val job = launch(Dispatchers.IO) { link.run() }
        try { withTimeout(12_000) { body(link) } } finally { job.cancel() }
        withTimeout(2_000) { job.join() }
    }

    private suspend fun until(check: () -> Boolean) { while (!check()) delay(10) }

    @Test fun controlsEveryKindOfLight() {
        power(true, "--home")
        withLink { link ->
            until { links.lastOrNull() == Link.ONLINE && state.scenes.size == 23 }
            link.send(Change.Colour(Hsv(240f, 1f, 1f)), turnOn = false)
            until { state.mode == Mode.COLOUR && state.colour == Hsv(240f, 1f, 1f) }
            until { log.any { "red=0 green=0 blue=1023 white=0" in it } }
            link.send(Change.White(1f, null), turnOn = false)
            until { log.any { "red=0 green=0 blue=0 white=1023" in it } }
            link.send(Change.Power(false), turnOn = false)
            until { !state.on && log.last { "leds" in it }.contains("white=0") }
            link.send(Change.PlayScene("ocean", 0.6f), turnOn = true)
            until { state.on && state.mode == Mode.SCENE && state.sceneId == "ocean" && state.brightness == 0.6f }
        }
    }

    @Test fun aMovingSliderSendsFewCommandsAndEndsRight() {
        power(true, "--home")
        var seconds = 0.0
        withLink { link ->
            until { links.lastOrNull() == Link.ONLINE }
            val start = System.nanoTime()
            for (i in 1..99) { link.send(Change.White(i / 100f, null), false); delay(4) }
            until { state.brightness == 0.99f }
            seconds = (System.nanoTime() - start) / 1e9
        }
        val sent = log.count { "level" in it }
        assertTrue("sent $sent in $seconds s", sent < 60 && sent <= seconds / 0.06 + 2) // At most one per 60 ms.
    }

    @Test fun comesBackAfterAPowerCut() {
        power(true, "--home")
        withLink { link ->
            until { links.lastOrNull() == Link.ONLINE }
            link.send(Change.Colour(Hsv(120f, 0.5f, 0.4f)), false)
            until { state.colour.h == 120f }
            delay(3_400) // The bulb saves once the light has settled.
            power(true)
            until { Link.OFFLINE in links }
            state = BulbState()
            until { links.last() == Link.ONLINE && state.colour == Hsv(120f, 0.5f, 0.4f) }
        }
    }

    @Test fun tileAndManualSetup() = runBlocking {
        power(true, "--home")
        val bulb = SavedBulb("0051A1", "127.0.0.1", SavedBulb.OURS)
        assertEquals("0051A1", AuraLink.identify("127.0.0.1", port))
        assertTrue(AuraLink.isOn(bulb, port))
        assertFalse(AuraLink.toggle(bulb, port))
        assertFalse(AuraLink.isOn(bulb, port))
    }

    @Test fun widgetLooks() = runBlocking {
        power(true, "--home")
        val bulb = SavedBulb("0051A1", "127.0.0.1", SavedBulb.OURS)
        AuraLink.toggle(bulb, port)
        assertTrue(AuraLink.set(bulb, Change.White(1f, null), port))
        waitFor { log.any { "white=1023" in it } }
    }

    /** The app's own logic, connected to the bulb's own logic. */
    /** [phone] tells phones apart: each has its own secret. */
    private fun withApp(phone: String = "11", body: (MainViewModel) -> Unit) {
        val vm = MainViewModel(ApplicationProvider.getApplicationContext<Application>())
        vm.ownerSecret = { phone.repeat(32) }
        vm.bulbPort = port
        vm.announcements = { flowOf(FoundBulb("0051A1", "127.0.0.1", SavedBulb.OURS)) }
        vm.start()
        vm.choose(FoundBulb("0051A1", "127.0.0.1", SavedBulb.OURS))
        try { vm.until { it.link == Link.ONLINE && it.light.extras != null } ; body(vm) } finally { vm.stop() }
    }

    private fun MainViewModel.until(check: (UiState) -> Boolean) = waitFor(9_000) { org.robolectric.shadows.ShadowLooper.idleMainLooper(10, java.util.concurrent.TimeUnit.MILLISECONDS); check(ui.value) }

    @Test fun ownEffectsSchedulesAndSettingsLiveInTheBulb() {
        power(true, "--home")
        withApp { vm ->
            vm.makeEffect()
            vm.editEffect { it.copy(name = "Caf\u00e9", motion = "breathe", shades = listOf(Hsv(0f, 1f, 1f))) }
            vm.until { log.any { "\"slot\":0" in it } && log.last { "leds" in it }.contains("green=0 blue=0 white=0") }
            assertEquals(null, vm.ui.value.light.sceneId) // Only a preview so far.
            vm.saveEffect()
            vm.until { it.light.sceneId == "own1" && it.light.scenes.any { s -> s.name == "Caf\u00e9" && s.motion == "breathe" } }
            vm.editAlarm()
            vm.saveAlarm(Alarm(0, hour = 6, minute = 45, days = 31))
            vm.until { it.light.extras!!.alarms == listOf(Alarm(0, hour = 6, minute = 45, days = 31)) }
            vm.options { it.copy(name = "Hall", wake = "same", fade = 10) }
            vm.sleep(30, true)
            vm.until { it.light.extras!!.run { name == "Hall" && rest?.kind == "off" && rest.minutesLeft in 29..30 } }
            vm.power(false)
            vm.until { !it.light.on && it.light.extras!!.rest == null }
            vm.power(true)
            Thread.sleep(3_400) // The bulb saves once things have settled.
        }
        power(true)
        withApp { vm ->
            val light = vm.ui.value.light
            assertEquals(listOf("Hall", "same", 10), light.extras!!.run { listOf(name, wake, fade) })
            assertEquals(31, light.extras!!.alarms.single().days)
            assertEquals("own1", light.sceneId)
            vm.makeEffect(light.scenes.last())
            vm.deleteEffect()
            vm.until { it.light.sceneId == "fireside" && it.light.scenes.size == 23 }
        }
    }

    /** Seen on a real phone: a bulb with other software kept the last bulb's timer, schedule and effects. */
    @Test fun anotherBulbStartsWithACleanSlate() {
        power(true, "--home")
        withApp { vm ->
            assertEquals(23, vm.ui.value.light.scenes.size)
            vm.choose(FoundBulb("0051A1", "127.0.0.1", SavedBulb.OURS)) // The same one again keeps what is known.
            assertTrue(vm.ui.value.light.extras != null)
            vm.choose(FoundBulb("another", "127.0.0.1", "3.1"))
            assertEquals(BulbState(), vm.ui.value.light)
        }
    }

    @Test fun musicMovesTheLightAndThenItReturns() {
        power(true, "--home")
        withApp { vm ->
            vm.white(1f, 0f)
            vm.until { log.any { "white=1023" in it } }
            vm.microphone = {
                flow { var at = 0; while (true) { emit(ShortArray(1024) { i -> beat(at + i) }); at += 1024; delay(23) } }
            }
            vm.startMusic()
            vm.until { it.music.on && log.last { l -> "leds" in l }.contains("white=0") && vm.music.value != null }
            vm.open(Screen.HOME)
            vm.until { !it.music.on && log.last { l -> "leds" in l }.contains("white=1023") }
        }
    }

    @Test fun updatesTheBulbWithTheSoftwareInTheApp() {
        power(true, "--home")
        withApp { vm ->
            vm.updateBulb()
            vm.until { it.update.done || it.update.error != null }
            assertEquals(null, vm.ui.value.update.error)
            waitFor { log.any { "md5" in it && "matches" in it } }
        }
    }

    /** The bulb in this house never noticed the wall switch, so the owner's phone must not need it. */
    @Test fun theOwnerUpdatesWithoutTheWallSwitchAndNobodyElse() {
        fun update(phone: String): String? {
            var problem: String? = null
            withApp(phone) { vm -> vm.acceptUpdate(); vm.until { it.update.done || it.update.error != null }; problem = vm.ui.value.update.error }
            return problem
        }
        power(true, "--home")
        power(true, "--reset", "restart")
        withApp { waitFor { log.any { "owner" in it } } } // Just opening Aura is enough.
        assertEquals(null, update("11"))
        power(true, "--reset", "restart")
        assertEquals(null, update("11"))
        power(true, "--reset", "restart")
        assertTrue(update("22")!!.startsWith("This phone isn't an owner"))
        power(true)
        assertEquals("The wall switch lets a second phone in", null, update("22"))
        for (phone in listOf("22", "11")) { power(true, "--reset", "restart"); assertEquals(phone, null, update(phone)) }
    }

    @Test fun settingsAreLockedUnlessItWasJustSwitchedOn() {
        power(true, "--home")
        power(true, "--reset", "restart")
        setup().use { bulb -> assertThrows(Locked::class.java) { bulb.light(1) } }
    }

    @Test fun linksTheBulbToTheRelayOnlyWhileItIsUnlocked() = PretendRelay().use { relay ->
        relay.answer = { if (it == "/app/bulb") 200 to """{"host":"127.0.0.1:9","key":"${"5a".repeat(32)}"}""" else 200 to """{"bulbs":[{"id":"0051A1","online":true}],"services":[]}""" }
        fun linkedTo() = AuraWire("127.0.0.1", port).use { it.hello.getString("link") }
        fun attempt(phone: String, check: (RelayUi) -> Boolean) = withApp(phone) { vm ->
            vm.relayBase = relay.base
            vm.relayToken = MainViewModel.Kept({ "t1" }, { })
            vm.linkBulb()
            vm.until { check(it.relay) && !it.relay.busy }
        }
        power(true, "--home")
        power(true, "--reset", "restart")
        withApp("22") { waitFor { log.any { "owner" in it } } } // Another phone came first.
        attempt("11") { it.error?.startsWith("This phone isn't an owner") == true }
        assertTrue("The old key must stay when the bulb is locked", relay.asked.none { it.first == "/app/bulb" })
        assertEquals("", linkedTo())
        power(true)
        attempt("11") { it.online == true && it.error == null }
        assertEquals("0051A1", relay.asked.first { it.first == "/app/bulb" }.third.getString("id"))
        assertEquals("127.0.0.1:9", linkedTo())
        power(true)
        assertEquals("It remembers after a power cut", "127.0.0.1:9", linkedTo())
    }

    @Test fun onlyListsBulbsThatAreOnWifi() {
        fun packet(setup: Boolean) = """{"aura":1,"id":"0051A1","version":"1.0.0","setup":$setup}""".toByteArray()
        assertEquals(FoundBulb("0051A1", "192.168.1.9", SavedBulb.OURS), Discovery.parseOurs(packet(false), "192.168.1.9"))
        assertEquals(null, Discovery.parseOurs(packet(true), "192.168.1.9"))
        assertEquals(null, Discovery.parseOurs("hello".toByteArray(), "192.168.1.9"))
    }

    /** The whole first-time journey through the real screens. */
    @Test fun newBulbFromSetupToColourCheck() {
        power(true)
        val vm = MainViewModel(ApplicationProvider.getApplicationContext<Application>())
        vm.reachNewBulb = { setup() }
        vm.ownerSecret = { "11".repeat(32) }
        rule.mainClock.autoAdvance = false
        rule.setContent { App(vm) }
        fun tick() { org.robolectric.shadows.ShadowLooper.idleMainLooper(); rule.mainClock.advanceTimeBy(900) }
        fun until(check: (UiState) -> Boolean) = waitFor(9_000) { tick(); check(vm.ui.value) }
        fun press(text: String) { tick(); rule.onNodeWithText(text).performClick(); tick() }

        press("Set up a new Aura bulb")
        shot("new-bulb")
        press("Connect to the bulb")
        until { it.newBulb.step == Step.CHOOSE }
        press("Home WiFi")
        rule.onNodeWithContentDescription("Password for Home WiFi").performTextInput("password1")
        tick()
        shot("new-bulb-wifi")
        press("Use this Wi-Fi")
        until { it.newBulb.step == Step.FINDING }
        waitFor { log.any { "wifi" in it } }
        assertEquals("0051A1", vm.ui.value.let { AuraWire("127.0.0.1", port).use { w -> w.hello.getString("id") } })
        shot("new-bulb-finding")
        assertTrue("The first phone owns it from the start", log.any { "owner" in it })
    }

    /** Red and green swapped inside the bulb: after the check, red has to be red. */
    @Test fun colourCheckLearnsTheWiring() {
        power(true, "--home")
        setup().use { bulb ->
            for (wire in 0 until BulbSetup.WIRES) bulb.light(wire)
            waitFor { log.any { "white=0 other=255" in it || "blue=255" in it } }
            bulb.saveWires(mapOf("red" to 2, "green" to 0, "blue" to 4, "white" to 1))
        }
        withLink { link ->
            until { links.lastOrNull() == Link.ONLINE }
            link.send(Change.Colour(Hsv(0f, 1f, 1f)), false)
            until { log.any { "red=0 green=1023 blue=0" in it } } // The log names wires by their usual colour.
        }
    }

    private fun shot(name: String) = rule.runOnIdle {
        val view = (rule.onRoot().fetchSemanticsNode().root as ViewRootForTest).view
        savePicture(view, name)
    }
}
