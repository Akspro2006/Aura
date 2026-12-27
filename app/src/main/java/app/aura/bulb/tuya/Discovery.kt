package app.aura.bulb.tuya

import android.content.Context
import android.net.wifi.WifiManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import org.json.JSONException
import org.json.JSONObject
import java.io.DataInputStream
import java.io.IOException
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetSocketAddress
import java.security.MessageDigest
import javax.crypto.Cipher
import javax.crypto.spec.SecretKeySpec

data class FoundBulb(val id: String, val ip: String, val version: String) {
    val ours get() = version == SavedBulb.OURS
    val supported get() = ours || version == "3.1" || version == "3.3"
}

/** Listens for the announcements that bulbs broadcast every few seconds. Nothing is sent. */
object Discovery {
    private const val OURS_PORT = 7781

    // Published constant shared by every Tuya device; it hides nothing.
    private val announceKey = MessageDigest.getInstance("MD5").digest("yGAdlopoPVldABfn".toByteArray())

    fun listen(context: Context): Flow<FoundBulb> = channelFlow {
        val wifi = context.applicationContext.getSystemService(Context.WIFI_SERVICE) as WifiManager
        val multicast = wifi.createMulticastLock("aura").apply { setReferenceCounted(false); acquire() }
        val sockets = listOf(6666, 6667, OURS_PORT).mapNotNull { port ->
            try {
                DatagramSocket(null).apply { reuseAddress = true; bind(InetSocketAddress(port)) }
            } catch (_: IOException) {
                null
            }
        }
        for (socket in sockets) launch(Dispatchers.IO) {
            val buffer = ByteArray(4096)
            while (isActive) {
                val packet = DatagramPacket(buffer, buffer.size)
                try { socket.receive(packet) } catch (_: IOException) { break }
                val bytes = packet.data.copyOf(packet.length)
                val found = if (socket.localPort == OURS_PORT) parseOurs(bytes, packet.address.hostAddress.orEmpty()) else parse(bytes)
                found?.let { send(it) }
            }
        }
        awaitClose {
            sockets.forEach { it.close() }
            multicast.release()
        }
    }

    /** A bulb still waiting for its Wi-Fi details announces that too, and is left out here. */
    fun parseOurs(packet: ByteArray, from: String): FoundBulb? = try {
        val json = JSONObject(String(packet))
        if (json.getInt("aura") == 1 && !json.getBoolean("setup")) FoundBulb(json.getString("id"), from, SavedBulb.OURS) else null
    } catch (_: JSONException) {
        null
    }

    fun parse(packet: ByteArray): FoundBulb? = try {
        val payload = Frames.read(DataInputStream(packet.inputStream())).payload
        val body = if (payload.size > 4 && payload[0].toInt() == 0) payload.copyOfRange(4, payload.size) else payload
        val text = if (body[0] == '{'.code.toByte()) String(body) else String(
            Cipher.getInstance("AES/ECB/PKCS5Padding")
                .apply { init(Cipher.DECRYPT_MODE, SecretKeySpec(announceKey, "AES")) }.doFinal(body)
        )
        val json = JSONObject(text)
        FoundBulb(json.getString("gwId"), json.getString("ip"), json.optString("version", "3.1"))
    } catch (_: Exception) {
        null // Any other device may use these ports; ignore what is not an announcement.
    }
}
