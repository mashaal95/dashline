package app.dashline.aa

import app.dashline.testing.Golden
import app.dashline.testing.ReferenceImages
import app.dashline.testing.SyntheticFrame
import app.dashline.testing.decodeArgb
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
 * Fingerprints the v1 frame pipeline: crop + bilinear scale + YUV->RGB, pixel-exact, for both plane
 * layouts, padded strides, both dash sizes and the right-edge crop. Also records reference PNGs so a
 * new encoder can be held to "looks the same" (PSNR) rather than "same bytes".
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

    private fun argb(decoder: AaVideoDecoder, c: Case): IntArray {
        decoder.cropRight = c.crop
        val (y, u, v) = c.frame.planes()
        return decoder.toArgb(c.frame.width, c.frame.height, y, u, v, c.outW, c.outH).copyOf()
    }

    @Test
    fun scaledPixels_areStable() {
        val lines = cases.map { c ->
            val pixels = argb(AaVideoDecoder(), c)
            assertEquals(c.outW * c.outH, pixels.size)
            ReferenceImages.record("decoder-${c.name}", pixels, c.outW, c.outH)
            val probes = listOf(0, c.outW / 2, c.outW * c.outH / 2 + 7, pixels.size - 1).joinToString(" ") { "%08x".format(pixels[it]) }
            "${c.name} sha=${pixels.sha256()} probes=$probes"
        }
        Golden.check("decoder-pixels", lines.joinToString("\n"))
    }

    @Test
    fun oneDecoder_handlesGeometryChangesBetweenFrames() {
        // Crop, size and layout changes mid-session must give exactly what a fresh decoder gives.
        val shared = AaVideoDecoder()
        for (c in cases + cases.reversed()) assertArrayEquals(c.name, argb(AaVideoDecoder(), c), argb(shared, c))
    }

    @Test
    fun jpeg_isDashSized_andCloseToTheScaledPicture() {
        val lines = cases.map { c ->
            val decoder = AaVideoDecoder().apply { outputWidth = c.outW; outputHeight = c.outH; cropRight = c.crop }
            val reference = argb(decoder, c)
            val (y, u, v) = c.frame.planes()
            val jpeg = decoder.toJpeg(c.frame.width, c.frame.height, y, u, v)
            val (pixels, size) = decodeArgb(jpeg)
            assertEquals(c.outW to c.outH, size)
            val db = psnr(reference, pixels)
            assertTrue("${c.name}: JPEG q70 PSNR $db dB", db > 30.0)
            "${c.name} q70 psnr>=30 size<=${(jpeg.size / 4096 + 1) * 4}KB"
        }
        Golden.check("decoder-jpeg", lines.joinToString("\n"))
    }
}
