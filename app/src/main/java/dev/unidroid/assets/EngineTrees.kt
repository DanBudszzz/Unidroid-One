package dev.unidroid.assets

import org.json.JSONObject
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.util.zip.GZIPInputStream
import java.util.zip.GZIPOutputStream

/**
 * Type trees of Unity's own classes (GameObject, Transform, Material, ...) for one Unity version, as
 * the player writes them (AssetRipper's TypeTreeDumps, "ReleaseRootNode"; identical to what Unity put
 * in bundles it built for Doki Doki Literature Club Plus' 2019.4.20 and Samurai Vandalism's 2018.3.14).
 * Downloaded once per version and kept as a small binary file.
 */
class EngineTrees private constructor(val version: String, private val byClass: Map<Int, List<TreeNode>>) {

    fun forClass(classId: Int): List<TreeNode>? = byClass[classId]

    /**
     * The same layouts with fields called what the engine calls them. Unity finds each field by its name and only knows
     * how names changed before its own time: a newer game's friction, drag and the like would silently be lost.
     */
    fun namedFor(engine: EngineTrees): EngineTrees = EngineTrees(version, byClass.mapValues { (cid, nodes) -> engine.named(cid, nodes) })

    /** One newer layout with this engine's names; the very same list if there is nothing to change. */
    fun named(classId: Int, nodes: List<TreeNode>): List<TreeNode> {
        val theirs = forClass(classId)?.filter { it.level == 1 }?.associateBy { it.name } ?: return nodes
        val mine = nodes.filter { it.level == 1 }.mapTo(HashSet()) { it.name }
        var changed = false
        val out = nodes.map { n ->
            val type = if (n.type == "PPtr<PhysicsMaterial>" && theirs[n.name]?.type == "PPtr<PhysicMaterial>") "PPtr<PhysicMaterial>" else n.type
            val name = if (n.level == 1 && n.name !in theirs) RENAMED[n.name].orEmpty().firstOrNull { it in theirs && it !in mine } else null
            if (name != null || type != n.type) changed = true
            when {
                name == null -> if (type == n.type) n else TreeNode(type, n.name, n.level, n.byteSize, n.version, n.typeFlags, n.meta)
                // a number of ways to combine shapes where there was a yes or no: its first byte says as much
                theirs.getValue(name).type == "bool" && n.type == "int" -> TreeNode("bool", name, 1, 1, n.version, 0, n.meta or 0x4000)
                else -> TreeNode(type, name, 1, n.byteSize, n.version, n.typeFlags, n.meta)
            }
        }
        return if (changed) out else nodes
    }

    /** The layout of a type that Unity's own classes contain, root first at level 0 (the same everywhere it is used). */
    fun part(type: String): List<TreeNode>? {
        for (cid in byClass.keys.sorted()) {
            val nodes = byClass.getValue(cid); val at = nodes.indexOfFirst { it.type == type && it.level > 0 }
            if (at < 0) continue
            val root = nodes[at]; var end = at + 1
            while (end < nodes.size && nodes[end].level > root.level) end++
            return nodes.subList(at, end).map { TreeNode(it.type, it.name, it.level - root.level, it.byteSize, it.version, it.typeFlags, it.meta) }
        }
        return null
    }

