package app.dashline.aa

import android.graphics.Bitmap
import android.media.Image
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaFormat
import android.os.SystemClock
import android.util.Log
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer

/**
 * Decodes Android Auto's H.264 stream and keeps the newest picture as a dash-sized JPEG.
 *
 * Android Auto renders 800x480 with [HEIGHT_MARGIN] rows of margin, so its content is the dash's
 * 2:1 shape. The picture is converted from YUV straight at the dash's size with a bilinear filter:
 * ~115k pixels per frame instead of converting all 320k and scaling a second bitmap, into one
 * reused bitmap and buffer, so a frame makes almost no garbage.
 */
class AaVideoDecoder {
    @Volatile var outputWidth = 480
    @Volatile var outputHeight = 240
    /** Pixels cut off the right of Android Auto's content (its app bar); applied on the next frame. */
    @Volatile var cropRight = 0
    @Volatile var jpegQuality = 70
    /** Minimum gap between converted frames; the bike never takes more than this rate. */
    @Volatile var convertIntervalMs = 66L

    @Volatile private var latest: ByteArray? = null
    @Volatile private var codec: MediaCodec? = null
    private var drainThread: Thread? = null
    private var lastConvertMs = 0L
    private var frames = 0

    // Conversion state, touched only by the drain thread.
    private var y = ByteArray(0)
    private var u = ByteArray(0)
    private var v = ByteArray(0)
    private var argb = IntArray(0)
    private var bitmap: Bitmap? = null
    private val jpeg = ByteArrayOutputStream(64 * 1024)
    private var geometryKey = ""
    private var colY = IntArray(0)
    private var colY1 = IntArray(0)
    private var colFx = IntArray(0)
    private var colU = IntArray(0)
    private var colV = IntArray(0)
    private var rowY = IntArray(0)
    private var rowFy = IntArray(0)
    private var rowC = IntArray(0)
    private var rowCv = IntArray(0)

    /** The newest picture while projecting. Android Auto only sends frames when the screen changes. */
    fun latestFrame(): ByteArray? = if (codec != null) latest else null

