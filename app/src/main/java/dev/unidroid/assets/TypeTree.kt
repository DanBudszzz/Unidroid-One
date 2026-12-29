package dev.unidroid.assets

/**
 * A Unity type tree: the field list Unity stores next to each object type in
 * asset bundles. Reading objects through it works for any Unity version
 * without hard-coded layouts.
 */
class TypeTree(val nodes: List<Node>, private val references: References? = null) {

    /**
     * Objects kept by [SerializeReference] fields are stored after all other fields, each with the name of its class, and only
     * that name tells what follows. Up to Unity 2021.1 they had 32-bit numbers and an end mark, since then 64-bit ones and a
     * count; both are read, the second is written.
     */
    interface References {
        val old: Boolean
        /** The table may stand before the object's own fields (6000.7). */
        val leads: Boolean get() = false
        /** The class's fields; null if it isn't known. */
        fun fields(cls: String, namespace: String, assembly: String): TypeTree?
        /** Called for each object read; the assembly's name (length first) is at [at]. */
        fun met(cls: String, namespace: String, assembly: String, at: Int) {}
    }

    class Node(val type: String, val name: String, val byteSize: Int, val level: Int, val metaFlag: Int) {
        val align get() = metaFlag and 0x4000 != 0
    }

    fun read(b: Bin): Map<String, Any?> {
        @Suppress("UNCHECKED_CAST")
        val m = LinkedHashMap<String, Any?>()
        var i = 1
        val end = subtreeEnd(0); var led = false
        while (i < end) {
            if (led && nodes[i].type == "ManagedReferencesRegistry") { i = subtreeEnd(i); continue }
            val name = nodes[i].name; val (v, next) = value(b, i); m[name] = v; i = next
            if (name == "m_Name" && references?.leads == true && nodes.any { it.type == "ManagedReferencesRegistry" }) leading(b)?.let { m["references"] = it; led = true }
        }
        if (nodes[0].align) b.align(4)
        return m
    }

    /** Where the field [path] ("m_Outer/m_Inner") of the object at [b] starts, without reading the rest; null if there is none. */
    fun locate(b: Bin, path: String): Int? {
        val steps = path.split('/'); var i = 1; var end = subtreeEnd(0); var depth = 0
        while (i < end) {
            if (nodes[i].name != steps[depth]) { skip(b, i); i = subtreeEnd(i); continue }
            if (++depth == steps.size) return b.pos
            end = subtreeEnd(i); i++
        }
        return null
    }

    /** Where every text field with one of these [names] starts, in lists too; null if the object can't be walked through to its end. */
    fun texts(b: Bin, names: Set<String>): List<Int>? {
        if (nodes.any { it.type == "ManagedReferencesRegistry" }) return null
        val out = ArrayList<Int>(); val end = subtreeEnd(0); var i = 1
        return runCatching { while (i < end) { skip(b, i) { n, at -> if (n.name in names) out += at }; i = subtreeEnd(i) }; out }.getOrNull()
    }

    private fun skip(b: Bin, i: Int, met: ((Node, Int) -> Unit)? = null) {
        val n = nodes[i]; val end = subtreeEnd(i); var align = n.align
        if (met != null && n.type == "string" && !numbered(i)) met(n, b.pos)
        if (numbered(i)) b.pos += 4
        else if (n.type == "string" || n.type == "TypelessData") { val size = b.i32(); b.pos += size; align = align || n.type == "string" }
        else if (i + 1 < end && nodes[i + 1].type == "Array") {
            val count = b.i32(); val e = i + 3; align = align || nodes[i + 1].align
            val flat = (e until end).none { nodes[it].align || nodes[it].type == "Array" || nodes[it].type == "string" }
            if (flat) b.pos += count * (e until end).filter { subtreeEnd(it) == it + 1 }.sumOf { nodes[it].byteSize } else repeat(count) { skip(b, e, met) }
        } else if (end == i + 1) b.pos += n.byteSize
        else { var j = i + 1; while (j < end) { skip(b, j, met); j = subtreeEnd(j) } }
        if (align) b.align(4)
    }

    /** Until 2019.4 the names of a cutscene's links (PropertyName) are stored as numbers, although Unity calls them texts. */
    private fun numbered(i: Int) = nodes[i].type == "string" && nodes.getOrNull(i + 1).let { it != null && it.type == "int" && it.level > nodes[i].level }

    /** Index just past the subtree rooted at [i]. */
    private fun subtreeEnd(i: Int): Int {
        val lv = nodes[i].level
        var j = i + 1
        while (j < nodes.size && nodes[j].level > lv) j++
        return j
    }

