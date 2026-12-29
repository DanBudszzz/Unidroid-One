package dev.unidroid.assets

/**
 * Minimal ECMA-335 metadata reader: enough to list a .NET assembly's types and
 * their fields (with signatures and [SerializeField]-style attributes), which is
 * how Unity's serialized layout of a game's own classes is reconstructed.
 */
class DotNetMeta(private val pe: ByteArray) {

    class TypeDef(
        val index: Int,             // 1-based row
        val flags: Int,
        val name: String,
        val namespace: String,
        val extends: Int,           // TypeDefOrRef coded index (raw)
        val fieldStart: Int,
        var fieldEnd: Int = 0,
        var enclosing: Int = 0,     // TypeDef row of the enclosing type for nested types
    ) {
        val fullName get() = if (namespace.isEmpty()) name else "$namespace.$name"
    }

    class Field(val index: Int, val flags: Int, val name: String, val sig: Int)

    class TypeRef(val scope: Int, val name: String, val namespace: String) {
        val fullName get() = if (namespace.isEmpty()) name else "$namespace.$name"
    }

    val assemblyName: String
    private val constants: Int
    val types = ArrayList<TypeDef>()
    val fields = ArrayList<Field>()
    val typeRefs = ArrayList<TypeRef>()
    /** Field rows carrying an attribute, by attribute simple name (e.g. "SerializeField"). */
    val fieldAttributes = HashMap<Int, MutableSet<String>>()
    val typeAttributes = HashMap<Int, MutableSet<String>>()
    private val typeSpecs = ArrayList<Int>()   // blob offsets
    /** Names of the assemblies this one references (AssemblyRef table). */
    val assemblyRefs = ArrayList<String>()
    /** Native libraries called through [DllImport] (ModuleRef names used by ImplMap). */
    val pinvokeModules = LinkedHashMap<String, Int>()
    /** Referenced external members as "Namespace.Type::member" (MemberRef with a TypeRef parent). */
    val memberRefs = LinkedHashSet<String>()
    val declaredMethods = LinkedHashSet<String>()
    /** Static methods marked [RuntimeInitializeOnLoadMethod], as "Namespace.Type::Method". */
    val runtimeInitMethods = ArrayList<String>()

    private var strings = 0
    private var blob = 0
    private var wideStr = false
    private var wideGuid = false
    private var wideBlob = false
    private val rows = IntArray(64)

