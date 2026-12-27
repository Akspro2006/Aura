package app.aura.bulb.aura

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.net.wifi.WifiNetworkSpecifier
import android.os.Build
import android.os.PatternMatcher
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import org.json.JSONObject
import java.io.Closeable
import java.io.IOException

data class WifiChoice(val ssid: String, val rssi: Int, val open: Boolean)

/** Thrown when the bulb only accepts a setting shortly after it was switched on at the wall. */
class Locked : IOException("The bulb is locked")

/** The one-time jobs: giving a new bulb its Wi-Fi details, and telling it which wire lights which colour. */
class BulbSetup(private val wire: AuraWire) : Closeable by wire {
    val id: String = wire.hello.getString("id")

    fun networks(): List<WifiChoice> {
        wire.send(JSONObject().put("scan", true))
        val list = answer("networks").getJSONArray("networks")
        return (0 until list.length()).map { list.getJSONObject(it) }
            .map { WifiChoice(it.getString("ssid"), it.getInt("rssi"), it.getBoolean("open")) }
            .sortedByDescending { it.rssi }
    }

    /** True once the bulb has joined. False means it could not, usually because of the password. */
    fun join(ssid: String, password: String): Boolean {
        wire.send(JSONObject().put("wifi", JSONObject().put("ssid", ssid).put("pass", password)))
        while (true) when (answer("wifi").getString("wifi")) {
            "trying" -> continue
            "failed" -> return false
            else -> return true
        }
    }

    /** Keeps the bulb from hanging up while the person reads or types. */
    fun stillHere() = wire.send(JSONObject().put("ping", true))

    /** Lights a single wire, or none for null. */
    fun light(wireNumber: Int?) {
        wire.send(JSONObject().put("test", wireNumber ?: -1))
        answer("test")
    }

    /** [wires] maps red, green, blue, white and warm to wire numbers. */
    fun saveWires(wires: Map<String, Int>) {
        wire.send(JSONObject().put("wiring", JSONObject(wires)))
        answer("wiring")
    }

    /** Unlocks the bulb as its owner, or becomes one. If neither works, only the wall switch unlocks it. */
    fun unlock(owner: Owner) {
        if (!Owner.knownTo(wire.hello)) return
        try {
            wire.send(if (wire.hello.optBoolean("owned")) owner.unlock(wire.hello) else owner.claim(wire.hello))
            answer(if (wire.hello.optBoolean("owned")) "unlock" else "owner")
        } catch (_: Locked) {
            try { wire.send(owner.claim(wire.hello)); answer("owner") } catch (_: Locked) { }
        }
    }

    /** Fails with [Locked] if the bulb doesn't accept settings from this phone now. Changes nothing. */
    fun checkUnlocked() = light(null)

    /** Connects the bulb to a relay, or ends that without a [host]. */
    fun link(host: String?, key: String = "") {
        wire.send(JSONObject().put("link", JSONObject().apply { if (host != null) put("host", host).put("key", key) }))
        answer("link")
    }

    /** Installs new software. The bulb checks it before using it, and restarts by itself afterwards. */
    fun update(image: BulbImage, onProgress: (Float) -> Unit) {
        wire.send(JSONObject().put("update", JSONObject().put("size", image.bytes.size).put("md5", image.md5)))
        answer("update")
        for (from in image.bytes.indices step 1024) {
            wire.sendBytes(image.bytes, from, minOf(1024, image.bytes.size - from))
            onProgress((from + 1024f).coerceAtMost(image.bytes.size.toFloat()) / image.bytes.size)
        }
        answer("update")
    }

    private fun answer(key: String): JSONObject {
        while (true) {
            val m = wire.read()
            when {
                m.has(key) -> return m
                m.optString("error") == "locked" -> throw Locked()
                m.has("error") -> throw IOException("The bulb answered: ${m.getString("error")}")
            }
        }
    }

    companion object {
        const val NETWORK_PREFIX = "Aura bulb "
        const val NETWORK_PASSWORD = "aurabulb"
        const val ADDRESS = "192.168.4.1"
        const val WIRES = 5

        /** From Android 10 the app can ask to join the bulb's network itself; before that the person picks it in Wi-Fi settings. */
        val joinsByItself = Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q

        /** The bulb's own Wi-Fi network while it is connected, or null when it could not be joined or was lost. */
        fun network(context: Context): Flow<Network?> = callbackFlow {
            val manager = context.getSystemService(ConnectivityManager::class.java)
            val request = NetworkRequest.Builder().addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
                .removeCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) request.setNetworkSpecifier(
                WifiNetworkSpecifier.Builder()
                    .setSsidPattern(PatternMatcher(NETWORK_PREFIX, PatternMatcher.PATTERN_PREFIX))
                    .setWpa2Passphrase(NETWORK_PASSWORD).build()
            )
            val callback = object : ConnectivityManager.NetworkCallback() {
                override fun onAvailable(network: Network) { trySend(network) }
                override fun onUnavailable() { trySend(null) }
                override fun onLost(network: Network) { trySend(null) }
            }
            manager.requestNetwork(request.build(), callback)
            awaitClose { manager.unregisterNetworkCallback(callback) }
        }
    }
}