    /** Reads the value of node [i]; returns it and the index of the next sibling. */
    private fun value(b: Bin, i: Int): Pair<Any?, Int> {
        val n = nodes[i]
        val end = subtreeEnd(i)
        var align = n.align
        val v: Any? = when (n.type) {
            "SInt8" -> b.u8().toByte().toInt()
            "UInt8", "char" -> b.u8()
            "bool" -> b.bool()
            "SInt16", "short" -> b.i16()
            "UInt16", "unsigned short" -> b.u16()
            "SInt32", "int", "Type*" -> b.i32()
            "UInt32", "unsigned int" -> b.u32()
            "SInt64", "long long", "UInt64", "unsigned long long", "FileSize" -> b.i64()
            "float" -> Float.fromBits(b.i32())
            "double" -> Double.fromBits(b.i64())
            "string" -> if (numbered(i)) b.i32().also { if (nodes[i + 1].align) align = true } else { val s = b.str0(); if (end > i + 1 && nodes[i + 1].align) align = true; s }
            "TypelessData" -> { val sz = b.i32(); b.bytes(sz) }
            "managedReference", "managedRefArrayItem" -> mapOf("rid" to if (references?.old == true) b.i32().toLong() else b.i64())
            "ManagedReferencesRegistry" -> registry(b)
            "map" -> {
                // map -> Array(size, data:pair(first, second))
                val arr = i + 1
                val pair = arr + 2
                val first = pair + 1
                val second = subtreeEnd(first)
                if (nodes[arr].align) align = true
                val count = b.i32()
                val out = ArrayList<Pair<Any?, Any?>>(minOf(count, 4096))
                repeat(count) { val (k, _) = value(b, first); val (x, _) = value(b, second); out += k to x }
                out
            }
            else -> {
                if (i + 1 < end && nodes[i + 1].type == "Array") {
                    val arr = i + 1
                    if (nodes[arr].align) align = true
                    val count = b.i32()
                    val elem = arr + 2
                    val et = nodes[elem]
                    if ((et.type == "UInt8" || et.type == "char" || et.type == "SInt8") && subtreeEnd(elem) == elem + 1) b.bytes(count)
                    else {
                        val out = ArrayList<Any?>(minOf(count, 65536))
                        repeat(count) { out += value(b, elem).first }
                        out
                    }
                } else if (end == i + 1) {
                    // unknown primitive: read by size
                    when (n.byteSize) { 1 -> b.u8(); 2 -> b.i16(); 4 -> b.i32(); 8 -> b.i64(); else -> null }
                } else {
                    val m = LinkedHashMap<String, Any?>()
                    var j = i + 1
                    while (j < end) { val (x, next) = value(b, j); m[nodes[j].name] = x; j = next }
                    m
                }
            }
        }
        if (align) b.align(4)
        return v to end
    }

    private fun registry(b: Bin): Map<String, Any?> {
        val known = references ?: error("no classes for [SerializeReference]")
        val version = b.i32(); check(version == if (known.old) 1 else 2) { "[SerializeReference] table of version $version" }
        val out = ArrayList<Map<String, Any?>>()
        fun text() = b.str0().also { b.align(4) }
        fun next(id: Long?): Boolean {
            val rid = id ?: b.i64(); val cls = text(); val ns = text(); val at = b.pos; val asm = text()
            if (id != null && cls == "Terminus" && ns == "UnityEngine.DMAT") return false
            val data = if (cls.isEmpty()) null else {
                known.met(cls, ns, asm, at)
                (known.fields(cls, ns, asm) ?: error("unknown class $ns.$cls behind [SerializeReference]")).read(b)
            }
            out += mapOf("rid" to rid, "type" to mapOf("class" to cls, "ns" to ns, "asm" to asm), "data" to data)
            return true
        }
        if (known.old) { var n = 0L; while (next(n)) n++ } else repeat(b.i32()) { next(null) }
        b.align(4)
        return mapOf("version" to 2, "RefIds" to out)
    }

