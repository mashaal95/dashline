package app.dashline.bench

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.Build
import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import app.dashline.aa.AaVideoDecoder
import app.dashline.aa.JpegEncoder
import app.dashline.testing.SyntheticFrame
import app.dashline.testing.argb
import app.dashline.testing.decodeArgb
import app.dashline.testing.psnr
import app.dashline.turbojpeg.TurboJpeg
import org.junit.Test
import org.junit.runner.RunWith
import java.io.ByteArrayOutputStream

/**
 * Per-frame cost of turning one decoded 800x480 frame into the dash's 480x240 JPEG (q70), on device:
 *   A  v1:        whole-plane copy, Kotlin YUV->RGB scale, Bitmap.compress
 *   C  shipping:  row-range copy, Kotlin scale to I420, TurboJPEG with optimised Huffman tables
 *   B  fallback:  the same scale, YuvImage.compressToJpeg (used where TurboJPEG is missing)
 * plus each stage alone on a prepared picture. Rounds are interleaved so heat and clock changes
 * hit every pipeline alike. Results: `adb logcat -s DashlineBench`.
 */
@RunWith(AndroidJUnit4::class)
class EncoderBenchmark {
    private val w = 480
    private val h = 240
    private val quality = 70
    private val frame = SyntheticFrame(semiPlanar = true) // most phones' decoders output NV12

    private class Series(val name: String) {
        val ns = ArrayList<Long>()
        var bytes = 0
        var db = 0.0
        fun line(): String {
            val s = ns.sorted()
            fun pct(p: Double) = s[((s.size - 1) * p).toInt()] / 1e6
            return "%-26s median %6.2f ms  p90 %6.2f ms  min %6.2f ms  %6d B  %s".format(
                name, pct(0.5), pct(0.9), s.first() / 1e6, bytes, if (db > 0) "%.2f dB".format(db) else "")
        }
    }

    private fun log(s: String) = Log.i("DashlineBench", s)

    @Test
    fun encoders() {
        val reference = InstrumentationRegistry.getInstrumentation().context.assets
            .open("decoder-nv12-480x240.png").use { BitmapFactory.decodeStream(it)!!.argb() }

        val v1 = V1Encoder(w, h, quality)
        val decoder = AaVideoDecoder().apply { outputWidth = w; outputHeight = h; jpegQuality = quality }
        val shipping = JpegEncoder.create()
        check(shipping.name == "turbojpeg") { "expected TurboJPEG on device, got ${shipping.name}" }
        val platform = JpegEncoder.Platform()
        val turbo = TurboJpeg()

        // Prepared inputs for the stage-only series.
        val (py, pu, pv) = frame.planes()
        val argbPrepared = v1.toArgb(frame.width, frame.height, py, pu, pv).copyOf()
        val bitmap = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888).apply { setPixels(argbPrepared, 0, w, 0, 0, w, h) }
        val (qy, qu, qv) = frame.planes()
        val i420Prepared = decoder.toI420(frame.width, frame.height, qy, qu, qv, w, h).copyOf()
        val out = ByteArrayOutputStream(64 * 1024)

        val runs: List<Pair<Series, () -> ByteArray>> = listOf(
            Series("A v1 full") to {
                val (y, u, v) = frame.planes(); v1.toJpeg(frame.width, frame.height, y, u, v)
            },
            Series("C shipping full (turbo)") to {
                val (y, u, v) = frame.planes(); decoder.toJpeg(frame.width, frame.height, y, u, v, shipping)
            },
            Series("B fallback full (YuvImage)") to {
                val (y, u, v) = frame.planes(); decoder.toJpeg(frame.width, frame.height, y, u, v, platform)
            },
            Series("  scale only: v1 RGB") to {
                val (y, u, v) = frame.planes(); v1.toArgb(frame.width, frame.height, y, u, v); ByteArray(0)
            },
            Series("  scale only: new I420") to {
                val (y, u, v) = frame.planes(); decoder.toI420(frame.width, frame.height, y, u, v, w, h); ByteArray(0)
            },
            Series("  encode only: Bitmap") to {
                out.reset(); bitmap.compress(Bitmap.CompressFormat.JPEG, quality, out); out.toByteArray()
            },
            Series("  encode only: Turbo opt") to { turbo.compress(i420Prepared, w, h, quality, optimize = true) },
            Series("  encode only: Turbo std") to { turbo.compress(i420Prepared, w, h, quality, optimize = false) },
            Series("  encode only: YuvImage") to { platform.encode(i420Prepared, w, h, quality) },
        )

        // Frame size (= Bluetooth time) and fidelity across the quality range.
        for (q in listOf(50, 60, 70, 80, 90)) {
            fun point(jpeg: ByteArray) = "%5d B %.2f dB".format(jpeg.size, psnr(reference, decodeArgb(jpeg).first))
            val (a1, a2, a3) = frame.planes()
            val old = V1Encoder(w, h, q).toJpeg(frame.width, frame.height, a1, a2, a3)
            val tjOpt = turbo.compress(i420Prepared, w, h, q, optimize = true)
            val yuv = platform.encode(i420Prepared, w, h, q)
            log("size q$q  v1 ${point(old)} | shipping turbo ${point(tjOpt)} | fallback YuvImage ${point(yuv)}")
        }

        // Warm up (JIT, caches), then interleaved measured rounds.
        repeat(3) { runs.forEach { (_, run) -> repeat(40) { run() } } }
        repeat(ROUNDS) {
            for ((series, run) in runs) repeat(PER_ROUND) {
                val t0 = System.nanoTime()
                val jpeg = run()
                series.ns += System.nanoTime() - t0
                series.bytes = jpeg.size
            }
        }
        for ((series, run) in runs) {
            val jpeg = run()
            if (jpeg.isNotEmpty()) series.db = psnr(reference, decodeArgb(jpeg).first)
        }
        turbo.close(); shipping.close(); platform.close()

        val soc = if (Build.VERSION.SDK_INT >= 31) " (${Build.SOC_MANUFACTURER} ${Build.SOC_MODEL})" else ""
        val debuggable = InstrumentationRegistry.getInstrumentation().targetContext.applicationInfo.flags and android.content.pm.ApplicationInfo.FLAG_DEBUGGABLE != 0
        log("device ${Build.MANUFACTURER} ${Build.MODEL}$soc Android ${Build.VERSION.RELEASE}; app debuggable=$debuggable")
        log("480x240 q$quality, ${ROUNDS * PER_ROUND} samples each; PSNR vs the v1 reference picture")
        runs.forEach { (s, _) -> log(s.line()) }
    }

    private companion object {
        const val ROUNDS = 10
        const val PER_ROUND = 50
    }
}
