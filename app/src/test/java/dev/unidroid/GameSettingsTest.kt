package dev.unidroid

import dev.unidroid.assets.*
import dev.unidroid.hybrid.GameSettings
import org.junit.Assert.*
import org.junit.Test
import java.io.File
import java.util.zip.*

class GameSettingsTest {
    private fun n(type: String, name: String, size: Int = -1, align: Boolean = false, vararg subs: String) =
        """{"TypeName":"$type","Name":"$name","ByteSize":$size,"Version":1,"TypeFlags":0,"MetaFlag":${if (align) 0x4000 else 0},"SubNodes":[${subs.joinToString(",")}]}"""
    private fun str(name: String) = n("string", name, -1, false, n("Array", "Array", -1, true, n("int", "size", 4), n("char", "data", 1)))
    private fun list(name: String, elem: String) = n("vector", name, -1, false, n("Array", "Array", -1, false, n("int", "size", 4), elem))
    private fun ref(name: String) = n("PPtr<Object>", name, 12, false, n("int", "m_FileID", 4), n("SInt64", "m_PathID", 8))
    private fun cls(id: Int, root: String) = """{"Name":"C$id","TypeID":$id,"IsAbstract":false,"ReleaseRootNode":$root}"""
    private fun trees(dir: File, v: String, vararg c: String): EngineTrees {
        // through the same cache file the app uses
        val m = EngineTrees::class.java.getDeclaredConstructor(String::class.java, Map::class.java).apply { isAccessible = true }
        return m.newInstance(v, EngineTrees.parse("""{"Classes":[${c.joinToString(",")}]}"""))
    }
    private fun type(cid: Int) = BinOut().apply { i32(cid); u8(0); i16(-1); bytes(ByteArray(16)) }.toByteArray()
    private fun value(t: EngineTrees, cid: Int, m: Map<String, Any?>) = BinOut().also { TypeTree(t.forClass(cid)!!.map { TypeTree.Node(it.type, it.name, it.byteSize, it.level, it.meta) }).write(m, it) }.toByteArray()
    private fun read(t: EngineTrees, file: ByteArray, cid: Int): Map<String, Any?> {
        val l = SerializedLayout.parse(file, file.size.toLong()); val o = l.objects.first { l.classOf(it) == cid }
        return TypeTree(t.forClass(cid)!!.map { TypeTree.Node(it.type, it.name, it.byteSize, it.level, it.meta) }).read(Bin(file, (l.dataOffset + o.start).toInt(), false))
    }

    @Test fun filmsAreTurnedIntoLinearColours() {
        val whole = n("unsigned int", "data", 4); fun table(name: String) = list(name, n("vector", "data", -1, false, n("Array", "Array", -1, false, n("int", "size", 4), whole)))
        val engine = trees(File("."), "2021.3.29f1", cls(48, n("Shader", "Base", -1, false, str("m_Name"), table("offsets"), table("compressedLengths"), table("decompressedLengths"),
            n("vector", "compressedBlob", -1, true, n("Array", "Array", -1, true, n("int", "size", 4), n("UInt8", "data", 1))), n("int", "after", 4))))
        val film = "#version 100\n#define UNITY_COLORSPACE_GAMMA 1\n#if defined(UNITY_COLORSPACE_GAMMA)\nreturn color;\n#endif\n".repeat(3); val other = "#version 300 es\nvoid main() {}\n".repeat(9)
        fun file(texts: List<String>): ByteArray {
            val packed = texts.map { Lz4.compress(it.toByteArray()) }
            val data = value(engine, 48, mapOf("m_Name" to "Hidden/Film", "offsets" to packed.runningFold(0) { a, p -> a + p.size }.dropLast(1).map { listOf(it) }, "compressedLengths" to packed.map { listOf(it.size) },
                "decompressedLengths" to texts.map { listOf(it.length) }, "compressedBlob" to packed.fold(ByteArray(0)) { a, p -> a + p }, "after" to 77))
            return SerializedLayout.build(22, "2021.3.29f1", 13, type(48), false, data, emptyList()) + data
        }
        val out = GameSettings.linearFilms(file(listOf(film, other)), engine.forClass(48)!!)!!
        val m = read(engine, out, 48); fun table(k: String, i: Int) = (((m[k] as List<*>)[i] as List<*>)[0] as Number).toInt()
        val texts = List(2) { String(Lz4.decompress(m["compressedBlob"] as ByteArray, table("offsets", it), table("compressedLengths", it), table("decompressedLengths", it))) }
        assertEquals(film.replace("UNITY_COLORSPACE_GAMMA 1", "UNITY_COLORSPACE_LINEAR "), texts[0]); assertEquals(other, texts[1]); assertEquals(77, m["after"])
        assertNull(GameSettings.linearFilms(file(listOf(other)), engine.forClass(48)!!))   // nothing to do
    }

