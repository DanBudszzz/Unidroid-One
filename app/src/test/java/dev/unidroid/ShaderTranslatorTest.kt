package dev.unidroid

import dev.unidroid.assets.*
import dev.unidroid.hybrid.ShaderTranslator
import org.junit.Assert.*
import org.junit.Test
import java.io.File
import kotlin.random.Random

class ShaderTranslatorTest {
    private val rules = ShaderTranslator.Companion
    /** The engine's own layout of a Shader object, as shipped in the app. */
    private val layout: List<TreeNode> by lazy {
        val dir = createTempDir(); try { File("src/main/assets/layouts/2021.3.29f1.utt").copyTo(File(dir, "2021.3.29f1.utt")); EngineTrees.load(dir, "2021.3.29f1") { error("no download needed") }.forClass(48)!! } finally { dir.deleteRecursively() }
    }
    private val tree by lazy { TypeTree(layout.map { TypeTree.Node(it.type, it.name, it.byteSize, it.level, it.meta) }) }

    @Test fun packedDataComesBack() {
        val r = Random(5)
        val samples = listOf(ByteArray(0), byteArrayOf(1), ByteArray(12) { 7 }, ByteArray(13) { 7 }, ByteArray(100_000), r.nextBytes(70_000), "uniform vec4 a;\n".repeat(9000).toByteArray(),
            ByteArray(300_000) { if (it % 90_000 < 400) (it % 90_000).toByte() else r.nextInt(3).toByte() })
        for (s in samples) { val p = Lz4.compress(s); assertArrayEquals("${s.size} bytes", s, Lz4.decompress(p, 0, p.size, s.size)) }
        assertTrue(Lz4.compress(samples[6]).size < samples[6].size / 50)
        repeat(300) { val s = ByteArray(r.nextInt(600)) { r.nextInt(1 + it % 4).toByte() }; val p = Lz4.compress(s); assertArrayEquals(s, Lz4.decompress(p, 0, p.size, s.size)) }
    }

    @Test fun inputsAreReadFromTheText() {
        val (values, textures) = rules.inputs("uniform \tvec4 hlslcc_mtx4x4unity_MatrixVP[4];\nuniform \tvec4 hlslcc_mtx4x4_Bones[128];\nuniform \tfloat _Cut;\nuniform \tint _N;\nuniform \tuvec2 _U;\nuniform \tvec4 _Lights[8];\n" +
            "uniform highp sampler2D _MainTex;\nuniform highp sampler2DShadow hlslcc_zcmp_Shadow;\nuniform highp samplerCube _Sky;\nuniform highp sampler2DMS _Depth;\nvec4 u_xlat0;\n")
        assertEquals(listOf("unity_MatrixVP 0 true", "_Bones 32 true", "_Cut 0 false", "_N 0 false", "_U 0 false", "_Lights 8 false"), values.map { "${it.name} ${it.array} ${it.matrix}" })
        assertEquals(listOf(0, 0, 0, 1, 5, 0), values.map { it.type }); assertEquals(listOf(4, 4, 1, 1, 2, 4), values.map { it.cols })
        assertEquals(listOf("_MainTex" to 4, "_Shadow" to 4, "_Sky" to 8, "_Depth" to 5), textures.map { it.name to it.shape })
        assertThrows(IllegalStateException::class.java) { rules.inputs("uniform mat4 what;\n") }
    }

    @Test fun texturesArePinnedToOneSlotEach() {
        val names = listOf("_MainTex", "hlslcc_zcmp_Shadow", "_Late")
        assertEquals("uniform \tvec4 a;\nUNITY_LOCATION(2) uniform highp sampler2D _Late;\nUNITY_LOCATION(1) uniform highp sampler2DShadow hlslcc_zcmp_Shadow;\nUNITY_LOCATION(0) uniform highp usampler2D _MainTex;\n",
            rules.pinned("uniform \tvec4 a;\nuniform highp sampler2D _Late;\nuniform highp sampler2DShadow hlslcc_zcmp_Shadow;\nuniform highp usampler2D _MainTex;\n", names))
    }