    /**
     * Since 6000.7 the table comes before the object's own fields: its version (3) and length, the classes, then per entry
     * its number, class and length, then all their fields one after the other. Null if there is none here.
     */
    private fun leading(b: Bin): Map<String, Any?>? {
        val start = b.pos; val known = references!!
        if (b.pos + 12 > b.buf.size || b.i32() != 3) { b.pos = start; return null }
        val end = b.i32() + b.pos; val n = b.i32()
        if (end !in b.pos..b.buf.size || n !in 0..65536) { b.pos = start; return null }
        fun text() = b.str0().also { b.align(4) }
        val types = List(n) { val cls = text(); val ns = text(); val at = b.pos; val asm = text(); if (cls.isNotEmpty()) known.met(cls, ns, asm, at); Triple(cls, ns, asm) }
        val entries = List(b.i32()) { Triple(b.i64(), b.i32(), b.i32()) }
        val out = entries.map { (rid, type, size) ->
            val (cls, ns, asm) = types.getOrNull(type) ?: Triple("", "", ""); val next = b.pos + size
            val data = if (cls.isEmpty()) null else (known.fields(cls, ns, asm) ?: error("unknown class $ns.$cls behind [SerializeReference]")).read(b)
            b.align(4); check(b.pos == next) { "$ns.$cls behind [SerializeReference] has another length" }
            mapOf("rid" to rid, "type" to mapOf("class" to cls, "ns" to ns, "asm" to asm), "data" to data)
        }
        check(b.pos == end) { "[SerializeReference] table has another length" }
        return mapOf("version" to 2, "RefIds" to out + mapOf("rid" to NONE, "type" to mapOf("class" to "", "ns" to "", "asm" to ""), "data" to null))   // empty fields say -2 without an entry
    }

    /** The numbers of the empty entries in a table read by [registry]: the older form has one for each empty field, the newer one -2 for all. */
    private fun empty(m: Map<String, Any?>): Set<Long> = ((m["references"] as? Map<*, *>)?.get("RefIds") as? List<*>).orEmpty()
        .filter { ((it as Map<*, *>)["type"] as Map<*, *>)["class"] == "" }.mapTo(HashSet()) { (it as Map<*, *>)["rid"] as Long }

    private fun putRegistry(o: BinOut, v: Any?) {
        val all = (v as? Map<*, *>)?.get("RefIds") as? List<*> ?: emptyList<Any?>()
        fun type(e: Any?, k: String) = (((e as Map<*, *>)["type"] as Map<*, *>)[k] as String)
        fun text(s: String) { o.str0(s); o.align(4) }
        val real = all.filter { type(it, "class").isNotEmpty() }
        o.i32(2); o.i32(real.size + if (real.size < all.size) 1 else 0)
        if (real.size < all.size) { o.i64(NONE); repeat(3) { text("") } }
        for (e in real) {
            o.i64(num((e as Map<*, *>)["rid"]).toLong()); for (k in listOf("class", "ns", "asm")) text(type(e, k))
            @Suppress("UNCHECKED_CAST")
            references!!.fields(type(e, "class"), type(e, "ns"), type(e, "asm"))!!.also { it.nulls = nulls }.write(e["data"] as Map<String, Any?>, o)
        }
        o.align(4)
    }
    private var nulls: Set<Long> = emptySet()

    /** Serializes [m] with this type tree (inverse of [read]). Missing values are written as zero/empty. */
    fun write(m: Map<String, Any?>, out: BinOut) {
        if (nodes.any { it.type == "ManagedReferencesRegistry" }) nulls = empty(m)
        var i = 1
        val end = subtreeEnd(0)
        while (i < end) { i = put(out, i, m[nodes[i].name]) }
        if (nodes[0].align) out.align(4)
    }

    private fun num(v: Any?): Number = when (v) { is Number -> v; is Boolean -> if (v) 1 else 0; else -> 0 }

    private fun put(o: BinOut, i: Int, v: Any?): Int {
        val n = nodes[i]
        val end = subtreeEnd(i)
        var align = n.align
        when (n.type) {
            "SInt8", "UInt8", "char" -> o.u8(num(v).toInt())
            "bool" -> o.u8(if (v == true || (v is Number && v.toInt() != 0)) 1 else 0)
            "SInt16", "short", "UInt16", "unsigned short" -> o.i16(num(v).toInt())
            "SInt32", "int", "Type*", "UInt32", "unsigned int" -> o.i32(num(v).toLong().toInt())
            "SInt64", "long long", "UInt64", "unsigned long long", "FileSize" -> o.i64(num(v).toLong())
            "float" -> o.f32(num(v).toFloat())
            "double" -> o.f64(num(v).toDouble())
            "string" -> if (numbered(i)) o.i32(num(v).toInt()) else { o.str0(v as? String ?: (v as? Number)?.let(::nameOf) ?: ""); if (end > i + 1 && nodes[i + 1].align) align = true }
            "managedReference", "managedRefArrayItem" -> o.i64(((v as? Map<*, *>)?.get("rid") as? Long)?.takeIf { it !in nulls } ?: NONE)
            "ManagedReferencesRegistry" -> putRegistry(o, v)
            "TypelessData" -> { val b = v as? ByteArray ?: ByteArray(0); o.i32(b.size); o.bytes(b) }
            "map" -> {
                val arr = i + 1; val first = arr + 3; val second = subtreeEnd(first)
                if (nodes[arr].align) align = true
                val l = v as? List<*> ?: emptyList<Any?>()
                o.i32(l.size)
                for (e in l) { val p = e as Pair<*, *>; put(o, first, p.first); put(o, second, p.second) }
            }
            else -> {
                if (i + 1 < end && nodes[i + 1].type == "Array") {
                    val arr = i + 1
                    if (nodes[arr].align) align = true
                    val elem = arr + 2
                    when (v) {
                        is ByteArray -> { o.i32(v.size); o.bytes(v) }
                        is List<*> -> { o.i32(v.size); for (x in v) put(o, elem, x) }
                        else -> o.i32(0)
                    }
                } else if (end == i + 1) {
                    when (n.byteSize) { 1 -> o.u8(num(v).toInt()); 2 -> o.i16(num(v).toInt()); 4 -> o.i32(num(v).toInt()); 8 -> o.i64(num(v).toLong()) }
                } else {
                    val m = v as? Map<*, *> ?: emptyMap<String, Any?>()
                    var j = i + 1
                    while (j < end) { j = put(o, j, m[nodes[j].name]) }
                }
            }
        }
        if (align) o.align(4)
        return end
    }