    init {
        val b = Bin(pe)
        b.pos = 0x3C
        val peOff = b.i32()
        b.pos = peOff + 4 + 2
        val nsec = b.u16()
        b.pos = peOff + 4 + 16
        val optSize = b.u16()
        val opt = peOff + 24
        b.pos = opt
        val magic = b.u16()
        val dirs = opt + if (magic == 0x20B) 112 else 96
        val secStart = opt + optSize
        val secs = (0 until nsec).map { i ->
            val o = secStart + 40 * i
            Bin(pe, o + 8).let { s -> intArrayOf(s.i32(), s.i32(), s.i32(), s.i32()) } // vsize, rva, rawsize, rawptr
        }
        fun off(rva: Int): Int {
            for (s in secs) if (rva >= s[1] && rva < s[1] + maxOf(s[0], s[2])) return rva - s[1] + s[3]
            throw IllegalStateException("rva 0x%x not in a section".format(rva))
        }
        b.pos = dirs + 8 * 14
        val cliRva = b.i32()
        require(cliRva != 0) { "not a .NET assembly" }
        b.pos = off(cliRva) + 8
        val mdRoot = off(b.i32())
        b.pos = mdRoot
        require(b.i32() == 0x424A5342) { "bad metadata signature" }
        b.skip(8)
        val vlen = b.i32()
        b.skip(vlen + 2)
        val nstreams = b.u16()
        var tables = 0
        repeat(nstreams) {
            val o = b.i32()
            b.i32()
            val name = b.cstr()
            b.align(4)
            when (name) {
                "#~", "#-" -> tables = mdRoot + o
                "#Strings" -> strings = mdRoot + o
                "#Blob" -> blob = mdRoot + o
            }
        }
        b.pos = tables + 6
        val heap = b.u8()
        wideStr = heap and 1 != 0; wideGuid = heap and 2 != 0; wideBlob = heap and 4 != 0
        b.u8()
        val valid = b.i64()
        b.i64()
        for (t in 0 until 64) if ((valid ushr t) and 1L == 1L) rows[t] = b.i32()
        // Row offsets of each table.
        val tableOff = IntArray(64)
        var p = b.pos
        for (t in 0 until 0x2D) { tableOff[t] = p; p += rowSize(t) * rows[t] }
        constants = tableOff[0x0B]

        val methodStarts = ArrayList<Int>()
        // TypeDef
        run {
            val r = Bin(pe, tableOff[2])
            for (i in 1..rows[2]) {
                val flags = r.i32()
                val name = str(r)
                val ns = str(r)
                val ext = coded(r, TYPE_DEF_OR_REF)
                val fl = idx(r, 4)
                methodStarts += idx(r, 6)
                types += TypeDef(i, flags, name, ns, ext, fl)
            }
            for ((k, t) in types.withIndex()) t.fieldEnd = if (k + 1 < types.size) types[k + 1].fieldStart else rows[4] + 1
        }
        // Field
        run {
            val r = Bin(pe, tableOff[4])
            for (i in 1..rows[4]) fields += Field(i, r.u16(), str(r), blobIdx(r))
        }
        // TypeRef
        run {
            val r = Bin(pe, tableOff[1])
            for (i in 1..rows[1]) typeRefs += TypeRef(coded(r, RESOLUTION_SCOPE), str(r), str(r))
        }
        // TypeSpec
        run {
            val r = Bin(pe, tableOff[0x1B])
            for (i in 1..rows[0x1B]) typeSpecs += blobIdx(r)
        }
        // MemberRef (for attribute constructors)
        val memberRefParents = IntArray(rows[0x0A] + 1)
        run {
            val r = Bin(pe, tableOff[0x0A])
            for (i in 1..rows[0x0A]) {
                val parent = coded(r, MEMBER_REF_PARENT); memberRefParents[i] = parent
                val name = str(r); blobIdx(r)
                if (parent and 7 == 1) typeRefs.getOrNull((parent ushr 3) - 1)?.let { memberRefs += it.fullName + "::" + name }
            }
        }
        // MethodDef names (row -> "Type::Method"), for attribute lookups
        val methodNames = arrayOfNulls<String>(rows[6] + 1)
        val methodOwner = IntArray(rows[6] + 1)   // method row -> TypeDef row
        run {
            val r = Bin(pe, tableOff[6])
            for (i in 1..rows[6]) { r.i32(); r.u16(); r.u16(); methodNames[i] = str(r); blobIdx(r); idx(r, 8) }
            for ((k, t) in types.withIndex()) {
                val end = if (k + 1 < methodStarts.size) methodStarts[k + 1] else rows[6] + 1
                for (m in methodStarts[k] until end) if (m in 1..rows[6]) {
                    methodNames[m] = t.fullName + "::" + methodNames[m]; methodOwner[m] = t.index
                    declaredMethods += methodNames[m]!!
                }
            }
        }
        // ModuleRef + ImplMap: native libraries used by [DllImport]
        run {
            val mods = ArrayList<String>()
            val r = Bin(pe, tableOff[0x1A])
            for (i in 1..rows[0x1A]) mods += str(r)
            val m = Bin(pe, tableOff[0x1C])
            for (i in 1..rows[0x1C]) { m.u16(); coded(m, MEMBER_FORWARDED); str(m); val scope = idx(m, 0x1A); mods.getOrNull(scope - 1)?.let { pinvokeModules[it] = (pinvokeModules[it] ?: 0) + 1 } }
        }
        // AssemblyRef
        run {
            val r = Bin(pe, tableOff[0x23])
            for (i in 1..rows[0x23]) { r.skip(8); r.i32(); blobIdx(r); assemblyRefs += str(r); str(r); blobIdx(r) }
        }
        // CustomAttribute: which fields/types carry which attributes
        run {
            val r = Bin(pe, tableOff[0x0C])
            for (i in 1..rows[0x0C]) {
                val parent = coded(r, HAS_CUSTOM_ATTRIBUTE)
                val type = coded(r, CUSTOM_ATTRIBUTE_TYPE)
                blobIdx(r)
                val attrName = attributeName(type, memberRefParents, methodOwner) ?: continue
                val tag = parent and 31
                val row = parent ushr 5
                when (tag) {
                    0 -> if (attrName.startsWith("RuntimeInitializeOnLoadMethod")) methodNames.getOrNull(row)?.let { runtimeInitMethods += it }
                    1 -> fieldAttributes.getOrPut(row) { HashSet() } += attrName
                    3 -> typeAttributes.getOrPut(row) { HashSet() } += attrName
                }
            }
        }
        // NestedClass
        run {
            val r = Bin(pe, tableOff[0x29])
            for (i in 1..rows[0x29]) {
                val nested = idx(r, 2)
                val enclosing = idx(r, 2)
                types.getOrNull(nested - 1)?.enclosing = enclosing
            }
        }
        assemblyName = run {
            if (rows[0x20] == 0) "" else {
                val r = Bin(pe, tableOff[0x20])
                r.i32(); r.skip(8); r.i32(); blobIdx(r)
                str(r)
            }
        }
    }