    @Test fun phonesGetWhatTheyCanHold() {
        assertEquals("uniform \thighp vec4 _AdditionalLightsPosition[32];\nuniform \tvec4 hlslcc_mtx4x4_AdditionalLightsWorldToShadow[128];\nuniform \tvec4 _AdditionalLightsColor[16];\nuniform \tvec4 _Other[256];",
            rules.phoneRules("uniform \tmediump vec4 _AdditionalLightsPosition[256];\nuniform \tvec4 hlslcc_mtx4x4_AdditionalLightsWorldToShadow[1024];\nuniform \tvec4 _AdditionalLightsColor[16];\nuniform \tvec4 _Other[256];"))
        val cube = "uniform highp samplerCubeShadow hlslcc_zcmp_S;\nfloat a = textureLod(hlslcc_zcmp_S, txVec0, 0.0);"
        assertTrue(rules.phoneRules(cube).endsWith("float a = texture(hlslcc_zcmp_S, txVec0);"))
        val flat = "uniform highp sampler2DShadow hlslcc_zcmp_S;\nfloat a = textureLod(hlslcc_zcmp_S, txVec0, 0.0);"
        assertEquals(flat, rules.phoneRules(flat))
    }

    @Test fun lightListsStayBuffers() {
        val pc = "uniform \thighp vec4 urp_ZBins[1024];\nuniform \tvec4 urp_Tiles[4096];\nuniform \tvec4 urp_ReflProbes_BoxMax[64];\nuniform \tvec4 urp_ReflProbes_MipScaleOffset[448];\nvoid main()\n{\n    a = urp_Tiles[i];\n}"
        val (text, lists) = rules.lists(rules.phoneRules(pc))
        assertTrue(text, "UNITY_BINDING(0) uniform urp_ZBinBuffer {\n\tvec4 urp_ZBins[1024];\n};" in text)
        assertTrue("a phone gets a quarter of the tiles: $text", "UNITY_BINDING(1) uniform urp_TileBuffer {\n\tvec4 urp_Tiles[1024];\n};" in text)
        assertTrue(text, "urp_ReflProbes_BoxMax[32];" in text); assertTrue(text, "urp_ReflProbes_MipScaleOffset[224];" in text); assertTrue(text, "a = urp_Tiles[i];" in text)
        assertEquals(listOf("urp_ZBinBuffer 16384", "urp_TileBuffer 16384"), lists.map { "${it.name} ${it.size}" })
        assertEquals("what is in a buffer isn't an input of its own", 2, rules.inputs(text).first.size)
    }

    @Test fun depthIsTurnedAroundOnTheWayInAndOut() {
        val v = rules.vertexRules("uniform \tvec4 hlslcc_mtx4x4unity_MatrixVP[4];\nin highp vec4 in_POSITION0;\nvoid main()\n{\n    gl_Position = hlslcc_mtx4x4unity_MatrixVP[0] * in_POSITION0.xxxx;\n    return;\n}\n")
        assertTrue(v, "uniform \tvec4 hlslcc_mtx4x4unity_MatrixVP[4];" in v); assertTrue(v, "gl_Position = ud_unity_MatrixVP[0] * in_POSITION0.xxxx;" in v)
        assertTrue(v, "ud_unity_MatrixVP[i].z = (ud_unity_MatrixVP[i].w - ud_unity_MatrixVP[i].z) * 0.5;" in v); assertTrue(v, v.trimEnd().endsWith("ud_main();\n    gl_Position.z = gl_Position.w - 2.0 * gl_Position.z;\n}"))
        assertEquals(1, Regex("^void main\\(\\)", RegexOption.MULTILINE).findAll(v).count())
        val p = rules.pixelRules("void main()\n{\n    gl_FragDepth = gl_FragCoord.z;\n}\n")
        assertTrue(p, "gl_FragDepth = ud_FragCoord().z;" in p); assertTrue(p, "gl_FragDepth = 1.0 - gl_FragDepth;" in p)
        val copied = rules.pixelRules("uniform highp sampler2D _CameraDepthTexture;\nvoid main()\n{\n    gl_FragDepth = texture(_CameraDepthTexture, uv).x;\n}\n")
        assertFalse("a depth picture is already the phone's way round", "1.0 - gl_FragDepth" in copied)
        assertThrows(IllegalStateException::class.java) { rules.vertexRules("void other() {}") }
    }