    companion object {
        /** A text for such a number: which one doesn't matter as long as it is the same everywhere. */
        fun nameOf(number: Number) = if (number.toInt() == 0) "" else "#${number.toInt()}"
        /** Number of an empty [SerializeReference] field. */
        private const val NONE = -2L

        fun parse(b: Bin, count: Int, strBytes: Int, v19: Boolean): TypeTree {
            val nodeSize = if (v19) 32 else 24
            val strStart = b.pos + count * nodeSize
            val raw = ArrayList<IntArray>(count)
            repeat(count) {
                b.u16()                    // version
                val level = b.u8()
                b.u8()                     // type flags
                val typeOff = b.i32()
                val nameOff = b.i32()
                val size = b.i32()
                b.i32()                    // index
                val meta = b.i32()
                if (v19) b.i64()           // ref type hash
                raw += intArrayOf(level, typeOff, nameOff, size, meta)
            }
            fun str(off: Int): String {
                if (off < 0) return COMMON[off and 0x7FFFFFFF] ?: "?"
                var e = strStart + off
                while (e < strStart + strBytes && b.buf[e] != 0.toByte()) e++
                return String(b.buf, strStart + off, e - strStart - off, Charsets.UTF_8)
            }
            return TypeTree(raw.map { Node(str(it[1]), str(it[2]), it[3], it[0], it[4]) })
        }

        /** Unity's shared type-tree strings, addressed by offset (high bit set). */
        private val COMMON: Map<Int, String> by lazy {
            val names = listOf("AABB", "AnimationClip", "AnimationCurve", "AnimationState", "Array", "Base", "BitField", "bitset", "bool",
                "char", "ColorRGBA", "Component", "data", "deque", "double", "dynamic_array", "FastPropertyName", "first", "float", "Font",
                "GameObject", "Generic Mono", "GradientNEW", "GUID", "GUIStyle", "int", "list", "long long", "map", "Matrix4x4f", "MdFour",
                "MonoBehaviour", "MonoScript", "m_ByteSize", "m_Curve", "m_EditorClassIdentifier", "m_EditorHideFlags", "m_Enabled",
                "m_ExtensionPtr", "m_GameObject", "m_Index", "m_IsArray", "m_IsStatic", "m_MetaFlag", "m_Name", "m_ObjectHideFlags",
                "m_PrefabInternal", "m_PrefabParentObject", "m_Script", "m_StaticEditorFlags", "m_Type", "m_Version", "Object", "pair",
                "PPtr<Component>", "PPtr<GameObject>", "PPtr<Material>", "PPtr<MonoBehaviour>", "PPtr<MonoScript>", "PPtr<Object>",
                "PPtr<Prefab>", "PPtr<Sprite>", "PPtr<TextAsset>", "PPtr<Texture>", "PPtr<Texture2D>", "PPtr<Transform>", "Prefab",
                "Quaternionf", "Rectf", "RectInt", "RectOffset", "second", "set", "short", "size", "SInt16", "SInt32", "SInt64", "SInt8",
                "staticvector", "string", "TextAsset", "TextMesh", "Texture", "Texture2D", "Transform", "TypelessData", "UInt16", "UInt32",
                "UInt64", "UInt8", "unsigned int", "unsigned long long", "unsigned short", "vector", "Vector2f", "Vector3f", "Vector4f",
                "m_ScriptingClassIdentifier", "Gradient", "Type*", "int2_storage", "int3_storage", "BoundsInt", "m_CorrespondingSourceObject",
                "m_PrefabInstance", "m_PrefabAsset", "FileSize", "Hash128")
            val m = HashMap<Int, String>(); var off = 0
            for (n in names) { m[off] = n; off += n.toByteArray().size + 1 }
            m
        }
    }
}
