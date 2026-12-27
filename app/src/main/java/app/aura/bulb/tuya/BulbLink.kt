package app.aura.bulb.tuya

import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.DataInputStream
import java.io.IOException
import java.net.InetSocketAddress
import java.net.Socket
import java.util.concurrent.atomic.AtomicInteger

data class SavedBulb(
    val id: String,
    val ip: String,
    val version: String,
    val name: String = "My bulb",
    val localKey: String? = null,
) {
    /** True for a bulb that runs Aura's own software, which needs no key. */
    val ours get() = version == OURS
    val controllable get() = ours || localKey != null

    companion object { const val OURS = "aura" }
}

enum class Link { CONNECTING, ONLINE, KEY_NEEDED, KEY_REJECTED, OFFLINE }

/** A live connection to either kind of bulb. */
interface Connection {
    fun send(change: Change, turnOn: Boolean)

    /** Runs until cancelled, reconnecting when needed. */
    suspend fun run()
}

/** Repeats [session] with growing pauses until cancelled. */
internal suspend fun keepConnected(onLink: (Link) -> Unit, session: suspend () -> Unit) {
    onLink(Link.CONNECTING)
    var pause = 1_000L
    while (true) {
        val started = System.nanoTime()
        try {
            session()
        } catch (_: IOException) {
        }
        currentCoroutineContext().ensureActive()
        onLink(Link.OFFLINE)
        if (millisSince(started) > 20_000) pause = 1_000L
        delay(pause)
        pause = (pause * 2).coerceAtMost(15_000L)
    }
}

internal fun millisSince(nanos: Long) = (System.nanoTime() - nanos) / 1_000_000

/**
 * Keeps one connection to a bulb with Tuya's software open. Changes made while a slider moves are merged,
 * so the bulb only gets the latest value. Reports arrive through [onReport].
 */
