package dev.unidroid.assets

/** One block (4 x 4 pixels, 16 bytes) of BC7, the format Unity uses for its best PC pictures. After Microsoft's description of the format. */
internal object Bc7 {
    private class Mode(val subsets: Int, val partition: Int, val rotation: Int, val select: Int, val colour: Int, val alpha: Int, val pEach: Int, val pShared: Int, val index: Int, val index2: Int)
    private val MODES = arrayOf(Mode(3, 4, 0, 0, 4, 0, 1, 0, 3, 0), Mode(2, 6, 0, 0, 6, 0, 0, 1, 3, 0), Mode(3, 6, 0, 0, 5, 0, 0, 0, 2, 0), Mode(2, 6, 0, 0, 7, 0, 1, 0, 2, 0),
        Mode(1, 0, 2, 1, 5, 6, 0, 0, 2, 3), Mode(1, 0, 2, 0, 7, 8, 0, 0, 2, 2), Mode(1, 0, 0, 0, 7, 7, 1, 0, 4, 0), Mode(2, 6, 0, 0, 5, 5, 1, 0, 2, 0))
    private val WEIGHTS = arrayOf(intArrayOf(), intArrayOf(), intArrayOf(0, 21, 43, 64), intArrayOf(0, 9, 18, 27, 37, 46, 55, 64), intArrayOf(0, 4, 9, 13, 17, 21, 26, 30, 34, 38, 43, 47, 51, 55, 60, 64))
    private val TWO = intArrayOf(0xCCCC, 0x8888, 0xEEEE, 0xECC8, 0xC880, 0xFEEC, 0xFEC8, 0xEC80, 0xC800, 0xFFEC, 0xFE80, 0xE800, 0xFFE8, 0xFF00, 0xFFF0, 0xF000, 0xF710, 0x008E, 0x7100, 0x08CE, 0x008C, 0x7310, 0x3100, 0x8CCE, 0x088C, 0x3110, 0x6666, 0x366C, 0x17E8, 0x0FF0, 0x718E, 0x399C,
        0xAAAA, 0xF0F0, 0x5A5A, 0x33CC, 0x3C3C, 0x55AA, 0x9696, 0xA55A, 0x73CE, 0x13C8, 0x324C, 0x3BDC, 0x6996, 0xC33C, 0x9966, 0x0660, 0x0272, 0x04E4, 0x4E40, 0x2720, 0xC936, 0x936C, 0x39C6, 0x639C, 0x9336, 0x9CC6, 0x817E, 0xE718, 0xCCF0, 0x0FCC, 0x7744, 0xEE22)
    private val THREE = longArrayOf(0xAA685050, 0x6A5A5040, 0x5A5A4200, 0x5450A0A8, 0xA5A50000, 0xA0A05050, 0x5555A0A0, 0x5A5A5050, 0xAA550000, 0xAA555500, 0xAAAA5500, 0x90909090, 0x94949494, 0xA4A4A4A4, 0xA9A59450, 0x2A0A4250, 0xA5945040, 0x0A425054, 0xA5A5A500, 0x55A0A0A0, 0xA8A85454, 0x6A6A4040, 0xA4A45000, 0x1A1A0500, 0x0050A4A4, 0xAAA59090, 0x14696914, 0x69691400, 0xA08585A0, 0xAA821414, 0x50A4A450, 0x6A5A0200,
        0xA9A58000, 0x5090A0A8, 0xA8A09050, 0x24242424, 0x00AA5500, 0x24924924, 0x24499224, 0x50A50A50, 0x500AA550, 0xAAAA4444, 0x66660000, 0xA5A0A5A0, 0x50A050A0, 0x69286928, 0x44AAAA44, 0x66666600, 0xAA444444, 0x54A854A8, 0x95809580, 0x96969600, 0xA85454A8, 0x80959580, 0xAA141414, 0x96960000, 0xAAAA1414, 0xA05050A0, 0xA0A5A5A0, 0x96000000, 0x40804080, 0xA9A8A9A8, 0xAAAAAA44, 0x2A4A5254)
    private val ANCHOR2 = intArrayOf(15, 15, 15, 15, 15, 15, 15, 15, 15, 15, 15, 15, 15, 15, 15, 15, 15, 2, 8, 2, 2, 8, 8, 15, 2, 8, 2, 2, 8, 8, 2, 2, 15, 15, 6, 8, 2, 8, 15, 15, 2, 8, 2, 2, 2, 15, 15, 6, 6, 2, 6, 8, 15, 15, 2, 2, 15, 15, 15, 15, 15, 2, 2, 15)
    private val ANCHOR3A = intArrayOf(3, 3, 15, 15, 8, 3, 15, 15, 8, 8, 6, 6, 6, 5, 3, 3, 3, 3, 8, 15, 3, 3, 6, 10, 5, 8, 8, 6, 8, 5, 15, 15, 8, 15, 3, 5, 6, 10, 8, 15, 15, 3, 15, 5, 15, 15, 15, 15, 3, 15, 5, 5, 5, 8, 5, 10, 5, 10, 8, 13, 15, 12, 3, 3)
    private val ANCHOR3B = intArrayOf(15, 8, 8, 3, 15, 15, 3, 8, 15, 15, 15, 15, 15, 15, 15, 8, 15, 8, 15, 3, 15, 8, 15, 8, 3, 15, 6, 10, 15, 15, 10, 8, 15, 3, 15, 10, 10, 8, 9, 10, 6, 15, 8, 15, 3, 6, 6, 8, 15, 3, 15, 15, 15, 15, 15, 15, 15, 15, 15, 15, 3, 15, 15, 8)

