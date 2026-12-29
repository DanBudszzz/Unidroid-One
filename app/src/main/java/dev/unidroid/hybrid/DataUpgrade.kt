package dev.unidroid.hybrid

import dev.unidroid.assets.Bin
import dev.unidroid.assets.BinOut
import dev.unidroid.assets.TreeNode
import dev.unidroid.assets.TypeTree

/**
 * Unity converts data of another version by itself, field by field, but a field the data doesn't have is not always
 * safe to leave out. Objects with such a gap are rewritten in the engine's own layout with the missing part worked out.
 */
object DataUpgrade {
    /**
     * Audio mixers: only Unity 2021.3 stores which sound group feeds which ("groupConnections"). The engine doesn't
     * clear the list when it is missing and then follows whatever was in memory (a crash as soon as sound starts).
     */
    private val MIXERS = setOf(240, 241)

    /**
     * Animations: Unity 6 counts the curves that switch between pictures apart from the others. The engine knows one count
     * for both; with 0 curves where a picture animation should be it reads from nowhere and crashes.
     */
    const val ANIMATION = 74
    private const val CURVES = "m_MuscleClip/m_Clip/data/m_StreamedClip/"

    /**
     * Pictures of a font's letters that are made while playing: Unity 6 ships them as 1 x 1, the engine takes only 0 x 0 for
     * "not made yet". With 1 x 1 it draws letters into a picture it believes to be full size, over whatever lies behind it.
     */
    const val TEXTURE = 28
    /** Larger ones hold a real picture and needn't be read. */
    const val PLACEHOLDER = 1024L

    /**
     * Sound sources: since Unity 2023.2 the sound is in "m_Resource"; the field the engine reads is still there, but empty.
     * Everything set in the editor (mostly the music) would stay silent without a word in the log.
     */
    const val SOUND = 82

    /**
     * What plays a cutscene (Timeline) finds the people and cameras of its scene by name. Until some 2019.4 the names are
     * numbers in the data; the engine expects texts and would find nobody.
     */
    const val DIRECTOR = 320
    private fun numbered(t: List<TreeNode>) = t.indices.any { t[it].type == "string" && t.getOrNull(it + 1).let { n -> n != null && n.type == "int" && n.level > t[it].level } }

    /** The objects of a class stay in the game's own layout, with the numbers in it put right. */
    fun inPlace(classId: Int) = classId == ANIMATION || classId == TEXTURE || classId == SOUND

    private fun sound(data: ByteArray, game: List<TreeNode>): ByteArray {
        val to = tree(game).locate(Bin(data, 0, false), "m_audioClip"); val from = tree(game).locate(Bin(data, 0, false), "m_Resource")
        if (to != null && from != null && (from until from + LINK).any { data[it] != 0.toByte() }) data.copyInto(data, to, from, from + LINK)
        return data
    }
    /** Bytes of a link to another object: which file, which object. */
    private const val LINK = 12

    private fun letters(data: ByteArray, game: List<TreeNode>): ByteArray {
        fun number(name: String) = tree(game).locate(Bin(data, 0, false), name)?.let { Bin(data, it, false).i32() }
        if (number("m_Width") != 1 || number("m_Height") != 1 || number("m_TextureFormat") != 1) return data
        val b = Bin(data, 0, false); val t = LinkedHashMap(tree(game).read(b))
        if (data.size - b.pos !in setOf(0, 24) || !t["m_Name"].toString().endsWith("Atlas") || (t["image data"] as? ByteArray)?.size != 1) return data
        t["m_Width"] = 0; t["m_Height"] = 0; t["m_CompleteImageSize"] = 0; t["image data"] = ByteArray(0)
        val out = BinOut(); tree(game).write(t, out); return out.toByteArray() + data.copyOfRange(b.pos, data.size)   // the edition for China has 24 bytes more
    }

    private fun curves(data: ByteArray, game: List<TreeNode>): ByteArray {
        val at = tree(game).locate(Bin(data, 0, false), CURVES + "curveCount"); val more = tree(game).locate(Bin(data, 0, false), CURVES + "discreteCurveCount")
        if (at == null || more == null) return data
        val n = Bin(data, at, false).u16() + Bin(data, more, false).u16()
        data[at] = n.toByte(); data[at + 1] = (n shr 8).toByte()
        return data
    }

    fun needed(classId: Int, game: List<TreeNode>?, engine: List<TreeNode>?): Boolean =
        game != null && engine != null && when (classId) {
            in MIXERS -> engine.any { it.name == "groupConnections" } && game.none { it.name == "groupConnections" }
            ANIMATION -> game.any { it.name == "discreteCurveCount" } && engine.none { it.name == "discreteCurveCount" }
            SOUND -> game.any { it.name == "m_Resource" } && engine.none { it.name == "m_Resource" }
            DIRECTOR -> numbered(game) && !numbered(engine)
            TEXTURE -> game.any { it.name == "image data" } && game.any { it.name == "m_TextureFormat" }
            else -> false
        }

