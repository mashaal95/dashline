package app.dashline.aa

import android.media.Image
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaFormat
import android.os.SystemClock
import android.util.Log
import java.nio.ByteBuffer

/**
 * Decodes Android Auto's H.264 stream and keeps the newest picture as a dash-sized JPEG.
 *
 * Android Auto renders 800x480 with [HEIGHT_MARGIN] rows of margin, so its content is the dash's
 * 2:1 shape. Each frame is cropped and scaled straight from the decoder's YUV planes into a reused
 * dash-sized I420 buffer (bilinear luma, 2x2-averaged chroma) and encoded as YUV by [JpegEncoder]
 * (TurboJPEG, else the platform encoder), so no pixel is ever converted to RGB and back. Only the
 * source rows the crop actually uses are copied out of the decoder.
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
    private var i420 = ByteArray(0)
    private var geometryKey = ""
    // Source rows [first, end) of each plane that the crop uses, as byte offsets into its buffer.
    private var yStart = 0; private var yEnd = 0
    private var uStart = 0; private var uEnd = 0
    private var vStart = 0; private var vEnd = 0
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
        // Owned by this thread, so a stop() racing an encode can never free it underneath.
        JpegEncoder.create().use { encoder ->
            Log.i(TAG, "aa: JPEG encoder ${encoder.name}")
            drain(c, encoder)
        }
    }

    private fun drain(c: MediaCodec, encoder: JpegEncoder) {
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
                        latest = toJpeg(image, encoder)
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

    private fun toJpeg(image: Image, encoder: JpegEncoder): ByteArray {
        val (yp, up, vp) = image.planes
        return toJpeg(
            image.width, image.height,
            Plane(yp.buffer, yp.pixelStride, yp.rowStride),
            Plane(up.buffer, up.pixelStride, up.rowStride),
            Plane(vp.buffer, vp.pixelStride, vp.rowStride),
            encoder,
        )
    }

    /** The dash JPEG for one decoded frame. Split from [Image] so tests can feed synthetic planes. */
    internal fun toJpeg(width: Int, height: Int, yp: Plane, up: Plane, vp: Plane, encoder: JpegEncoder): ByteArray {
        val outW = outputWidth
        val outH = outputHeight
        return encoder.encode(toI420(width, height, yp, up, vp, outW, outH), outW, outH, jpegQuality)
    }

    /**
     * Crops and scales to [outW]x[outH] planar I420 (full-range JFIF YCbCr, which is what a JPEG holds):
     * bilinear luma as v1 did, chroma averaged over each 2x2 block, video range expanded to full.
     * The returned array is reused by the next call.
     */
    internal fun toI420(width: Int, height: Int, yp: Plane, up: Plane, vp: Plane, outW: Int, outH: Int): ByteArray {
        require(outW % 2 == 0 && outH % 2 == 0) { "dash size must be even: ${outW}x$outH" }
        prepareGeometry(width, height, outW, outH, yp.pixelStride, yp.rowStride, up.pixelStride, up.rowStride, vp.pixelStride, vp.rowStride)
        y = copyRange(yp.buffer, yStart, yEnd, y)
        u = copyRange(up.buffer, uStart, uEnd, u)
        v = copyRange(vp.buffer, vStart, vEnd, v)
        val ySize = outW * outH
        if (i420.size != ySize + ySize / 2) i420 = ByteArray(ySize + ySize / 2)
        val out = i420
        val yMax = yEnd - yStart - 1
        val yRow = yp.rowStride

        var i = 0
        for (r in 0 until outH) {
            val a0 = rowY[r]
            val b0 = a0 + yRow
            val fy = rowFy[r]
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
                out[i++] = LUMA_FULL[((top shl 8) + (bottom - top) * fy) shr 16]
            }
        }
        // I420 chroma: the U plane, then the V plane, one sample each per 2x2 output block.
        var iv = i + ySize / 4
        for (cr in 0 until outH / 2) {
            val ru0 = rowC[2 * cr]; val ru1 = rowC[2 * cr + 1]
            val rv0 = rowCv[2 * cr]; val rv1 = rowCv[2 * cr + 1]
            for (cc in 0 until outW / 2) {
                val cu0 = colU[2 * cc]; val cu1 = colU[2 * cc + 1]
                val cv0 = colV[2 * cc]; val cv1 = colV[2 * cc + 1]
                val uu = (u[ru0 + cu0].toInt() and 0xff) + (u[ru0 + cu1].toInt() and 0xff) +
                    (u[ru1 + cu0].toInt() and 0xff) + (u[ru1 + cu1].toInt() and 0xff)
                val vv = (v[rv0 + cv0].toInt() and 0xff) + (v[rv0 + cv1].toInt() and 0xff) +
                    (v[rv1 + cv0].toInt() and 0xff) + (v[rv1 + cv1].toInt() and 0xff)
                out[i++] = CHROMA_FULL[(uu + 2) shr 2]
                out[iv++] = CHROMA_FULL[(vv + 2) shr 2]
            }
        }
        return out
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

        // Only these source rows are read (bilinear needs one row past the last).
        val yFirst = top
        val yLast = minOf(top + srcH, height - 1)
        val cFirst = yFirst / 2
        val cLast = minOf(yLast / 2, height / 2 - 1)
        yStart = yFirst * yRow; yEnd = (yLast + 1) * yRow
        uStart = cFirst * uRow; uEnd = (cLast + 1) * uRow
        vStart = cFirst * vRow; vEnd = (cLast + 1) * vRow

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
            rowY[r] = (top + y0) * yRow - yStart
            rowFy[r] = ((sy - y0) * 256).toInt()
            val yc = (top + (sy + 0.5f).toInt()) / 2
            rowC[r] = yc * uRow - uStart
            rowCv[r] = yc * vRow - vStart
        }
    }

    /** Copies bytes [start, end) of [buffer] (relative to its position), clipped to what it holds. */
    private fun copyRange(buffer: ByteBuffer, start: Int, end: Int, reuse: ByteArray): ByteArray {
        val from = buffer.position() + start
        val n = minOf(end, buffer.remaining()) - start
        val dst = if (reuse.size == n) reuse else ByteArray(n)
        buffer.duplicate().apply { position(from) }.get(dst, 0, n)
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

        /** BT.601 video range (Y 16..235, C 16..240) to JPEG's full range, as v1's RGB maths did. */
        private val LUMA_FULL = ByteArray(256) { (((it - 16) * 255 + 109) / 219).coerceIn(0, 255).toByte() }
        private val CHROMA_FULL = ByteArray(256) { (((it - 128) * 255 + if (it >= 128) 112 else -112) / 224 + 128).coerceIn(0, 255).toByte() }
    }
}