    @Synchronized
    fun start() {
        if (codec != null) return
        val format = MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC, WIDTH, HEIGHT).apply {
            setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420Flexible)
            // Ask for the decoder's low-latency mode where supported (Android 11+): a frame out per frame in.
            setInteger(MediaFormat.KEY_LOW_LATENCY, 1)
        }
        val c = MediaCodec.createDecoderByType(MediaFormat.MIMETYPE_VIDEO_AVC)
        c.configure(format, null, null, 0)
        c.start()
        codec = c
        frames = 0
        drainThread = Thread({ drain(c) }, "aa-video").apply { isDaemon = true; start() }
        Log.i(TAG, "aa: decoder ${c.name} started")
    }

    @Synchronized
    fun stop() {
        val c = codec ?: return
        codec = null
        drainThread?.interrupt()
        drainThread = null
        runCatching { c.stop() }
        runCatching { c.release() }
        latest = null
    }

    /** Queues one access unit (or SPS/PPS when [config]); drops it if the decoder is busy. */
    fun feed(data: ByteArray, offset: Int, config: Boolean) {
        val c = codec ?: return
        try {
            val index = c.dequeueInputBuffer(INPUT_TIMEOUT_US)
            if (index < 0) return
            val buffer = c.getInputBuffer(index) ?: return
            val length = data.size - offset
            buffer.clear()
            buffer.put(data, offset, length)
            val flags = if (config) MediaCodec.BUFFER_FLAG_CODEC_CONFIG else 0
            c.queueInputBuffer(index, 0, length, SystemClock.elapsedRealtimeNanos() / 1000, flags)
        } catch (e: IllegalStateException) {
            Log.w(TAG, "aa: decoder rejected input", e)
        }
    }

    private fun drain(c: MediaCodec) {
        val info = MediaCodec.BufferInfo()
        while (!Thread.currentThread().isInterrupted && codec === c) {
            val index = try {
                c.dequeueOutputBuffer(info, OUTPUT_TIMEOUT_US)
            } catch (e: IllegalStateException) {
                return
            }
            if (index < 0) continue
            val now = SystemClock.elapsedRealtime()
            try {
                if (now - lastConvertMs >= convertIntervalMs) {
                    lastConvertMs = now
                    c.getOutputImage(index)?.use { image ->
                        latest = toJpeg(image)
                        if (frames++ == 0) Log.i(TAG, "aa: first video frame ${image.width}x${image.height}")
                    }
                }
            } catch (t: Throwable) {
                Log.w(TAG, "aa: frame conversion failed", t)
            } finally {
                runCatching { c.releaseOutputBuffer(index, false) }
            }
        }
    }

    /** One plane of a YUV420 frame, as [Image.Plane] reports it. */
    internal class Plane(val buffer: ByteBuffer, val pixelStride: Int, val rowStride: Int)

    private fun toJpeg(image: Image): ByteArray {
        val (yp, up, vp) = image.planes
        return toJpeg(
            image.width, image.height,
            Plane(yp.buffer, yp.pixelStride, yp.rowStride),
            Plane(up.buffer, up.pixelStride, up.rowStride),
            Plane(vp.buffer, vp.pixelStride, vp.rowStride),
        )
    }

    /** The dash JPEG for one decoded frame. Split from [Image] so tests can feed synthetic planes. */
    internal fun toJpeg(width: Int, height: Int, yp: Plane, up: Plane, vp: Plane): ByteArray {
        val outW = outputWidth
        val outH = outputHeight
        val pixels = toArgb(width, height, yp, up, vp, outW, outH)
        val bmp = bitmap?.takeIf { it.width == outW && it.height == outH }
            ?: Bitmap.createBitmap(outW, outH, Bitmap.Config.ARGB_8888).also { bitmap?.recycle(); bitmap = it }
        bmp.setPixels(pixels, 0, outW, 0, 0, outW, outH)
        jpeg.reset()
        bmp.compress(Bitmap.CompressFormat.JPEG, jpegQuality, jpeg)
        return jpeg.toByteArray()
    }

    /** Crops, scales (bilinear luma) and converts to ARGB at the dash's size. */
    internal fun toArgb(width: Int, height: Int, yp: Plane, up: Plane, vp: Plane, outW: Int, outH: Int): IntArray {
        prepareGeometry(width, height, outW, outH, yp.pixelStride, yp.rowStride, up.pixelStride, up.rowStride, vp.pixelStride, vp.rowStride)
        y = copy(yp.buffer, y); u = copy(up.buffer, u); v = copy(vp.buffer, v)
        val yMax = y.size - 1
        if (argb.size != outW * outH) argb = IntArray(outW * outH)
        var i = 0
        for (r in 0 until outH) {
            val a0 = rowY[r]
            val b0 = a0 + yp.rowStride
            val fy = rowFy[r]
            val cRow = rowC[r]
            val cRowV = rowCv[r]
            for (c in 0 until outW) {
                val x0 = colY[c]
                val x1 = colY1[c]
                val fx = colFx[c]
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

    /** Maps each output pixel to its source pixels; rebuilt only when the crop or sizes change. */
    private fun prepareGeometry(
        width: Int, height: Int, outW: Int, outH: Int,
        yPix: Int, yRow: Int, uPix: Int, uRow: Int, vPix: Int, vRow: Int,
    ) {
        val key = "${width}x${height}|$outW x$outH|$cropRight|$yPix,$yRow,$uPix,$uRow,$vPix,$vRow"
        if (key == geometryKey) return
        geometryKey = key
        val contentW = width - WIDTH_MARGIN
        val contentH = height - HEIGHT_MARGIN
        // Hiding the right edge keeps the dash's shape by trimming top and bottom to match.
        val srcW = (contentW - cropRight).coerceIn(contentW / 2, contentW) and 1.inv()
        val srcH = (srcW * outH / outW).coerceAtMost(contentH) and 1.inv()
        val left = WIDTH_MARGIN / 2
        val top = HEIGHT_MARGIN / 2 + (contentH - srcH) / 2

        colY = IntArray(outW); colY1 = IntArray(outW); colFx = IntArray(outW); colU = IntArray(outW); colV = IntArray(outW)
        for (c in 0 until outW) {
            val sx = ((c + 0.5f) * srcW / outW - 0.5f).coerceIn(0f, (srcW - 1).toFloat())
            val x0 = sx.toInt()
            val x1 = minOf(x0 + 1, srcW - 1)
            colY[c] = (left + x0) * yPix
            colY1[c] = (left + x1) * yPix
            colFx[c] = ((sx - x0) * 256).toInt()
            val xc = (left + (sx + 0.5f).toInt()) / 2
            colU[c] = xc * uPix
            colV[c] = xc * vPix
        }
        rowY = IntArray(outH); rowFy = IntArray(outH); rowC = IntArray(outH); rowCv = IntArray(outH)
        for (r in 0 until outH) {
            val sy = ((r + 0.5f) * srcH / outH - 0.5f).coerceIn(0f, (srcH - 1).toFloat())
            val y0 = sy.toInt()
            rowY[r] = (top + y0) * yRow
            rowFy[r] = ((sy - y0) * 256).toInt()
            val yc = (top + (sy + 0.5f).toInt()) / 2
            rowC[r] = yc * uRow
            rowCv[r] = yc * vRow
        }
    }

    private fun clamp(x: Int) = if (x < 0) 0 else if (x > 255) 255 else x

    private fun copy(buffer: ByteBuffer, reuse: ByteArray): ByteArray {
        val dst = if (reuse.size == buffer.remaining()) reuse else ByteArray(buffer.remaining())
        buffer.get(dst)
        return dst
    }

    companion object {
        private const val TAG = "Dashline"
        const val WIDTH = 800
        const val HEIGHT = 480
        const val WIDTH_MARGIN = 0
        const val HEIGHT_MARGIN = 80 // 800x400 content = the dash's 2:1
        private const val INPUT_TIMEOUT_US = 20_000L
        private const val OUTPUT_TIMEOUT_US = 50_000L
    }
}