    fun apply(classId: Int, data: ByteArray, game: List<TreeNode>, engine: List<TreeNode>): ByteArray =
        when (classId) { ANIMATION -> curves(data, game); TEXTURE -> letters(data, game); SOUND -> sound(data, game); DIRECTOR -> { val out = BinOut(); tree(engine).write(tree(game).read(Bin(data, 0, false)), out); out.toByteArray() }; else -> mixer(data, game, engine) }

    private fun mixer(data: ByteArray, game: List<TreeNode>, engine: List<TreeNode>): ByteArray {
        val b = Bin(data, 0, false); val m = LinkedHashMap(tree(game).read(b))
        check(b.pos == data.size) { "audio mixer not understood (${b.pos} of ${data.size} bytes)" }
        @Suppress("UNCHECKED_CAST") val c = LinkedHashMap(m["m_MixerConstant"] as Map<String, Any?>)
        fun list(k: String) = (c[k] as? List<*>).orEmpty().map { it as Map<*, *> }
        fun int(e: Map<*, *>, k: String) = (e[k] as? Number)?.toLong()?.toInt() ?: -1
        val effects = list("effects")
        c["groupConnections"] = connections(list("groups").map { int(it, "parentConstantIndex") },
            effects.mapIndexedNotNull { i, e -> effects.getOrNull(int(e, "sendTargetEffectIndex"))?.let { t -> Triple(int(e, "groupConstantIndex"), int(t, "groupConstantIndex"), i) } })
            .map { (from, to, effect) -> mapOf("sourceGroupIndex" to from, "targetGroupIndex" to to, "sendEffectIndex" to effect) }
        m["m_MixerConstant"] = c
        val out = BinOut(); tree(engine).write(m, out); return out.toByteArray()
    }

    /**
     * (group, the group it feeds, the Send effect it goes through or -1 for its parent). The engine works out how loud
     * each group ends up in a single pass over this list, so a group's own outputs come before anything that feeds it.
     */
    fun connections(parents: List<Int>, sends: List<Triple<Int, Int, Int>>): List<Triple<Int, Int, Int>> {
        val left = (parents.mapIndexedNotNull { g, p -> if (p in parents.indices) Triple(g, p, -1) else null } +
            sends.filter { it.first in parents.indices && it.second in parents.indices }).toMutableList()
        val out = ArrayList<Triple<Int, Int, Int>>(left.size)
        while (left.isNotEmpty()) {
            val waiting = left.mapTo(HashSet()) { it.first }
            val ready = left.filter { it.second !in waiting }.ifEmpty { left.toList() }   // a loop can't be ordered
            out += ready; left -= ready.toSet()
        }
        return out
    }

    /**
     * A font's size in script data: a whole number in the engine, a fraction since Unity 2023. Where Unity expects the
     * one and finds the other it reads 0, and every letter ends up at "not a number".
     */
    private fun fontSizes(t: List<TreeNode>): Map<Int, String> {
        val found = LinkedHashMap<Int, String>(); val above = ArrayList<TreeNode>()
        for ((i, n) in t.withIndex()) {
            while (above.isNotEmpty() && above.last().level >= n.level) above.removeAt(above.size - 1)   // removeLast() of an ArrayList is only there since Android 15
            if (n.name == "m_PointSize" && n.type == "float" && above.lastOrNull()?.type == "FaceInfo" && above.none { it.type == "Array" }) found[i] = (above.drop(1) + n).joinToString("/") { it.name }
            above += n
        }
        return found
    }
    /** A script's layout as the engine reads it; the same list if nothing is different. */
    fun script(t: List<TreeNode>): List<TreeNode> = named(fontSizes(t).let { f -> if (f.isEmpty()) t else t.mapIndexed { i, n -> if (i in f) TreeNode("int", n.name, n.level, n.byteSize, n.version, n.typeFlags, n.meta) else n } })
    /** With texts where names are numbers. */
    private fun named(t: List<TreeNode>): List<TreeNode> = if (!numbered(t) || t.any { it.type == "ManagedReferencesRegistry" }) t else buildList {
        for ((i, n) in t.withIndex()) {
            val up = t.getOrNull(i - 1)
            if (n.type == "int" && up?.type == "string" && n.level > up.level) {
                add(TreeNode("string", n.name, n.level, -1, meta = 0xc000)); add(TreeNode("Array", "Array", n.level + 1, -1, typeFlags = 1, meta = 0x4001)); add(TreeNode("int", "size", n.level + 2, 4, meta = 0x1)); add(TreeNode("char", "data", n.level + 2, 1, meta = 0x1))
            } else add(if (n.type == "string" && t.getOrNull(i + 1).let { it != null && it.type == "int" && it.level > n.level }) TreeNode("string", n.name, n.level, -1, n.version, n.typeFlags, n.meta) else n)
        }
    }
    /** Puts the numbers of a script's object right for that layout; null if there is nothing to do for this script. */
    fun script(t: List<TreeNode>, before: ((ByteArray) -> ByteArray)?): ((Long, ByteArray) -> ByteArray)? {
        val paths = fontSizes(t).values; val texts = script(t).takeIf { numbered(t) && !numbered(it) }; if (paths.isEmpty() && before == null && texts == null) return null
        return { _, original ->
            val data = before?.invoke(original) ?: original
            for (p in paths) tree(t).locate(Bin(data, 0, false), p)?.let { at ->
                val whole = Math.round(Float.fromBits(Bin(data, at, false).i32()))
                for (k in 0..3) data[at + k] = (whole shr 8 * k).toByte()
            }
            if (texts == null) data else { val out = BinOut(); tree(texts).write(tree(t).read(Bin(data, 0, false)), out); out.toByteArray() }
        }
    }

