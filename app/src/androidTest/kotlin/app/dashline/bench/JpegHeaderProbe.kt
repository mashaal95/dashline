package app.dashline.bench

import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.dashline.aa.AaVideoDecoder
import app.dashline.aa.JpegEncoder
import app.dashline.testing.SyntheticFrame
import org.junit.Test
import org.junit.runner.RunWith

/** Diagnostic: how each platform encoder configures its JPEG (sampling, tables, markers). */
@RunWith(AndroidJUnit4::class)
class JpegHeaderProbe {
    private fun describe(jpeg: ByteArray): String {
        val out = StringBuilder()
        var i = 2
        var dhtBytes = 0
        var dqt = 0
        while (i + 4 <= jpeg.size && jpeg[i] == 0xff.toByte()) {
            val marker = jpeg[i + 1].toInt() and 0xff
            val len = ((jpeg[i + 2].toInt() and 0xff) shl 8) or (jpeg[i + 3].toInt() and 0xff)
            when (marker) {
                0xc0, 0xc1, 0xc2 -> {
                    out.append("SOF%x ".format(marker))
                    val n = jpeg[i + 9].toInt()
                    for (k in 0 until n) {
                        val s = jpeg[i + 11 + k * 3].toInt() and 0xff
                        out.append("c$k=${s shr 4}x${s and 15} ")
                    }
                }
                0xc4 -> dhtBytes += len
                0xdb -> { dqt++; out.append("DQT[q0..3=${(0 until 4).joinToString(",") { (jpeg[i + 5 + it].toInt() and 0xff).toString() }}] ") }
                0xe0 -> out.append("APP0 ")
                0xda -> { out.append("DHT=${dhtBytes}B "); out.append("scan=${jpeg.size - i}B"); return out.toString() }
                else -> out.append("M%x ".format(marker))
            }
            i += 2 + len
        }
        return out.toString()
    }

    @Test
    fun headers() {
        val frame = SyntheticFrame(semiPlanar = true)
        for (q in listOf(50, 70, 90)) {
            val (y, u, v) = frame.planes()
            val old = V1Encoder(480, 240, q).toJpeg(frame.width, frame.height, y, u, v)
            val (y2, u2, v2) = frame.planes()
            val new = JpegEncoder.create().use { AaVideoDecoder().apply { jpegQuality = q }.toJpeg(frame.width, frame.height, y2, u2, v2, it) }
            Log.i("DashlineBench", "hdr q$q v1  ${old.size}B ${describe(old)}")
            Log.i("DashlineBench", "hdr q$q new ${new.size}B ${describe(new)}")
        }
    }
}
