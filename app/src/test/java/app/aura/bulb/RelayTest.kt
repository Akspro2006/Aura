package app.aura.bulb

import android.app.Application
import androidx.compose.ui.platform.ViewRootForTest
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTextInput
import androidx.test.core.app.ApplicationProvider
import app.aura.bulb.aura.NotJoined
import app.aura.bulb.aura.Relay
import app.aura.bulb.tuya.BulbState
import app.aura.bulb.tuya.Extras
import app.aura.bulb.tuya.SavedBulb
import app.aura.bulb.ui.RelayPage
import app.aura.bulb.ui.canLink
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.IOException
import java.net.InetAddress
import java.net.ServerSocket
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.concurrent.thread

/** Answers like the relay, and remembers what it was asked: path, token and content. */
internal class PretendRelay : AutoCloseable {
    val asked = CopyOnWriteArrayList<Triple<String, String?, JSONObject>>()
    @Volatile var answer: (String) -> Pair<Int, String> = { 200 to "{}" }
    private val server = ServerSocket(0, 5, InetAddress.getByName("127.0.0.1"))
    val base = "http://127.0.0.1:${server.localPort}"

    init {
        thread(isDaemon = true) {
            while (!server.isClosed) try {
                server.accept().use { socket ->
                    val input = socket.getInputStream().bufferedReader()
                    val what = input.readLine().split(' ')[1]
                    val heads = generateSequence { input.readLine().ifEmpty { null } }.associate { it.substringBefore(':').lowercase() to it.substringAfter(':').trim() }
                    val body = CharArray(heads["content-length"]?.toInt() ?: 0).also { var n = 0; while (n < it.size) n += input.read(it, n, it.size - n) }
                    asked += Triple(what, heads["authorization"], JSONObject(String(body)))
                    val (code, text) = answer(what)
                    socket.getOutputStream().write("HTTP/1.1 $code X\r\nContent-Length: ${text.toByteArray().size}\r\nConnection: close\r\n\r\n$text".toByteArray())
                }
            } catch (_: IOException) { }
        }
    }

    override fun close() = server.close()
}