    @Test fun oldMatricesAreMultipliedFromTheirParts() {
        val t = rules.phoneRules("uniform \tvec4 hlslcc_mtx4x4unity_ObjectToWorld[4];\nuniform \tvec4 hlslcc_mtx4x4glstate_matrix_mvp[4];\nvoid main()\n{\n    gl_Position = hlslcc_mtx4x4glstate_matrix_mvp[3];\n}\n")
        assertEquals("the engine is asked for the parts, each once", listOf("unity_ObjectToWorld", "unity_MatrixVP"), rules.inputs(t).first.map { it.name })
        val v = rules.vertexRules(t); val product = v.indexOf("hlslcc_mtx4x4glstate_matrix_mvp[i] = hlslcc_mtx4x4unity_MatrixVP[0] * hlslcc_mtx4x4unity_ObjectToWorld[i].x"); val turned = v.indexOf("ud_glstate_matrix_mvp[i] = hlslcc_mtx4x4glstate_matrix_mvp[i]")
        assertTrue(v, product > 0 && turned > product); assertTrue(v, "gl_Position = ud_glstate_matrix_mvp[3];" in v); assertFalse(v, Regex("uniform .*glstate").containsMatchIn(v))
        val p = rules.pixelRules(rules.phoneRules("uniform vec4 hlslcc_mtx4x4glstate_matrix_invtrans_modelview0[4];\nvoid main()\n{\n    a = hlslcc_mtx4x4glstate_matrix_invtrans_modelview0[0];\n}\n"))
        assertTrue(p, "vec4 c = hlslcc_mtx4x4unity_WorldToObject[0] * hlslcc_mtx4x4unity_MatrixInvV[i].x" in p)
    }

    @Test fun drawingStatesOfUnity55KeepTheirValues() {
        val old = mapOf("m_Name" to "FORWARD", "rtBlend0" to mapOf("colMask" to mapOf("val" to 15f, "name" to mapOf("name" to "<noninit>"))), "zTest" to mapOf("val" to 4f, "name" to mapOf("name" to "_ZTest")))
        val new = mapOf("m_Name" to "FORWARD", "rtBlend0" to mapOf("colMask" to mapOf("val" to 15f, "name" to "<noninit>")), "zTest" to mapOf("val" to 4f, "name" to "_ZTest"))
        assertEquals(new, ShaderTranslator.plain(old)); assertEquals("newer ones stay as they are", new, ShaderTranslator.plain(new))
    }

    // ---- a whole object

    private fun BinOut.text(s: String) { val b = s.toByteArray(); i32(b.size); bytes(b); align(4) }
    private fun code(keywords: List<String>, mark: String) = BinOut().apply { i32(202012090); i32(17); bytes(ByteArray(16)); i32(keywords.size); keywords.forEach { text(it) }
        val c = "\u0000\u0001junkDXBC$mark".toByteArray(); i32(c.size); bytes(c); align(4); i32(3); i32(0) }.toByteArray()
    private fun joined(texture: String) = BinOut().apply { i32(202012090); i32(1); text("Object"); i32(64); i32(1); text("unity_ObjectToWorld"); i32(0); i32(4); i32(4); i32(1); i32(0); i32(0); i32(0)
        i32(2); text(texture); i32(0); i32(0); i32(0); i32(4); text("Object"); i32(1); i32(0); i32(0) }.toByteArray()
    /** As Unity 6000.6 lists it: a list for each kind, a nameless group first; 6000.7 puts constants before all that. */
    private fun split(texture: String, stamp: Int, constants: Boolean) = BinOut().apply { i32(stamp)
        if (constants) { i32(1); text("_Quality"); i32(0); i32(0) }
        i32(2); text(""); repeat(4) { i32(0) }; text("Object"); i32(64); i32(0); i32(1); text("unity_ObjectToWorld"); i32(4); i32(0); i32(0); i32(0)
        i32(1); text(texture); i32(0); i32(0); i32(0); i32(0); i32(4); i32(0); i32(1); text("Object"); i32(0); i32(0); i32(0) }.toByteArray()
    private var values: (String) -> ByteArray = ::joined
    private fun blob(entries: List<ByteArray>) = BinOut().apply { i32(entries.size); var at = 4 + 12 * entries.size; for (e in entries) { i32(at); i32(e.size); i32(0); at += e.size }; entries.forEach(::bytes) }.toByteArray()

