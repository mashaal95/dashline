package app.dashline.dash

/**
 * Encodes/decodes NaviLite frames.
 *
 * Frame layout: magic "nAl@" | version(1) | frameType(1) | serviceType(1) |
 *               payloadSize(4 LE) | payloadDataType(1) | CRC(4 LE) | payload[payloadSize]
 */
object NaviLiteCodec {
    const val HEADER_SIZE = 12
    const val CRC_SIZE = 4
    val MAGIC = byteArrayOf(0x6e, 0x41, 0x6c, 0x40) // "nAl@"

    fun build(frameType: Int, serviceType: Int, payloadDataType: Int, payload: ByteArray): ByteArray =
        build(frameType, serviceType, payloadDataType, payload.size) { out, at -> payload.copyInto(out, at) }

    /**
     * Builds a frame whose payload [write] fills straight into the output array: a map image is
     * written once instead of being copied through three intermediate arrays.
     */
    inline fun build(
        frameType: Int,
        serviceType: Int,
        payloadDataType: Int,
        size: Int,
        write: (out: ByteArray, offset: Int) -> Unit,
    ): ByteArray {
        val out = ByteArray(HEADER_SIZE + CRC_SIZE + size)
        MAGIC.copyInto(out, 0)
        out[4] = 1
        out[5] = frameType.toByte()
        out[6] = serviceType.toByte()
        putIntLe(out, 7, size)
        out[11] = payloadDataType.toByte()
        write(out, HEADER_SIZE + CRC_SIZE)
        var crc = Crc32Mpeg2.update(Crc32Mpeg2.INIT, out, 0, HEADER_SIZE)
        crc = Crc32Mpeg2.update(crc, out, HEADER_SIZE + CRC_SIZE, size)
        putIntLe(out, HEADER_SIZE, crc)
        return out
    }

    fun putIntLe(out: ByteArray, at: Int, value: Int) {
        out[at] = (value and 0xff).toByte()
        out[at + 1] = ((value ushr 8) and 0xff).toByte()
        out[at + 2] = ((value ushr 16) and 0xff).toByte()
        out[at + 3] = ((value ushr 24) and 0xff).toByte()
    }

    fun payloadSizeAt(data: ByteArray, off: Int): Int =
        (data[off + 7].toInt() and 0xff) or
            ((data[off + 8].toInt() and 0xff) shl 8) or
            ((data[off + 9].toInt() and 0xff) shl 16) or
            ((data[off + 10].toInt() and 0xff) shl 24)

    fun serviceTypeAt(data: ByteArray, off: Int): Int = data[off + 6].toInt() and 0xff

    fun hasMagicAt(data: ByteArray, off: Int): Boolean =
        data[off] == MAGIC[0] && data[off + 1] == MAGIC[1] &&
            data[off + 2] == MAGIC[2] && data[off + 3] == MAGIC[3]
}