/** Aura against a pretend relay. The real one is tested in relay/test, together with the real bulb software. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w411dp-h1100dp-xhdpi")
class RelayTest {
    @get:Rule val rule = createComposeRule()
    private val relay = PretendRelay()
    private val base = relay.base
    private val asked = relay.asked
    private var answer by relay::answer

    @After fun stop() = relay.close()

    @Test fun speaksTheRelaysLanguage() {
        answer = { if (it == "/app/join") 200 to """{"token":"t1"}""" else if (it == "/app/bulb") 200 to """{"host":"r.dev","key":"ab"}""" else if (it == "/app/code") 200 to """{"code":"ABCD-EFGH","seconds":600}"""
            else 200 to """{"bulbs":[{"id":"A1B2C3","name":"","version":"1.2.0","online":true}],"services":[{"id":3,"service":"google","name":"Google Home","since":1}]}""" }
        assertEquals("t1", Relay(base).join("abcd"))
        val relay = Relay(base, "t1")
        assertEquals("r.dev" to "ab", relay.admit("A1B2C3"))
        assertEquals("ABCD-EFGH" to 600, relay.code())
        val status = relay.status()
        assertEquals(mapOf("A1B2C3" to true), status.bulbsOnline)
        relay.end(status.services.single())
        assertEquals(listOf("/app/join", "/app/bulb", "/app/code", "/app/status", "/app/forget"), asked.map { it.first })
        assertEquals(listOf(null, "Bearer t1", "Bearer t1", "Bearer t1", "Bearer t1"), asked.map { it.second })
        assertEquals("A1B2C3", asked[1].third.getString("id"))
        assertEquals(3, asked[4].third.getInt("service"))
    }

    @Test fun saysWhatWentWrong() {
        answer = { 403 to """{"error":"That code is wrong or no longer valid."}""" }
        assertEquals("That code is wrong or no longer valid.", assertThrows(IOException::class.java) { Relay(base).join("x") }.message)
        answer = { 401 to """{"error":"This phone isn't connected to the relay any more."}""" }
        assertThrows(NotJoined::class.java) { Relay(base, "old").status() }
        answer = { 502 to "<html>" }
        assertTrue(assertThrows(IOException::class.java) { Relay(base, "t").status() }.message!!.contains("502"))
    }

    @Test fun knowsWhichBulbsCanBeLinked() {
        for (v in listOf("1.2.0", "1.10.3", "2.0.0")) assertTrue(v, canLink(v))
        for (v in listOf("1.1.0", "0.9.9", "", "x")) assertFalse(v, canLink(v))
    }

    private val vm by lazy { MainViewModel(ApplicationProvider.getApplicationContext<Application>()) }
    private fun page(version: String, relay: RelayUi, name: String) {
        rule.mainClock.autoAdvance = false
        val ui = UiState(Screen.VOICE, SavedBulb("A1B2C3", "1.2.3.4", SavedBulb.OURS), BulbState(extras = Extras(version = version)), relay = relay)
        rule.setContent { app.aura.bulb.ui.Room(app.aura.bulb.ui.RoomLight().apply { away = androidx.compose.runtime.mutableStateOf(1f) }) { app.aura.bulb.ui.Page("Voice and other apps", {}) { RelayPage(ui, vm) } } }
        rule.mainClock.advanceTimeBy(900)
        rule.runOnIdle { savePicture((rule.onRoot().fetchSemanticsNode().root as ViewRootForTest).view, name) }
    }

    @Test fun anOldBulbIsUpdatedFirst() {
        page("1.1.0", RelayUi(), "relay-old")
        rule.onNodeWithText("First, update the bulb").assertIsDisplayed()
        rule.onNodeWithText("Connect").assertDoesNotExist()
    }

    @Test fun thePhoneJoinsWithACode() {
        answer = { if (it == "/app/join") 200 to """{"token":"t1"}""" else 200 to """{"bulbs":[],"services":[]}""" }
        var kept: String? = null
        vm.relayBase = base
        vm.relayToken = MainViewModel.Kept({ kept }, { kept = it })
        page("1.2.0", RelayUi(), "relay-join")
        rule.onNodeWithContentDescription("Code").performTextInput("abcd-efgh")
        rule.mainClock.advanceTimeBy(300)
        rule.onNodeWithText("Connect").performSemanticsAction(SemanticsActions.OnClick)
        val end = System.nanoTime() + 5_000_000_000
        while (asked.size < 2 && System.nanoTime() < end) Thread.sleep(20)
        assertEquals("ABCD-EFGH", asked[0].third.getString("code"))
        assertEquals("/app/status" to "Bearer t1", asked[1].first to asked[1].second)
        assertEquals("t1", kept)
    }

    @Test fun onlyRealAddressesAreAsked() {
        var kept: String? = null
        vm.relayToken = MainViewModel.Kept({ kept }, { kept = it })
        for (wrong in listOf("relay", "my relay.dev", "http://a.dev", "a.dev:80@evil.dev", "")) {
            vm.joinRelay(wrong, "ABCD-EFGH")
            val end = System.nanoTime() + 3_000_000_000
            while ((vm.ui.value.relay.busy || vm.ui.value.relay.error == null) && System.nanoTime() < end) Thread.sleep(10)
            assertTrue(wrong, vm.ui.value.relay.error!!.startsWith("That isn't the address"))
        }
        assertEquals(null, kept)
    }

    @Test fun aLinkedBulbShowsCodesAndServices() {
        val google = app.aura.bulb.aura.Linked(3, "google", "Google Home")
        vm.relayBase = "https://aura-relay.example.workers.dev"
        page("1.2.0", RelayUi(true, known = true, online = true, services = listOf(google), code = "ABCD-EFGH", codeUntil = System.nanoTime() + 590_000_000_000), "relay-ready")
        rule.onNodeWithText("ABCD-EFGH").assertIsDisplayed()
        rule.onNodeWithText("Google Home is linked").assertIsDisplayed()
        rule.onNodeWithText("Open SmartThings").assertDoesNotExist()
        rule.onNodeWithText("Get SmartThings").assertExists()
    }

    @Test fun anUpdateIsOfferedOnTheHomeScreen() {
        rule.mainClock.autoAdvance = false
        vm.demo()
        val ui = vm.ui.value.copy(offer = "1.4.0")
        rule.setContent { app.aura.bulb.ui.Room(app.aura.bulb.ui.RoomLight()) { app.aura.bulb.ui.Home(ui, vm) } }
        rule.mainClock.advanceTimeBy(900)
        rule.onNodeWithText("Update now").assertIsDisplayed()
        rule.runOnIdle { savePicture((rule.onRoot().fetchSemanticsNode().root as ViewRootForTest).view, "home-update") }
    }

    @Test fun aNewBulbIsConnected() {
        page("1.2.0", RelayUi(true, online = false), "relay-bulb")
        rule.onNodeWithText("Connect the bulb").assertIsDisplayed()
    }
}