    @Test fun gameSettingsReplaceTheEngines() {
        val dir = File("."); 
        val engine = trees(dir, "2021.3.29f1", cls(78, n("TagManager", "Base", -1, false, list("tags", str("data")))),
            cls(5, n("TimeManager", "Base", 8, false, n("float", "Fixed Timestep", 4), n("float", "m_TimeScale", 4))),
            cls(55, n("PhysicsManager", "Base", -1, false, n("float", "m_New", 4), n("float", "m_Bounce", 4), ref("m_DefaultMaterial"))),
            cls(129, n("PlayerSettings", "Base", -1, false, str("companyName"), n("int", "m_ActiveColorSpace", 4), n("int", "activeInputHandler", 4), n("int", "targetDevice", 4))),
            cls(141, n("BuildSettings", "Base", -1, false, list("scenes", str("data")), n("bool", "usesOnMouseEvents", 1))))
        // the game's Unity keeps the time step as a fraction, has no m_New, and orders things differently
        val game = trees(dir, "6000.0.1f1", cls(78, n("TagManager", "Base", -1, false, list("tags", str("data")))),
            cls(5, n("TimeManager", "Base", -1, false, n("float", "m_TimeScale", 4), n("RationalTime", "Fixed Timestep", -1, false, n("SInt64", "m_Count", 8), n("TicksPerSecond", "m_Rate", 8, false, n("unsigned int", "m_Denominator", 4), n("unsigned int", "m_Numerator", 4))))),
            cls(55, n("PhysicsManager", "Base", -1, false, ref("m_DefaultMaterial"), n("float", "m_Bounce", 4))),
            cls(129, n("PlayerSettings", "Base", -1, false, n("int", "targetDevice", 4), str("companyName"), n("int", "m_ActiveColorSpace", 4), n("int", "activeInputHandler", 4))),
            cls(141, n("BuildSettings", "Base", -1, false, n("bool", "usesOnMouseEvents", 1), list("scenes", str("data")))))
        fun file(t: EngineTrees, v: String, vals: List<Pair<Int, Map<String, Any?>>>) = SerializedLayout.buildMulti(22, v, 13, vals.map { type(it.first) }, false,
            vals.mapIndexed { i, (cid, m) -> Triple(i + 1L, i, value(t, cid, m)) }, emptyList())
        val e = file(engine, "2021.3.29f1", listOf(78 to mapOf("tags" to emptyList<String>()), 5 to mapOf("Fixed Timestep" to 0.02f, "m_TimeScale" to 1f),
            55 to mapOf("m_New" to 7f, "m_Bounce" to 2f, "m_DefaultMaterial" to mapOf("m_FileID" to 0, "m_PathID" to 0L)), 129 to mapOf("companyName" to "Engine", "m_ActiveColorSpace" to 0, "activeInputHandler" to 0, "targetDevice" to 3),
            141 to mapOf("scenes" to listOf("start"), "usesOnMouseEvents" to false)))
        val g = file(game, "6000.0.1f1", listOf(78 to mapOf("tags" to listOf("Enemy", "Coin")), 129 to mapOf("companyName" to "Someone", "m_ActiveColorSpace" to 1, "activeInputHandler" to 1, "targetDevice" to 9),
            55 to mapOf("m_Bounce" to 5f, "m_DefaultMaterial" to mapOf("m_FileID" to 4, "m_PathID" to 77L)), 5 to mapOf("m_TimeScale" to 1f, "Fixed Timestep" to mapOf("m_Count" to 2822399L, "m_Rate" to mapOf("m_Denominator" to 1, "m_Numerator" to 141120000))),
            141 to mapOf("scenes" to listOf("menu", "street"), "usesOnMouseEvents" to true)))
        val r = GameSettings.merge(e, g, engine, game)
        assertEquals(emptyList<String>(), r.failed); assertEquals(5, r.taken.size)
        assertEquals(listOf("Enemy", "Coin"), read(engine, r.data, 78)["tags"])
        assertEquals(0.02f, read(engine, r.data, 5)["Fixed Timestep"] as Float, 1e-6f)
        val p = read(engine, r.data, 55)
        assertEquals(5f, p["m_Bounce"]); assertEquals("a setting the game doesn't know stays", 7f, p["m_New"])
        assertEquals("references point into the game's own files", 0L, (p["m_DefaultMaterial"] as Map<*, *>)["m_PathID"])
        val s = read(engine, r.data, 129)
        assertEquals("Someone", s["companyName"]); assertEquals(1, s["m_ActiveColorSpace"]); assertEquals("both input systems", 2, s["activeInputHandler"]); assertEquals("the phone's own", 3, s["targetDevice"])
        val b = read(engine, r.data, 141)
        assertEquals("objects hear OnMouseDown", true, b["usesOnMouseEvents"]); assertEquals("the engine starts with its own scene", listOf("start"), b["scenes"])
    }

