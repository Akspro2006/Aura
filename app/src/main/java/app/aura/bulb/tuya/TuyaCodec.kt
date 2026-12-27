package app.aura.bulb.tuya

import org.json.JSONObject
import java.io.DataInputStream
import java.io.IOException
import java.nio.ByteBuffer
import java.security.MessageDigest
import java.util.Base64
import java.util.zip.CRC32
import javax.crypto.Cipher
import javax.crypto.spec.SecretKeySpec

object Cmd {
    const val CONTROL = 0x07
    const val STATUS = 0x08
    const val HEARTBEAT = 0x09
    const val QUERY = 0x0a
}

class Frame(val seq: Int, val cmd: Int, val payload: ByteArray)

/** The bulb answered with something we could not read: usually a wrong local key. */
class UnreadableReply(message: String) : IOException(message)

/** Frame layout shared by Tuya 3.1 and 3.3: prefix, seq, cmd, length, payload, crc32, suffix. */
object Frames {
    private const val PREFIX = 0x000055aa
    private const val SUFFIX = 0x0000aa55
    private const val MAX_BODY = 64 * 1024

    fun encode(seq: Int, cmd: Int, payload: ByteArray): ByteArray {
        val buf = ByteBuffer.allocate(16 + payload.size + 8)
        buf.putInt(PREFIX).putInt(seq).putInt(cmd).putInt(payload.size + 8).put(payload)
        val crc = CRC32().apply { update(buf.array(), 0, 16 + payload.size) }
        buf.putInt(crc.value.toInt()).putInt(SUFFIX)
        return buf.array()
    }

    /** Blocks until one whole frame has arrived. */
    fun read(input: DataInputStream): Frame {
        if (input.readInt() != PREFIX) throw IOException("Not a Tuya frame")
        val seq = input.readInt()
        val cmd = input.readInt()
        val length = input.readInt()
        if (length < 8 || length > MAX_BODY) throw IOException("Bad frame length $length")
        val body = ByteArray(length).also(input::readFully)
        if (ByteBuffer.wrap(body, length - 4, 4).int != SUFFIX) throw IOException("Bad frame ending")
        return Frame(seq, cmd, body.copyOf(length - 8))
    }
}

/** Encrypts commands and reads replies for one bulb. Without a key only 3.1 status reads work. */
class TuyaCodec(private val version: String, private val localKey: String?) {

    init {
        require(version == "3.1" || version == "3.3") { "Unsupported protocol $version" }
        require(localKey == null || localKey.toByteArray().size == 16) { "A local key has 16 characters" }
    }

    fun query(devId: String): ByteArray {
        val json = JSONObject().put("gwId", devId).put("devId", devId).toString().toByteArray()
        return if (version == "3.1") json else aes(Cipher.ENCRYPT_MODE, json)
    }

    fun control(devId: String, dps: Map<String, Any>, epochSeconds: Long): ByteArray {
        val json = JSONObject()
            .put("devId", devId).put("uid", devId).put("t", epochSeconds.toString())
            .put("dps", JSONObject(dps)).toString().toByteArray()
        val sealed = aes(Cipher.ENCRYPT_MODE, json)
        if (version == "3.3") return "3.3".toByteArray() + ByteArray(12) + sealed
        val text = Base64.getEncoder().encodeToString(sealed)
        return ("3.1" + sign(text) + text).toByteArray()
    }

    /** Returns the JSON in a reply, or null when the bulb sent a bare acknowledgement. */
    fun decode(payload: ByteArray): String? {
        val hasReturnCode = payload.size >= 4 && payload[0].toInt() == 0 && payload[1].toInt() == 0 && payload[2].toInt() == 0
        val body = if (hasReturnCode) payload.copyOfRange(4, payload.size) else payload
        if (body.isEmpty()) return null
        if (body[0] == '{'.code.toByte()) return String(body)
        val plain = try {
            when {
                body.startsWith("3.1") -> aes(Cipher.DECRYPT_MODE, Base64.getDecoder().decode(body.copyOfRange(19, body.size)))
                body.startsWith("3.3") -> aes(Cipher.DECRYPT_MODE, body.copyOfRange(15, body.size))
                else -> aes(Cipher.DECRYPT_MODE, body)
            }
        } catch (e: Exception) {
            throw UnreadableReply("Could not decrypt the bulb's reply")
        }
        val text = String(plain)
        if (!text.startsWith("{")) throw UnreadableReply("The bulb refused the request")
        return text
    }

    private fun sign(text: String): String =
        MessageDigest.getInstance("MD5").digest("data=$text||lpv=3.1||$localKey".toByteArray())
            .joinToString("") { "%02x".format(it) }.substring(8, 24)

    private fun aes(mode: Int, data: ByteArray): ByteArray {
        val key = localKey ?: throw UnreadableReply("A local key is needed")
        return Cipher.getInstance("AES/ECB/PKCS5Padding")
            .apply { init(mode, SecretKeySpec(key.toByteArray(), "AES")) }.doFinal(data)
    }

    private fun ByteArray.startsWith(text: String) =
        size > text.length && text.indices.all { this[it] == text[it].code.toByte() }
}
