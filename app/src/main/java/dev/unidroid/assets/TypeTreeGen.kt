package dev.unidroid.assets

/**
 * One node of a Unity type tree, as written in a serialized file (formats 17-21).
 * [meta] bit 0x4000 = align to 4 bytes after this value, 0x8000 = some child aligns.
 */
class TreeNode(
    val type: String, val name: String, val level: Int, var byteSize: Int,
    val version: Int = 1, val typeFlags: Int = 0, var meta: Int = 0,
) {
    fun dump() = "${"  ".repeat(level)}$type $name size=$byteSize v=$version tf=$typeFlags meta=0x${Integer.toHexString(meta)}"
}

/**
 * Builds the type trees Unity would write for a game's MonoBehaviour / ScriptableObject classes, from
 * the game's DLLs (and the engine DLLs in its Managed folder, for Unity's own serializable classes such
 * as UnityEvent). PC builds strip type trees; without them a player that wasn't built with the game's
 * scripts (a version runner) refuses the data. Checked against trees Unity itself wrote for Doki Doki
 * Literature Club Plus (2019.4) and Samurai Vandalism (2018.3).
 */
class TypeTreeGen(
    private val set: AssemblySet, private val unityMajor: Int,
    /** A Unity type's layout as it appears inside Unity's own classes of the game's version ("Gradient"), root first at level 0. */
    private val engine: (String) -> List<TreeNode>? = { null },
) {

    class Unsupported(why: String) : Exception(why)

    /** Full tree of a script class ("Namespace.Class", nested "Outer/Inner"), or null if the class isn't in the DLLs. */
    fun forScript(fullName: String): List<TreeNode>? {
        val (m, t) = set.find(fullName) ?: return null
        val out = baseOnly()
        classFields(m, t, 1, emptyList(), 0, out)
        if (out.any { it.type in REFERENCE }) registry(out)
        return out
    }

    /** Fields of a class that a [SerializeReference] field points to, as listed in the file's table of such classes; null if it isn't in the DLLs. */
    fun forReference(cls: String, namespace: String): List<TreeNode>? {
        if ('[' in cls) throw Unsupported("generic class $cls behind [SerializeReference]")
        val (m, t) = set.find(if (namespace.isEmpty()) cls else "$namespace.$cls") ?: return null
        val out = ArrayList<TreeNode>(); val root = TreeNode(cls.substringAfterLast('/'), "Base", 0, -1); out += root
        classFields(m, t, 1, emptyList(), 0, out)
        finish(root, out, 1)
        return out
    }

    /** What follows the fields of an object that has [SerializeReference] ones: every object they point to, with its class and data. */
    private fun registry(out: MutableList<TreeNode>) {
        // flags as in bundles Unity's own editor wrote: the engine finds the table and the numbers by them
        out += TreeNode("ManagedReferencesRegistry", "references", 1, -1, typeFlags = 4, meta = 0x8001)
        out += TreeNode("int", "version", 2, 4, meta = 0x1)
        out += TreeNode("vector", "RefIds", 2, -1, meta = 0x8001)
        out += TreeNode("Array", "Array", 3, -1, typeFlags = 1, meta = 0xC001); out += TreeNode("int", "size", 4, 4, meta = 0x1)
        out += TreeNode("ReferencedObject", "data", 4, -1, meta = 0x8001)
        out += TreeNode("SInt64", "rid", 5, 8, meta = 0x1)
        out += TreeNode("ReferencedManagedType", "type", 5, -1, meta = 0x208001)
        for (n in listOf("class", "ns", "asm")) {
            out += TreeNode("string", n, 6, -1, meta = 0x208001)
            out += TreeNode("Array", "Array", 7, -1, typeFlags = 1, meta = 0x204001)
            out += TreeNode("int", "size", 8, 4, meta = 0x200001); out += TreeNode("char", "data", 8, 1, meta = 0x200001)
        }
        out += TreeNode("ReferencedObjectData", "data", 5, 0, meta = 0x1)
    }

    /** A field that keeps an object by number; that object itself is in the registry. */
    private fun reference(collection: String?, name: String, level: Int, out: MutableList<TreeNode>) {
        if (collection == null) { out += TreeNode("managedReference", name, level, 8, typeFlags = 2); out += TreeNode("SInt64", "rid", level + 1, 8); return }
        out += TreeNode(collection, name, level, -1, typeFlags = 8); out += TreeNode("Array", "Array", level + 1, -1, typeFlags = 1); out += TreeNode("int", "size", level + 2, 4)
        out += TreeNode("managedRefArrayItem", "data", level + 2, 8, typeFlags = 2); out += TreeNode("SInt64", "rid", level + 3, 8)
    }

    /** Unity ignores the attribute on numbers, text, structs and its own objects, and on lists of those. */
    private fun referable(t: Ty): Boolean {
        val s = t.sig
        if (s is DotNetMeta.Sig.Prim) return s.code == 0x1C            // object
        if (s is DotNetMeta.Sig.Named && (s.valueType || s.coded and 3 == 2)) return false
        val n = nameOf(t) ?: return false
        if (n == "System.String") return false
        val (dm, dt) = set.find(n) ?: return !n.startsWith("UnityEngine.")
        return !derivesFromUnityObject(dm, dt) && dm.nameOf(dt.extends) !in setOf("System.ValueType", "System.Enum")
    }

    /** MonoBehaviour's own fields only: for a script that can't be found (Unity reads those and skips the rest). */
    fun baseOnly(): MutableList<TreeNode> {
        val out = ArrayList<TreeNode>()
        out += TreeNode("MonoBehaviour", "Base", 0, -1, meta = 0x8000)
        out += TreeNode("PPtr<GameObject>", "m_GameObject", 1, 12, meta = 0x41)
        out += TreeNode("int", "m_FileID", 2, 4, meta = 0x41)
        out += TreeNode("SInt64", "m_PathID", 2, 8, meta = 0x41)
        out += TreeNode("UInt8", "m_Enabled", 1, 1, meta = 0x4101)
        out += TreeNode("PPtr<MonoScript>", "m_Script", 1, 12)
        out += TreeNode("int", "m_FileID", 2, 4, meta = 0x800001)
        out += TreeNode("SInt64", "m_PathID", 2, 8, meta = 0x800001)
        out += TreeNode("string", "m_Name", 1, -1, meta = 0x88001)
        out += TreeNode("Array", "Array", 2, -1, typeFlags = 1, meta = 0x84001)
        out += TreeNode("int", "size", 3, 4, meta = 0x80001)
        out += TreeNode("char", "data", 3, 1, meta = 0x80001)
        return out
    }

    // ---- fields ----------------------------------------------------------------------------------

    private class Ty(val m: DotNetMeta, val sig: DotNetMeta.Sig, val gen: List<Ty?>)

    private fun classFields(m: DotNetMeta, t: DotNetMeta.TypeDef, level: Int, gen: List<Ty?>, depth: Int, out: MutableList<TreeNode>,
                            start: Int = out.size) {
        // base classes first, down to (not including) Unity's MonoBehaviour/ScriptableObject/Object
        val baseEnc = t.extends
        if (baseEnc != 0) {
            if (baseEnc and 3 == 2) {
                val sig = m.typeSpecSig(baseEnc ushr 2)
                if (sig is DotNetMeta.Sig.Generic) {
                    val bn = m.nameOf(sig.base.coded)
                    if (bn != null && bn !in STOP_BASES) set.find(bn)?.let { (bm, bt) ->
                        classFields(bm, bt, level, sig.args.map { resolve(Ty(m, it, gen)) }, depth, out, start)
                    }
                }
            } else {
                val bn = m.nameOf(baseEnc)
                if (bn != null && bn !in STOP_BASES) set.find(bn)?.let { (bm, bt) -> classFields(bm, bt, level, emptyList(), depth, out, start) }
            }
        }
        for (f in m.fieldsOf(t)) {
            val fl = f.flags
            if (fl and 0x10 != 0 || fl and 0x40 != 0 || fl and 0x20 != 0 || fl and 0x80 != 0) continue   // static, literal, initonly, NotSerialized
            val attrs = m.fieldAttributes[f.index] ?: emptySet()
            val public = fl and 7 == 6
            if (!public && "SerializeField" !in attrs && "SerializeReference" !in attrs) continue
            val ty = resolve(Ty(m, m.fieldSig(f), gen)) ?: continue
            if ("SerializeReference" in attrs && (if (isCollection(ty)) element(ty)?.let { !isCollection(it) && referable(it) } == true else referable(ty))) {
                if ((start until out.size).none { out[it].level == level && out[it].name == f.name }) reference(if (isCollection(ty)) element(ty)?.let { nameOf(it) }?.substringAfterLast('.')?.substringAfterLast('/') ?: "vector" else null, f.name, level, out)
                continue
            }
            if (!serializable(ty, depth)) continue
            if ((start until out.size).any { out[it].level == level && out[it].name == f.name }) continue   // a base class field of the same name wins
            val at = out.size
            field(ty, f.name, level, depth, out, element = false)
            if ("HideInInspector" in attrs) for (i in at until out.size) out[i].meta = out[i].meta or 0x1
        }
    }

    /** Replaces generic parameters (Var) with the actual arguments. */
    private fun resolve(t: Ty?): Ty? {
        if (t == null) return null
        val s = t.sig
        return if (s is DotNetMeta.Sig.Var) t.gen.getOrNull(s.n) else t
    }

    private fun nameOf(t: Ty): String? = when (val s = t.sig) {
        is DotNetMeta.Sig.Named -> if (s.coded and 3 == 2) null else t.m.nameOf(s.coded)
        is DotNetMeta.Sig.Generic -> t.m.nameOf(s.base.coded)
        else -> null
    }

    private fun element(t: Ty): Ty? = when (val s = t.sig) {
        is DotNetMeta.Sig.SzArray -> resolve(Ty(t.m, s.elem, t.gen))
        is DotNetMeta.Sig.Generic -> if (t.m.nameOf(s.base.coded) == "System.Collections.Generic.List`1" && s.args.size == 1) resolve(Ty(t.m, s.args[0], t.gen)) else null
        else -> null
    }

    private fun isCollection(t: Ty) = t.sig is DotNetMeta.Sig.SzArray ||
        (t.sig is DotNetMeta.Sig.Generic && t.m.nameOf((t.sig as DotNetMeta.Sig.Generic).base.coded) == "System.Collections.Generic.List`1")

    private enum class Kind { PRIM, STRING, ENUM, POINTER, NATIVE, CLASS, NONE }

    private fun kind(t: Ty): Kind {
        val s = t.sig
        if (s is DotNetMeta.Sig.Prim) return if (s.code == 0x0E) Kind.STRING else if (s.code in 0x02..0x0D) Kind.PRIM else Kind.NONE
        if (s is DotNetMeta.Sig.Generic) when (t.m.nameOf(s.base.coded)) {
            "UnityEngine.ExposedReference`1" -> return Kind.NATIVE
            "UnityEngine.LazyLoadReference`1" -> return Kind.POINTER
        }
        // an enum declared inside a generic class is generic to .NET, but a plain number to every Unity (SpriteStudio's lists of flags)
        if (s is DotNetMeta.Sig.Generic) nameOf(t)?.let { set.find(it) }?.let { (dm, dt) -> if (dm.nameOf(dt.extends) == "System.Enum") return Kind.ENUM }
        if (s !is DotNetMeta.Sig.Named && !(s is DotNetMeta.Sig.Generic && unityMajor >= 2020)) return Kind.NONE   // generic classes: from Unity 2020.1
        if (s is DotNetMeta.Sig.Named && s.coded and 3 == 2) return Kind.NONE
        val n = nameOf(t) ?: return Kind.NONE
        if (n == "System.String") return Kind.STRING
        if (n in NATIVE) return Kind.NATIVE
        val (dm, dt) = set.find(n) ?: return if (s is DotNetMeta.Sig.Named && !s.valueType && n.startsWith("UnityEngine.")) Kind.POINTER else Kind.NONE
        if (dm.nameOf(dt.extends) == "System.Enum") return Kind.ENUM
        if (derivesFromUnityObject(dm, dt)) return Kind.POINTER
        val serializable = dt.flags and 0x2000 != 0
        val abstractOrInterface = dt.flags and 0xA0 != 0
        if (!serializable || abstractOrInterface) return Kind.NONE
        if (n.startsWith("System.")) return Kind.NONE
        return Kind.CLASS
    }

    private fun serializable(t: Ty, depth: Int): Boolean {
        if (isCollection(t)) {
            val e = element(t) ?: return false
            if (isCollection(e)) return false   // no nested collections
            return kind(e) != Kind.NONE
        }
        return kind(t) != Kind.NONE
    }

    private fun field(t: Ty, name: String, level: Int, depth: Int, out: MutableList<TreeNode>, element: Boolean) {
        if (isCollection(t)) {
            val e = element(t)!!
            val ek = kind(e)
            // arrays and lists alike: "vector" for simple elements, else named after the element type
            val native = ek == Kind.NATIVE && nameOf(e) !in NATIVE_CLASSES
            val outerType = if (ek == Kind.CLASS || (ek == Kind.NATIVE && !native)) typeName(e) else "vector"
            val outer = TreeNode(outerType, name, level, -1); out += outer
            val arr = TreeNode("Array", "Array", level + 1, -1, typeFlags = 1); out += arr
            val size = TreeNode("int", "size", level + 2, 4); out += size
            val start = out.size
            field(e, "data", level + 2, depth, out, element = true)
            val childAligns = out.subList(start, out.size).any { it.meta and 0x4000 != 0 || it.meta and 0x8000 != 0 }
            val elemAlign = ek == Kind.PRIM || ek == Kind.STRING || ek == Kind.ENUM || native
            arr.meta = (if (elemAlign) 0x4000 else 0) or (if (childAligns) 0x8000 else 0)
            outer.meta = if (elemAlign || childAligns) 0x8000 else 0
            // arrays of 1- and 2-byte values: the array as a whole is aligned too
            val small = (ek == Kind.PRIM || ek == Kind.ENUM) && out[start].byteSize in 1..2
            if (small) outer.meta = outer.meta or 0x4000
            if (ek == Kind.PRIM && (e.sig as DotNetMeta.Sig.Prim).code == 0x02) {   // bool[]: the bool flag on every node
                outer.meta = outer.meta or 0x100; arr.meta = arr.meta or 0x100; size.meta = size.meta or 0x100
            }
            return
        }
        when (kind(t)) {
            Kind.PRIM -> {
                val code = (t.sig as DotNetMeta.Sig.Prim).code
                val (ty, size) = PRIMS[code]!!
                var meta = 0
                if (code == 0x02) meta = 0x100                                   // bool
                if (code == 0x03) meta = 0x2000000                               // char
                if (size < 4 && !element) meta = meta or 0x4000
                out += TreeNode(ty, name, level, size, meta = meta)
            }
            Kind.ENUM -> {
                // stored as its underlying integer type
                val code = enumBase(t)
                val (ty, size) = PRIMS[code] ?: ("int" to 4)
                out += TreeNode(ty, name, level, size, meta = if (size < 4 && !element) 0x4000 else 0)
            }
            Kind.STRING -> {
                out += TreeNode("string", name, level, -1, meta = 0x8000)
                out += TreeNode("Array", "Array", level + 1, -1, typeFlags = 1, meta = 0x4001)
                out += TreeNode("int", "size", level + 2, 4, meta = 0x1)
                out += TreeNode("char", "data", level + 2, 1, meta = 0x1)
            }
            Kind.POINTER -> {
                val target = (t.sig as? DotNetMeta.Sig.Generic)?.takeIf { nameOf(t) == "UnityEngine.LazyLoadReference`1" }?.let { resolve(Ty(t.m, it.args[0], t.gen)) }?.let { nameOf(it) }
                out += TreeNode("PPtr<\$${shortName(target ?: nameOf(t)!!)}>", name, level, 12)
                out += TreeNode("int", "m_FileID", level + 1, 4, meta = 0x800001)
                out += TreeNode("SInt64", "m_PathID", level + 1, 8, meta = 0x800001)
            }
            Kind.NATIVE -> native(nameOf(t)!!, name, level, out)
            Kind.CLASS -> {
                val n = nameOf(t)!!
                val (dm, dt) = set.find(n)!!
                val node = TreeNode(shortName(n), name, level, -1); out += node
                val start = out.size
                val args = (t.sig as? DotNetMeta.Sig.Generic)?.args?.map { resolve(Ty(t.m, it, t.gen)) } ?: emptyList()
                if (depth < MAX_DEPTH) classFields(dm, dt, level + 1, args, depth + 1, out)
                finish(node, out, start)
            }
            Kind.NONE -> {}
        }
    }

    private fun enumBase(t: Ty): Int {
        val (dm, dt) = set.find(nameOf(t) ?: return 0x08) ?: return 0x08
        val v = dm.fieldsOf(dt).firstOrNull { it.name == "value__" } ?: return 0x08
        return (dm.fieldSig(v) as? DotNetMeta.Sig.Prim)?.code ?: 0x08
    }

    /** Fixed size when every child has one (Unity adds no padding), and the "a child aligns" flag. */
    private fun finish(node: TreeNode, out: List<TreeNode>, start: Int) {
        val kids = out.subList(start, out.size)
        val direct = kids.filter { it.level == node.level + 1 }
        node.byteSize = if (direct.all { it.byteSize >= 0 }) direct.sumOf { it.byteSize } else -1
        if (kids.any { it.meta and 0x4000 != 0 || it.meta and 0x8000 != 0 }) node.meta = node.meta or 0x8000
    }

    private fun typeName(t: Ty): String = when (kind(t)) {
        Kind.NATIVE -> NATIVE_TYPE[nameOf(t)] ?: shortName(nameOf(t)!!)
        else -> shortName(nameOf(t) ?: "?")
    }

    private fun shortName(full: String) = full.substringAfterLast('/').substringAfterLast('.')

    private fun derivesFromUnityObject(m: DotNetMeta, t: DotNetMeta.TypeDef): Boolean {
        if (m.fullName(t) == "UnityEngine.Object") return true
        var cm = m; var ct = t
        repeat(32) {
            val baseEnc = ct.extends
            if (baseEnc == 0) return false
            val bn = if (baseEnc and 3 == 2) (cm.typeSpecSig(baseEnc ushr 2) as? DotNetMeta.Sig.Generic)?.let { cm.nameOf(it.base.coded) } else cm.nameOf(baseEnc)
            bn ?: return false
            if (bn == "UnityEngine.Object") return true
            if (bn == "System.Object" || bn == "System.ValueType") return false
            val next = set.find(bn) ?: return bn.startsWith("UnityEngine.")
            cm = next.first; ct = next.second
        }
        return false
    }

    // ---- Unity's native-backed serializable types ------------------------------------------------

    private fun native(cls: String, name: String, level: Int, out: MutableList<TreeNode>) {
        fun leaf(t: String, n: String, l: Int, s: Int, meta: Int = 0) { out += TreeNode(t, n, l, s, meta = meta) }
        fun floats(type: String, names: String, meta: Int, kidMeta: Int, version: Int = 1) {
            val ns = names.split(' ')
            out += TreeNode(type, name, level, 4 * ns.size, version = version, meta = meta)
            for (n in ns) leaf("float", n, level + 1, 4, kidMeta)
        }
        when (cls) {
            "UnityEngine.Vector2" -> floats("Vector2f", "x y", 0x200000, 0x200000)
            "UnityEngine.Vector3" -> floats("Vector3f", "x y z", 0x200000, 0x200000)
            "UnityEngine.Vector4" -> floats("Vector4f", "x y z w", 0x200000, 0x200000)
            "UnityEngine.Quaternion" -> floats("Quaternionf", "x y z w", 0x200001, 0x200001)
            "UnityEngine.Color" -> floats("ColorRGBA", "r g b a", 0x200000, 0x200001)
            "UnityEngine.Rect" -> floats("Rectf", "x y width height", 0, 0, version = 2)
            "UnityEngine.Matrix4x4" -> floats("Matrix4x4f", (0..3).flatMap { r -> (0..3).map { c -> "e$r$c" } }.joinToString(" "), 0, 0)
            "UnityEngine.Bounds" -> {
                out += TreeNode("AABB", name, level, 24)
                for (n in listOf("m_Center", "m_Extent")) {
                    out += TreeNode("Vector3f", n, level + 1, 12, meta = 0x200000)
                    for (c in listOf("x", "y", "z")) leaf("float", c, level + 2, 4, 0x200000)
                }
            }
            "UnityEngine.Color32" -> {
                out += TreeNode("ColorRGBA", name, level, 4, version = 2)
                leaf("unsigned int", "rgba", level + 1, 4, 0x1)
            }
            "UnityEngine.LayerMask" -> {
                out += TreeNode("BitField", name, level, 4, version = 2)
                leaf("unsigned int", "m_Bits", level + 1, 4, 0x400001)
            }
            "UnityEngine.Vector2Int" -> { out += TreeNode("int2_storage", name, level, 8, meta = 0x200000); for (c in listOf("x", "y")) leaf("int", c, level + 1, 4, 0x200000) }
            "UnityEngine.Vector3Int" -> { out += TreeNode("int3_storage", name, level, 12, meta = 0x200000); for (c in listOf("x", "y", "z")) leaf("int", c, level + 1, 4, 0x200000) }
            "UnityEngine.RectInt" -> { out += TreeNode("RectInt", name, level, 16); for (c in listOf("x", "y", "width", "height")) leaf("int", c, level + 1, 4) }
            "UnityEngine.RectOffset" -> { out += TreeNode("RectOffset", name, level, 16); for (c in listOf("m_Left", "m_Right", "m_Top", "m_Bottom")) leaf("int", c, level + 1, 4) }
            "UnityEngine.ExposedReference`1" -> {
                // its PropertyName is a number until some 2019.4, a text since: Unity's own table of such links says which
                if (engine("ExposedReferenceTable")?.let { t -> t.none { it.name == "id" && it.type == "int" } } ?: (unityMajor >= 2020)) {
                    out += TreeNode("ExposedReference`1", name, level, -1, meta = 0x8000)
                    out += TreeNode("string", "exposedName", level + 1, -1, meta = 0x8000)
                    out += TreeNode("string", "id", level + 2, -1, meta = 0xc000)
                    out += TreeNode("Array", "Array", level + 3, -1, typeFlags = 1, meta = 0x4001)
                    leaf("int", "size", level + 4, 4, 0x1)
                    leaf("char", "data", level + 4, 1, 0x1)
                } else {
                    out += TreeNode("ExposedReference`1", name, level, 16, meta = 0x8000)
                    out += TreeNode("string", "exposedName", level + 1, 4, meta = 0x8000)
                    leaf("int", "id", level + 2, 4, 0x4000)
                }
                out += TreeNode("PPtr<\$Object>", "defaultValue", level + 1, 12)
                leaf("int", "m_FileID", level + 2, 4, 0x800001)
                leaf("SInt64", "m_PathID", level + 2, 8, 0x800001)
            }
            "UnityEngine.AnimationCurve" -> {
                out += TreeNode("AnimationCurve", name, level, -1, version = 2, meta = 0x8000)
                out += TreeNode("vector", "m_Curve", level + 1, -1, meta = 0x8001)
                out += TreeNode("Array", "Array", level + 2, -1, typeFlags = 1, meta = 0x4001)
                leaf("int", "size", level + 3, 4, 0x1)
                val kf = if (unityMajor >= 2018) listOf("time", "value", "inSlope", "outSlope", "weightedMode", "inWeight", "outWeight")
                         else listOf("time", "value", "inSlope", "outSlope")
                out += TreeNode("Keyframe", "data", level + 3, 4 * kf.size, version = if (unityMajor >= 2018) 3 else 2, meta = 0x1)
                for (k in kf) leaf(if (k == "weightedMode") "int" else "float", k, level + 4, 4, 0x1)
                for (k in listOf("m_PreInfinity", "m_PostInfinity", "m_RotationOrder")) leaf("int", k, level + 1, 4, 0x1)
            }
            "UnityEngine.Gradient" -> {
                val g = engine("Gradient") ?: throw Unsupported("field type $cls")
                g.forEachIndexed { i, n -> out += TreeNode(n.type, if (i == 0) name else n.name, level + n.level, n.byteSize, n.version, n.typeFlags, n.meta) }
            }
            "UnityEngine.RenderingLayerMask" -> { out += TreeNode("RenderingLayerMask", name, level, 4); leaf("unsigned int", "m_Bits", level + 1, 4) }
            "UnityEngine.Hash128" -> { out += TreeNode("Hash128", name, level, 16); for (i in 0..15) leaf("UInt8", "bytes[$i]", level + 1, 1) }
            "UnityEngine.GUIStyle" -> {
                fun text(n: String) { out += TreeNode("string", n, level + 1, -1, meta = 0x8000); out += TreeNode("Array", "Array", level + 2, -1, typeFlags = 1, meta = 0x4001); leaf("int", "size", level + 3, 4, 0x1); leaf("char", "data", level + 3, 1, 0x1) }
                fun pointer(type: String, n: String, l: Int) { out += TreeNode("PPtr<$type>", n, l, 12); leaf("int", "m_FileID", l + 1, 4, 0x800001); leaf("SInt64", "m_PathID", l + 1, 8, 0x800001) }
                fun flag(n: String, last: Boolean) = leaf("bool", n, level + 1, 1, if (last) 0x4000 else 0)
                out += TreeNode("GUIStyle", name, level, -1, meta = 0x8000)
                text("m_Name")
                for (state in listOf("Normal", "Hover", "Active", "Focused", "OnNormal", "OnHover", "OnActive", "OnFocused")) {
                    out += TreeNode("GUIStyleState", "m_$state", level + 1, 28)
                    pointer("Texture2D", "m_Background", level + 2)
                    out += TreeNode("ColorRGBA", "m_TextColor", level + 2, 16); for (c in listOf("r", "g", "b", "a")) leaf("float", c, level + 3, 4)
                }
                for (side in listOf("Border", "Margin", "Padding", "Overflow")) { out += TreeNode("RectOffset", "m_$side", level + 1, 16); for (c in listOf("m_Left", "m_Right", "m_Top", "m_Bottom")) leaf("int", c, level + 2, 4) }
                pointer("Font", "m_Font", level + 1)
                for (n in listOf("m_FontSize", "m_FontStyle", "m_Alignment")) leaf("int", n, level + 1, 4)
                flag("m_WordWrap", false); flag("m_RichText", true)
                for (n in listOf("m_TextClipping", "m_ImagePosition")) leaf("int", n, level + 1, 4)
                out += TreeNode("Vector2f", "m_ContentOffset", level + 1, 8); for (c in listOf("x", "y")) leaf("float", c, level + 2, 4)
                for (n in listOf("m_FixedWidth", "m_FixedHeight")) leaf("float", n, level + 1, 4)
                flag("m_StretchWidth", false); flag("m_StretchHeight", true)
            }
            else -> throw Unsupported("field type $cls")
        }
    }

    companion object {
        const val MAX_DEPTH = 10
        val REFERENCE = setOf("managedReference", "managedRefArrayItem")
        private val STOP_BASES = setOf(
            "UnityEngine.MonoBehaviour", "UnityEngine.ScriptableObject", "UnityEngine.Behaviour", "UnityEngine.Component",
            "UnityEngine.Object", "System.Object", "System.ValueType",
        )
        private val PRIMS = mapOf(
            0x02 to ("UInt8" to 1), 0x03 to ("UInt16" to 2), 0x04 to ("SInt8" to 1), 0x05 to ("UInt8" to 1),
            0x06 to ("SInt16" to 2), 0x07 to ("UInt16" to 2), 0x08 to ("int" to 4), 0x09 to ("unsigned int" to 4),
            0x0A to ("SInt64" to 8), 0x0B to ("UInt64" to 8), 0x0C to ("float" to 4), 0x0D to ("double" to 8),
        )
        private val NATIVE_TYPE = mapOf(
            "UnityEngine.Vector2" to "Vector2f", "UnityEngine.Vector3" to "Vector3f", "UnityEngine.Vector4" to "Vector4f",
            "UnityEngine.Quaternion" to "Quaternionf", "UnityEngine.Color" to "ColorRGBA", "UnityEngine.Color32" to "ColorRGBA",
            "UnityEngine.Rect" to "Rectf", "UnityEngine.Matrix4x4" to "Matrix4x4f", "UnityEngine.Bounds" to "AABB",
            "UnityEngine.LayerMask" to "BitField", "UnityEngine.Vector2Int" to "int2_storage", "UnityEngine.Vector3Int" to "int3_storage",
            "UnityEngine.RectInt" to "RectInt", "UnityEngine.RectOffset" to "RectOffset", "UnityEngine.AnimationCurve" to "AnimationCurve",
        )
        private val NATIVE = NATIVE_TYPE.keys + setOf("UnityEngine.Gradient", "UnityEngine.GUIStyle", "UnityEngine.Hash128", "UnityEngine.RenderingLayerMask", "UnityEngine.ExposedReference`1")
        /** Native-backed types that behave like classes in collections (named after the type, not "vector"). */
        private val NATIVE_CLASSES = setOf("UnityEngine.AnimationCurve", "UnityEngine.RectOffset", "UnityEngine.Gradient", "UnityEngine.GUIStyle", "UnityEngine.ExposedReference`1")
    }
}