    companion object {
        /** What Unity 2022.2 and later call a field, and its names before. */
        private val RENAMED = mapOf(
            "m_LinearDamping" to listOf("m_LinearDrag", "m_Drag"), "m_AngularDamping" to listOf("m_AngularDrag"),
            "m_DynamicFriction" to listOf("dynamicFriction"), "m_StaticFriction" to listOf("staticFriction"), "m_Bounciness" to listOf("bounciness"),
            "m_FrictionCombine" to listOf("frictionCombine"), "m_BounceCombine" to listOf("bounceCombine"),
            "m_CompositeOperation" to listOf("m_UsedByComposite"), "m_Active" to listOf("m_IsContraintActive"), "m_BounceThreshold" to listOf("m_VelocityThreshold"))

        private const val BASE = "https://raw.githubusercontent.com/AssetRipper/TypeTreeDumps/main/InfoJson/"
        private const val MAGIC = 0x55545431   // "UTT1"

        /** Trees for [version] (or the nearest dumped version of the same release line), cached in [cacheDir]. */
        fun load(cacheDir: File, version: String, progress: (String) -> Unit = {}): EngineTrees {
            cacheDir.mkdirs()
            File(cacheDir, "$version.utt").takeIf { it.isFile }?.let { f -> runCatching { return read(f, version) } }
            var lastError: Exception? = null
            // one by one: the list of all versions is only fetched when the closest guesses don't exist
            val candidates = sequenceOf(version) + sequence { yieldAll(runCatching { closest(version, published()) }.getOrDefault(nearby(version))) }
            for (v in candidates) {
                File(cacheDir, "$v.utt").takeIf { it.isFile }?.let { f -> runCatching { return read(f, v) } }
                try {
                    progress("Downloading Unity $v class layouts")
                    val json = download(BASE + "$v.json") ?: continue
                    val trees = parse(json)
                    val f = File(cacheDir, "$v.utt"); write(f, trees)
                    if (v != version) File(cacheDir, "$version.utt").let { f.copyTo(it, overwrite = true) }
                    return EngineTrees(v, trees)
                } catch (e: Exception) { lastError = e }
            }
            throw IllegalStateException("The first start of a game made with Unity $version needs the internet once, for a small file about that version.", lastError)
        }

        /** Same major.minor, closest patch first ("2019.4.20f1" -> 2019.4.19f1, 2019.4.21f1, ...). */
        private fun nearby(v: String): List<String> {
            val m = Regex("(\\d+)\\.(\\d+)\\.(\\d+)([abfp])(\\d+)").matchEntire(v) ?: return emptyList()
            val (maj, min, patch) = m.destructured
            val p = patch.toInt()
            return (1..12).flatMap { d -> listOf(p - d, p + d) }.filter { it >= 0 }.map { "$maj.$min.${it}f1" }
        }

        private const val LIST = "https://api.github.com/repos/AssetRipper/TypeTreeDumps/git/trees/"
        private fun published(): List<String> {
            fun rows(id: String) = JSONObject(download(LIST + id) ?: error("no list")).getJSONArray("tree").let { a -> (0 until a.length()).map { a.getJSONObject(it) } }
            return rows(rows("main").first { it.getString("path") == "InfoJson" }.getString("sha")).map { it.getString("path").removeSuffix(".json") }
        }
        /** The versions to try instead, best first: the same release line, then the lines before it (a game can be newer than the list). */
        fun closest(version: String, all: List<String>): List<String> {
            fun numbers(v: String) = Regex("(\\d+)\\.(\\d+)\\.(\\d+)(?:([abfp])(\\d+))?").find(v)?.groupValues?.let { g -> listOf(g[1].toInt(), g[2].toInt(), g[3].toInt(), "abfp".indexOf(g[4].ifEmpty { "f" }), g[5].toIntOrNull() ?: 0) }
            val mine = numbers(version) ?: return emptyList()
            val known = all.mapNotNull { v -> numbers(v)?.let { v to it } }
            val same = known.filter { it.second[0] == mine[0] && it.second[1] == mine[1] }
                .sortedWith(compareBy({ Math.abs(it.second[2] - mine[2]) }, { -it.second[3] }, { -it.second[4] }))
            val before = known.filter { it.second[0] == mine[0] && it.second[1] < mine[1] && it.second[3] >= 2 }.sortedWith(compareBy({ -it.second[1] }, { -it.second[2] }))
            return (same + before).map { it.first }.take(24)
        }

        private fun download(url: String): String? {
            val c = URL(url).openConnection() as HttpURLConnection
            c.connectTimeout = 20000; c.readTimeout = 60000
            return try {
                if (c.responseCode == 404) null
                else { require(c.responseCode == 200) { "HTTP ${c.responseCode} for $url" }; c.inputStream.bufferedReader().readText() }
            } finally { c.disconnect() }
        }

        fun parse(json: String): Map<Int, List<TreeNode>> {
            val classes = JSONObject(json).getJSONArray("Classes")
            val out = HashMap<Int, List<TreeNode>>()
            for (i in 0 until classes.length()) {
                val c = classes.getJSONObject(i)
                val root = c.optJSONObject("ReleaseRootNode") ?: continue
                val nodes = ArrayList<TreeNode>()
                // the dumps carried each node's level until December 2026; it is the depth in the tree
                fun walk(n: JSONObject, depth: Int) {
                    nodes += TreeNode(n.getString("TypeName"), n.getString("Name"), depth, n.getInt("ByteSize"),
                        n.getInt("Version"), n.getInt("TypeFlags"), n.getLong("MetaFlag").toInt())
                    val subs = n.getJSONArray("SubNodes")
                    for (k in 0 until subs.length()) walk(subs.getJSONObject(k), depth + 1)
                }
                walk(root, 0)
                out[c.getInt("TypeID")] = nodes
            }
            return out
        }

        private fun write(f: File, trees: Map<Int, List<TreeNode>>) {
            DataOutputStream(GZIPOutputStream(f.outputStream().buffered())).use { o ->
                o.writeInt(MAGIC); o.writeInt(trees.size)
                for ((cid, nodes) in trees) {
                    o.writeInt(cid); o.writeInt(nodes.size)
                    for (n in nodes) {
                        o.writeUTF(n.type); o.writeUTF(n.name); o.writeByte(n.level); o.writeInt(n.byteSize)
                        o.writeShort(n.version); o.writeByte(n.typeFlags); o.writeInt(n.meta)
                    }
                }
            }
        }

        private fun read(f: File, version: String): EngineTrees {
            DataInputStream(GZIPInputStream(f.inputStream().buffered())).use { i ->
                require(i.readInt() == MAGIC) { "not a layout file" }
                val out = HashMap<Int, List<TreeNode>>()
                repeat(i.readInt()) {
                    val cid = i.readInt()
                    out[cid] = List(i.readInt()) {
                        TreeNode(i.readUTF(), i.readUTF(), i.readUnsignedByte(), i.readInt(), i.readUnsignedShort(), i.readUnsignedByte(), i.readInt())
                    }
                }
                return EngineTrees(version, out)
            }
        }
    }
}

