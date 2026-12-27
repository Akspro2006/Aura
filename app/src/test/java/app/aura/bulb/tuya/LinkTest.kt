package app.aura.bulb.tuya

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.DataInputStream
import java.net.ServerSocket
import java.net.Socket
import java.util.Collections
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger
import javax.crypto.Cipher
import javax.crypto.spec.SecretKeySpec
import kotlin.concurrent.thread

/** Behaves like the real bulb: answers queries, and silently ignores commands it cannot decrypt. */
private class FakeBulb(val version: String, val key: String) : AutoCloseable {
    private val server = ServerSocket(0)
    val port = server.localPort
    val dps: MutableMap<String, Any> = Collections.synchronizedMap(linkedMapOf<String, Any>("1" to true, "2" to "white", "3" to 255))
    val commands = AtomicInteger()
    private val clients = CopyOnWriteArrayList<Socket>()

    init {
        thread(isDaemon = true) {
            while (!server.isClosed) {
                val client = try { server.accept() } catch (_: Exception) { break }
                clients += client
                thread(isDaemon = true) { try { serve(client) } catch (_: Exception) { client.close() } }
            }
        }
    }

    fun dropConnections() = clients.forEach { it.close() }
    override fun close() { server.close(); dropConnections() }

    private fun state() = JSONObject().put("devId", "x").put("dps", JSONObject(dps)).toString().toByteArray()

    private fun serve(client: Socket) {
        val input = DataInputStream(client.getInputStream())
        val codec = TuyaCodec(version, key)
        while (true) {
            val frame = Frames.read(input)
            fun reply(cmd: Int, body: ByteArray) = client.getOutputStream().write(Frames.encode(frame.seq, cmd, body))
            when (frame.cmd) {
                Cmd.HEARTBEAT -> reply(Cmd.HEARTBEAT, ByteArray(4))
                Cmd.QUERY -> reply(Cmd.QUERY, ByteArray(4) + if (version == "3.1") state() else aes(state()))
                Cmd.CONTROL -> {
                    val sent = try { codec.decode(frame.payload) } catch (_: UnreadableReply) { null } ?: continue
                    commands.incrementAndGet()
                    val change = JSONObject(sent).getJSONObject("dps")
                    change.keys().forEach { dps[it] = change.get(it) }
                    reply(Cmd.CONTROL, ByteArray(4))
                    reply(Cmd.STATUS, codec.control("x", dps.toMap(), 1))
                }
            }
        }
    }

    private fun aes(data: ByteArray) = Cipher.getInstance("AES/ECB/PKCS5Padding")
        .apply { init(Cipher.ENCRYPT_MODE, SecretKeySpec(key.toByteArray(), "AES")) }.doFinal(data)
}

class LinkTest {
    private val key = "0123456789abcdef"
    private val wrong = "fedcba9876543210"
    private var fake: FakeBulb? = null
    private val links = CopyOnWriteArrayList<Link>()
    @Volatile private var state = BulbState()

    @After fun closeFake() { fake?.close() }

    private fun withLink(version: String, localKey: String?, body: suspend (BulbLink, FakeBulb) -> Unit) = runBlocking {
        val bulb = FakeBulb(version, key).also { fake = it }
        val link = BulbLink(SavedBulb("x", "127.0.0.1", version, localKey = localKey), bulb.port, { state = state.merge(it) }, { links += it })
        val job = launch(Dispatchers.IO) { link.run() }
        try { withTimeout(8_000) { body(link, bulb) } } finally { job.cancel() }
        withTimeout(2_000) { job.join() }
    }

    private suspend fun until(check: () -> Boolean) { while (!check()) delay(10) }

    @Test fun readsStateWithoutAKey() = withLink("3.1", null) { link, bulb ->
        until { links.lastOrNull() == Link.KEY_NEEDED }
        assertTrue(state.on)
        link.send(mapOf("1" to false))
        delay(300)
        assertEquals(0, bulb.commands.get())
    }

    @Test fun addingTheKeyReconnectsWithControl() = withLink("3.1", null) { _, bulb ->
        until { links.lastOrNull() == Link.KEY_NEEDED }
        val withKey = BulbLink(SavedBulb("x", "127.0.0.1", "3.1", localKey = key), bulb.port, { state = state.merge(it) }, { links += it })
        val job = CoroutineScope(Dispatchers.IO).launch { withKey.run() }
        try {
            until { links.last() == Link.ONLINE }
            withKey.send(mapOf("1" to false))
            until { bulb.dps["1"] == false }
        } finally {
            job.cancel()
        }
    }

    @Test fun controlsOn31() = controls("3.1")
    @Test fun controlsOn33() = controls("3.3")

    private fun controls(version: String) = withLink(version, key) { link, bulb ->
        until { links.lastOrNull() == Link.ONLINE }
        link.send(mapOf("1" to false))
        until { !state.on }
        assertEquals(false, bulb.dps["1"])
        delay(1_200)
        assertEquals(Link.ONLINE, links.last())
    }

    @Test fun noticesAnIgnoredWrongKeyOn31() = withLink("3.1", wrong) { link, bulb ->
        until { links.lastOrNull() == Link.ONLINE }
        link.send(mapOf("1" to false))
        until { links.last() == Link.KEY_REJECTED }
        assertEquals(true, bulb.dps["1"])
    }

    @Test fun noticesAWrongKeyOn33() = withLink("3.3", wrong) { _, _ -> until { links.lastOrNull() == Link.KEY_REJECTED } }

    @Test fun mergesFastSliderMovesAndKeepsTheLast() = withLink("3.1", key) { link, bulb ->
        until { links.lastOrNull() == Link.ONLINE }
        for (level in 25..124) { link.send(mapOf("3" to level)); delay(4) }
        until { bulb.dps["3"] == 124 }
        assertTrue("sent ${bulb.commands.get()} commands", bulb.commands.get() < 20)
    }

    @Test fun reconnectsAfterADrop() = withLink("3.1", key) { _, bulb ->
        until { links.lastOrNull() == Link.ONLINE }
        bulb.dropConnections()
        until { Link.OFFLINE in links }
        until { links.last() == Link.ONLINE }
    }

    @Test fun tileTogglesOnce() = runBlocking {
        val bulb = FakeBulb("3.1", key).also { fake = it }
        val saved = SavedBulb("x", "127.0.0.1", "3.1", localKey = key)
        assertEquals(false, withTimeout(4_000) { BulbLink.toggle(saved, bulb.port) })
        assertEquals(false, bulb.dps["1"])
    }

    @Test fun readsTheAnnouncementFormats() {
        val json = """{"ip":"192.168.1.20","gwId":"testdevice0000000001","version":"3.1"}""".toByteArray()
        assertEquals(FoundBulb("testdevice0000000001", "192.168.1.20", "3.1"), Discovery.parse(Frames.encode(0, 0, ByteArray(4) + json)))
        assertEquals(null, Discovery.parse(byteArrayOf(1, 2, 3)))
    }
}
