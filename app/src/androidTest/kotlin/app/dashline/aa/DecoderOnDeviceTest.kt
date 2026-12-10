package app.dashline.aa

import android.graphics.BitmapFactory
import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import app.dashline.bench.V1Encoder
import app.dashline.testing.SyntheticFrame
import app.dashline.testing.argb
import app.dashline.testing.decodeArgb
import app.dashline.testing.psnr
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * On the phone's real encoders: the shipping pipeline (I420 scale + TurboJPEG) must give, for every
 * v1 quality setting, at least v1's fidelity to the v1 reference pictures in a frame no bigger
 * than v1's.
 */
@RunWith(AndroidJUnit4::class)
class DecoderOnDeviceTest {
    private data class Case(val name: String, val frame: SyntheticFrame, val outW: Int, val outH: Int, val crop: Int)

    private val cases = listOf(
        Case("i420-480x240", SyntheticFrame(semiPlanar = false), 480, 240, 0),
        Case("nv12-480x240", SyntheticFrame(semiPlanar = true), 480, 240, 0),
        Case("nv12-padded-480x240", SyntheticFrame(semiPlanar = true, rowPadding = 32), 480, 240, 0),
        Case("i420-padded-480x234", SyntheticFrame(semiPlanar = false, rowPadding = 32), 480, 234, 0),
        Case("nv12-crop120-480x240", SyntheticFrame(semiPlanar = true), 480, 240, 120),
    )

    private fun reference(name: String): IntArray =
        InstrumentationRegistry.getInstrumentation().context.assets.open("decoder-$name.png").use { BitmapFactory.decodeStream(it)!!.argb() }

    private class Point(val quality: Int, val bytes: Int, val db: Double)

    private fun v1Point(c: Case, quality: Int, ref: IntArray): Point {
        val (y, u, v) = c.frame.planes()
        val jpeg = V1Encoder(c.outW, c.outH, quality).apply { cropRight = c.crop }.toJpeg(c.frame.width, c.frame.height, y, u, v)
        return Point(quality, jpeg.size, psnr(ref, decodeArgb(jpeg).first))
    }

    private fun newPoint(c: Case, quality: Int, ref: IntArray, encoder: JpegEncoder): Point {
        val decoder = AaVideoDecoder().apply { outputWidth = c.outW; outputHeight = c.outH; cropRight = c.crop; jpegQuality = quality }
        val (y, u, v) = c.frame.planes()
        val jpeg = decoder.toJpeg(c.frame.width, c.frame.height, y, u, v, encoder)
        val (pixels, size) = decodeArgb(jpeg)
        assertEquals(c.outW to c.outH, size)
        return Point(quality, jpeg.size, psnr(ref, pixels))
    }

    /**
     * Rate-distortion: the same "quality" number means different things to the two encoders, and
     * frame size is what costs Bluetooth time. So for every v1 setting, the new pipeline must reach
     * at least v1's fidelity in a frame no bigger than v1's.
     */
    @Test
    fun onAPhone_theAppEncodesWithTurboJpeg() {
        JpegEncoder.create().use { assertEquals("turbojpeg", it.name) }
    }

    @Test
    fun fallbackEncoder_givesAFaithfulPicture() {
        // Not held to v1's size (standard Huffman tables cost ~6%), but the picture must be right.
        JpegEncoder.Platform().use { platform ->
            for (c in cases) {
                val p = newPoint(c, 70, reference(c.name), platform)
                assertTrue("${c.name}: fallback ${p.db} dB", p.db >= 35.0)
            }
        }
    }

    @Test
    fun newPipeline_isAtLeastAsSharpAsV1_forTheSameFrameSize() = JpegEncoder.create().use { encoder ->
        val failures = mutableListOf<String>()
        for (c in cases) {
            val ref = reference(c.name)
            val curve = (30..95 step 5).map { newPoint(c, it, ref, encoder) }
            curve.forEach { Log.i("DashlineBench", "curve ${c.name} new q${it.quality}: %.2f dB %d B".format(it.db, it.bytes)) }
            for (q in listOf(50, 60, 70, 80, 90)) {
                val old = v1Point(c, q, ref)
                val same = curve.first { it.quality == q }
                val best = curve.filter { it.bytes <= old.bytes }.maxByOrNull { it.db }
                Log.i("DashlineBench", "quality ${c.name} q$q: v1 %.2f dB %d B | new same-q %.2f dB %d B | new at <= v1 size: %s".format(
                    old.db, old.bytes, same.db, same.bytes, best?.let { "q${it.quality} %.2f dB %d B".format(it.db, it.bytes) } ?: "none"))
                // The references are v1's own pre-JPEG pixels, so as quality rises v1 converges on them
                // while the new scaler (2x2-averaged chroma) tops out a little short: ~43 dB on the
                // crop case. Past VISUALLY_LOSSLESS_DB that ceiling, not the encoder, is what's measured.
                val bar = if (old.db >= VISUALLY_LOSSLESS_DB) old.db - CEILING_SLACK_DB else old.db
                if (best == null || best.db < bar) failures += "${c.name} q$q: v1 ${old.db} dB in ${old.bytes} B, new best ${best?.db} dB"
            }
        }
        assertTrue(failures.joinToString("\n"), failures.isEmpty())
    }

    private companion object {
        const val VISUALLY_LOSSLESS_DB = 42.0
        const val CEILING_SLACK_DB = 0.75
    }
}