    @Test fun packageKeepsTheEnginesDataAndSwapsOneFile() {
        val dir = createTempDir(); try {
            val apk = File(dir, "engine.apk"); val big = ByteArray(200_000) { (it * 31 % 251).toByte() }
            ZipOutputStream(apk.outputStream()).use { z ->
                fun add(n: String, b: ByteArray, stored: Boolean = false) { val x = ZipEntry(n); if (stored) { x.method = ZipEntry.STORED; x.size = b.size.toLong(); x.crc = CRC32().apply { update(b) }.value }; z.putNextEntry(x); z.write(b); z.closeEntry() }
                add("classes.dex", big); add(GameSettings.MANAGERS, "old".toByteArray()); add("lib/arm64-v8a/libunity.so", big); add("assets/bin/Data/level0", big); add("assets/raw", big, true); add("AndroidManifest.xml", "m".toByteArray())
            }
            val out = File(dir, "player.apk"); GameSettings.writePackage(apk, out, GameSettings.MANAGERS, "the game's".toByteArray())
            ZipFile(out).use { z ->
                assertEquals(setOf(GameSettings.MANAGERS, "assets/bin/Data/level0", "assets/raw", "AndroidManifest.xml"), z.entries().toList().map { it.name }.toSet())
                assertEquals("the game's", z.getInputStream(z.getEntry(GameSettings.MANAGERS)).readBytes().decodeToString())
                assertArrayEquals(big, z.getInputStream(z.getEntry("assets/bin/Data/level0")).readBytes()); assertArrayEquals(big, z.getInputStream(z.getEntry("assets/raw")).readBytes())
            }
            ZipInputStream(out.inputStream()).use { z -> var n = 0; while (z.nextEntry != null) { z.readBytes(); n++ }; assertEquals("readable from the front too", 4, n) }
        } finally { dir.deleteRecursively() }
    }

    @Test fun theGamesOwnRendererIsFound() {
        val t = trees(File("."), "2020.1.7f1", cls(30, n("GraphicsSettings", "Base", -1, false, n("int", "m_Deferred", 4), ref("m_CustomRenderPipeline"))),
            cls(47, n("QualitySettings", "Base", -1, false, n("int", "m_CurrentQuality", 4), list("m_QualitySettings", n("QualitySetting", "data", -1, false, str("name"), ref("customRenderPipeline"))))))
        fun to(file: Int, id: Long) = mapOf("m_FileID" to file, "m_PathID" to id)
        fun managers(general: Map<String, Any?>, vararg levels: Map<String, Any?>) = SerializedLayout.buildMulti(22, "2020.1.7f1", 13, listOf(type(30), type(47)), false, listOf(
            Triple(1L, 0, value(t, 30, mapOf("m_Deferred" to 1, "m_CustomRenderPipeline" to general))),
            Triple(2L, 1, value(t, 47, mapOf("m_CurrentQuality" to 1, "m_QualitySettings" to levels.mapIndexed { i, l -> mapOf("name" to "Level $i", "customRenderPipeline" to l) })))),
            listOf(SerializedLayout.external("Library/unity default resources"), SerializedLayout.external("Assets/sharedassets0.ASSETS")))
        fun found(b: ByteArray) = GameSettings.named(b, t).map { "${it.name} ${it.file} ${it.pathId}" }
        assertEquals(listOf("unidroid/pipeline sharedassets0.assets 41", "unidroid/pipeline/1 sharedassets0.assets 42"), found(managers(to(2, 41), to(0, 0), to(2, 42))))
        assertEquals("a game without one", emptyList<String>(), found(managers(to(0, 0), to(0, 0))))
        assertEquals("a reference that leads nowhere", emptyList<String>(), found(managers(to(9, 5))))
    }

    @Test fun theGamesOwnButtonNamesLeadToKeys() {
        fun axis(name: String, plus: String = "", minus: String = "", plus2: String = "", type: Int = 0, axis: Int = 0) =
            mapOf("m_Name" to name, "positiveButton" to plus, "negativeButton" to minus, "altPositiveButton" to plus2, "altNegativeButton" to "", "type" to type, "axis" to axis)
        val found = GameSettings.buttons(mapOf("m_Axes" to listOf(axis("Skip", "left ctrl"), axis("Horizontal", "right", "left", "d"), axis("Skip", "right ctrl"), axis("Submit", "enter", plus2 = "joystick button 0"),
            axis("Mouse X", type = 1), axis("Mouse ScrollWheel", type = 1, axis = 2), axis("Pad", "joystick button 3"), axis("Keys", "[7]", "f11", "mouse 1"), axis("Digit", "1", ";", "page down"), axis("", "a"))))
        assertEquals(listOf("Skip\tLeftControl RightControl", "Horizontal\tLeftArrow RightArrow D", "Submit\tKeypadEnter", "Mouse ScrollWheel\tWheel", "Keys\tF11 Keypad7 Mouse1", "Digit\tSemicolon Alpha1 PageDown"), found)
        assertEquals(emptyList<String>(), GameSettings.buttons(emptyMap()))
        // every name is one the on-screen buttons know as well
        for (line in found) for (key in line.substringAfter('\t').split(' ')) assertEquals(key, 1, dev.unidroid.controls.ControlKeys.heard(key).size.coerceAtMost(1))
    }
}
