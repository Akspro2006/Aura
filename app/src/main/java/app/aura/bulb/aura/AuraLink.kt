package app.aura.bulb.aura

import app.aura.bulb.tuya.Alarm
import app.aura.bulb.tuya.BulbState
import app.aura.bulb.tuya.Change
import app.aura.bulb.tuya.Connection
import app.aura.bulb.tuya.Extras
import app.aura.bulb.tuya.Hsv
import app.aura.bulb.tuya.Link
import app.aura.bulb.tuya.Mode
import app.aura.bulb.tuya.Rest
import app.aura.bulb.tuya.SavedBulb
import app.aura.bulb.tuya.Scene
import app.aura.bulb.tuya.keepConnected
import app.aura.bulb.tuya.millisSince
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import java.io.BufferedReader
import java.io.Closeable
import java.io.IOException
import java.net.InetSocketAddress
import java.net.Socket
import java.util.TimeZone
import javax.net.SocketFactory
import kotlin.math.roundToInt

/** A connection to a bulb that runs Aura's own software: one JSON object per line, both ways. */
class AuraWire(ip: String, port: Int = PORT, sockets: SocketFactory = SocketFactory.getDefault(), timeout: Int = 24_000) : Closeable {
    private val socket: Socket = sockets.createSocket()
    private val input: BufferedReader

    /** What the bulb says about itself: id, version, scenes, and whether it is waiting for Wi-Fi details. */
    val hello: JSONObject

    init {
        try {
            socket.connect(InetSocketAddress(ip, port), 4_000)
            socket.tcpNoDelay = true
            socket.soTimeout = timeout
            input = socket.getInputStream().bufferedReader()
            hello = read()
            if (hello.optString("hello") != "aura-bulb") throw IOException("Not an Aura bulb")
        } catch (e: IOException) {
            socket.close()
            throw e
        }
    }

    fun send(message: JSONObject) = synchronized(this) {
        socket.getOutputStream().run { write((message.toString() + "\n").toByteArray()); flush() }
    }

    fun read(): JSONObject = try {
        JSONObject(input.readLine() ?: throw IOException("The bulb hung up"))
    } catch (e: JSONException) {
        throw IOException("Unexpected answer", e)
    }

    /** Everything the bulb says when a phone connects, ending with its current state. */
    fun greeting(): List<JSONObject> = buildList {
        add(hello)
        do add(read()) while (!last().has("on"))
    }

    fun sendBytes(data: ByteArray, from: Int, count: Int) = socket.getOutputStream().write(data, from, count)

    override fun close() = socket.close()

    companion object { const val PORT = 7780 }
}

/** Applies one line from the bulb; anything missing keeps its value. */
fun BulbState.mergeAura(line: JSONObject): BulbState {
    val more = extras ?: Extras()
    line.optJSONObject("effect")?.let { e -> return copy(scenes = scenes.filter { it.id != e.getString("id") } + sceneFrom(e)) }
    line.optJSONObject("alarm")?.let { a ->
        return copy(extras = more.copy(alarms = (more.alarms.filter { it.slot != a.getInt("slot") } + alarmFrom(a)).sortedBy { it.slot }))
    }
    line.optJSONObject("options")?.let { o ->
        return copy(extras = more.copy(name = o.getString("name"), wake = o.getString("wake"), flick = o.getBoolean("flick"), fade = o.getInt("fade")))
    }
    line.optJSONObject("gone")?.let { g ->
        return copy(scenes = scenes.filter { it.id != g.optString("effect") }, extras = more.copy(alarms = more.alarms.filter { it.slot != g.optInt("alarm", -1) }))
    }
    if (line.has("hello")) return copy(scenes = emptyList(), extras = Extras(version = line.getString("version")))
    if (!line.has("on")) return this
    val mode = when (line.getString("mode")) {
        "colour" -> Mode.COLOUR
        "scene" -> Mode.SCENE
        else -> Mode.WHITE
    }
    return copy(
        on = line.getBoolean("on"),
        mode = mode,
        sceneId = if (mode == Mode.SCENE) line.getString("scene") else null,
        brightness = line.getInt("level") / 100f,
        warmth = line.getInt("warmth") / 100f,
        colour = Hsv(line.getInt("hue").toFloat(), line.getInt("sat") / 100f, line.getInt("val") / 100f),
        extras = more.copy(
            speed = line.getInt("speed") / 100f,
            followsDay = line.getBoolean("day"),
            rest = if (line.has("rest")) Rest(line.getString("rest"), System.nanoTime() + line.getLong("left") * 1_000_000_000) else null,
        ),
    )
}

