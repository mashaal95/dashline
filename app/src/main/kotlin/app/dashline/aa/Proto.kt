package app.dashline.aa

import java.io.ByteArrayOutputStream

/** Just enough protobuf to speak to Android Auto without pulling in generated classes. */
class ProtoWriter {
    private val out = ByteArrayOutputStream()

    fun varint(field: Int, value: Long) = apply { tag(field, 0); raw(value) }
    fun int(field: Int, value: Int) = varint(field, value.toLong())
    fun bool(field: Int, value: Boolean) = varint(field, if (value) 1 else 0)
    fun string(field: Int, value: String) = bytes(field, value.encodeToByteArray())
    fun message(field: Int, build: ProtoWriter.() -> Unit) = bytes(field, ProtoWriter().apply(build).toByteArray())

    fun bytes(field: Int, value: ByteArray) = apply {
        tag(field, 2)
        raw(value.size.toLong())
        out.write(value)
    }

    fun toByteArray(): ByteArray = out.toByteArray()

    private fun tag(field: Int, wire: Int) = raw(((field shl 3) or wire).toLong())

    private fun raw(value: Long) {
        var v = value
        while (v and 0x7fL.inv() != 0L) {
            out.write(((v and 0x7f) or 0x80).toInt())
            v = v ushr 7
        }
        out.write(v.toInt())
    }
}

/** Reads a message as field -> values; nested messages stay as bytes for a further [ProtoReader]. */
class ProtoReader(private val buf: ByteArray, private var pos: Int = 0, private val end: Int = buf.size) {
    val fields: Map<Int, List<Any>> by lazy { parse() }

    fun long(field: Int): Long? = fields[field]?.firstOrNull() as? Long
    fun int(field: Int): Int? = long(field)?.toInt()
    fun bytes(field: Int): ByteArray? = fields[field]?.firstOrNull() as? ByteArray
    fun string(field: Int): String? = bytes(field)?.decodeToString()
    fun message(field: Int): ProtoReader? = bytes(field)?.let { ProtoReader(it) }
    fun messages(field: Int): List<ProtoReader> = fields[field].orEmpty().filterIsInstance<ByteArray>().map { ProtoReader(it) }

    private fun parse(): Map<Int, List<Any>> {
        val result = mutableMapOf<Int, MutableList<Any>>()
        while (pos < end) {
            val key = readVarint()
            val field = (key ushr 3).toInt()
            val value: Any = when ((key and 7).toInt()) {
                0 -> readVarint()
                1 -> { pos += 8; continue }
                2 -> {
                    val len = readVarint().toInt()
                    buf.copyOfRange(pos, pos + len).also { pos += len }
                }
                5 -> { pos += 4; continue }
                else -> break
            }
            result.getOrPut(field) { mutableListOf() }.add(value)
        }
        return result
    }

    private fun readVarint(): Long {
        var shift = 0
        var result = 0L
        while (true) {
            val b = buf[pos++].toInt() and 0xff
            result = result or ((b and 0x7f).toLong() shl shift)
            if (b and 0x80 == 0) return result
            shift += 7
        }
    }
}
