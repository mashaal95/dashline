package app.dashline.turbojpeg

import java.io.Closeable

/**
 * TurboJPEG (libjpeg-turbo, NEON) compressor for planar I420 frames. One instance per thread.
 * Check [isAvailable] first: the native library only ships for ARM, and JVM tests have none.
 */
class TurboJpeg : Closeable {
    private var handle = nativeCreate().also { check(it != 0L) { "tj3Init failed" } }
    private var out = ByteArray(0)

    /**
     * Encodes [i420] (Y, U, V planes tightly packed, even [width] and [height]) as 4:2:0 and returns
     * the JPEG's exact bytes. [optimize] builds per-image Huffman tables: ~10% smaller frames.
     */
    fun compress(
        i420: ByteArray, width: Int, height: Int, quality: Int,
        optimize: Boolean = true, fastDct: Boolean = false,
    ): ByteArray {
        check(handle != 0L) { "closed" }
        require(width > 0 && height > 0 && width % 2 == 0 && height % 2 == 0) { "need even size: ${width}x$height" }
        val need = nativeBufferSize(width, height).toInt()
        if (out.size < need) out = ByteArray(need)
        val n = nativeCompressI420(handle, i420, width, height, quality, fastDct, optimize, out)
        check(n > 0) { "TurboJPEG compress failed" }
        return out.copyOf(n)
    }

    override fun close() {
        if (handle != 0L) nativeDestroy(handle)
        handle = 0L
    }

    companion object {
        /** Whether the native library loaded. Safe to call anywhere; never throws. */
        val isAvailable: Boolean by lazy {
            try {
                System.loadLibrary("dashline_turbojpeg"); true
            } catch (t: Throwable) {
                false
            }
        }

        @JvmStatic private external fun nativeCreate(): Long
        @JvmStatic private external fun nativeDestroy(handle: Long)
        @JvmStatic private external fun nativeBufferSize(width: Int, height: Int): Long
        @JvmStatic private external fun nativeCompressI420(
            handle: Long, i420: ByteArray, width: Int, height: Int, quality: Int,
            fastDct: Boolean, optimize: Boolean, out: ByteArray,
        ): Int
    }
}