    /** Whether a script's data names classes in words: what a button calls when it's pressed (UnityEvent). */
    fun namesTypes(t: List<TreeNode>) = t.any { it.name == "m_ObjectArgumentAssemblyTypeName" }
    /**
     * "Shop.Item, Shop.Runtime" -> "Shop.Item, U0__________" for DLLs that have another name in the engine. It looks a
     * button's argument up by that name; without it the function isn't found and the button does nothing.
     */
    fun typeNames(d: ByteArray, dlls: Map<String, String>, layout: List<TreeNode>? = null): ByteArray {
        // only the button's own fields: other texts of the same script are the game's business (Naninovel compares such names itself)
        layout?.let { tree(it).texts(Bin(d, 0, false), TYPE_NAMES) }?.let { return typeNamesAt(d, dlls, it) }
        class Found(val at: Int, val length: Int, val text: String)
        val found = java.util.TreeMap<Int, Found>()
        for ((from, to) in dlls) {
            val f = ", $from".toByteArray(); var i = 4
            while (i + f.size <= d.size) {
                if (d[i] != f[0] || !f.indices.all { d[i + it] == f[it] }) { i++; continue }
                val end = i + f.size
                // the text starts at a multiple of 4 with its length; a class name is plain, visible text
                var start = i; while (start > 0 && d[start - 1] in 32..126) start--
                for (at in (maxOf(0, start - 4) + 3) / 4 * 4..i - 5 step 4) {
                    val n = Bin(d, at, false).i32(); val stop = at + 4 + n
                    if (n < end - at - 4 || n > 4096 || stop > d.size || (at + 4 until stop).any { d[it] !in 32..126 }) continue
                    val text = String(d, at + 4, n); val rest = text.substring(end - at - 4)
                    if (rest.isEmpty() || rest.startsWith(", Version=")) found[at] = Found(at, (n + 7) / 4 * 4, text.substring(0, i - at - 4) + ", " + to + rest)
                    break
                }
                i = end
            }
        }
        if (found.isEmpty()) return d
        val o = BinOut(); var pos = 0
        for (x in found.values) { o.bytes(d.copyOfRange(pos, x.at)); val t = x.text.toByteArray(); o.i32(t.size); o.bytes(t); o.align(4); pos = minOf(x.at + x.length, d.size) }
        o.bytes(d.copyOfRange(pos, d.size)); return o.toByteArray()
    }

    private val TYPE_NAMES = setOf("m_ObjectArgumentAssemblyTypeName", "m_TargetAssemblyTypeName")
    private fun typeNamesAt(d: ByteArray, dlls: Map<String, String>, places: List<Int>): ByteArray {
        val o = BinOut(); var pos = 0
        for (at in places) {
            val b = Bin(d, at, false); val text = b.str(); val cut = text.indexOf(", "); if (cut < 0) continue
            val home = text.substring(cut + 2).substringBefore(','); val to = dlls[home] ?: continue
            val t = (text.substring(0, cut + 2) + to + text.substring(cut + 2 + home.length)).toByteArray()
            o.bytes(d.copyOfRange(pos, at)); o.i32(t.size); o.bytes(t); o.align(4); pos = b.pos
        }
        if (pos == 0) return d
        o.bytes(d.copyOfRange(pos, d.size)); return o.toByteArray()
    }

    private fun tree(t: List<TreeNode>) = TypeTree(t.map { TypeTree.Node(it.type, it.name, it.byteSize, it.level, it.meta) })
}
