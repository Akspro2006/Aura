package app.aura.bulb.aura

import org.json.JSONException
import org.json.JSONObject
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL

/** Thrown when the relay doesn't know this phone, or not any more. */
class NotJoined(message: String) : IOException(message)

/** Google Home or SmartThings, once it has been linked. */
data class Linked(val id: Int, val service: String, val name: String)

data class RelayStatus(val bulbsOnline: Map<String, Boolean>, val services: List<Linked>)

/** The person's own relay, through which Google Home and SmartThings reach their bulbs. [base] is its address with https. */
class Relay(private val base: String, private val token: String? = null) {

    /** Trades the setup code, or a code from another phone, for this phone's own token. */
    fun join(code: String): String = post("join", JSONObject().put("code", code)).getString("token")

    fun status(): RelayStatus = read(post("status"))

    /** A code to type into the page that Google Home or SmartThings opens. */
    fun code(): Pair<String, Int> = post("code").run { getString("code") to getInt("seconds") }

    /** Lets this bulb in, and returns the address and key it needs. An older key stops working. */
    fun admit(bulb: String): Pair<String, String> = post("bulb", JSONObject().put("id", bulb)).run { getString("host") to getString("key") }

    fun forgetBulb(bulb: String) = read(post("forget", JSONObject().put("bulb", bulb)))

    fun end(service: Linked) = read(post("forget", JSONObject().put("service", service.id)))

    private fun read(o: JSONObject): RelayStatus {
        val bulbs = o.getJSONArray("bulbs")
        val services = o.getJSONArray("services")
        return RelayStatus(
            (0 until bulbs.length()).map(bulbs::getJSONObject).associate { it.getString("id") to it.getBoolean("online") },
            (0 until services.length()).map(services::getJSONObject).map { Linked(it.getInt("id"), it.getString("service"), it.getString("name")) },
        )
    }

    private fun post(what: String, body: JSONObject = JSONObject()): JSONObject {
        val connection = URL("$base/app/$what").openConnection() as HttpURLConnection
        try {
            connection.requestMethod = "POST"
            connection.doOutput = true
            connection.connectTimeout = 8_000
            connection.readTimeout = 12_000
            connection.instanceFollowRedirects = false
            connection.setRequestProperty("Content-Type", "application/json")
            if (token != null) connection.setRequestProperty("Authorization", "Bearer $token")
            connection.outputStream.use { it.write(body.toString().toByteArray()) }
            val code = connection.responseCode
            val text = (if (code < 400) connection.inputStream else connection.errorStream)?.bufferedReader()?.use { it.readText() }.orEmpty()
            val answer = try { JSONObject(text) } catch (_: JSONException) { throw IOException("The relay isn't answering as expected ($code).") }
            if (code == 401) throw NotJoined(answer.optString("error"))
            if (code != 200) throw IOException(answer.optString("error").ifEmpty { "The relay answered with error $code." })
            return answer
        } finally {
            connection.disconnect()
        }
    }
}
