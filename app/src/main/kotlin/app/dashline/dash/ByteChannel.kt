package app.dashline.dash

/** A bidirectional raw byte link to the dash. */
interface ByteChannel {
    fun open()
    fun write(bytes: ByteArray)
    /** Blocking read into [buffer] at [offset]; returns the count read (>0) or -1 when closed. */
    fun read(buffer: ByteArray, offset: Int, length: Int): Int
    fun close()
}
