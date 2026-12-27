package app.aura.bulb.aura

import android.content.Context
import java.security.MessageDigest

/** The bulb software that comes with this app. */
class BulbImage(val bytes: ByteArray) {
    val version: String = MARK.toByteArray().let { mark ->
        val at = (0..bytes.size - mark.size).first { i -> mark.indices.all { bytes[i + it] == mark[it] } } + mark.size
        String(bytes, at, (at until bytes.size).first { bytes[it].toInt() == 0 } - at)
    }
    val md5: String = MessageDigest.getInstance("MD5").digest(bytes).joinToString("") { "%02x".format(it) }

    fun newerThan(installed: String): Boolean {
        fun parts(v: String) = v.split('.').map { it.toIntOrNull() ?: 0 }
        val (mine, theirs) = parts(version) to parts(installed)
        for (i in 0 until maxOf(mine.size, theirs.size)) {
            val difference = mine.getOrElse(i) { 0 } - theirs.getOrElse(i) { 0 }
            if (difference != 0) return difference > 0
        }
        return false
    }

    companion object {
        private const val MARK = "~aura-bulb-software "
        fun load(context: Context) = BulbImage(context.assets.open("aura-bulb.bin").use { it.readBytes() })
    }
}
