package app.aura.bulb

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import app.aura.bulb.aura.Owner
import app.aura.bulb.tuya.Hsv
import app.aura.bulb.tuya.SavedBulb
import java.security.GeneralSecurityException
import java.security.KeyStore
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/** Remembers the bulb and favourite colours. The local key is encrypted with a key that stays in Android's keystore. */
class Store(context: Context) {
    private val prefs = context.getSharedPreferences("aura", Context.MODE_PRIVATE)

    var bulb: SavedBulb?
        get() {
            val id = prefs.getString("id", null) ?: return null
            return SavedBulb(
                id = id,
                ip = prefs.getString("ip", "")!!,
                version = prefs.getString("version", "3.1")!!,
                name = prefs.getString("name", "My bulb")!!,
                localKey = prefs.getString("key", null)?.let(::open),
            )
        }
        set(value) = prefs.edit().apply {
            if (value == null) {
                listOf("id", "ip", "version", "name", "key").forEach { remove(it) }
            } else {
                putString("id", value.id).putString("ip", value.ip)
                putString("version", value.version).putString("name", value.name)
                putString("key", value.localKey?.let(::seal))
            }
        }.apply()

    /** What makes this phone the owner of its bulbs. See [app.aura.bulb.aura.Owner]. */
    val ownerSecret: String
        get() = prefs.getString("owner", null)?.let(::open) ?: Owner.newSecret().also { prefs.edit().putString("owner", seal(it)).apply() }

    /** Where the person's own relay is, such as aura-relay.example.workers.dev. */
    var relayHost: String
        get() = prefs.getString("relayHost", "")!!
        set(value) = prefs.edit().putString("relayHost", value).apply()

    /** This phone's key to the relay for Google Home and SmartThings. */
    var relayToken: String?
        get() = prefs.getString("relay", null)?.let(::open)
        set(value) = prefs.edit().putString("relay", value?.let(::seal)).apply()

    var favourites: List<Hsv>
        get() = prefs.getString("favourites", "")!!.split(',').mapNotNull { Hsv.fromDp(it) }
        set(value) = prefs.edit().putString("favourites", value.joinToString(",") { it.toDp() }).apply()

    private fun secret(): SecretKey {
        val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (store.getKey(ALIAS, null) as? SecretKey)?.let { return it }
        val spec = KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .build()
        return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore").apply { init(spec) }.generateKey()
    }

    private fun seal(text: String): String {
        val cipher = Cipher.getInstance(TRANSFORM).apply { init(Cipher.ENCRYPT_MODE, secret()) }
        return Base64.getEncoder().encodeToString(cipher.iv + cipher.doFinal(text.toByteArray()))
    }

    private fun open(sealed: String): String? = try {
        val bytes = Base64.getDecoder().decode(sealed)
        val cipher = Cipher.getInstance(TRANSFORM)
        cipher.init(Cipher.DECRYPT_MODE, secret(), GCMParameterSpec(128, bytes, 0, 12))
        String(cipher.doFinal(bytes, 12, bytes.size - 12))
    } catch (_: GeneralSecurityException) {
        null // The keystore entry is gone, so the app asks for the key again.
    }

    private companion object {
        const val ALIAS = "aura-local-key"
        const val TRANSFORM = "AES/GCM/NoPadding"
    }
}
