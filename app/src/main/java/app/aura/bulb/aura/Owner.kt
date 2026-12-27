package app.aura.bulb.aura

import org.json.JSONObject
import java.security.SecureRandom
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

/**
 * Makes this phone an owner of its bulbs, so it can update and set them up at any time without the wall switch.
 * [secret] never leaves the phone. Every bulb gets a key of its own made from it.
 */
class Owner(private val secret: ByteArray) {
    private fun hmac(key: ByteArray, data: ByteArray) = Mac.getInstance("HmacSHA256").apply { init(SecretKeySpec(key, "HmacSHA256")) }.doFinal(data)
    private fun key(bulb: String) = hmac(secret, "aura bulb $bulb".toByteArray())

    /** Asks a bulb to accept this phone. It does if it has no owner yet, or was just switched on at the wall. */
    fun claim(hello: JSONObject): JSONObject = JSONObject().put("owner", hex(key(hello.getString("id"))))

    /** Answers the random number in a bulb's greeting. The key itself isn't sent. */
    fun unlock(hello: JSONObject): JSONObject =
        JSONObject().put("unlock", hex(hmac(key(hello.getString("id")), "aura-owner 1".toByteArray() + bytes(hello.getString("ask")))))

    companion object {
        /** Software before 1.3.0 knows nothing of owners. */
        fun knownTo(hello: JSONObject) = Regex("[0-9a-f]{32}").matches(hello.optString("ask"))
        fun newSecret(): String = hex(ByteArray(32).also { SecureRandom().nextBytes(it) })
        fun bytes(hex: String) = hex.chunked(2).map { it.toInt(16).toByte() }.toByteArray()
        private fun hex(bytes: ByteArray) = bytes.joinToString("") { "%02x".format(it) }
    }
}
