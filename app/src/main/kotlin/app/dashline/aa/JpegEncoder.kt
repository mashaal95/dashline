package app.dashline.aa

import android.graphics.ImageFormat
import android.graphics.Rect
import android.graphics.YuvImage
import android.util.Log
import app.dashline.turbojpeg.TurboJpeg
import java.io.ByteArrayOutputStream
import java.io.Closeable

/** Encodes one planar I420 dash frame (full-range JFIF YCbCr) as a 4:2:0 JPEG. One per thread. */
internal interface JpegEncoder : Closeable {
    val name: String
    fun encode(i420: ByteArray, width: Int, height: Int, quality: Int): ByteArray

    companion object {
        /** TurboJPEG where its native library is present (every ARM phone), else the platform encoder. */
        fun create(): JpegEncoder =
            if (TurboJpeg.isAvailable) runCatching { Turbo() }.getOrElse { Log.w(TAG, "aa: TurboJPEG unusable", it); Platform() }
            else Platform()
    }

    /**
     * libjpeg-turbo with per-image (optimised) Huffman tables: the same quantisation as the platform
     * encoder but ~10% smaller frames, so less Bluetooth time per frame. Falls back to [Platform] for
     * good if it ever fails.
     */
    class Turbo : JpegEncoder {
        private val turbo = TurboJpeg()
        private var fallback: Platform? = null
        override val name get() = if (fallback == null) "turbojpeg" else "platform (turbojpeg failed)"

        override fun encode(i420: ByteArray, width: Int, height: Int, quality: Int): ByteArray {
            fallback?.let { return it.encode(i420, width, height, quality) }
            return try {
                turbo.compress(i420, width, height, quality, optimize = true)
            } catch (e: RuntimeException) {
                Log.w(TAG, "aa: TurboJPEG failed; using the platform encoder from now on", e)
                Platform().also { fallback = it }.encode(i420, width, height, quality)
            }
        }

        override fun close() = turbo.close()
    }

    /** The platform's YUV encoder (YuvImage, NV21 in). Standard Huffman tables. */
    class Platform : JpegEncoder {
        private var nv21 = ByteArray(0)
        private val out = ByteArrayOutputStream(64 * 1024)
        override val name get() = "platform"

        override fun encode(i420: ByteArray, width: Int, height: Int, quality: Int): ByteArray {
            val ySize = width * height
            val cSize = ySize / 4
            if (nv21.size != ySize + 2 * cSize) nv21 = ByteArray(ySize + 2 * cSize)
            System.arraycopy(i420, 0, nv21, 0, ySize)
            var o = ySize
            for (i in 0 until cSize) {
                nv21[o++] = i420[ySize + cSize + i] // V
                nv21[o++] = i420[ySize + i] // U
            }
            out.reset()
            YuvImage(nv21, ImageFormat.NV21, width, height, null).compressToJpeg(Rect(0, 0, width, height), quality, out)
            return out.toByteArray()
        }

        override fun close() {}
    }
}

private const val TAG = "Dashline"