    private fun shader(name: String, geometry: Boolean = false): ByteArray {
        val keywords = listOf("FOG", "RED", "SHADOWS_SCREEN")
        val raw = blob(listOf(code(emptyList(), "v"), code(listOf("FOG"), "vf"), code(emptyList(), "p"), code(listOf("FOG"), "pf"), code(listOf("RED"), "pr"), code(listOf("SHADOWS_SCREEN"), "ps"), values("_Wave"), values("_MainTex")))
        val packed = Lz4.compress(raw)
        fun stage(kind: Int, params: Int, vararg p: Pair<Int, List<Int>>): Map<String, Any?> = mapOf("m_PlayerSubPrograms" to listOf<List<Any>>(emptyList(), emptyList(), emptyList(), p.map { mapOf("m_BlobIndex" to it.first, "m_KeywordIndices" to it.second, "m_GpuProgramType" to kind) }),
            "m_ParameterBlobIndices" to listOf<List<Int>>(emptyList(), emptyList(), emptyList(), p.map { params }))
        val pass = LinkedHashMap<String, Any?>(mapOf("m_Type" to 0, "progVertex" to stage(17, 6, 0 to emptyList(), 1 to listOf(0)),
            "progFragment" to stage(19, 7, 2 to emptyList(), 3 to listOf(0), 4 to listOf(1), 5 to listOf(2)), "m_State" to mapOf("m_Name" to "FORWARD")))
        if (geometry) pass["progGeometry"] = stage(21, 6, 0 to emptyList())
        val m = mapOf("m_ParsedForm" to mapOf("m_Name" to name, "m_KeywordNames" to keywords, "m_KeywordFlags" to ByteArray(3), "m_SubShaders" to listOf(mapOf("m_Passes" to listOf(pass), "m_Tags" to mapOf("tags" to listOf("RenderPipeline" to "UniversalPipeline"))))),
            "platforms" to listOf(4), "offsets" to listOf(listOf(0)), "compressedLengths" to listOf(listOf(packed.size)), "decompressedLengths" to listOf(listOf(raw.size)), "compressedBlob" to packed, "stageCounts" to listOf(5))
        return BinOut().also { tree.write(m, it) }.toByteArray()
    }
    private val asked = ArrayList<String>()
    /** Stands in for the native converter: says what it was given and answers with small programs. */
    @Synchronized private fun convert(block: ByteArray): ByteArray {
        val b = Bin(block, 0, false); assertEquals("language", 300, b.i32()); assertEquals("both halves", 2, b.i32())
        for (kind in listOf(1, 0)) { assertEquals("pixel half first", kind, b.i32()); val c = b.bytes(b.i32()).decodeToString(); assertTrue(c, c.startsWith("DXBC")); asked += c.drop(4)
            assertEquals(1, b.i32()); assertEquals("Object", b.str0()); b.skip(8); assertEquals(1, b.i32()); assertEquals("unity_ObjectToWorld", b.str0()); b.skip(24); assertEquals(0, b.i32())
            assertEquals(1, b.i32()); assertEquals(if (kind == 1) "_MainTex" else "_Wave", b.str0()); b.skip(16); assertEquals(0, b.i32()) }
        assertEquals(block.size, b.pos)
        return BinOut().apply { i32(1); i32(2)
            i32(1); str0("#version 300 es\nuniform \tvec4 _Color;\nuniform highp sampler2D _MainTex;\nuniform highp sampler2D _Wave;\nvoid main()\n{\n}\n"); i32(0); i32(0); i32(0)
            i32(0); str0("#version 300 es\nuniform \tvec4 hlslcc_mtx4x4unity_ObjectToWorld[4];\nuniform highp sampler2D _Wave;\nvoid main()\n{\n}\n"); i32(0); i32(0); i32(0) }.toByteArray()
    }
    private fun Map<*, *>.at(vararg path: Any): Any? = path.fold(this as Any?) { a, k -> if (k is Int) (a as List<*>)[k] else (a as Map<*, *>)[k] }

