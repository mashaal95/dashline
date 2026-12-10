package app.dashline.testing

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import app.dashline.aa.AaVideoDecoder
import java.io.File
import java.nio.ByteBuffer
import kotlin.math.log10

/** A synthetic 800x480 decoded Android Auto frame, in the two plane layouts devices really use. */
class SyntheticFrame(val width: Int = 800, val height: Int = 480, val semiPlanar: Boolean, val rowPadding: Int = 0, val seed: Int = 0) {
    val yRow = width + rowPadding
    private val y = ByteArray(yRow * height)
    private val cW = width / 2
    private val cH = height / 2
    private val chroma: ByteArray
    private val uRow: Int
    private val vOffset: Int

    init {
        for (r in 0 until height) for (c in 0 until width) {
            // Gradient + a road-like diagonal band + fine text-like stripes in one corner.
            var v = (c * 255 / width + r * 64 / height + seed) and 0xff
            if (kotlin.math.abs(c - r * 2 - 100) < 18) v = 235
            if (c in 600..760 && r in 40..90 && (c / 2 + r / 3) % 3 == 0) v = 16
            y[r * yRow + c] = v.toByte()
        }
        if (semiPlanar) {
            uRow = width + rowPadding
            chroma = ByteArray(uRow * cH)
            for (r in 0 until cH) for (c in 0 until cW) {
                chroma[r * uRow + c * 2] = (64 + c * 128 / cW).toByte() // U
                chroma[r * uRow + c * 2 + 1] = (200 - r * 128 / cH).toByte() // V
            }
            vOffset = 1
        } else {
            uRow = cW + rowPadding / 2
            chroma = ByteArray(uRow * cH * 2)
            for (r in 0 until cH) for (c in 0 until cW) {
                chroma[r * uRow + c] = (64 + c * 128 / cW).toByte()
                chroma[uRow * cH + r * uRow + c] = (200 - r * 128 / cH).toByte()
            }
            vOffset = uRow * cH
        }
    }

    /** Fresh planes each call: the decoder consumes the buffers' positions. */
    internal fun planes(): Triple<AaVideoDecoder.Plane, AaVideoDecoder.Plane, AaVideoDecoder.Plane> {
        val pix = if (semiPlanar) 2 else 1
        // As on real devices, a semi-planar U/V plane ends one byte short of a full row pair.
        val uLen = if (semiPlanar) uRow * cH - 1 else uRow * cH
        val u = ByteBuffer.wrap(chroma, 0, uLen).slice()
        val v = ByteBuffer.wrap(chroma, vOffset, uLen).slice()
        return Triple(
            AaVideoDecoder.Plane(ByteBuffer.wrap(y), 1, yRow),
            AaVideoDecoder.Plane(u, pix, uRow),
            AaVideoDecoder.Plane(v, pix, uRow),
        )
    }
}

fun argbToBitmap(argb: IntArray, w: Int, h: Int): Bitmap =
    Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888).apply { setPixels(argb, 0, w, 0, 0, w, h) }

fun Bitmap.argb(): IntArray = IntArray(width * height).also { getPixels(it, 0, width, 0, 0, width, height) }

fun decodeArgb(bytes: ByteArray): Pair<IntArray, Pair<Int, Int>> {
    val bmp = BitmapFactory.decodeByteArray(bytes, 0, bytes.size)!!
    return bmp.argb() to (bmp.width to bmp.height)
}

/** Peak signal-to-noise ratio over RGB, in dB (higher = closer; ~35+ is visually identical). */
fun psnr(a: IntArray, b: IntArray): Double {
    require(a.size == b.size)
    var sum = 0.0
    for (i in a.indices) for (shift in intArrayOf(16, 8, 0)) {
        val d = ((a[i] ushr shift) and 0xff) - ((b[i] ushr shift) and 0xff)
        sum += d * d
    }
    val mse = sum / (a.size * 3)
    return if (mse == 0.0) 99.0 else 10 * log10(255.0 * 255.0 / mse)
}

/** v1 reference pictures, stored as lossless PNG beside the text goldens. */
object ReferenceImages {
    private val dir = File(System.getProperty("dashline.goldenDir") ?: "src/test/resources/golden")
    private val update = System.getProperty("dashline.updateGoldens") == "true"

    fun record(name: String, argb: IntArray, w: Int, h: Int) {
        if (!update) return
        File(dir, "$name.png").outputStream().use { argbToBitmap(argb, w, h).compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    fun load(name: String): IntArray = decodeArgb(File(dir, "$name.png").readBytes()).first
}
