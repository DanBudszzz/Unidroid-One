package dev.unidroid.hybrid

import dev.unidroid.assets.Bin
import dev.unidroid.assets.BinOut
import dev.unidroid.assets.Lz4
import dev.unidroid.assets.TreeNode
import dev.unidroid.assets.TypeTree
import dev.unidroid.runtime.ShaderNative
import java.util.concurrent.Callable
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit

/**
 * A Windows build carries its shaders as Direct3D 11 programs, which no Android phone can run. This rewrites a Shader
 * object into one of the engine's own version with OpenGL ES programs, the way Unity builds them for Android: vertex and
 * pixel program merged into one text per keyword combination, with a list of the values the engine has to fill in.
 *
 * Direct3D and OpenGL disagree about depth (1 is near / 1 is far, 0..1 / -1..1), and the programs have Direct3D's idea
 * compiled in (fog, screen positions). So the camera matrices are turned into Direct3D's when a vertex program starts,
 * and its result back into OpenGL's when it ends: in between everything means what it meant on the PC.
 */
class ShaderTranslator(private val gameVersion: String, game: List<TreeNode>, engine: List<TreeNode>,
                       private val convert: (ByteArray) -> ByteArray = ShaderNative::translate) {
    private val from = tree(game); private val to = tree(engine)
    private val version = Regex("\\d+").findAll(gameVersion).take(2).map { it.value.toInt() }.toList().let { it[0] * 100 + it.getOrElse(1) { 0 } }

    /** Names of the shaders that now run on the phone, and what had to be left out (shader → reason → how often). */
    /** Unity's own that got out of the way: what was drawn with them is drawn with the engine's of the same name. */
    val hiddenOnes = LinkedHashSet<String>()
    val translated = LinkedHashSet<String>()
    /** The one [apply] just translated, null if it couldn't. */
    var last: String? = null; private set
    /** Shaders that only work while the named renderer (URP) is switched on. */
    val pipelines = HashMap<String, String>()
    val problems = LinkedHashMap<String, MutableMap<String, Int>>()
    var programs = 0; private set
    /** For checks: gets every finished program text. */
    var onProgram: ((shader: String, keywords: List<String>, text: String) -> Unit)? = null

    private fun problem(shader: String, what: String) { problems.getOrPut(shader) { LinkedHashMap() }.merge(what, 1, Int::plus) }

    /** [builtIn]: one of Unity's own. The engine draws its own things with those called "Hidden/...", so the game's get out of the way. */
    fun apply(data: ByteArray, builtIn: Boolean = false): ByteArray {
        last = null
        val b = Bin(data, 0, false)
        val m = try { LinkedHashMap(from.read(b)).also { check(b.pos == data.size) { "${b.pos} of ${data.size} bytes" } } }
            catch (e: Exception) { problem("(unreadable)", e.message ?: e.javaClass.simpleName); return BinOut().also { to.write(emptyMap(), it) }.toByteArray() }
        val form = LinkedHashMap(map(m["m_ParsedForm"])); val name = form["m_Name"] as? String ?: ""
        val hidden = builtIn && name.startsWith("Hidden/"); if (hidden) { form["m_Name"] = "Unidroid/$name"; hiddenOnes += name }
        val wanted = !hidden && !(name.startsWith("Hidden/Internal-") || name.startsWith("Hidden/VR/") || name.startsWith("Hidden/Video"))
        val blob = Blob(); var subs: List<Any?> = emptyList(); val keywords = Keywords()
        if (wanted) try { subs = subShaders(name, m, form, blob, keywords) } catch (e: Exception) { problem(name, e.message ?: e.javaClass.simpleName) }
        form["m_SubShaders"] = subs; form["m_KeywordNames"] = keywords.names; form["m_KeywordFlags"] = ByteArray(keywords.names.size)
        m["m_ParsedForm"] = form
        val parts = if (subs.isEmpty()) emptyList() else blob.segments()
        val packed = parts.map { Lz4.compress(it) }
        m["platforms"] = if (parts.isEmpty()) emptyList<Int>() else listOf(GLES3)
        m["offsets"] = if (parts.isEmpty()) emptyList<Any>() else listOf(packed.runningFold(0) { a, p -> a + p.size }.dropLast(1))
        m["compressedLengths"] = if (parts.isEmpty()) emptyList<Any>() else listOf(packed.map { it.size })
        m["decompressedLengths"] = if (parts.isEmpty()) emptyList<Any>() else listOf(parts.map { it.size })
        m["compressedBlob"] = BinOut().also { o -> packed.forEach(o::bytes) }.toByteArray()
        m["stageCounts"] = if (parts.isEmpty()) emptyList<Int>() else listOf(1)
        if (subs.isNotEmpty()) {
            translated += name; last = name
            val tags = subs.map { s -> list(map(map(s)["m_Tags"])["tags"]).mapNotNull { it as? Pair<*, *> }.firstOrNull { it.first == "RenderPipeline" }?.second as? String }
            if (tags.all { !it.isNullOrEmpty() }) pipelines[name] = tags.first()!!
        }
        val out = BinOut(); to.write(m, out); return out.toByteArray()
    }

    private class Keywords { val names = ArrayList<String>(); fun index(n: String) = names.indexOf(n).let { if (it >= 0) it else { names += n; names.size - 1 } } }

    /** One compiled program of the game, as listed by its pass. */
    private class Listed(val blob: Int, val params: Int, val keywords: List<String>, val tier: Int) { val at get() = (blob.toLong() shl 32) or (params.toLong() and 0xFFFFFFFFL) }
    private class Job(val which: Pair<Long, Long>, val vertex: Program, val pixel: Program) { var why: Throwable? = null }
    private class Built(val program: Int, val params: Int, val kind: Int)
    private class Program(val code: ByteArray, val inputs: Int, val params: Params) {
        /** For vertex programs: what in them is made for pictures that start at the top. */
        val turn by lazy {
            val slots = HashMap<Int, Pair<IntArray, BooleanArray>>()
            for (b in params.bindings) if (b.kind == CONSTANTS) params.groups.firstOrNull { it.name == b.name }?.let { g ->
                val v = IntArray(g.size / 4 + 4) { 1f.toRawBits() }; val m = BooleanArray(v.size)
                for (x in g.values) {
                    if (x.matrix) for (i in 0 until 16 * maxOf(1, x.array)) { val at = x.offset / 4 + i; if (at < v.size) { m[at] = true; v[at] = (if (i % 16 % 5 == 0) 1f else 0f).toRawBits() } }
                    else if (x.type != 0) for (i in 0 until x.cols) v[x.offset / 4 + i] = 0
                    else if (x.name == "_ScaleBiasRt") for (i in 0..3) v[x.offset / 4 + i] = SCREEN[i].toRawBits()
                }
                slots[b.slot] = v to m
            }
            UpsideDown.check(code, { s, i -> slots[s]?.first?.getOrNull(i) ?: 0 }) { s, i -> slots[s]?.second?.getOrNull(i) ?: false }
        }
    }

    private fun subShaders(name: String, m: Map<String, Any?>, form: Map<String, Any?>, blob: Blob, keywords: Keywords): List<Any?> {
        val entries = entries(m); val cache = HashMap<Long, Program?>()
        return list(form["m_SubShaders"]).mapNotNull { s ->
            val sub = map(s)
            val passes = list(sub["m_Passes"]).mapNotNull { pass(name, map(it), form, entries, cache, blob, keywords) }
            if (passes.isEmpty()) null else LinkedHashMap(sub).also { it["m_Passes"] = passes }
        }
    }

    private fun pass(shader: String, p: Map<String, Any?>, form: Map<String, Any?>, entries: List<ByteArray>, cache: MutableMap<Long, Program?>, blob: Blob, keywords: Keywords): Map<String, Any?>? {
        val out = LinkedHashMap(p); out["m_NameIndices"] = emptyList<Any>()
        out["m_EditorDataHash"] = listOf(emptyMap<String, Any?>()); out["m_Platforms"] = byteArrayOf(GLES3.toByte())
        out["m_HasInstancingVariant"] = false; out["m_HasProceduralInstancingVariant"] = false
        for (k in STAGES) out[k] = emptyMap<String, Any?>()
        map(plain(p["m_State"])).let { st -> if (st.isNotEmpty()) out["m_State"] = if ("conservative" in st) st else st + ("conservative" to mapOf("val" to 0f, "name" to "<noninit>")) }   // new in Unity 2020
        if (int(p["m_Type"]) != 0) return out                                      // UsePass, GrabPass: no programs
        val names = list(p["m_NameIndices"]).associate { val e = it as Pair<*, *>; int(e.second) to e.first as String }
        if (listOf("progGeometry", "progHull", "progDomain").any { listed(map(p[it]), names, form).isNotEmpty() }) { problem(shader, "pass with geometry or tessellation programs"); return null }
        val vertex = map(p["progVertex"]); val pixel = map(p["progFragment"])
        val vs = listed(vertex, names, form); val fs = listed(pixel, names, form)
        val commonV = common(map(vertex["m_CommonParameters"]), names); val commonF = common(map(pixel["m_CommonParameters"]), names)
        fun program(l: Listed, common: Params?): Program? = cache.getOrPut(l.at) {
            read(entries[l.blob], if (l.params >= 0) entries[l.params] else null, common)
        }
        val done = LinkedHashMap<List<String>, Built>()
        // Unity picks the best vertex and pixel program separately; here they come merged, so every combination that can occur
        val shared = vs.flatMapTo(HashSet()) { it.keywords }.also { a -> a.retainAll(fs.flatMapTo(HashSet()) { it.keywords }) }
        val byShared = fs.groupBy { f -> f.keywords.filterTo(HashSet()) { it in shared } }
        val waiting = LinkedHashMap<List<String>, Job>(); val made = HashMap<Pair<Long, Long>, Merged>()
        /** Translates what is waiting on several cores; the results go in one after the other, so the outcome is always the same. */
        fun finish() {
            val fresh = waiting.values.distinctBy { it.which }.filter { it.which !in made }
            for ((job, result) in fresh.zip(sideBySide(fresh) { runCatching { merge(it.vertex, it.pixel) } })) result.onSuccess { made[job.which] = it }.onFailure { job.why = it }
            val failed = fresh.filter { it.why != null }.associate { it.which to it.why!! }
            for ((kw, job) in waiting) try {
                val one = made[job.which] ?: throw failed.getValue(job.which)
                onProgram?.invoke(shader, kw, one.text); programs++
                done[kw] = Built(blob.program(one.text, kw, job.vertex.inputs, one.kind), blob.add(one.params), one.kind)
            } catch (e: Exception) { problem(shader, (e.message ?: e.javaClass.simpleName).take(120)) }
            waiting.clear(); if (made.size > KEPT) made.clear()
        }
        for (v in vs) for (f in byShared[v.keywords.filterTo(HashSet()) { it in shared }].orEmpty()) {
            val kw = (v.keywords + f.keywords).distinct().sorted()
            if (kw in waiting || waiting.size >= GROUP || done.size + waiting.size >= MAX_VARIANTS) finish()
            if (kw in done || kw.any(::leftOut)) continue
            if (done.size >= MAX_VARIANTS) { problem(shader, "more than $MAX_VARIANTS keyword combinations"); break }
            try { waiting[kw] = Job(v.at to f.at, program(v, commonV) ?: continue, program(f, commonF) ?: continue) }
            catch (e: Exception) { problem(shader, (e.message ?: e.javaClass.simpleName).take(120)) }
        }
        finish()
        if (done.isEmpty()) { if (shader !in problems) problem(shader, if (vs.isEmpty() || fs.isEmpty()) "a pass without programs" else "a pass whose programs don't fit together"); return null }
        val subs = done.map { (kw, at) -> mapOf("m_BlobIndex" to at.program, "m_KeywordIndices" to kw.map(keywords::index).sorted(), "m_ShaderRequirements" to 1L, "m_GpuProgramType" to at.kind) }
        val params = done.values.map { it.params }
        out["progVertex"] = mapOf("m_PlayerSubPrograms" to listOf(subs, subs, subs, emptyList<Any>()), "m_ParameterBlobIndices" to listOf(params, params, params, emptyList<Any>()))
        out["m_ProgramMask"] = 6
        out["m_SerializedKeywordStateMask"] = done.keys.flatten().distinct().map(keywords::index).sorted()
        return out
    }

    /** The programs of one stage; the lists look different in every other Unity version. */
    private fun listed(stage: Map<String, Any?>, names: Map<Int, String>, form: Map<String, Any?>): List<Listed> {
        val table = list(form["m_KeywordNames"]).map { it as String }
        fun words(e: Map<String, Any?>): List<String> = if (table.isNotEmpty()) list(e["m_KeywordIndices"]).map { table[int(it)] } else
            (list(e["m_KeywordIndices"]) + list(e["m_GlobalKeywordIndices"]) + list(e["m_LocalKeywordIndices"])).mapNotNull { names[int(it)] }
        val player = list(stage["m_PlayerSubPrograms"]); val out = ArrayList<Listed>()
        for ((tier, l) in player.withIndex()) {
            val params = list(list(stage["m_ParameterBlobIndices"]).getOrNull(tier))
            list(l).forEachIndexed { i, x -> val e = map(x); if (int(e["m_GpuProgramType"]) in DIRECT3D11) out += Listed(int(e["m_BlobIndex"]), params.getOrNull(i)?.let(::int) ?: -1, words(e), tier) }
        }
        for (x in list(stage["m_SubPrograms"])) { val e = map(x); if (int(e["m_GpuProgramType"]) in DIRECT3D11) out += Listed(int(e["m_BlobIndex"]), -1, words(e), int(e["m_ShaderHardwareTier"])) }
        // a phone counts as Unity's middle tier; programs for all tiers are filed under 3
        val tier = out.groupBy { it.tier }.keys.minByOrNull { listOf(3, 1, 0, 2).indexOf(it) } ?: return out
        return out.filter { it.tier == tier }
    }

    // ---- the programs' data

    class Value(val name: String, val type: Int, val rows: Int, val cols: Int, val matrix: Boolean, val array: Int, val offset: Int)
    class Struct(val name: String, val offset: Int, val array: Int, val size: Int, val values: List<Value>)
    class Group(val name: String, val size: Int, val values: List<Value>, val structs: List<Struct>)
    class Binding(val name: String, val kind: Int, val slot: Int, val extra: Int, val shape: Int)
    class Params(val groups: List<Group>, val bindings: List<Binding>)

    private fun entries(m: Map<String, Any?>): List<ByteArray> {
        val at = list(m["platforms"]).indexOfFirst { int(it) == D3D11 }; check(at >= 0) { "no Direct3D 11 programs" }
        fun ints(k: String) = list(m[k]).getOrNull(at).let { if (it is List<*>) it.map(::int) else listOf(int(it)) }
        val packed = m["compressedBlob"] as ByteArray; val sizes = ints("decompressedLengths"); val lengths = ints("compressedLengths")
        val segments = ints("offsets").mapIndexed { i, o -> Lz4.decompress(packed, o, lengths[i], sizes[i]) }
        val h = Bin(segments[0], 0, false); val segmented = version > 201902
        return List(h.i32()) { val o = h.i32(); val n = h.i32(); val s = if (segmented) h.i32() else 0; segments[s].copyOfRange(o, o + n) }
    }

    private fun Bin.text(): String = String(block(), Charsets.UTF_8)
    private fun Bin.block(): ByteArray { val n = i32(); check(n >= 0 && n <= buf.size - pos) { "program not understood" }; return bytes(n).also { align(4) } }
    /** How many things follow: never more than there are bytes left, so a misread program costs one shader and not all memory. */
    private fun Bin.count(): Int { val n = i32(); check(n in 0..(buf.size - pos) / 4) { "program not understood" }; return n }
    private fun Bin.values() = List(count()) { Value(text(), i32(), i32(), i32(), i32() != 0, i32(), i32()) }

    /** Up to 2017.2 without structures, up to 2018.1 with a texture's shape and sampler in one number. */
    private fun params(b: Bin, stamp: Int): Params {
        val ways = listOf<(Bin) -> Params>(::joined, { split(it, false) }, { split(it, true) })
        val first = when { stamp >= CONSTANTS_APART -> 2; stamp >= SPLIT -> 1; else -> 0 }
        // a Unity version nobody has seen yet most likely writes what one of its neighbours does
        var why: Exception? = null
        for (k in listOf(first) + ways.indices.reversed().filter { it != first }) try { return ways[k](Bin(b.buf, b.pos, false)) } catch (e: Exception) { if (why == null) why = e }
        throw why!!
    }

    private fun joined(b: Bin): Params {
        val groups = List(b.count()) { val n = b.text(); val size = b.i32(); val v = b.values(); Group(n, size, v, if (version < 201703) emptyList() else List(b.count()) { Struct(b.text(), b.i32(), b.i32(), b.i32(), b.values()) }) }
        return Params(groups, List(b.count()) {
            val n = b.text(); val k = b.i32(); val i = b.i32(); val x = b.i32()
            if (k == TEXTURE && version < 201802) { val many = if (version >= 201703) b.i32() else 0; Binding(n, k, i, x shr 8, (x and 0xFF) shl 1 or (many and 1)) }
            else Binding(n, k, i, x, if (k == TEXTURE) b.i32() else 0)
        })
    }

    /** Since 6000.6 every kind of value and resource has a list of its own, and a resource's place is two numbers (group and slot); 6000.7 put a list of [constants] first. */
    private fun split(b: Bin, constants: Boolean): Params {
        fun values(matrix: Boolean) = List(b.count()) {
            val n = b.text(); val shape = b.i32(); val array = b.i32(); val size = shape and 0xFF; val type = shape shr 16
            Value(n, type, if (matrix) size else 1, if (matrix) 4 else size, matrix, array, b.i32())
        }
        fun resources(kind: Int, rest: Int) = List(b.count()) { val n = b.text(); b.i32(); val slot = b.i32(); b.skip(4 * rest); Binding(n, kind, slot, 0, 0) }
        if (constants) repeat(b.count()) { b.text(); b.skip(8) }                                               // specialization constants: Vulkan only
        val groups = List(b.count()) {
            val n = b.text(); val size = b.i32(); val v = values(false) + values(true)
            Group(n, size, v, List(b.count()) { val s = b.text(); val at = b.i32(); val array = b.i32(); val one = b.i32(); Struct(s, at, array, one, values(false) + values(true)) })
        }
        val textures = List(b.count()) { val n = b.text(); b.i32(); val slot = b.i32(); b.i32(); val sampler = b.i32(); Binding(n, TEXTURE, slot, sampler, b.i32()) }
        val writable = resources(WRITABLE, 2); val blocks = resources(CONSTANTS, 0); val buffers = resources(BUFFER, 2)
        return Params(groups.filter { it.name.isNotEmpty() }, textures + writable + blocks + buffers)
    }

    private fun read(entry: ByteArray, apart: ByteArray?, common: Params?): Program? {
        val b = Bin(entry, 0, false); val stamp = b.i32(); b.i32(); b.skip(if (version < 505) 12 else 16)
        repeat(b.count()) { b.text() }; if (version in 201901..202101) repeat(b.count()) { b.text() }
        val code = b.block(); val inputs = b.i32(); b.skip(8 * b.i32())
        var p = if (b.pos < entry.size) params(b, stamp) else if (apart != null) Bin(apart, 0, false).let { params(it, it.i32()) } else Params(emptyList(), emptyList())
        if (common != null) p = Params(join(p.groups, common.groups), p.bindings + common.bindings.filter { c -> p.bindings.none { it.kind == c.kind && it.slot == c.slot && it.name == c.name } })
        val start = (0..minOf(64, code.size - 4)).firstOrNull { code[it] == 'D'.code.toByte() && code[it + 1] == 'X'.code.toByte() && code[it + 2] == 'B'.code.toByte() && code[it + 3] == 'C'.code.toByte() } ?: return null
        return Program(code.copyOfRange(start, code.size), inputs, p)
    }

    private fun join(a: List<Group>, b: List<Group>): List<Group> = (a + b).groupBy { it.name }.map { (n, l) ->
        Group(n, l.maxOf { it.size }, l.flatMap { it.values }.distinctBy { it.name }, l.flatMap { it.structs }.distinctBy { it.name }) }

    /** What all programs of a stage have in common is listed with the pass in newer versions, by name number. */
    private fun common(c: Map<String, Any?>, names: Map<Int, String>): Params? {
        if (c.isEmpty()) return null
        fun name(e: Map<String, Any?>) = names[int(e["m_NameIndex"])] ?: ""
        fun at(e: Map<String, Any?>) = int(e["m_Index"] ?: e["m_OffsetInConstantBuffer"])
        fun slot(e: Map<String, Any?>, old: String = "m_Index", new: String = "m_Binding") = int(e[old] ?: map(e[new])["m_Slot"])      // since 6000.7
        fun values(e: Map<String, Any?>) = list(e["m_VectorParams"]).map { val v = map(it); Value(name(v), int(v["m_Type"]), 1, int(v["m_Dim"]), false, int(v["m_ArraySize"]), at(v)) } +
            list(e["m_MatrixParams"]).map { val v = map(it); Value(name(v), int(v["m_Type"]), int(v["m_RowCount"]), 4, true, int(v["m_ArraySize"]), at(v)) }
        val groups = list(c["m_ConstantBuffers"]).map { val g = map(it); Group(name(g), int(g["m_Size"]), values(g),
            list(g["m_StructParams"]).map { x -> val s = map(x); Struct(name(s), at(s), int(s["m_ArraySize"]), int(s["m_StructSize"]), values(s)) }) }
        val bindings = list(c["m_TextureParams"]).map { val t = map(it); Binding(name(t), TEXTURE, slot(t), slot(t, "m_SamplerIndex", "m_SamplerBinding"), int(t["m_Dim"]) shl 1 or if (t["m_MultiSampled"] == true) 1 else 0) } +
            list(c["m_ConstantBufferBindings"]).map { val t = map(it); Binding(name(t), CONSTANTS, slot(t), 0, 0) } +
            list(c["m_BufferParams"]).map { val t = map(it); Binding(name(t), BUFFER, slot(t), 0, 0) } +
            list(c["m_UAVParams"]).map { val t = map(it); Binding(name(t), WRITABLE, slot(t), 0, 0) }
        return Params(groups, bindings)
    }

    // ---- conversion

    private fun stage(o: BinOut, kind: Int, p: Program) {
        fun text(s: String) = o.str0(s)
        fun values(l: List<Value>) { o.i32(l.size); for (v in l) { text(v.name); o.i32(v.type); o.i32(v.rows); o.i32(v.cols); o.i32(if (v.matrix) 1 else 0); o.i32(v.array); o.i32(v.offset) } }
        o.i32(kind); o.i32(p.code.size); o.bytes(p.code)
        val constants = p.params.bindings.filter { it.kind == CONSTANTS }; o.i32(constants.size)
        for (c in constants) {
            val g = p.params.groups.firstOrNull { it.name == c.name }
            text(c.name); o.i32(c.slot); o.i32(g?.size ?: 0); values(g?.values.orEmpty())
            o.i32(g?.structs?.size ?: 0); g?.structs?.forEach { text(it.name); o.i32(it.offset); o.i32(it.array); o.i32(it.size); values(it.values) }
        }
        val textures = p.params.bindings.filter { it.kind == TEXTURE }; o.i32(textures.size)
        for (t in textures) { text(t.name); o.i32(t.slot); o.i32(t.extra); o.i32(t.shape shr 1); o.i32(t.shape and 1) }
        val buffers = p.params.bindings.filter { it.kind == BUFFER || it.kind == WRITABLE }; o.i32(buffers.size)
        for (t in buffers) { text(t.name); o.i32(t.slot); o.i32(if (t.kind == WRITABLE) 1 else 0) }
    }

    private class Converted(val text: String, val values: List<Value>, val textures: List<Binding>, val buffers: List<Binding>, val lists: List<Group>)
    class Merged(val text: String, val params: Params, val kind: Int)

    private fun merge(vertex: Program, pixel: Program): Merged {
        val buffered = (vertex.params.bindings + pixel.params.bindings).any { it.kind == BUFFER || it.kind == WRITABLE }
        val o = BinOut(); o.i32(if (buffered) 310 else 300); o.i32(2); stage(o, 1, pixel); stage(o, 0, vertex)
        val b = Bin(convert(o.toByteArray()), 0, false); check(b.i32() == 1) { b.str0().trim() }
        val stages = List(b.i32()) {
            b.i32(); val (text, lists) = lists(phoneRules(b.str0()))
            repeat(b.i32()) { b.str0(); b.skip(24) }; repeat(b.i32()) { b.str0(); b.skip(20) }
            val buffers = List(b.i32()) { val n = b.str0(); val at = b.i32(); Binding(n, if (b.i32() != 0) WRITABLE else BUFFER, at, 0, 0) }
            for (missing in MISSING) check(missing !in text) { "uses ${missing.removeSuffix("(")}, which phones don't have" }
            val (values, textures) = inputs(text); Converted(text, values, textures, buffers, lists)
        }
        val (ps, vs) = stages
        val groups = listOf(Group("", 0, emptyList(), emptyList())) + listOf(ps, vs).filter { it.values.isNotEmpty() }.map { s ->
            var at = 0
            Group("\$Globals", 0, s.values.map { v ->
                val one = if (v.matrix) 64 else 4 * v.cols; if (v.matrix || v.array > 0 || v.cols > 1) at = (at + 15) / 16 * 16
                Value(v.name, v.type, v.rows, v.cols, v.matrix, v.array, at).also { at += if (v.array > 0) (if (v.matrix) 64 else 16) * v.array else one }
            }, emptyList()).let { Group(it.name, at, it.values.filter { v -> !v.matrix } + it.values.filter { v -> v.matrix }, it.structs) }
        }
        val names = (samplers(ps.text) + samplers(vs.text)).distinct(); val shapes = (ps.textures + vs.textures).associate { it.name to it.shape }
        val textures = names.mapIndexed { i, n -> n.removePrefix("hlslcc_zcmp").let { Binding(it, TEXTURE, i, i, shapes.getValue(it)) } }
        val text = "#ifdef VERTEX\n" + pinned(vertexRules(vs.text, vertex.turn), names).trimEnd('\n') + "\n#endif\n#ifdef FRAGMENT\n" + pinned(pixelRules(ps.text), names).trimEnd('\n') + "\n#endif\n"
        val lists = (ps.lists + vs.lists).distinctBy { it.name }
        return Merged(text, Params(groups + lists, textures + lists.map { Binding(it.name, CONSTANTS, LISTS.values.indexOf(it.name), 0, 0) } + (ps.buffers + vs.buffers).distinctBy { it.name }), if (buffered) PROGRAM_GLES31 else PROGRAM_GLES3)
    }

    companion object {
        /** File beside the bundles with the names of the translated shaders, one a line (with the renderer they belong to); the engine bridge keeps those. */
        const val LIST = "shaders.txt"
        /** The date stamp on program data since which every kind of value has its own list (Unity 6000.7). */
        private const val SPLIT = 202605000                                                     // 6000.6.4f1 writes 202605290
        private const val CONSTANTS_APART = 202606000                                           // 6000.7.0f1 writes 202606220
        /** Each translated shader is an entry of its bundle: this and its name in small letters. */
        const val ENTRY = "unidroid/shader/"
        const val D3D11 = 4; const val GLES3 = 9; const val PROGRAM_GLES3 = 4; const val PROGRAM_GLES31 = 3
        const val TEXTURE = 0; const val CONSTANTS = 1; const val BUFFER = 2; const val WRITABLE = 3
        private const val MAX_VARIANTS = 4096
        /** Programs translated side by side before their results are put away, and finished ones kept for other keywords with the same programs. */
        private const val GROUP = 48; private const val KEPT = 200
        private val CORES = (Runtime.getRuntime().availableProcessors() - 1).coerceIn(1, 6)
        /** The converter follows a program's nesting, so its threads get more room than usual. They end when nobody needs them. */
        private val workers by lazy { ThreadPoolExecutor(CORES, CORES, 5, TimeUnit.SECONDS, LinkedBlockingQueue()) { Thread(null, it, "shaders", 8L shl 20).apply { isDaemon = true } }.apply { allowCoreThreadTimeOut(true) } }
        private fun <T, R> sideBySide(all: List<T>, work: (T) -> R): List<R> = if (all.size < 2) all.map(work) else all.map { workers.submit(Callable { work(it) }) }.map { it.get() }
        private val DIRECT3D11 = 15..22
        private val STAGES = listOf("progVertex", "progFragment", "progGeometry", "progHull", "progDomain", "progRayTracing")
        /** Drawing many copies in one go, VR, and shadows collected on screen first (a phone's engine has none of these ready). */
        private fun leftOut(k: String) = k.endsWith("INSTANCING_ON") || k.startsWith("STEREO_") || k == "UNITY_SINGLE_PASS_STEREO" || k == "SHADOWS_SCREEN"
        /** Matrices that end in clip space. */
        private val CLIP = listOf("unity_MatrixVP", "glstate_matrix_projection", "glstate_matrix_mvp")

        /** Up to Unity 5.5 the name of a drawing state is an object with the text inside; read as it is, every state would arrive as 0 ("write no colours"). */
        fun plain(v: Any?): Any? = when (v) {
            is Map<*, *> -> v.entries.associateTo(LinkedHashMap<Any?, Any?>()) { (k, x) -> k to if (k == "name" && x is Map<*, *>) x["name"] ?: "" else plain(x) }
            is List<*> -> v.map(::plain)
            else -> v
        }
        private fun map(v: Any?): Map<String, Any?> { @Suppress("UNCHECKED_CAST") return v as? Map<String, Any?> ?: emptyMap() }
        private fun list(v: Any?): List<Any?> = when (v) { is List<*> -> v; is ByteArray -> v.map { it.toInt() and 0xFF }; else -> emptyList() }
        private fun int(v: Any?): Int = (v as? Number)?.toLong()?.toInt() ?: 0
        private fun tree(t: List<TreeNode>) = TypeTree(t.map { TypeTree.Node(it.type, it.name, it.byteSize, it.level, it.meta) })

        private val MAIN = Regex("^void main\\(\\)", RegexOption.MULTILINE)

        private val MISSING = listOf("textureSamples(", "textureQueryLevels(", "imageSamples(", "gl_Layer")
        /** Which lights reach which part of the picture, and the buffers Unity's newer renderer ("Forward+", what Unity 6 starts a project with) keeps that in. */
        private val LISTS = mapOf("urp_ZBins" to "urp_ZBinBuffer", "urp_Tiles" to "urp_TileBuffer")
        private val LIST_LINE = Regex("^uniform\\s+(?:highp\\s+)?vec4 (urp_ZBins|urp_Tiles)\\[(\\d+)];", RegexOption.MULTILINE)
        private const val LIST_SIZE = 1024   // what the renderer fills on a phone
        /** These lists are longer than everything a program can take in otherwise, so they stay buffers: [text] with them, and what the engine is told about them. */
        fun lists(text: String): Pair<String, List<Group>> {
            val found = ArrayList<Group>()
            val out = LIST_LINE.replace(text) { m ->
                val (name, size) = m.destructured; val n = minOf(size.toInt(), LIST_SIZE); val buffer = LISTS.getValue(name)
                found += Group(buffer, 16 * n, listOf(Value(name, 0, 1, 4, false, n, 0)), emptyList())
                "UNITY_BINDING(${LISTS.keys.indexOf(name)}) uniform $buffer {\n\tvec4 $name[$n];\n};"
            }
            return out to found
        }
        /** The renderer has room for 64 mirrors of the surroundings on a PC and for 32 on a phone, with 7 sizes of each. */
        private val MIRRORS = Regex("\\b(urp_ReflProbes_\\w+)\\[(\\d+)]")
        private val LIGHTS = Regex("\\b((?:hlslcc_mtx4x4)?_Additional(?:Light|Shadow)\\w*)\\[(\\d+)]")
        /** What the engine has to fill in, read from the finished program: it looks everything up there by name. */
        fun inputs(text: String): Pair<List<Value>, List<Binding>> {
            val values = ArrayList<Value>(); val textures = ArrayList<Binding>()
            for (line in text.lineSequence()) {
                if (!line.startsWith("uniform")) continue
                val m = UNIFORM.matchEntire(line.trim()) ?: error("unknown input: ${line.trim()}")
                val (type, name) = m.destructured; val size = m.groupValues[3].toIntOrNull() ?: 0
                val shape = SHAPES[type.removePrefix("i").removePrefix("u").removeSuffix("Shadow")]
                if (shape != null) { val n = name.removePrefix("hlslcc_zcmp"); if (textures.none { it.name == n }) textures += Binding(n, TEXTURE, 0, 0, shape); continue }
                if (name.startsWith("hlslcc_mtx4x4")) { values += Value(name.removePrefix("hlslcc_mtx4x4"), 0, 4, 4, true, if (size > 4) size / 4 else 0, 0); continue }
                val kind = when { type == "float" || type.startsWith("vec") -> 0; type == "int" || type.startsWith("ivec") -> 1; type == "bool" || type.startsWith("bvec") -> 2; type == "uint" || type.startsWith("uvec") -> 5; else -> error("unknown input: ${line.trim()}") }
                values += Value(name, kind, 1, type.last().digitToIntOrNull() ?: 1, false, size, 0)
            }
            return values to textures
        }
        private val SAMPLER = Regex("^uniform\\s+(?:(?:highp|mediump|lowp)\\s+)?[iu]?sampler\\w+\\s+(\\w+);", RegexOption.MULTILINE)
        fun samplers(text: String): List<String> = SAMPLER.findAll(text).map { it.groupValues[1] }.toList()
        /** On phones that can pin inputs the engine takes a texture's position in the program for the slot it goes to, so both halves have to state it, counted from 0. */
        fun pinned(text: String, names: List<String>): String = SAMPLER.replace(text) { "UNITY_LOCATION(${names.indexOf(it.groupValues[1])}) ${it.value}" }
        private val UNIFORM = Regex("uniform\\s+(?:(?:highp|mediump|lowp)\\s+)?(\\w+)\\s+(\\w+)(?:\\[(\\d+)])?;")
        /** Kind of texture, as Unity numbers them, doubled; odd for multisampled ones. */
        private val SHAPES = mapOf("sampler2D" to 4, "sampler3D" to 6, "samplerCube" to 8, "sampler2DArray" to 10, "samplerCubeArray" to 12, "sampler2DMS" to 5, "sampler2DMSArray" to 11, "samplerBuffer" to 0)

        /** Unity's newer renderer has room for 256 extra lights on a PC, more than a phone's shader can hold; on phones it never hands over more than 32. */
        fun phoneRules(text: String): String = text.lineSequence().joinToString("\n") { l ->
            if (l.startsWith("uniform")) MIRRORS.replace(LIGHTS.replace(l) { m -> val n = m.groupValues[2].toInt(); m.groupValues[1] + "[" + (if (n >= 256) n / 8 else n) + "]" }) { m ->
                val n = m.groupValues[2].toInt(); m.groupValues[1] + "[" + (if (n == 64 || n == 448) n / 2 else n) + "]" } else l
        }.replace("mediump ", "highp ").replace("lowp ", "highp ")                 // a PC calculates everything at full precision
            .let { SCREEN_LINE.replace(it, "const vec4 _ScaleBiasRt = vec4(" + SCREEN.joinToString() + ");") }
            .let { t -> if ("mtx4x4glstate_matrix_" in t) parts(t) else t }
            .let { t -> if ("unity_Sprite" in t) sprites(t) else t }
            .let { t -> if ("CubeShadow" in t || "ArrayShadow" in t) SHADOW_LOOKUP.replace(t) { m -> if (Regex("sampler(Cube|2DArray)Shadow ${m.groupValues[1]};").containsMatchIn(t)) "texture(${m.groupValues[1]}, ${m.groupValues[2]})" else m.value } else t }
        /** Up to version 5.5 Unity handed over its matrices already multiplied; newer engines have only the parts. The last two are wanted lying on their side. */
        private val PRODUCTS = mapOf("glstate_matrix_mvp" to ("unity_MatrixVP" to "unity_ObjectToWorld"), "glstate_matrix_modelview0" to ("unity_MatrixV" to "unity_ObjectToWorld"),
            "glstate_matrix_transpose_modelview0" to ("unity_MatrixV" to "unity_ObjectToWorld"), "glstate_matrix_invtrans_modelview0" to ("unity_WorldToObject" to "unity_MatrixInvV"))
        private val PRODUCT_LINE = Regex("^uniform\\s+(?:highp\\s+)?vec4 hlslcc_mtx4x4(glstate_matrix_(?:mvp|(?:transpose_|invtrans_)?modelview0))\\[4];", RegexOption.MULTILINE)
        /** Such a matrix is no longer asked for, only its parts are; [multiplied] fills it in. */
        private fun parts(text: String): String {
            var declared = text
            return PRODUCT_LINE.replace(text) { m ->
                val (one, two) = PRODUCTS.getValue(m.groupValues[1]); val more = StringBuilder()
                for (n in listOf(one, two)) if (!Regex("^uniform .*\\bhlslcc_mtx4x4$n\\[", RegexOption.MULTILINE).containsMatchIn(declared)) { val l = "uniform vec4 hlslcc_mtx4x4$n[4];\n"; more.append(l); declared += "\n$l" }
                "${more}vec4 hlslcc_mtx4x4${m.groupValues[1]}[4];"
            }
        }
        private fun multiplied(text: String): String = PRODUCTS.entries.filter { Regex("^vec4 hlslcc_mtx4x4${it.key}\\[4];", RegexOption.MULTILINE).containsMatchIn(text) }.joinToString("") { (name, of) ->
            val a = "hlslcc_mtx4x4${of.first}"; val b = "hlslcc_mtx4x4${of.second}"; val o = "hlslcc_mtx4x4$name"
            val product = "$a[0] * $b[i].x + $a[1] * $b[i].y + $a[2] * $b[i].z + $a[3] * $b[i].w"
            if ("trans" !in name) "    for (int i = 0; i < 4; i++) $o[i] = $product;\n"
            else "    for (int i = 0; i < 4; i++) { vec4 c = $product; $o[0][i] = c.x; $o[1][i] = c.y; $o[2][i] = c.z; $o[3][i] = c.w; }\n"
        }
        /** Unity 6 hands a sprite's colour and mirroring over under new names; this engine has one for the colour, and mirrors the shape before drawing. */
        private fun sprites(t: String): String {
            val flipped = Regex("^uniform\\s+(?:highp\\s+)?vec4 unity_SpriteProps;", RegexOption.MULTILINE).replace(t, "const vec4 unity_SpriteProps = vec4(1.0, 1.0, -1.0, 0.0);")
            val known = Regex("^uniform .*\\b_RendererColor;", RegexOption.MULTILINE).containsMatchIn(t)
            return (if (known) Regex("^uniform .*\\bunity_SpriteColor;\\n", RegexOption.MULTILINE).replace(flipped, "") else flipped).replace(Regex("\\bunity_SpriteColor\\b"), "_RendererColor")
        }
        /** How URP describes drawing into a texture on Direct3D; its programs turn positions on the screen over by that, and always have to here. */
        private val SCREEN = floatArrayOf(-1f, 1f, -1f, 1f)
        private val SCREEN_LINE = Regex("^uniform\\s+(?:highp\\s+)?vec4 _ScaleBiasRt;", RegexOption.MULTILINE)
        private val SHADOW_LOOKUP = Regex("textureLod\\((hlslcc_zcmp\\w+), (\\w+), 0\\.0\\)")

        fun vertexRules(text: String, turn: UpsideDown.Verdict = UpsideDown.Verdict(false, emptyList())): String {
            val used = CLIP.filter { text.indexOf("hlslcc_mtx4x4$it[") != text.lastIndexOf("hlslcc_mtx4x4$it[") }   // named and used
            var t = text; val setup = StringBuilder(); val copies = StringBuilder()
            for (m in used) {
                val name = "hlslcc_mtx4x4$m"; val declared = Regex("((?:uniform\\s+)?(?:\\w+\\s+)?vec4 )$name(\\[\\d+];)").find(t) ?: continue
                t = t.replace("$name[", "ud_$m["); t = t.replace(declared.value.replace("$name[", "ud_$m["), declared.value)
                copies.append("vec4 ud_$m[4];\n")
                setup.append("    for (int i = 0; i < 4; i++) { ud_$m[i] = $name[i]; ud_$m[i].z = (ud_$m[i].w - ud_$m[i].z) * 0.5; }\n")
            }
            val end = StringBuilder("    gl_Position.z = gl_Position.w - 2.0 * gl_Position.z;\n")
            if (turn.picture) end.append("    gl_Position.y = -gl_Position.y;\n")
            for (n in turn.lookups) if (Regex("^out .*vec4 vs_TEXCOORD$n;", RegexOption.MULTILINE).containsMatchIn(t)) end.append("    vs_TEXCOORD$n.y = vs_TEXCOORD$n.w - vs_TEXCOORD$n.y;\n")
            return wrap(t, copies.toString(), multiplied(t) + setup, end.toString())
        }

        fun pixelRules(text: String): String {
            var t = text
            if (t.contains("gl_FragCoord")) t = Regex("^void main\\(\\)", RegexOption.MULTILINE).replace(t.replace("gl_FragCoord", "ud_FragCoord()"), "void main()")
                .let { MAIN.replace(it, "vec4 ud_FragCoord() { return vec4(gl_FragCoord.xy, 1.0 - gl_FragCoord.z, gl_FragCoord.w); }\nvoid main()") }
            val depth = t.contains("gl_FragDepth") && !Regex("uniform .*sampler\\w+ \\w*[Dd]epth").containsMatchIn(t)
            val before = multiplied(t)
            return if (depth || before.isNotEmpty()) wrap(t, "", before, if (depth) "    gl_FragDepth = 1.0 - gl_FragDepth;\n" else "") else t
        }

        /** Runs [before] and [after] around the program's own main, wherever that returns. */
        private fun wrap(text: String, globals: String, before: String, after: String): String {
            check(MAIN.containsMatchIn(text)) { "program without a main" }
            return MAIN.replace(text, Regex.escapeReplacement(globals) + "void ud_main()").trimEnd('\n') + "\nvoid main()\n{\n$before    ud_main();\n$after}\n"
        }
    }

    /** Collects programs and parameter lists in the engine's own layout. */
    private class Blob {
        private val entries = ArrayList<ByteArray>(); private val known = HashMap<String, Int>()
        private fun put(b: ByteArray): Int = known.getOrPut(String(b, Charsets.ISO_8859_1)) { entries += b; entries.size - 1 }
        private fun BinOut.text(s: String) { str0(s); align(4) }

        fun program(text: String, keywords: List<String>, inputs: Int, kind: Int): Int {
            val o = BinOut(); o.i32(FORMAT); o.i32(kind); repeat(4) { o.i32(0) }
            o.i32(keywords.size); keywords.forEach { o.text(it) }; o.text(text); o.i32(inputs); o.i32(0)
            return put(o.toByteArray())
        }
        fun add(p: Params): Int {
            val o = BinOut(); o.i32(FORMAT); o.i32(p.groups.size)
            for (g in p.groups) {
                o.text(g.name); o.i32(g.size); o.i32(g.values.size)
                for (v in g.values) { o.text(v.name); o.i32(v.type); o.i32(v.rows); o.i32(v.cols); o.i32(if (v.matrix) 1 else 0); o.i32(v.array); o.i32(v.offset) }
                o.i32(0)
            }
            o.i32(p.bindings.size); for (b in p.bindings) { o.text(b.name); o.i32(b.kind); o.i32(b.slot); o.i32(b.extra); if (b.kind == TEXTURE) o.i32(b.shape) }
            return put(o.toByteArray())
        }
        /** Table of (offset, length, segment), then the entries; big shaders are cut into several segments. */
        fun segments(): List<ByteArray> {
            val parts = arrayListOf(BinOut()); val at = ArrayList<IntArray>(); var pos = 4 + 12 * entries.size
            for (e in entries) { if (pos > SEGMENT) { parts += BinOut(); pos = 0 }; at += intArrayOf(pos, e.size, parts.size - 1); parts.last().bytes(e); pos += e.size }
            val head = BinOut(); head.i32(entries.size); at.forEach { a -> a.forEach(head::i32) }; head.bytes(parts[0].toByteArray())
            return listOf(head.toByteArray()) + parts.drop(1).map { it.toByteArray() }
        }
        private companion object { const val FORMAT = 202012090; const val SEGMENT = 4 shl 20 }
    }
}
