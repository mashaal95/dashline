package app.dashline.bench

import android.graphics.Bitmap
import app.dashline.aa.AaVideoDecoder
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer

/**
 * v1's frame pipeline, frozen verbatim from commit 674342d (AaVideoDecoder.toArgb/toJpeg): copy whole
 * planes, scale + YUV->RGB in Kotlin, then Bitmap.compress. Kept only as the benchmark/quality baseline.
 */
internal class V1Encoder(private val outW: Int = 480, private val outH: Int = 240, var quality: Int = 70) {
    var cropRight = 0
    private var y = ByteArray(0)
    private var u = ByteArray(0)
    private var v = ByteArray(0)
    private var argb = IntArray(0)
    private var bitmap: Bitmap? = null
    private val jpeg = ByteArrayOutputStream(64 * 1024)
    private var geometryKey = ""
    private var colY = IntArray(0); private var colY1 = IntArray(0); private var colFx = IntArray(0)
    private var colU = IntArray(0); private var colV = IntArray(0)
    private var rowY = IntArray(0); private var rowFy = IntArray(0); private var rowC = IntArray(0); private var rowCv = IntArray(0)

    fun toJpeg(width: Int, height: Int, yp: AaVideoDecoder.Plane, up: AaVideoDecoder.Plane, vp: AaVideoDecoder.Plane): ByteArray {
        val pixels = toArgb(width, height, yp, up, vp)
        val bmp = bitmap?.takeIf { it.width == outW && it.height == outH }
            ?: Bitmap.createBitmap(outW, outH, Bitmap.Config.ARGB_8888).also { bitmap?.recycle(); bitmap = it }
        bmp.setPixels(pixels, 0, outW, 0, 0, outW, outH)
        jpeg.reset()
        bmp.compress(Bitmap.CompressFormat.JPEG, quality, jpeg)
        return jpeg.toByteArray()
    }

    fun toArgb(width: Int, height: Int, yp: AaVideoDecoder.Plane, up: AaVideoDecoder.Plane, vp: AaVideoDecoder.Plane): IntArray {
        prepareGeometry(width, height, yp.pixelStride, yp.rowStride, up.pixelStride, up.rowStride, vp.pixelStride, vp.rowStride)
        y = copy(yp.buffer, y); u = copy(up.buffer, u); v = copy(vp.buffer, v)
        val yMax = y.size - 1
        if (argb.size != outW * outH) argb = IntArray(outW * outH)
        var i = 0
        for (r in 0 until outH) {
            val a0 = rowY[r]; val b0 = a0 + yp.rowStride; val fy = rowFy[r]; val cRow = rowC[r]; val cRowV = rowCv[r]
            for (c in 0 until outW) {
                val x0 = colY[c]; val x1 = colY1[c]; val fx = colFx[c]
                val p00 = y[a0 + x0].toInt() and 0xff
                val p01 = y[a0 + x1].toInt() and 0xff
                val p10 = y[minOf(b0 + x0, yMax)].toInt() and 0xff
                val p11 = y[minOf(b0 + x1, yMax)].toInt() and 0xff
                val top = (p00 shl 8) + (p01 - p00) * fx
                val bottom = (p10 shl 8) + (p11 - p10) * fx
                val yy = (((top shl 8) + (bottom - top) * fy) shr 16) - 16
                val uu = (u[cRow + colU[c]].toInt() and 0xff) - 128
                val vv = (v[cRowV + colV[c]].toInt() and 0xff) - 128
                val l = 1192 * (if (yy < 0) 0 else yy)
                val red = clamp((l + 1634 * vv) shr 10)
                val green = clamp((l - 833 * vv - 400 * uu) shr 10)
                val blue = clamp((l + 2066 * uu) shr 10)
                argb[i++] = (0xff shl 24) or (red shl 16) or (green shl 8) or blue
            }
        }
        return argb
    }

    private fun prepareGeometry(width: Int, height: Int, yPix: Int, yRow: Int, uPix: Int, uRow: Int, vPix: Int, vRow: Int) {
        val key = "${width}x${height}|$outW x$outH|$cropRight|$yPix,$yRow,$uPix,$uRow,$vPix,$vRow"
        if (key == geometryKey) return
        geometryKey = key
        val contentW = width - AaVideoDecoder.WIDTH_MARGIN
        val contentH = height - AaVideoDecoder.HEIGHT_MARGIN
        val srcW = (contentW - cropRight).coerceIn(contentW / 2, contentW) and 1.inv()
        val srcH = (srcW * outH / outW).coerceAtMost(contentH) and 1.inv()
        val left = AaVideoDecoder.WIDTH_MARGIN / 2
        val top = AaVideoDecoder.HEIGHT_MARGIN / 2 + (contentH - srcH) / 2
        colY = IntArray(outW); colY1 = IntArray(outW); colFx = IntArray(outW); colU = IntArray(outW); colV = IntArray(outW)
        for (c in 0 until outW) {
            val sx = ((c + 0.5f) * srcW / outW - 0.5f).coerceIn(0f, (srcW - 1).toFloat())
            val x0 = sx.toInt(); val x1 = minOf(x0 + 1, srcW - 1)
            colY[c] = (left + x0) * yPix; colY1[c] = (left + x1) * yPix; colFx[c] = ((sx - x0) * 256).toInt()
            val xc = (left + (sx + 0.5f).toInt()) / 2
            colU[c] = xc * uPix; colV[c] = xc * vPix
        }
        rowY = IntArray(outH); rowFy = IntArray(outH); rowC = IntArray(outH); rowCv = IntArray(outH)
        for (r in 0 until outH) {
            val sy = ((r + 0.5f) * srcH / outH - 0.5f).coerceIn(0f, (srcH - 1).toFloat())
            val y0 = sy.toInt()
            rowY[r] = (top + y0) * yRow; rowFy[r] = ((sy - y0) * 256).toInt()
            val yc = (top + (sy + 0.5f).toInt()) / 2
            rowC[r] = yc * uRow; rowCv[r] = yc * vRow
        }
    }

    private fun clamp(x: Int) = if (x < 0) 0 else if (x > 255) 255 else x

    private fun copy(buffer: ByteBuffer, reuse: ByteArray): ByteArray {
        val dst = if (reuse.size == buffer.remaining()) reuse else ByteArray(buffer.remaining())
        buffer.get(dst)
        return dst
    }
}
