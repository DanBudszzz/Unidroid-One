package dev.unidroid.assets

/**
 * Decodes Unity Texture2D pixel data into ARGB pixels (top row first).
 * Covers the formats PC visual novels normally ship: uncompressed RGBA/RGB,
 * DXT1 (BC1), DXT5 (BC3) and BC7. Returns null for formats not handled yet.
 */
object TextureDecoder {
    fun formatName(f: Int): String = NAMES[f] ?: "format $f"

    private val NAMES = mapOf(
        1 to "Alpha8", 2 to "ARGB4444", 3 to "RGB24", 4 to "RGBA32", 5 to "ARGB32", 7 to "RGB565", 9 to "R16",
        10 to "DXT1", 12 to "DXT5", 13 to "RGBA4444", 14 to "BGRA32", 24 to "BC6H", 25 to "BC7", 26 to "BC4", 27 to "BC5",
        28 to "DXT1Crunched", 29 to "DXT5Crunched", 34 to "ETC_RGB4", 45 to "ETC2_RGB", 47 to "ETC2_RGBA8", 48 to "ASTC_4x4",
        63 to "R8", 64 to "ETC_RGB4Crunched", 65 to "ETC2_RGBA8Crunched",
    )

    fun supported(f: Int) = f in setOf(1, 2, 3, 4, 5, 7, 10, 12, 13, 14, 25, 63)

    /** Bytes of one picture of this size. */
    fun bytes(f: Int, w: Int, h: Int): Int = when (f) {
        10 -> (w + 3) / 4 * ((h + 3) / 4) * 8; 12, 25 -> (w + 3) / 4 * ((h + 3) / 4) * 16
        1, 63 -> w * h; 2, 7, 13 -> w * h * 2; 3 -> w * h * 3; else -> w * h * 4
    }

    /** Pixels in ARGB_8888, top row first (Unity stores bottom row first). */
    fun decode(format: Int, w: Int, h: Int, d: ByteArray): IntArray? {
        if (w <= 0 || h <= 0) return null
        val px = IntArray(w * h)
        fun put(x: Int, y: Int, c: Int) { px[(h - 1 - y) * w + x] = c }
        fun u(i: Int) = d[i].toInt() and 0xFF
        when (format) {
            1 -> for (i in 0 until w * h) put(i % w, i / w, u(i) shl 24 or 0xFFFFFF)
            63 -> for (i in 0 until w * h) { val v = u(i); put(i % w, i / w, (0xFF shl 24) or (v shl 16) or (v shl 8) or v) }
            3 -> for (i in 0 until w * h) put(i % w, i / w, (0xFF shl 24) or (u(i * 3) shl 16) or (u(i * 3 + 1) shl 8) or u(i * 3 + 2))
            4 -> for (i in 0 until w * h) put(i % w, i / w, (u(i * 4 + 3) shl 24) or (u(i * 4) shl 16) or (u(i * 4 + 1) shl 8) or u(i * 4 + 2))
            5 -> for (i in 0 until w * h) put(i % w, i / w, (u(i * 4) shl 24) or (u(i * 4 + 1) shl 16) or (u(i * 4 + 2) shl 8) or u(i * 4 + 3))
            14 -> for (i in 0 until w * h) put(i % w, i / w, (u(i * 4 + 3) shl 24) or (u(i * 4 + 2) shl 16) or (u(i * 4 + 1) shl 8) or u(i * 4))
            7 -> for (i in 0 until w * h) { val v = u(i * 2) or (u(i * 2 + 1) shl 8); put(i % w, i / w, rgb565(v)) }
            2, 13 -> for (i in 0 until w * h) {
                val v = u(i * 2) or (u(i * 2 + 1) shl 8)
                val n = IntArray(4) { k -> ((v shr (k * 4)) and 0xF) * 17 }
                // ARGB4444: a r g b from high to low nibble; RGBA4444: r g b a
                val (a, r, g, b) = if (format == 2) listOf(n[3], n[2], n[1], n[0]) else listOf(n[0], n[3], n[2], n[1])
                put(i % w, i / w, (a shl 24) or (r shl 16) or (g shl 8) or b)
            }
            10, 12 -> {
                val bw = (w + 3) / 4; val bh = (h + 3) / 4
                val blockBytes = if (format == 10) 8 else 16
                if (d.size < bw * bh * blockBytes) return null
                val colors = IntArray(4); val alphas = IntArray(8)
                for (by in 0 until bh) for (bx in 0 until bw) {
                    var o = (by * bw + bx) * blockBytes
                    var alphaBits = 0L
                    if (format == 12) {
                        val a0 = u(o); val a1 = u(o + 1)
                        alphas[0] = a0; alphas[1] = a1
                        if (a0 > a1) for (k in 1..6) alphas[k + 1] = ((7 - k) * a0 + k * a1) / 7
                        else { for (k in 1..4) alphas[k + 1] = ((5 - k) * a0 + k * a1) / 5; alphas[6] = 0; alphas[7] = 255 }
                        for (k in 0 until 6) alphaBits = alphaBits or (u(o + 2 + k).toLong() shl (8 * k))
                        o += 8
                    }
                    val c0 = u(o) or (u(o + 1) shl 8); val c1 = u(o + 2) or (u(o + 3) shl 8)
                    colors[0] = rgb565(c0); colors[1] = rgb565(c1)
                    if (c0 > c1 || format == 12) { colors[2] = mix(colors[0], colors[1], 2, 1, 3); colors[3] = mix(colors[0], colors[1], 1, 2, 3) }
                    else { colors[2] = mix(colors[0], colors[1], 1, 1, 2); colors[3] = 0 }
                    val bits = u(o + 4) or (u(o + 5) shl 8) or (u(o + 6) shl 16) or (u(o + 7) shl 24)
                    for (k in 0 until 16) {
                        val x = bx * 4 + (k and 3); val y = by * 4 + (k shr 2)
                        if (x >= w || y >= h) continue
                        var c = colors[(bits ushr (2 * k)) and 3]
                        if (format == 12) c = (c and 0xFFFFFF) or (alphas[((alphaBits ushr (3 * k)) and 7).toInt()] shl 24)
                        put(x, y, c)
                    }
                }
            }
            25 -> { val block = IntArray(16); val bw = (w + 3) / 4; val bh = (h + 3) / 4; if (d.size < bw * bh * 16) return null
                for (by in 0 until bh) for (bx in 0 until bw) { Bc7.block(d, (by * bw + bx) * 16, block); for (k in 0 until 16) { val x = bx * 4 + (k and 3); val y = by * 4 + (k shr 2); if (x < w && y < h) put(x, y, block[k]) } } }
            else -> return null
        }
        return px
    }

    private fun rgb565(v: Int): Int {
        val r = (v shr 11) and 31; val g = (v shr 5) and 63; val b = v and 31
        return (0xFF shl 24) or (((r shl 3) or (r shr 2)) shl 16) or (((g shl 2) or (g shr 4)) shl 8) or ((b shl 3) or (b shr 2))
    }

    private fun mix(a: Int, b: Int, wa: Int, wb: Int, div: Int): Int {
        fun ch(s: Int) = (((a shr s) and 0xFF) * wa + ((b shr s) and 0xFF) * wb) / div
        return (0xFF shl 24) or (ch(16) shl 16) or (ch(8) shl 8) or ch(0)
    }
}
