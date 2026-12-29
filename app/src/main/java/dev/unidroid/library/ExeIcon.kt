package dev.unidroid.library

import dev.unidroid.io.GameNode
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.MessageDigest

/** The icon a Windows game carries in its .exe: the first picture there is of a game that has never run. */
object ExeIcon {
    /** Either a finished PNG or raw pixels (ARGB, top row first). */
    class Icon(val size: Int, val png: ByteArray?, val pixels: IntArray?, val id: String)

    /** The game's own icon; null if it has none or kept the one Unity gives every game. */
    fun of(root: GameNode, dataName: String): Icon? {
        val exes = root.children().filter { !it.isDirectory && it.name.endsWith(".exe", true) && !it.name.startsWith("UnityCrash", true) }
        val exe = exes.firstOrNull { it.name.dropLast(4).equals(dataName.removeSuffix("_Data"), true) } ?: exes.maxByOrNull { it.size } ?: return null
        return runCatching { read(exe) }.getOrNull()?.takeIf { it.id !in UNITYS }
    }

    fun read(exe: GameNode): Icon? {
        val head = exe.head(4096); val b = ByteBuffer.wrap(head).order(ByteOrder.LITTLE_ENDIAN)
        if (head.size < 512 || b.getShort(0) != 0x5A4D.toShort()) return null
        val pe = b.getInt(0x3C); if (pe < 0 || pe + 264 > head.size || b.getInt(pe) != 0x4550) return null
        val count = b.getShort(pe + 6).toInt(); val opt = b.getShort(pe + 20).toInt() and 0xFFFF
        val dirs = pe + 24 + if (b.getShort(pe + 24).toInt() == 0x20B) 112 else 96
        val rva = b.getInt(dirs + 2 * 8); if (rva == 0) return null
        val section = (0 until count).map { pe + 24 + opt + it * 40 }.firstOrNull { it + 40 <= head.size && rva >= b.getInt(it + 12) && rva < b.getInt(it + 12) + maxOf(b.getInt(it + 8), b.getInt(it + 16)) } ?: return null
        val at = b.getInt(section + 20).toLong(); val size = b.getInt(section + 16); val base = b.getInt(section + 12)
        if (size !in 1..(16 shl 20)) return null
        val data = exe.open().use { i -> var left = at; while (left > 0) { val n = i.skip(left); if (n <= 0) return null; left -= n }; ByteArray(size).also { var r = 0; while (r < size) { val n = i.read(it, r, size - r); if (n < 0) break; r += n } } }
        val d = ByteBuffer.wrap(data).order(ByteOrder.LITTLE_ENDIAN); val root = rva - base
        fun entries(dir: Int): List<Pair<Int, Int>> { val n = (d.getShort(dir + 12).toInt() and 0xFFFF) + (d.getShort(dir + 14).toInt() and 0xFFFF); return (0 until n).map { d.getInt(dir + 16 + it * 8) to d.getInt(dir + 20 + it * 8) } }
        fun sub(offset: Int) = root + (offset and 0x7FFFFFFF)
        /** The first language of a resource. */
        fun bytes(offset: Int): Pair<Int, Int> { val leaf = if (offset < 0) entries(sub(offset)).first().second else offset; return d.getInt(sub(leaf)) - base to d.getInt(sub(leaf) + 4) }
        val types = entries(root).toMap()
        val group = types[14]?.let { entries(sub(it)).firstOrNull() }?.let { bytes(it.second) } ?: return null
        val icons = types[3]?.let { entries(sub(it)).toMap() } ?: return null
        var best = -1; var bestScore = -1; var width = 0
        for (i in 0 until (d.getShort(group.first + 4).toInt() and 0xFFFF)) {
            val e = group.first + 6 + i * 14; val w = (d.get(e).toInt() and 0xFF).let { if (it == 0) 256 else it }; val bits = d.getShort(e + 6).toInt()
            val score = w * 64 + bits; if (score > bestScore) { bestScore = score; best = d.getShort(e + 12).toInt() and 0xFFFF; width = w }
        }
        val (from, length) = icons[best]?.let { bytes(it) } ?: return null
        val raw = data.copyOfRange(from, from + length)
        val id = MessageDigest.getInstance("SHA-256").digest(raw).take(6).joinToString("") { "%02x".format(it) }
        if (raw.size > 8 && raw[0] == 0x89.toByte() && raw[1] == 0x50.toByte()) return Icon(width, raw, null, id)
        return pixels(raw)?.let { (w, px) -> Icon(w, null, px, id) }
    }

    /** An icon in Windows' older form: colours from the bottom row up, then one bit per pixel for what is see-through. */
    private fun pixels(raw: ByteArray): Pair<Int, IntArray>? {
        val b = ByteBuffer.wrap(raw).order(ByteOrder.LITTLE_ENDIAN); val header = b.getInt(0); val w = b.getInt(4); val h = b.getInt(8) / 2; val bits = b.getShort(14).toInt()
        if (w !in 16..512 || h != w || bits !in setOf(8, 24, 32)) return null
        val colours = if (bits == 8) (b.getInt(32).takeIf { it > 0 } ?: 256) else 0
        val start = header + colours * 4; val row = (w * bits + 31) / 32 * 4; val mask = start + row * h; val maskRow = (w + 31) / 32 * 4
        val out = IntArray(w * h); var solid = false
        fun u(i: Int) = raw[i].toInt() and 0xFF
        for (y in 0 until h) for (x in 0 until w) {
            val o = start + (h - 1 - y) * row + x * bits / 8
            var c = when (bits) { 32 -> b.getInt(o); 24 -> (0xFF shl 24) or (u(o + 2) shl 16) or (u(o + 1) shl 8) or u(o); else -> (0xFF shl 24) or (b.getInt(header + u(o) * 4) and 0xFFFFFF) }
            if (bits != 32) { val m = mask + (h - 1 - y) * maskRow + x / 8; if (m < raw.size && (u(m) shr (7 - x % 8)) and 1 == 1) c = 0 }
            if (c ushr 24 != 0) solid = true
            out[y * w + x] = c
        }
        return if (solid) w to out else null
    }

    /** Icons Unity puts into a game whose maker chose none. */
    val UNITYS = setOf("140bc93cc273", "7025a4e9d4ae", "a16dfd1ae487", "2e91f3f5f7cb")
}