    /** The values of an enumeration, by number. */
    fun enumValues(t: TypeDef): Map<Int, String> {
        val own = fieldsOf(t).associateBy { it.index }; val out = LinkedHashMap<Int, String>(); val r = Bin(pe, constants)
        for (i in 1..rows[0x0B]) {
            val type = r.u8(); r.u8(); val parent = coded(r, HAS_CONSTANT); val at = blobIdx(r)
            if (parent and 3 == 0 && type == 0x08) own[parent ushr 2]?.let { out[Bin(pe, blob + at + 1).run { (u8() or (u8() shl 8) or (u8() shl 16) or (u8() shl 24)) }] = it.name }
        }
        return out
    }

    /** Name of the attribute type behind a CustomAttributeType coded index (MemberRef ctor of a TypeRef/TypeDef). */
    private fun attributeName(type: Int, memberRefParents: IntArray, methodOwner: IntArray): String? {
        val tag = type and 7
        val row = type ushr 3
        return when (tag) {
            3 -> { // MemberRef
                val parent = memberRefParents.getOrNull(row) ?: return null
                when (parent and 7) {
                    1 -> typeRefs.getOrNull((parent ushr 3) - 1)?.name   // TypeRef
                    0 -> types.getOrNull((parent ushr 3) - 1)?.name      // TypeDef
                    else -> null
                }
            }
            2 -> types.getOrNull(methodOwner.getOrElse(row) { 0 } - 1)?.name   // MethodDef ctor: an attribute defined in this assembly
            else -> null
        }?.removeSuffix("Attribute")
    }

    fun fieldsOf(t: TypeDef): List<Field> = (t.fieldStart until t.fieldEnd).mapNotNull { fields.getOrNull(it - 1) }

    /** Full name of a type for nested types: Outer/Inner. */
    fun fullName(t: TypeDef): String {
        if (t.enclosing == 0) return t.fullName
        val outer = types.getOrNull(t.enclosing - 1) ?: return t.fullName
        return fullName(outer) + "/" + t.name
    }

    // ---- signatures ---------------------------------------------------------

    sealed class Sig {
        data class Prim(val code: Int) : Sig()
        data class Named(val coded: Int, val valueType: Boolean) : Sig()   // TypeDefOrRef encoded (tag 0..2)
        data class SzArray(val elem: Sig) : Sig()
        data class Generic(val base: Named, val args: List<Sig>) : Sig()
        data class Var(val n: Int) : Sig()
        object Other : Sig()
    }

    fun fieldSig(f: Field): Sig {
        val r = Bin(pe, blob + f.sig)
        compressed(r)                // blob length
        val kind = r.u8()
        if (kind != 0x06) return Sig.Other
        return typeSig(r)
    }

