package dev.unidroid.assets

import java.nio.ByteBuffer
import java.nio.ByteOrder

/** Small cursor over a byte array with switchable endianness (Unity mixes both). */
class Bin(val buf: ByteArray, var pos: Int = 0, var bigEndian: Boolean = false) {
    private fun bb(n: Int): ByteBuffer {
        if (pos + n > buf.size) throw IndexOutOfBoundsException("read past end ($pos+$n > ${buf.size})")
        val b = ByteBuffer.wrap(buf, pos, n).order(if (bigEndian) ByteOrder.BIG_ENDIAN else ByteOrder.LITTLE_ENDIAN)
        pos += n
        return b
    }
    fun u8(): Int = buf[pos++].toInt() and 0xFF
    fun bool(): Boolean = u8() != 0
    fun i16(): Int = bb(2).short.toInt()
    fun u16(): Int = bb(2).short.toInt() and 0xFFFF
    fun i32(): Int = bb(4).int
    fun u32(): Long = bb(4).int.toLong() and 0xFFFFFFFFL
    fun i64(): Long = bb(8).long
    fun bytes(n: Int): ByteArray = buf.copyOfRange(pos, pos + n).also { pos += n }
    fun skip(n: Int) { pos += n }
    fun align(n: Int = 4) { pos = (pos + n - 1) / n * n }
    fun cstr(): String {
        val s = pos
        while (pos < buf.size && buf[pos] != 0.toByte()) pos++
        return String(buf, s, pos++ - s, Charsets.UTF_8)
    }
    /** Unity serialized string: int32 length + UTF-8 bytes + align 4. */
    fun str(): String {
        val n = i32()
        if (n < 0 || n > buf.size - pos) throw IllegalStateException("bad string length $n")
        return String(buf, pos, n, Charsets.UTF_8).also { pos += n; align(4) }
    }
    /** Length-prefixed UTF-8 string without alignment (type-tree reads align separately). */
    fun str0(): String {
        val n = i32()
        if (n < 0 || n > buf.size - pos) throw IllegalStateException("bad string length $n")
        return String(buf, pos, n, Charsets.UTF_8).also { pos += n }
    }
    val remaining get() = buf.size - pos
}