    @Test fun wholeShaderBecomesAPhoneShader() {
        val t = ShaderTranslator("2021.3.29f1", layout, layout, ::convert); val r = Bin(t.apply(shader("Game/Water")), 0, false)
        val m = tree.read(r); assertEquals("nothing left over", r.buf.size, r.pos)
        assertEquals(emptyMap<String, Any>(), t.problems); assertEquals(setOf("Game/Water"), t.translated.toSet()); assertEquals("UniversalPipeline", t.pipelines["Game/Water"]); assertEquals(3, t.programs)
        assertEquals("each vertex program with the pixel programs it can meet, once", listOf("p" to "v", "pf" to "vf", "pr" to "v"), asked.chunked(2).map { it[0] to it[1] }.sortedBy { it.first })
        assertEquals(listOf(ShaderTranslator.GLES3), (m["platforms"] as List<*>).map { (it as Number).toInt() })
        val form = m["m_ParsedForm"] as Map<*, *>; val words = form["m_KeywordNames"] as List<*>; assertEquals(setOf("FOG", "RED"), words.toSet())
        val stage = form.at("m_SubShaders", 0, "m_Passes", 0, "progVertex") as Map<*, *>
        val size = (m.at("decompressedLengths", 0, 0) as Number).toInt(); val packed = m["compressedBlob"] as ByteArray; val raw = Lz4.decompress(packed, 0, packed.size, size)
        fun entry(i: Int): Bin { val h = Bin(raw, 4 + 12 * i, false); return Bin(raw, h.i32(), false) }
        fun Bin.word(): String { val n = i32(); return bytes(n).decodeToString().also { align(4) } }
        for (tier in 0..2) assertEquals(3, (stage.at("m_PlayerSubPrograms", tier) as List<*>).size)
        val found = (stage.at("m_PlayerSubPrograms", 1) as List<*>).mapIndexed { i, x ->
            x as Map<*, *>; val e = entry((x["m_BlobIndex"] as Number).toInt()); e.i32(); assertEquals(ShaderTranslator.PROGRAM_GLES3, e.i32()); e.skip(16)
            val kw = List(e.i32()) { e.word() }; val indices = (x["m_KeywordIndices"].let { it as List<*> }).map { words[(it as Number).toInt()] }; assertEquals(kw.toSet(), indices.toSet())
            val text = e.word(); val (vs, ps) = text.split("#ifdef FRAGMENT\n"); assertTrue(vs.startsWith("#ifdef VERTEX\n#version 300 es\n"))
            assertTrue(ps, "UNITY_LOCATION(0) uniform highp sampler2D _MainTex;" in ps); assertTrue(ps, "UNITY_LOCATION(1) uniform highp sampler2D _Wave;" in ps)
            assertTrue("the same slot in both halves", "UNITY_LOCATION(1) uniform highp sampler2D _Wave;" in vs)
            val p = entry((stage.at("m_ParameterBlobIndices", 1, i) as Number).toInt()); p.i32(); val groups = List(p.i32()) { val n = p.word(); p.i32(); val v = List(p.i32()) { p.word().also { p.skip(24) } }; assertEquals(0, p.i32()); n to v }
            assertEquals(listOf("" to emptyList(), "\$Globals" to listOf("_Color"), "\$Globals" to listOf("unity_ObjectToWorld")), groups)
            assertEquals("the list names the same slots", listOf("_MainTex 0 0 0 4", "_Wave 0 1 1 4"), List(p.i32()) { "${p.word()} ${p.i32()} ${p.i32()} ${p.i32()} ${p.i32()}" })
            kw
        }
        assertEquals(setOf(emptyList(), listOf("RED"), listOf("FOG")), found.toSet())
    }

    @Test fun newerListsOfInputsAreUnderstood() {
        fun made(): Pair<ByteArray, List<String>> { asked.clear(); val t = ShaderTranslator("2021.3.29f1", layout, layout, ::convert); val r = t.apply(shader("Game/Water")); assertEquals(emptyMap<String, Any>(), t.problems); return r to asked.chunked(2).map { it.joinToString() }.sorted() }
        val (known, order) = made()
        // the versions seen so far, and two that nobody has seen
        for ((stamp, constants) in listOf(202605290 to false, 202606220 to true, 202702010 to true, 202702010 to false)) {
            values = { split(it, stamp, constants) }
            val (now, again) = made(); assertArrayEquals("$stamp $constants", known, now); assertEquals(order, again)
        }
        values = { BinOut().apply { i32(202702010); repeat(30) { i32(0x7FFFFFF0) } }.toByteArray() }
        val t = ShaderTranslator("2021.3.29f1", layout, layout, ::convert); t.apply(shader("Game/Water"))
        assertEquals("a list nobody understands costs that shader only", setOf("Game/Water"), t.problems.keys)
    }

    @Test fun whatCannotBeTranslatedStaysHarmless() {
        val t = ShaderTranslator("2021.3.29f1", layout, layout, ::convert)
        for (s in listOf(shader("Hidden/Internal-Colored"), shader("Game/Grass", geometry = true), ByteArray(40))) { val r = Bin(t.apply(s), 0, false); val m = tree.read(r); assertEquals(r.buf.size, r.pos)
            assertEquals(emptyList<Any>(), m.at("m_ParsedForm", "m_SubShaders")); assertEquals(0, (m["platforms"] as List<*>).size) }
        assertTrue(t.translated.isEmpty()); assertEquals(setOf("Game/Grass", "(unreadable)"), t.problems.keys)
        val broken = ShaderTranslator("2021.3.29f1", layout, layout) { BinOut().apply { i32(0); str0("bad program") }.toByteArray() }
        broken.apply(shader("Game/Water")); assertEquals(mapOf("bad program" to 3), broken.problems["Game/Water"])
    }
}
