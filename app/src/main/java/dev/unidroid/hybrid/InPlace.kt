package dev.unidroid.hybrid

import dev.unidroid.assets.Bin
import dev.unidroid.assets.BinOut
import dev.unidroid.assets.TreeNode
import dev.unidroid.assets.TypeTree

/**
 * Pictures, sounds and films of a bundle are "somewhere in this file, from here, this long". Where they lie unpacked in the
 * game's own bundle, the converted one names the place there instead of holding a copy: a game's bundles are mostly these
 * (13 GB of them in one with 0.5 GB of everything else), and a phone has neither the room nor the time to write them twice.
 *
 * [file]: the game's bundle; [places]: where each file inside it that lies there unpacked starts.
 */
class InPlace(private val file: String, private val places: Map<String, Long>) {
    /** Files inside the bundle that something still looks for in the converted one. */
    val needed = HashSet<String>()
    /** Something was not understood: everything stays in the converted bundle. */
    var all = false
    var moved = 0; private set

    fun leavesOut(name: String) = !all && name in places && name !in needed

    /** An object that now points into the game's own file; null if it has nothing to point to, or has to keep its place. */
    fun rewrite(layout: List<TreeNode>, data: ByteArray): ByteArray? {
        val at = field(layout) ?: return null
        val start = tree(layout).locate(Bin(data, 0, false), layout[at].name) ?: return null
        val parts = layout.drop(at + 1).takeWhile { it.level > layout[at].level }.filter { it.level == layout[at].level + 1 }
        val b = Bin(data, start, false); val out = BinOut(); out.bytes(data.copyOfRange(0, start))
        var path = ""; var offset = 0L; val read = ArrayList<Any>()
        for (p in parts) {
            if (p.type == "string") { path = b.str(); read += path }
            else { val n = if (p.byteSize == 8) b.i64() else b.u32(); if (p.name.endsWith("ffset")) offset = n; read += n }
        }
        val name = path.substringAfterLast('/'); if (name.isEmpty()) return null
        val from = places[name]?.let { it + offset }
        if (from == null || parts.any { it.name.endsWith("ffset") && it.byteSize != 8 && from > 0xFFFFFFFFL }) { needed += name; return null }
        for ((p, v) in parts.zip(read)) when {
            p.type == "string" -> { val t = file.toByteArray(); out.i32(t.size); out.bytes(t); out.align(4) }
            p.byteSize == 8 -> out.i64(if (p.name.endsWith("ffset")) from else v as Long)
            else -> out.i32((if (p.name.endsWith("ffset")) from else v as Long).toInt())
        }
        out.bytes(data.copyOfRange(b.pos, data.size)); moved++
        return out.toByteArray()
    }

    companion object {
        private val FIELDS = setOf("m_StreamData", "m_Resource", "m_ExternalResources")
        private fun tree(t: List<TreeNode>) = TypeTree(t.map { TypeTree.Node(it.type, it.name, it.byteSize, it.level, it.meta) })
        private fun field(layout: List<TreeNode>): Int? = layout.indices.firstOrNull { i ->
            layout[i].level == 1 && layout[i].name in FIELDS && (layout[i].type == "StreamingInfo" || layout[i].type == "StreamedResource") }
        /** Whether objects of this layout can have a part of theirs elsewhere. */
        fun concerns(layout: List<TreeNode>) = field(layout) != null
    }
}
