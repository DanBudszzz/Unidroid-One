package dev.unidroid.library

import dev.unidroid.assets.Bin
import dev.unidroid.assets.EngineTrees
import dev.unidroid.assets.SerializedFile
import dev.unidroid.assets.SerializedLayout
import dev.unidroid.assets.TextureDecoder
import dev.unidroid.assets.TypeTree
import dev.unidroid.io.GameNode
import kotlin.math.abs
import kotlin.math.ln

/**
 * The picture a game shows behind its title: the largest wide, opaque picture among those its first scenes use.
 * It stands for the game in the library until there is a picture of the reader's own last scene.
 */
object TitlePicture {
    class Pixels(val width: Int, val height: Int, val argb: IntArray, val name: String)
    private class Candidate(val node: GameNode, val name: String, val w: Int, val h: Int, val format: Int, val skip: Long, val bytes: Int, val stream: Long, val path: String, val order: Int) {
        val score: Double get() {
            val n = name.lowercase()
            var s = ln(minOf(w.toLong() * h, 1920L * 1080).toDouble()) * 1.5 - abs(ln(w.toDouble() / h / (16.0 / 9))) * 3 - order * 1.2
            if (GOOD.any { it in n }) s += 2.0
            if (BAD.any { it in n }) s -= 6.0
            return s
        }
    }
    /** Surfaces of 3D things, meant to be repeated: never what a title stands on. */
    private val SURFACE = Regex("(^|[^a-z])(wood|planks?|stone|rock|brick|concrete|metal|fabric|leather|grass|dirt|sand|terrain|tiles?|floor|wall|ground|albedo|diffuse|basecolor|roughness|texture)s?([^a-z]|$)")
    private val GOOD = listOf("title", "menu", "cover", "main", "start", "bg", "back", "key", "splash")
    private val BAD = listOf("atlas", "sactx", "lightmap", "font", "normal", "noise", "icon", "button", "cursor", "ramp", "lut", "cloud", "mask", "_n", "panel", "frame", "sheet", "tile")

    fun of(data: GameNode, trees: EngineTrees): Pixels? {
        val tree = trees.forClass(28)?.let { t -> TypeTree(t.map { TypeTree.Node(it.type, it.name, it.byteSize, it.level, it.meta) }) } ?: return null
        val found = ArrayList<Candidate>()
        for ((order, file) in listOf("sharedassets0.assets", "sharedassets1.assets", "sharedassets2.assets", "resources.assets").withIndex()) {
            data.child(file)?.let { n -> runCatching { found += candidates(n, tree, order) } }
        }
        for (c in found.filter { c -> c.name.lowercase().let { n -> !SURFACE.containsMatchIn(n) || GOOD.any { it in n } } }.sortedByDescending { it.score }.take(8)) {
            val p = runCatching { decode(data, c) }.getOrNull() ?: continue
            if (speaks(p)) return p
        }
        return null
    }

    private fun candidates(n: GameNode, tree: TypeTree, order: Int): List<Candidate> {
        val head = n.head(64 shl 10); val meta = SerializedFile.metadataLength(head) ?: return emptyList()
        val layout = SerializedLayout.parse(if (meta <= head.size) head else n.head(meta), n.size)
        val out = ArrayList<Candidate>()
        n.open().use { input ->
            var at = 0L
            for (o in layout.objects.filter { layout.classOf(it) == 28 }.sortedBy { it.start }) {
                val from = layout.dataOffset + o.start; var left = from - at
                while (left > 0) { val k = input.skip(left); if (k <= 0) return out; left -= k }
                val b = ByteArray(minOf(o.size, 1024L).toInt()); var r = 0; while (r < b.size) { val k = input.read(b, r, b.size - r); if (k < 0) break; r += k }
                at = from + r
                runCatching {
                    fun find(p: String) = tree.locate(Bin(b, 0, false), p)
                    fun int(p: String) = Bin(b, find(p)!!, false).i32()
                    val w = int("m_Width"); val h = int("m_Height"); val f = int("m_TextureFormat")
                    if (w < 480 || h < 270 || w > 8192 || w.toDouble() / h !in 1.2..2.7 || !TextureDecoder.supported(f)) return@runCatching
                    val image = find("image data")!!; val inside = Bin(b, image, false).i32()
                    val name = Bin(b, 0, false).str()
                    if (inside > 0) out += Candidate(n, name, w, h, f, from + image + 4, inside, 0, "", order)
                    else {
                        val s = Bin(b, find("m_StreamData/offset")!!, false); val wide = find("m_StreamData/size")!! - find("m_StreamData/offset")!! == 8
                        val offset = if (wide) s.i64() else s.u32(); val size = s.u32()
                        out += Candidate(n, name, w, h, f, 0, size.toInt(), offset, Bin(b, find("m_StreamData/path")!!, false).str(), order)
                    }
                }
            }
        }
        return out
    }

    private fun decode(data: GameNode, c: Candidate): Pixels? {
        // a smaller copy (Unity keeps them one after the other) if the picture is larger than any phone needs here
        var w = c.w; var h = c.h; var skip = 0L
        while (w > 1600 && skip + TextureDecoder.bytes(c.format, w, h) < c.bytes) { skip += TextureDecoder.bytes(c.format, w, h); w = maxOf(w / 2, 1); h = maxOf(h / 2, 1) }
        val need = TextureDecoder.bytes(c.format, w, h); if (need > 64 shl 20) return null
        val node = if (c.path.isEmpty()) c.node else data.child(c.path.substringAfterLast('/')) ?: return null
        val bytes = node.open().use { i -> var left = c.skip + c.stream + skip; while (left > 0) { val k = i.skip(left); if (k <= 0) return null; left -= k }; ByteArray(need).also { var r = 0; while (r < need) { val k = i.read(it, r, need - r); if (k < 0) return null; r += k } } }
        val px = TextureDecoder.decode(c.format, w, h, bytes) ?: return null
        val step = maxOf(1, (w + 639) / 1280); if (step == 1) return Pixels(w, h, px, c.name)
        val sw = w / step; val sh = h / step
        return Pixels(sw, sh, IntArray(sw * sh) { px[it / sw * step * w + it % sw * step] }, c.name)
    }

    /** Whether there is something to see: no cut-out figure, no plain colour, no grey pattern. */
    private fun speaks(p: Pixels): Boolean {
        var clear = 0; var n = 0; val seen = HashMap<Int, Int>(); var i = 0; var colour = 0L
        val step = maxOf(1, p.argb.size / 20000)
        while (i < p.argb.size) {
            val c = p.argb[i]; n++; if (c ushr 24 < 250) clear++
            val r = (c shr 16) and 255; val g = (c shr 8) and 255; val b = c and 255; colour += maxOf(r, g, b) - minOf(r, g, b)
            seen.merge((r shr 4 shl 8) or (g shr 4 shl 4) or (b shr 4), 1, Int::plus); i += step
        }
        return clear < n / 50 && seen.size >= 24 && seen.values.max() < n * 0.6 && colour / n >= 4
    }
}