/** Type tree blob as stored in a serialized file's type table (strings kept locally, no shared-string references). */
object TreeBlob {
    /** [uses]: which entries of the file's table of [SerializeReference] classes the type needs. */
    fun encode(nodes: List<TreeNode>, format: Int, uses: List<Int> = emptyList()): ByteArray {
        val o = BinOut(); o.bytes(tree(nodes, format))
        if (format >= 21) { o.i32(uses.size); uses.forEach { o.i32(it) } }
        return o.toByteArray()
    }
    fun tree(nodes: List<TreeNode>, format: Int): ByteArray {
        val strings = java.io.ByteArrayOutputStream()
        val offsets = HashMap<String, Int>()
        fun off(s: String) = offsets.getOrPut(s) { val o = strings.size(); strings.write(s.toByteArray(Charsets.UTF_8)); strings.write(0); o }
        val body = BinOut()
        nodes.forEachIndexed { i, n ->
            body.i16(n.version); body.u8(n.level); body.u8(n.typeFlags)
            body.i32(off(n.type)); body.i32(off(n.name)); body.i32(n.byteSize); body.i32(i); body.i32(n.meta)
            if (format >= 19) body.i64(0L)   // ref type hash
        }
        val o = BinOut()
        o.i32(nodes.size); o.i32(strings.size()); o.bytes(body.toByteArray()); o.bytes(strings.toByteArray())
        return o.toByteArray()
    }

    /** Reads what [tree] writes, with Unity's shared strings too. */
    fun read(b: Bin, format: Int): List<TreeNode> {
        val count = b.i32(); val bytes = b.i32(); val from = b.pos; val v19 = format >= 19
        val names = TypeTree.parse(b, count, bytes, v19).nodes
        val out = names.mapIndexed { i, n ->
            val at = from + i * (if (v19) 32 else 24)
            TreeNode(n.type, n.name, n.level, n.byteSize, Bin(b.buf, at, false).u16(), b.buf[at + 3].toInt() and 0xFF, n.metaFlag)
        }
        b.pos = from + count * (if (v19) 32 else 24) + bytes
        return out
    }
}