private fun sceneFrom(e: JSONObject): Scene {
    val shades = e.getJSONArray("shades")
    return Scene(
        e.getString("id"), e.getString("name"),
        (0 until shades.length()).map(shades::getJSONArray).map { Hsv(it.getInt(0).toFloat(), it.getInt(1) / 100f, it.getInt(2) / 100f) },
        e.getInt("step"), e.getString("motion"), e.getString("group"),
    )
}

private fun alarmFrom(a: JSONObject) = Alarm(
    a.getInt("slot"), a.getBoolean("on"), a.getInt("hour"), a.getInt("minute"), a.getInt("days"),
    a.getString("does"), a.getInt("minutes"), a.getInt("level"), a.getString("effect"),
)

/** Requests that go to the bulb as they are, unlike slider changes, which are merged. */
object Tell {
    fun sleep(minutes: Int, dim: Boolean) = one("sleep", JSONObject().put("minutes", minutes).put("dim", dim))
    fun alarm(a: Alarm) = one("alarm", JSONObject().put("slot", a.slot).put("on", a.on).put("hour", a.hour).put("minute", a.minute).put("days", a.days)
        .put("does", a.does).put("minutes", a.minutes).put("level", a.level).put("effect", a.effect))
    fun noAlarm(slot: Int) = one("alarm", JSONObject().put("slot", slot))
    /** Slot 0 plays it without saving; 1 to 8 keep it. */
    fun effect(slot: Int, e: Scene) = one("effect", JSONObject().put("slot", slot).put("name", e.name).put("motion", e.motion).put("step", e.step)
        .put("shades", JSONArray(e.shades.map { JSONArray(it.whole()) })))
    fun noEffect(slot: Int) = one("effect", JSONObject().put("slot", slot))
    fun options(e: Extras) = one("options", JSONObject().put("name", e.name).put("wake", e.wake).put("flick", e.flick).put("fade", e.fade))
    fun time() = System.currentTimeMillis().let { now ->
        one("time", JSONObject().put("epoch", now / 1000).put("offset", TimeZone.getDefault().getOffset(now) / 60_000))
    }
    fun live(c: Hsv) = one("live", JSONArray(c.whole()))
    private fun one(key: String, value: Any) = JSONObject().put(key, value)
}

/** Hue in degrees, saturation and value in percent. */
private fun Hsv.whole() = listOf(h.roundToInt() % 360, (s * 100).roundToInt(), (v * 100).roundToInt())

/** In the words Aura's own bulb software understands. */
fun Change.toAura(): Map<String, Any> {
    fun percent(f: Float, least: Int = 0) = (f * 100).roundToInt().coerceIn(least, 100)
    return when (this) {
        is Change.Power -> mapOf("on" to on)
        is Change.White -> buildMap {
            put("mode", "white")
            put("level", percent(level, 1))
            if (warmth != null) put("warmth", percent(warmth))
        }
        is Change.Colour -> mapOf(
            "mode" to "colour", "hue" to colour.h.roundToInt() % 360, "sat" to percent(colour.s), "val" to percent(colour.v, 1),
        )
        is Change.PlayScene -> mapOf("mode" to "scene", "scene" to id, "level" to percent(level, 1))
        is Change.Speed -> mapOf("speed" to percent(speed, 1))
        is Change.FollowDay -> mapOf("mode" to "white", "day" to on)
    }
}