    internal fun subset(subsets: Int, partition: Int, pixel: Int) = when (subsets) { 1 -> 0; 2 -> (TWO[partition] shr pixel) and 1; else -> ((THREE[partition] shr (2 * pixel)) and 3).toInt() }
    internal fun anchor(subsets: Int, partition: Int, subset: Int) = when { subset == 0 -> 0; subsets == 2 -> ANCHOR2[partition]; subset == 1 -> ANCHOR3A[partition]; else -> ANCHOR3B[partition] }

    fun block(d: ByteArray, at: Int, out: IntArray) {
        var pos = 0
        fun bits(n: Int): Int { var v = 0; for (i in 0 until n) { v = v or (((d[at + (pos shr 3)].toInt() shr (pos and 7)) and 1) shl i); pos++ }; return v }
        var mode = 0; while (mode < 8 && bits(1) == 0) mode++
        if (mode == 8) { out.fill(0); return }
        val m = MODES[mode]; val partition = bits(m.partition); val rotation = bits(m.rotation); val select = bits(m.select)
        val ends = m.subsets * 2; val e = Array(4) { IntArray(ends) { 255 } }
        for (c in 0..2) for (i in 0 until ends) e[c][i] = bits(m.colour)
        if (m.alpha > 0) for (i in 0 until ends) e[3][i] = bits(m.alpha)
        val channels = if (m.alpha > 0) 4 else 3; var extra = 0
        if (m.pEach == 1) { extra = 1; for (i in 0 until ends) { val p = bits(1); for (c in 0 until channels) e[c][i] = e[c][i] * 2 + p } }
        if (m.pShared == 1) { extra = 1; for (s in 0 until m.subsets) { val p = bits(1); for (i in s * 2..s * 2 + 1) for (c in 0 until channels) e[c][i] = e[c][i] * 2 + p } }
        for (c in 0 until channels) { val n = (if (c == 3) m.alpha else m.colour) + extra; for (i in 0 until ends) e[c][i] = (e[c][i] shl (8 - n)).let { it or (it shr n) } }
        val first = IntArray(16); val second = IntArray(16)
        for (i in 0 until 16) first[i] = bits(m.index - if ((0 until m.subsets).any { anchor(m.subsets, partition, it) == i }) 1 else 0)
        if (m.index2 > 0) for (i in 0 until 16) second[i] = bits(m.index2 - if (i == 0) 1 else 0)
        for (i in 0 until 16) {
            val s = subset(m.subsets, partition, i) * 2
            val cw: Int; val aw: Int
            if (m.index2 == 0) { cw = WEIGHTS[m.index][first[i]]; aw = cw }
            else if (select == 0) { cw = WEIGHTS[m.index][first[i]]; aw = WEIGHTS[m.index2][second[i]] }
            else { cw = WEIGHTS[m.index2][second[i]]; aw = WEIGHTS[m.index][first[i]] }
            fun mix(c: Int, w: Int) = ((64 - w) * e[c][s] + w * e[c][s + 1] + 32) shr 6
            val v = intArrayOf(mix(0, cw), mix(1, cw), mix(2, cw), if (m.alpha > 0) mix(3, aw) else 255)
            if (rotation > 0) { val t = v[3]; v[3] = v[rotation - 1]; v[rotation - 1] = t }
            out[i] = (v[3] shl 24) or (v[0] shl 16) or (v[1] shl 8) or v[2]
        }
    }
}
