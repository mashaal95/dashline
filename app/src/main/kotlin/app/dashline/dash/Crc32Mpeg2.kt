package app.dashline.dash

/**
 * CRC-32/MPEG-2: poly 0x04C11DB7, init 0xFFFFFFFF, no reflection, xorout 0. [update] lets a frame's
 * header and payload be checksummed in place, without first gluing them into one array.
 */
object Crc32Mpeg2 {
    const val INIT = -1 // 0xFFFFFFFF

    private val table: IntArray = IntArray(256).also { t ->
        for (i in 0 until 256) {
            var c = i shl 24
            repeat(8) { c = if (c and (1 shl 31) != 0) (c shl 1) xor 0x04C11DB7 else c shl 1 }
            t[i] = c
        }
    }

    fun update(crc: Int, data: ByteArray, offset: Int = 0, length: Int = data.size - offset): Int {
        var c = crc
        for (i in offset until offset + length) {
            c = (c shl 8) xor table[((c ushr 24) xor (data[i].toInt() and 0xff)) and 0xff]
        }
        return c
    }

    fun compute(data: ByteArray): Int = update(INIT, data)
}
