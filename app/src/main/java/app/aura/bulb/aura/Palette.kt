package app.aura.bulb.aura

import android.content.Context
import android.graphics.BitmapFactory
import android.net.Uri
import app.aura.bulb.tuya.Hsv
import java.io.IOException

/** Picks up to six colours that stand out in a picture, strongest first. Pixels are 0xRRGGBB. */
fun paletteOf(pixels: IntArray): List<Hsv> {
    val bins = 24
    val weight = FloatArray(bins)
    val sat = FloatArray(bins)
    val value = FloatArray(bins)
    var pale = 0f
    for (p in pixels) {
        val c = Hsv.fromRgb(p and 0xFFFFFF)
        if (c.s < 0.2f || c.v < 0.15f) { if (c.v > 0.6f) pale += c.v; continue }
        val w = c.s * c.s * c.v
        val bin = (c.h / 360 * bins).toInt() % bins
        weight[bin] += w
        sat[bin] += w * c.s
        value[bin] += w * c.v
    }
    val total = weight.sum()
    val picked = mutableListOf<Int>()
    for (bin in weight.indices.sortedByDescending { weight[it] }) {
        val apart = picked.all { minOf((it - bin).mod(bins), (bin - it).mod(bins)) >= 2 }
        if (weight[bin] > total * 0.02f && apart && picked.size < 6) picked += bin
    }
    // LEDs look paler than a screen, so the colours are made a little stronger.
    val colours = picked.map { Hsv((it + 0.5f) * 360 / bins, (sat[it] / weight[it] * 1.15f).coerceAtMost(1f), (value[it] / weight[it] * 1.1f).coerceIn(0.35f, 1f)) }
    return if (colours.size < 6 && (pale > pixels.size * 0.25f || colours.isEmpty())) colours + Hsv(0f, 0f, 1f) else colours
}

/** Reads the picture on the phone only; nothing is sent anywhere but the chosen colours, to the bulb. */
fun paletteOf(context: Context, picture: Uri): List<Hsv> {
    fun open() = context.contentResolver.openInputStream(picture) ?: throw IOException("The picture could not be opened")
    val size = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    open().use { BitmapFactory.decodeStream(it, null, size) }
    val shrink = BitmapFactory.Options().apply { inSampleSize = (maxOf(size.outWidth, size.outHeight) / 160).coerceAtLeast(1) }
    val small = open().use { BitmapFactory.decodeStream(it, null, shrink) } ?: throw IOException("This picture can't be read")
    return paletteOf(IntArray(small.width * small.height).also { small.getPixels(it, 0, small.width, 0, 0, small.width, small.height) })
}