/** Keeps one connection open. While a slider moves, the bulb only gets the latest value. */
class AuraLink(
    private val bulb: SavedBulb,
    private val port: Int = AuraWire.PORT,
    private val onReport: (List<JSONObject>) -> Unit,
    private val onLink: (Link) -> Unit,
    private val owner: () -> Owner? = { null },
) : Connection {
    private val wake = Channel<Unit>(Channel.CONFLATED)
    private val pending = LinkedHashMap<String, Any>()
    private var pendingAt = 0L
    private val requests = Channel<JSONObject>(32)
    private val music = Channel<JSONObject>(Channel.CONFLATED)
    @Volatile private var online = false

    /** Sends a request from [Tell] if the bulb is connected right now. */
    fun tell(request: JSONObject): Boolean = online && requests.trySend(request).isSuccess

    /** For many colours a second: only the newest is sent. */
    fun live(colour: Hsv) { if (online) music.trySend(Tell.live(colour)) }

    override fun send(change: Change, turnOn: Boolean) {
        synchronized(pending) {
            pending.putAll(change.toAura())
            if (turnOn) pending["on"] = true
            pendingAt = System.nanoTime()
        }
        wake.trySend(Unit)
    }

    override suspend fun run() = keepConnected(onLink) { try { session() } finally { online = false } }

    private suspend fun session() = withContext(Dispatchers.IO) {
        synchronized(pending) { if (millisSince(pendingAt) > 5_000) pending.clear() } // An old tap would only surprise someone.
        wake.trySend(Unit)
        AuraWire(bulb.ip, port).use { wire ->
            coroutineScope {
                // Closing the connection is what unblocks the reader when this scope is cancelled.
                launch(start = CoroutineStart.UNDISPATCHED) {
                    try { awaitCancellation() } finally { wire.close() }
                }
                onReport(wire.greeting())
                while (requests.tryReceive().isSuccess) Unit
                online = true
                onLink(Link.ONLINE)
                wire.send(Tell.time())
                // Done at the first meeting, so it never depends on the wall switch later.
                if (Owner.knownTo(wire.hello) && !wire.hello.optBoolean("owned")) owner()?.let { wire.send(it.claim(wire.hello)) }
                launch { for (request in requests) wire.send(request) }
                launch { for (colour in music) { wire.send(colour); delay(40) } }
                launch {
                    while (true) {
                        delay(8_000)
                        wire.send(JSONObject().put("ping", true))
                    }
                }
                launch { writeChanges(wire) }
                while (true) onReport(listOf(wire.read()))
            }
        }
    }

    private suspend fun writeChanges(wire: AuraWire) = coroutineScope {
        var confirm: Job? = null
        for (signal in wake) {
            val batch = synchronized(pending) { JSONObject(pending.toMap()).also { pending.clear() } }
            if (batch.length() == 0) continue
            confirm?.cancel()
            wire.send(batch)
            confirm = launch {
                delay(900)
                wire.send(JSONObject().put("get", true))
            }
            delay(60)
        }
    }

    companion object {
        /** One-off requests for the quick settings tile and manual setup. */
        suspend fun isOn(bulb: SavedBulb, port: Int = AuraWire.PORT): Boolean = once(bulb.ip, port) { power(it) }

        suspend fun toggle(bulb: SavedBulb, port: Int = AuraWire.PORT): Boolean = once(bulb.ip, port) { wire ->
            val target = !power(wire)
            wire.send(JSONObject().put("on", target))
            while (power(wire) != target) Unit // Ends with a timeout if the bulb never confirms.
            target
        }

        /** Shows one look, switching the bulb on if needed. */
        suspend fun set(bulb: SavedBulb, change: Change, port: Int = AuraWire.PORT): Boolean = once(bulb.ip, port) { wire ->
            power(wire)
            wire.send(JSONObject(change.toAura() + ("on" to true)))
            power(wire)
        }

        suspend fun identify(ip: String, port: Int = AuraWire.PORT): String = once(ip, port) { it.hello.getString("id") }

        private suspend fun <T> once(ip: String, port: Int, request: (AuraWire) -> T): T =
            withContext(Dispatchers.IO) { AuraWire(ip, port, timeout = 3_000).use(request) }

        private fun power(wire: AuraWire): Boolean {
            while (true) wire.read().let { if (it.has("on")) return it.getBoolean("on") }
        }
    }
}
