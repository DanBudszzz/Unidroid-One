package dev.unidroid.assets

/** LZ4 blocks (the format Unity uses for bundles, no frame header). */
object Lz4 {
    fun decompress(src: ByteArray, srcOff: Int, srcLen: Int, outSize: Int): ByteArray {
        val dst = ByteArray(outSize)
        var s = srcOff
        val end = srcOff + srcLen
        var d = 0
        while (s < end) {
            val token = src[s++].toInt() and 0xFF
            var lit = token ushr 4
            if (lit == 15) {
                var b: Int
                do { b = src[s++].toInt() and 0xFF; lit += b } while (b == 255)
            }
            System.arraycopy(src, s, dst, d, lit)
            s += lit; d += lit
            if (s >= end) break            // last sequence has literals only
            val offset = (src[s].toInt() and 0xFF) or ((src[s + 1].toInt() and 0xFF) shl 8)
            s += 2
            var len = token and 15
            if (len == 15) {
                var b: Int
                do { b = src[s++].toInt() and 0xFF; len += b } while (b == 255)
            }
            len += 4
            var m = d - offset
            if (offset == 0 || m < 0) throw IllegalStateException("bad LZ4 offset")
            repeat(len) { dst[d++] = dst[m++] }   // byte-by-byte: matches may overlap
        }
        if (d != outSize) throw IllegalStateException("LZ4 size mismatch $d != $outSize")
        return dst
    }

    fun compress(src: ByteArray): ByteArray { val c = Compressor(src.size); val n = c.compress(src, src.size, src.size + src.size / 255 + 16); return c.out.copyOf(n) }

    /** Compresses block after block without new memory for each. One for every thread. */
    class Compressor(blockSize: Int) {
        val out = ByteArray(blockSize + blockSize / 255 + 16)
        private val last = IntArray(1 shl 14)

        /** The first [size] bytes of [src] into [out]; the length there, or -1 if it would take [limit] bytes or more. */
        fun compress(src: ByteArray, size: Int, limit: Int): Int {
            java.util.Arrays.fill(last, -1); var o = 0; var i = 0; var from = 0; val end = size - 12; var misses = 0   // the format wants the last bytes as they are
            while (i < end) {
                val w = word(src, i); val h = (w * -1640531535) ushr 18; val at = last[h]; last[h] = i
                if (at < 0 || i - at > 65535 || word(src, at) != w) { i += 1 + (misses++ shr 6); continue }   // the longer nothing repeats, the larger the steps
                misses = 0
                var a = at; while (i > from && a > 0 && src[a - 1] == src[i - 1]) { i--; a-- }
                var n = 4; val most = size - 5 - i; while (n + 4 <= most && word(src, a + n) == word(src, i + n)) n += 4; while (n < most && src[a + n] == src[i + n]) n++
                val literals = i - from; if (o + literals + literals / 255 + n / 255 + 16 >= limit) return -1
                o = put(src, from, literals, i - a, n, o); i += n; from = i
                if (i < end) last[(word(src, i - 2) * -1640531535) ushr 18] = i - 2
            }
            val literals = size - from; if (o + literals + literals / 255 + 8 >= limit && limit <= size) return -1
            return put(src, from, literals, 0, 0, o)
        }

        private fun word(b: ByteArray, i: Int) = (b[i].toInt() and 0xFF) or ((b[i + 1].toInt() and 0xFF) shl 8) or ((b[i + 2].toInt() and 0xFF) shl 16) or (b[i + 3].toInt() shl 24)

        /** [literals] bytes as they are, then [match] bytes that stood [offset] before; match 0: the end. */
        private fun put(src: ByteArray, from: Int, literals: Int, offset: Int, match: Int, start: Int): Int {
            var o = start; val m = if (match > 0) match - 4 else 0
            out[o++] = ((minOf(literals, 15) shl 4) or minOf(m, 15)).toByte()
            if (literals >= 15) { var k = literals - 15; while (k >= 255) { out[o++] = -1; k -= 255 }; out[o++] = k.toByte() }
            System.arraycopy(src, from, out, o, literals); o += literals
            if (match > 0) { out[o++] = offset.toByte(); out[o++] = (offset ushr 8).toByte(); if (m >= 15) { var k = m - 15; while (k >= 255) { out[o++] = -1; k -= 255 }; out[o++] = k.toByte() } }
            return o
        }
    }
}