    fun typeSpecSig(row: Int): Sig {
        val off = typeSpecs.getOrNull(row - 1) ?: return Sig.Other
        val r = Bin(pe, blob + off)
        compressed(r)
        return typeSig(r)
    }

    private fun typeSig(r: Bin): Sig {
        var e = r.u8()
        while (e == 0x1F || e == 0x20) { compressed(r); e = r.u8() }   // custom modifiers
        return when (e) {
            in 0x02..0x0E, 0x18, 0x19, 0x1C -> Sig.Prim(e)
            0x11 -> Sig.Named(compressed(r), true)
            0x12 -> Sig.Named(compressed(r), false)
            0x1D -> Sig.SzArray(typeSig(r))
            0x15 -> {
                val vt = r.u8() == 0x11
                val base = Sig.Named(compressed(r), vt)
                val n = compressed(r)
                Sig.Generic(base, List(n) { typeSig(r) })
            }
            0x13 -> Sig.Var(compressed(r))
            else -> Sig.Other
        }
    }

    /** Resolves a TypeDefOrRef encoded token to a full name; TypeSpecs give null. */
    fun nameOf(encoded: Int): String? {
        val tag = encoded and 3
        val row = encoded ushr 2
        return when (tag) {
            0 -> types.getOrNull(row - 1)?.let { fullName(it) }
            1 -> typeRefs.getOrNull(row - 1)?.let { ref ->
                // nested TypeRef: scope is another TypeRef (ResolutionScope tag 3)
                if (ref.scope and 3 == 3) typeRefs.getOrNull((ref.scope ushr 2) - 1)?.let { it.fullName + "/" + ref.name } ?: ref.fullName
                else ref.fullName
            }
            else -> null
        }
    }

    fun typeDefOf(encoded: Int): TypeDef? = if (encoded and 3 == 0) types.getOrNull((encoded ushr 2) - 1) else null

    /** TypeDef `extends` as a TypeDefOrRef encoded token (same encoding as signatures). */
    fun baseEncoded(t: TypeDef): Int = t.extends

    // ---- table layout -------------------------------------------------------

    fun string(off: Int): String {
        var e = strings + off
        while (pe[e] != 0.toByte()) e++
        return String(pe, strings + off, e - strings - off, Charsets.UTF_8)
    }
    private fun str(r: Bin): String = string(if (wideStr) r.i32() else r.u16())
    private fun blobIdx(r: Bin): Int = if (wideBlob) r.i32() else r.u16()
    private fun idx(r: Bin, table: Int): Int = if (rows[table] > 0xFFFF) r.i32() else r.u16()
    private fun coded(r: Bin, kind: IntArray): Int = if (codedWide(kind)) r.i32() else r.u16()

    private fun codedWide(kind: IntArray): Boolean {
        val bits = kind[0]
        val max = (1 until kind.size).maxOf { i -> if (kind[i] < 0) 0 else rows[kind[i]] }
        return max >= (1 shl (16 - bits))
    }