class BulbLink(
    private val bulb: SavedBulb,
    private val port: Int = PORT,
    private val onReport: (JSONObject) -> Unit,
    private val onLink: (Link) -> Unit,
) : Connection {
    private val codec = TuyaCodec(bulb.version, bulb.localKey)
    private val wake = Channel<Unit>(Channel.CONFLATED)
    private val lock = Any()
    private val pending = LinkedHashMap<String, Any>()
    private var pendingAt = 0L
    private var expected = emptyMap<String, Any>()
    @Volatile private var keyProven = false

    override fun send(change: Change, turnOn: Boolean) =
        send(if (turnOn) mapOf<String, Any>(BulbState.POWER to true) + change.toDps() else change.toDps())

    fun send(dps: Map<String, Any>) {
        if (bulb.localKey == null) return
        synchronized(lock) {
            pending.putAll(dps)
            pendingAt = System.nanoTime()
        }
        wake.trySend(Unit)
    }

    override suspend fun run() = keepConnected(onLink) { session() }

    private suspend fun session() = withContext(Dispatchers.IO) {
        val socket = Socket()
        coroutineScope {
            // Closing the socket is what unblocks the reader when this scope is cancelled.
            launch(start = CoroutineStart.UNDISPATCHED) {
                try { awaitCancellation() } finally { socket.close() }
            }
            val wire = Wire(socket, bulb.ip, port)
            wire.write(Cmd.QUERY, codec.query(bulb.id))
            launch {
                while (true) {
                    delay(HEARTBEAT_MS)
                    wire.write(Cmd.HEARTBEAT, ByteArray(0))
                }
            }
            launch { writeChanges(wire) }
            while (true) handle(wire.read())
        }
    }

    private suspend fun writeChanges(wire: Wire) = coroutineScope {
        synchronized(lock) { if (millisSince(pendingAt) > STALE_MS) pending.clear() }
        wake.trySend(Unit)
        var confirm: Job? = null
        for (signal in wake) {
            val batch = synchronized(lock) { pending.toMap().also { pending.clear() } }
            if (batch.isEmpty()) continue
            confirm?.cancel()
            synchronized(lock) { expected = expected + batch.filterKeys { it == BulbState.POWER || it == BulbState.MODE } }
            wire.write(Cmd.CONTROL, codec.control(bulb.id, batch, System.currentTimeMillis() / 1000))
            confirm = launch {
                delay(CONFIRM_MS)
                wire.write(Cmd.QUERY, codec.query(bulb.id))
            }
            delay(MIN_GAP_MS)
        }
    }

    private fun handle(frame: Frame) {
        if (frame.cmd == Cmd.HEARTBEAT) return
        val dps = try {
            codec.decode(frame.payload)?.let { JSONObject(it).optJSONObject("dps") } ?: return
        } catch (_: IOException) {
            return onLink(Link.KEY_REJECTED)
        }
        if (frame.cmd == Cmd.STATUS && bulb.localKey != null) keyProven = true
        if (frame.cmd == Cmd.QUERY) {
            val wanted = synchronized(lock) {
                if (pending.isEmpty()) expected.also { expected = emptyMap() } else emptyMap()
            }
            // Some firmware silently drops commands sealed with the wrong key, so check that they took effect.
            val ignored = !keyProven && wanted.any { (dp, value) -> dps.opt(dp) != value }
            onLink(
                when {
                    bulb.localKey == null -> Link.KEY_NEEDED
                    ignored -> Link.KEY_REJECTED
                    else -> Link.ONLINE
                }
            )
        }
        onReport(dps)
    }

    /** A connected socket that writes and reads whole frames. */
    private class Wire(private val socket: Socket, ip: String, port: Int) {
        private val seq = AtomicInteger()
        private val input: DataInputStream

        init {
            socket.connect(InetSocketAddress(ip, port), 4_000)
            socket.tcpNoDelay = true
            socket.soTimeout = (HEARTBEAT_MS * 5 / 2).toInt()
            input = DataInputStream(socket.getInputStream().buffered())
        }

        fun write(cmd: Int, body: ByteArray) = synchronized(this) {
            socket.getOutputStream().run { write(Frames.encode(seq.incrementAndGet(), cmd, body)); flush() }
        }

        fun read() = Frames.read(input)
    }

    companion object {
        const val PORT = 6668
        private const val HEARTBEAT_MS = 9_000L
        private const val CONFIRM_MS = 900L
        private const val MIN_GAP_MS = 120L
        private const val STALE_MS = 5_000L

        /** One-off request for the quick settings tile. */
        suspend fun isOn(bulb: SavedBulb, port: Int = PORT): Boolean = once(bulb, port) { wire, codec -> readPower(bulb, wire, codec) }

        /** Switches the bulb and returns whether it is now on, as the bulb itself reports it. */
        suspend fun toggle(bulb: SavedBulb, port: Int = PORT): Boolean = once(bulb, port) { wire, codec ->
            val target = !readPower(bulb, wire, codec)
            wire.write(Cmd.CONTROL, codec.control(bulb.id, mapOf(BulbState.POWER to target), System.currentTimeMillis() / 1000))
            delay(500)
            readPower(bulb, wire, codec)
        }

        /** Shows one look, switching the bulb on if needed. */
        suspend fun set(bulb: SavedBulb, change: Change, port: Int = PORT): Boolean = once(bulb, port) { wire, codec ->
            wire.write(Cmd.CONTROL, codec.control(bulb.id, mapOf<String, Any>(BulbState.POWER to true) + change.toDps(), System.currentTimeMillis() / 1000))
            delay(500)
            readPower(bulb, wire, codec)
        }

        private suspend fun once(bulb: SavedBulb, port: Int, request: suspend (Wire, TuyaCodec) -> Boolean) =
            withContext(Dispatchers.IO) {
                Socket().use { socket ->
                    val wire = Wire(socket, bulb.ip, port)
                    socket.soTimeout = 3_000
                    request(wire, TuyaCodec(bulb.version, bulb.localKey))
                }
            }

        private fun readPower(bulb: SavedBulb, wire: Wire, codec: TuyaCodec): Boolean {
            wire.write(Cmd.QUERY, codec.query(bulb.id))
            while (true) {
                val frame = wire.read()
                if (frame.cmd != Cmd.QUERY) continue
                val dps = codec.decode(frame.payload)?.let { JSONObject(it).optJSONObject("dps") }
                return dps?.optBoolean(BulbState.POWER) ?: throw IOException("No state in the reply")
            }
        }
    }
}
