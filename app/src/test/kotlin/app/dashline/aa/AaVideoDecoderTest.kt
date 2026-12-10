package app.dashline.aa

import app.dashline.testing.Golden
import app.dashline.testing.ReferenceImages
import app.dashline.testing.SyntheticFrame
import app.dashline.testing.i420ToNv21
import app.dashline.testing.psnr
import app.dashline.testing.sha256
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.GraphicsMode

/**
 * The frame pipeline's scaler: crop + scale straight to planar I420 (JFIF YCbCr).
 * Fingerprinted as NV21 (the layout the first YUV cut produced) so the golden carries over unchanged.
 *
 * Held to v1: the reference PNGs recorded from v1's RGB pipeline (golden/decoder-*.png) must be
 * reproduced near-losslessly before JPEG. The JPEG step itself (TurboJPEG, or the platform's YUV
 * encoder) only exists on a real device; see androidTest DecoderOnDeviceTest.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class AaVideoDecoderTest {
    private data class Case(val name: String, val frame: SyntheticFrame, val outW: Int, val outH: Int, val crop: Int)

    private val cases = listOf(
        Case("i420-480x240", SyntheticFrame(semiPlanar = false), 480, 240, 0),
        Case("nv12-480x240", SyntheticFrame(semiPlanar = true), 480, 240, 0),
        Case("nv12-padded-480x240", SyntheticFrame(semiPlanar = true, rowPadding = 32), 480, 240, 0),
        Case("i420-padded-480x234", SyntheticFrame(semiPlanar = false, rowPadding = 32), 480, 234, 0),
        Case("nv12-crop120-480x240", SyntheticFrame(semiPlanar = true), 480, 240, 120),
    )

    private fun nv21(decoder: AaVideoDecoder, c: Case): ByteArray {
        decoder.cropRight = c.crop
        val (y, u, v) = c.frame.planes()
        return i420ToNv21(decoder.toI420(c.frame.width, c.frame.height, y, u, v, c.outW, c.outH), c.outW, c.outH)
    }

    /** JFIF YCbCr (NV21, nearest chroma) back to ARGB, for comparing against the v1 references. */
    private fun nv21ToArgb(nv21: ByteArray, w: Int, h: Int): IntArray = IntArray(w * h) { i ->
        val r = i / w; val c = i % w
        val yy = nv21[i].toInt() and 0xff
        val ci = w * h + (r / 2) * w + (c / 2) * 2
        val cr = (nv21[ci].toInt() and 0xff) - 128
        val cb = (nv21[ci + 1].toInt() and 0xff) - 128
        fun clamp(x: Double) = x.toInt().coerceIn(0, 255)
        (0xff shl 24) or (clamp(yy + 1.402 * cr + 0.5) shl 16) or (clamp(yy - 0.344136 * cb - 0.714136 * cr + 0.5) shl 8) or clamp(yy + 1.772 * cb + 0.5)
    }

    @Test
    fun scaledPicture_isStable() {
        val lines = cases.map { c ->
            val out = nv21(AaVideoDecoder(), c)
            assertEquals(c.outW * c.outH * 3 / 2, out.size)
            "${c.name} sha=${out.sha256()}"
        }
        Golden.check("decoder-nv21", lines.joinToString("\n"))
    }

    @Test
    fun scaledPicture_matchesV1BeforeJpeg() {
        for (c in cases) {
            val db = psnr(ReferenceImages.load("decoder-${c.name}"), nv21ToArgb(nv21(AaVideoDecoder(), c), c.outW, c.outH))
            assertTrue("${c.name}: scaled picture vs v1 = $db dB", db >= 38.0)
        }
    }

    @Test
    fun oneDecoder_handlesGeometryChangesBetweenFrames() {
        // Crop, size and layout changes mid-session must give exactly what a fresh decoder gives.
        val shared = AaVideoDecoder()
        for (c in cases + cases.reversed()) assertArrayEquals(c.name, nv21(AaVideoDecoder(), c), nv21(shared, c))
    }

    @Test
    fun layouts_agree() {
        // The same picture in planar, semi-planar and padded layouts scales identically.
        val a = nv21(AaVideoDecoder(), cases[0]); val b = nv21(AaVideoDecoder(), cases[1]); val c = nv21(AaVideoDecoder(), cases[2])
        assertArrayEquals(a, b); assertArrayEquals(a, c)
    }

    @Test
    fun withoutTheNativeLibrary_encoderFallsBackToThePlatform() {
        // JVM tests have no ARM TurboJPEG build: exactly the case the fallback is for.
        JpegEncoder.create().use { assertEquals("platform", it.name) }
    }
}
