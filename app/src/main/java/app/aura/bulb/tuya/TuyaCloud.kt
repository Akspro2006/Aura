package app.aura.bulb.tuya

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

enum class Region(val label: String, val host: String) {
    INDIA("India", "openapi.tuyain.com"),
    EUROPE("Europe", "openapi.tuyaeu.com"),
    AMERICA("America", "openapi.tuyaus.com"),
    CHINA("China", "openapi.tuyacn.com"),
}

class CloudError(message: String) : IOException(message)

/** Looks up a bulb's local key once through the user's own Tuya developer project. Nothing is stored here. */
class TuyaCloud(private val region: Region, private val accessId: String, private val accessSecret: String) {

    suspend fun localKey(deviceId: String): String = withContext(Dispatchers.IO) {
        val token = get("/v1.0/token?grant_type=1", "").getJSONObject("result").getString("access_token")
        get("/v1.0/devices/$deviceId", token).getJSONObject("result").optString("local_key")
            .ifEmpty { throw CloudError("Tuya did not return a key for this bulb") }
    }

    private fun get(path: String, token: String): JSONObject {
        val time = System.currentTimeMillis().toString()
        val connection = URL("https://${region.host}$path").openConnection() as HttpURLConnection
        try {
            connection.connectTimeout = 8_000
            connection.readTimeout = 8_000
            connection.setRequestProperty("client_id", accessId)
            connection.setRequestProperty("sign", sign(accessId, accessSecret, token, time, path))
            connection.setRequestProperty("sign_method", "HMAC-SHA256")
            connection.setRequestProperty("t", time)
            if (token.isNotEmpty()) connection.setRequestProperty("access_token", token)
            val stream = if (connection.responseCode < 400) connection.inputStream else connection.errorStream
            val json = JSONObject(stream?.bufferedReader()?.use { it.readText() } ?: "{}")
            if (!json.optBoolean("success")) {
                throw CloudError(json.optString("msg").ifEmpty { "Tuya answered with error ${connection.responseCode}" })
            }
            return json
        } finally {
            connection.disconnect()
        }
    }

    companion object {
        private val EMPTY_BODY_HASH = hex(MessageDigest.getInstance("SHA-256").digest(ByteArray(0)))

        fun sign(id: String, secret: String, token: String, time: String, path: String): String {
            val request = "GET\n$EMPTY_BODY_HASH\n\n$path"
            val mac = Mac.getInstance("HmacSHA256").apply { init(SecretKeySpec(secret.toByteArray(), "HmacSHA256")) }
            return hex(mac.doFinal("$id$token$time$request".toByteArray())).uppercase()
        }

        private fun hex(bytes: ByteArray) = bytes.joinToString("") { "%02x".format(it) }
    }
}
