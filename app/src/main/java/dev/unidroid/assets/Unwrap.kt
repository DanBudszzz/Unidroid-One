package dev.unidroid.assets

import java.io.FilterInputStream
import java.io.InputStream

/**
 * Some games store their Unity bundles behind a simple byte transform (e.g. a
 * one-byte XOR) with a custom file extension. For files the user owns, detect
 * that from the known "UnityFS" header and undo it, so the bundle can be read.
 */
object Unwrap {
    private val MAGIC = "UnityFS".toByteArray(Charsets.US_ASCII)

    /** Returns the single-byte XOR key that turns [head] into a UnityFS header, or null. */
    fun xorKey(head: ByteArray): Int? {
        if (head.size < MAGIC.size) return null
        val k = (head[0].toInt() xor MAGIC[0].toInt()) and 0xFF
        if (k == 0) return null
        for (i in MAGIC.indices) if ((head[i].toInt() xor k) and 0xFF != MAGIC[i].toInt()) return null
        return k
    }

    class XorStream(s: InputStream, private val key: Int) : FilterInputStream(s) {
        override fun read(): Int { val b = super.read(); return if (b < 0) b else (b xor key) and 0xFF }
        override fun read(b: ByteArray, off: Int, len: Int): Int {
            val n = super.read(b, off, len)
            for (i in off until off + maxOf(n, 0)) b[i] = (b[i].toInt() xor key).toByte()
            return n
        }
    }
}
