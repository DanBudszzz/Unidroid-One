package dev.unidroid.runtime

import dev.unidroid.patches.CompatibilityPack
import dev.unidroid.patches.PatchStore
import dev.unidroid.runtime.UniversalEngine.Fit
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class UniversalEngineTest {
    @get:Rule val tmp = TemporaryFolder()
    private val features = listOf("patch.api/2", "preload.rules/1", "modules.managed/1")
    private fun caps(api: Int = 2, f: List<String> = features) = JSONObject().put("patchApi", api).put("features", JSONArray(f))

    @Test fun everyUnityVersionFitsOneVersionEngine() {
        val engine = "2021.3.29f1"
        assertEquals(Fit.EXACT, UniversalEngine.fit(engine, engine, true, caps()))
        for (v in listOf("5.6.7f1", "2017.4.40f1", "2018.2.18f1", "2019.4.20f1", "2020.3.32f1", "2021.3.3f1", "2022.3.62f1", "2023.2.20f1", "6000.3.30f1"))
            assertEquals(v, Fit.BRIDGED, UniversalEngine.fit(v, engine, true, caps()))
    }

    @Test fun enginesThatCannotTakeTheBridgeKeepTheExactVersionRule() {
        val engine = "2021.3.29f1"
        assertEquals("built for one game", Fit.NONE, UniversalEngine.fit("2019.4.20f1", engine, false, caps()))
        assertEquals("old pack contract", Fit.NONE, UniversalEngine.fit("2019.4.20f1", engine, true, caps(api = 1)))
        assertEquals("no managed modules", Fit.NONE, UniversalEngine.fit("2019.4.20f1", engine, true, caps(f = listOf("patch.api/2"))))
        assertEquals("unknown game version", Fit.NONE, UniversalEngine.fit(null, engine, true, caps()))
        assertEquals("its own version needs nothing", Fit.EXACT, UniversalEngine.fit(engine, engine, false, JSONObject()))
    }

    @Test fun choosesTheExactEngineThenTheNewest() {
        val engines = listOf("a" to "2019.4.41f1", "b" to "6000.0.9f1", "c" to "6000.0.10f1", "d" to "2021.3.29f1")
        fun pick(v: String, fit: (String) -> Fit = { e -> UniversalEngine.fit(v, engines.toMap()[e], true, caps()) }) = UniversalEngine.choose(v, engines, fit)
        assertEquals("d", pick("2021.3.29f1"))
        assertEquals("c", pick("2021.3.30f1"))
        assertEquals("a", pick("2019.4.20f1") { if (it == "a") Fit.BRIDGED else Fit.NONE })
        assertNull(pick("2019.4.20f1") { Fit.NONE })
    }

    @Test fun versionsCompareByNumber() {
        assertTrue(UniversalEngine.compare("2019.4.9f1", "2019.4.10f1") < 0)
        assertTrue(UniversalEngine.compare("6000.0.1f1", "2023.2.20f1") > 0)
        assertEquals(0, UniversalEngine.compare("2021.3.29f1", "2021.3.29f1"))
    }

    @Test fun theBridgeIsAValidPackForExactlyOneEngineAndUpdatesInPlace() {
        val patches = File(tmp.root, "patches"); val dll = byteArrayOf(1, 2, 3)
        val own = File(patches, "mine").apply { mkdirs() }; File(own, "patch.json").writeText("""{"name":"Mine","enabled":true}"""); File(own, "patch.lua").writeText("-- mine")
        UniversalEngine.installBridge(patches, "2021.3.29f1", dll, "1")
        val listed = PatchStore(patches).list().associateBy { it.name }
        assertNull(listed.getValue("Engine bridge").problem); assertTrue(listed.getValue("Engine bridge").enabled); assertNull(listed.getValue("Mine").problem)
        fun active(engine: String) = CompatibilityPack.resolve(patches.listFiles()!!.filter { it.isDirectory }, engine, "0".repeat(64), features.toSet()).map { it.id }
        assertEquals(listOf(UniversalEngine.PACK_ID), active("2021.3.29f1")); assertEquals(emptyList<String>(), active("2022.3.62f1"))
        val stamp = File(patches, "${UniversalEngine.PACK_ID}/patch.json").also { it.setLastModified(1_000_000L) }
        UniversalEngine.installBridge(patches, "2021.3.29f1", dll, "1"); assertEquals("nothing rewritten", 1_000_000L, stamp.lastModified())
        UniversalEngine.installBridge(patches, "2021.3.29f1", byteArrayOf(9), "2")
        assertEquals("2", PatchStore(patches).list().first { it.id == UniversalEngine.PACK_ID }.version)
        UniversalEngine.removeBridge(patches)
        assertEquals(listOf("mine"), patches.listFiles()!!.map { it.name })
    }

    @Test fun aPackMadeForTheGameKeepsTheBridgeOut() {
        fun pack(hash: String?) = dev.unidroid.patches.CompatibilityPack.Pack(File("."), JSONObject(), "p", "1", "2021.3.29f1", hash, emptyList(), "")
        val c = caps()
        assertTrue("its shaders were made for a PC all the same", UniversalEngine.wantsBridge(Fit.EXACT, true, c, emptyList()))
        assertTrue("a pack for any game", UniversalEngine.wantsBridge(Fit.EXACT, true, c, listOf(pack(null))))
        assertFalse("a pack for this game", UniversalEngine.wantsBridge(Fit.EXACT, true, c, listOf(pack(null), pack("a".repeat(64)))))
        assertTrue("another version can't do without", UniversalEngine.wantsBridge(Fit.BRIDGED, true, c, listOf(pack("a".repeat(64)))))
        assertFalse("an engine built for one game", UniversalEngine.wantsBridge(Fit.EXACT, false, c, emptyList())); assertFalse(UniversalEngine.wantsBridge(Fit.NONE, true, c, emptyList()))
    }

    @Test fun scriptsFollowTheirAssemblyToItsNewName() {
        // Unity 2022.2 dropped ".dll" from the name; a script may be called like an assembly
        fun script(cls: String, assembly: String) = dev.unidroid.assets.BinOut().apply {
            for (s in listOf(cls)) { i32(s.length); bytes(s.toByteArray()); align(4) }; i32(7); bytes(ByteArray(16) { 9 })
            for (s in listOf(cls, "My.Space", assembly)) { i32(s.length); bytes(s.toByteArray()); align(4) }; i32(1)
        }.toByteArray()
        val map = mapOf("Common" to "U0____", "Plugins" to "U0_____")
        for (old in listOf("Common", "Common.dll")) assertArrayEquals(old, script("Plugins", "U0____.dll"), dev.unidroid.hybrid.HybridPrep.renameAssembly(script("Plugins", old), map))
        assertNull("another assembly's class called Common", dev.unidroid.hybrid.HybridPrep.renameAssembly(script("Common", "Assembly-CSharp"), map))
    }

    @Test fun theBridgeInTheAppIsTheOneThePackNames() {
        val dll = File("src/main/assets/engine-bridge/Unidroid.Compat.EngineBridge.dll").readBytes()
        val meta = dev.unidroid.assets.DotNetMeta(dll)
        assertEquals("Unidroid.Compat.EngineBridge", meta.assemblyName)
        // the engine refuses a module that needs a library it doesn't have
        assertEquals(emptySet<String>(), meta.assemblyRefs.toSet() - setOf("mscorlib", "System", "System.Core", "Mono.Cecil", "UnityEngine.CoreModule", "UnityEngine.AnimationModule", "UnityEngine.AssetBundleModule", "UnityEngine.AudioModule", "UnityEngine.PhysicsModule", "UnityEngine.Physics2DModule", "UnityEngine.TextCoreFontEngineModule", "UnityEngine.TextRenderingModule", "UnityEngine.UIElementsModule", "UnityEngine.UI", "UnityEngine.UIModule", "UnityEngine.InputLegacyModule", "UnityEngine.VideoModule", "UnityEngine.TerrainModule", "UnityEngine.AndroidJNIModule", "Unidroid.Runtime"))
    }
}
