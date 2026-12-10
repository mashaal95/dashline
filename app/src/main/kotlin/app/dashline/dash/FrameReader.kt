package app.dashline.dash

/** A frame parsed off the wire. */
class NaviFrameView(val serviceType: Int, val payload: ByteArray)

/**
 * Reads complete NaviLite frames from a [ByteChannel], resyncing on the magic. Bytes live in one
 * growable buffer with a read cursor, so a burst of small acks costs no array copying.
 */
class FrameReader(private val channel: ByteChannel) {
    private var buf = ByteArray(16 * 1024)
    private var start = 0
    private var end = 0

    fun next(): NaviFrameView {
        while (true) {
            fill(NaviLiteCodec.HEADER_SIZE + NaviLiteCodec.CRC_SIZE)
            if (NaviLiteCodec.hasMagicAt(buf, start)) break
            start++
        }
        val size = NaviLiteCodec.payloadSizeAt(buf, start)
        check(size in 0..MAX_PAYLOAD) { "bad frame payload size $size" }
        val len = NaviLiteCodec.HEADER_SIZE + NaviLiteCodec.CRC_SIZE + size
        fill(len)
        val service = NaviLiteCodec.serviceTypeAt(buf, start)
        val payloadAt = start + NaviLiteCodec.HEADER_SIZE + NaviLiteCodec.CRC_SIZE
        val view = NaviFrameView(service, buf.copyOfRange(payloadAt, payloadAt + size))
        start += len
        return view
    }

    private fun fill(n: Int) {
        if (end - start >= n) return
        if (buf.size - start < n) {
            // Slide the unread bytes to the front, growing only if one frame needs more room.
            val target = if (n > buf.size) ByteArray(maxOf(n, buf.size * 2)) else buf
            buf.copyInto(target, 0, start, end)
            buf = target
            end -= start
            start = 0
        }
        while (end - start < n) {
            val r = channel.read(buf, end, buf.size - end)
            if (r < 0) error("channel closed")
            end += r
        }
    }

    private companion object {
        const val MAX_PAYLOAD = 4 * 1024 * 1024
    }
}