    private fun rowSize(t: Int): Int {
        val s = if (wideStr) 4 else 2
        val g = if (wideGuid) 4 else 2
        val bl = if (wideBlob) 4 else 2
        fun ix(tab: Int) = if (rows[tab] > 0xFFFF) 4 else 2
        fun c(k: IntArray) = if (codedWide(k)) 4 else 2
        return when (t) {
            0x00 -> 2 + s + 3 * g
            0x01 -> c(RESOLUTION_SCOPE) + 2 * s
            0x02 -> 4 + 2 * s + c(TYPE_DEF_OR_REF) + ix(4) + ix(6)
            0x03 -> ix(4)
            0x04 -> 2 + s + bl
            0x05 -> ix(6)
            0x06 -> 4 + 2 + 2 + s + bl + ix(8)
            0x07 -> ix(8)
            0x08 -> 2 + 2 + s
            0x09 -> ix(2) + c(TYPE_DEF_OR_REF)
            0x0A -> c(MEMBER_REF_PARENT) + s + bl
            0x0B -> 2 + c(HAS_CONSTANT) + bl
            0x0C -> c(HAS_CUSTOM_ATTRIBUTE) + c(CUSTOM_ATTRIBUTE_TYPE) + bl
            0x0D -> c(HAS_FIELD_MARSHAL) + bl
            0x0E -> 2 + c(HAS_DECL_SECURITY) + bl
            0x0F -> 2 + 4 + ix(2)
            0x10 -> 4 + ix(4)
            0x11 -> bl
            0x12 -> ix(2) + ix(0x14)
            0x13 -> ix(0x14)
            0x14 -> 2 + s + c(TYPE_DEF_OR_REF)
            0x15 -> ix(2) + ix(0x17)
            0x16 -> ix(0x17)
            0x17 -> 2 + s + bl
            0x18 -> 2 + ix(6) + c(HAS_SEMANTICS)
            0x19 -> ix(2) + 2 * c(METHOD_DEF_OR_REF)
            0x1A -> s
            0x1B -> bl
            0x1C -> 2 + c(MEMBER_FORWARDED) + s + ix(0x1A)
            0x1D -> 4 + ix(4)
            0x1E -> 8
            0x1F -> 4
            0x20 -> 4 + 8 + 4 + bl + 2 * s
            0x21 -> 4
            0x22 -> 12
            0x23 -> 8 + 4 + bl + 2 * s + bl
            0x24 -> 4 + ix(0x23)
            0x25 -> 12 + ix(0x23)
            0x26 -> 4 + s + bl
            0x27 -> 8 + 2 * s + c(IMPLEMENTATION)
            0x28 -> 8 + s + c(IMPLEMENTATION)
            0x29 -> 2 * ix(2)
            0x2A -> 4 + c(TYPE_OR_METHOD_DEF) + s
            0x2B -> c(METHOD_DEF_OR_REF) + bl
            0x2C -> ix(0x2A) + c(TYPE_DEF_OR_REF)
            else -> 0
        }
    }

    companion object {
        // [tag bits, tables...]; -1 = unused slot
        val TYPE_DEF_OR_REF = intArrayOf(2, 0x02, 0x01, 0x1B)
        val HAS_CONSTANT = intArrayOf(2, 0x04, 0x08, 0x17)
        val HAS_CUSTOM_ATTRIBUTE = intArrayOf(5, 0x06, 0x04, 0x01, 0x02, 0x08, 0x09, 0x0A, 0x00, 0x0E, 0x17, 0x14, 0x11,
            0x1A, 0x1B, 0x20, 0x23, 0x26, 0x27, 0x28, 0x2A, 0x2C, 0x2B)
        val HAS_FIELD_MARSHAL = intArrayOf(1, 0x04, 0x08)
        val HAS_DECL_SECURITY = intArrayOf(2, 0x02, 0x06, 0x20)
        val MEMBER_REF_PARENT = intArrayOf(3, 0x02, 0x01, 0x1A, 0x06, 0x1B)
        val HAS_SEMANTICS = intArrayOf(1, 0x14, 0x17)
        val METHOD_DEF_OR_REF = intArrayOf(1, 0x06, 0x0A)
        val MEMBER_FORWARDED = intArrayOf(1, 0x04, 0x06)
        val IMPLEMENTATION = intArrayOf(2, 0x26, 0x23, 0x27)
        val CUSTOM_ATTRIBUTE_TYPE = intArrayOf(3, -1, -1, 0x06, 0x0A, -1)
        val RESOLUTION_SCOPE = intArrayOf(2, 0x00, 0x1A, 0x23, 0x01)
        val TYPE_OR_METHOD_DEF = intArrayOf(1, 0x02, 0x06)

        fun compressed(r: Bin): Int {
            val b0 = r.u8()
            return when {
                b0 and 0x80 == 0 -> b0
                b0 and 0xC0 == 0x80 -> ((b0 and 0x3F) shl 8) or r.u8()
                else -> ((b0 and 0x1F) shl 24) or (r.u8() shl 16) or (r.u8() shl 8) or r.u8()
            }
        }
    }
}
