package dev.unidroid.runtime

import dev.unidroid.assets.BinOut
import dev.unidroid.patches.CompatibilityPack
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.io.File
import java.nio.file.Files
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class EngineModuleStoreTest {
    private fun fixture(root: File, version: String = "2021.3.29f1", marker: String = "first",
                        kind: String = "version", omit: String = "", wrongAbi: Boolean = false,
                        badDex: Boolean = false, modify: (JSONObject) -> Unit = {}): File {
        val header = BinOut(0, true).apply {
            i32(100); i32(1024); i32(22); i32(512); i32(0)
            i32(100); i64(1024); i64(512); i64(0); cstr(version)
        }.toByteArray()
        val cap = JSONObject().put("schemaVersion", 1).put("recipeApi", 1).put("patchApi", 2).put("moduleApi", 1)
            .put("unity", version).put("platform", "Android").put("architecture", "arm64-v8a").put("interpretedPackages", true)
            .put("features", JSONArray(listOf("patch.api/2", "modules.managed/1"))).also(modify)
        val elf = ByteArray(64).apply {
            byteArrayOf(127, 69, 76, 70, 2, 1, 1).copyInto(this)
            this[16] = 3; this[18] = if (wrongAbi) 40 else 183.toByte()
        }
        val dex = if (badDex) "broken" else "dex\n035\u0000"
        val entries = linkedMapOf("assets/bin/Data/globalgamemanagers" to header,
            "assets/unidroid/capabilities.json" to cap.toString().toByteArray(),
            "assets/unidroid/runner-kind.txt" to "$kind\n".toByteArray(),
            "classes.dex" to "$dex$marker".toByteArray(), "classes2.dex" to "${dex}second".toByteArray(),
            "lib/arm64-v8a/libunity.so" to (elf + "unity-$marker".toByteArray()),
            "lib/arm64-v8a/libmain.so" to elf, "lib/arm64-v8a/libil2cpp.so" to elf)
        return File.createTempFile("fixture", ".apk", root).also { apk ->
            ZipOutputStream(apk.outputStream()).use { zip -> entries.filterKeys { it != omit }.forEach { (name, bytes) ->
                zip.putNextEntry(ZipEntry(name)); zip.write(bytes); zip.closeEntry()
            } }
        }
    }
    private fun check(block: (File, EngineModuleStore) -> Unit) {
        val root = Files.createTempDirectory("engine-store").toFile()
        try { block(root, EngineModuleStore(File(root, "engines"))) } finally { root.deleteRecursively() }
    }
    @Test fun enginesAreImmutableSharedAndSideBySide() = check { root, store ->
        val apk = fixture(root)
        val first = store.importApk(apk)
        assertEquals(CompatibilityPack.hash(apk), first.sha256)
        assertEquals(first, store.importApk(apk))
        val updated = store.importApk(fixture(root, marker = "updated"))
        val future = store.importApk(fixture(root, version = "6000.2.1f1"))
        assertNotEquals(first.id, updated.id)
        assertEquals(3, store.list().size)
        for (module in listOf(first, updated, future)) store.verify(module)
        assertEquals("dex\n035\u0000first", File(first.runtime, "dex/classes.dex").readText())
    }
    /** After an installed app has started its first game, Android keeps its own copy of the engine's code beside it. */
    @Test fun whatAndroidAddsDoesNotBlockTheNextGame() = check { root, store ->
        val m = store.importApk(fixture(root))
        for (n in listOf("dex/oat/arm64/classes.odex", "dex/oat/arm64/classes.vdex", "dex/oat/classes.dex.cur.prof")) File(m.runtime, n).apply { parentFile!!.mkdirs(); writeText("Android's") }
        store.verify(m)
        File(m.runtime, "dex/other.dex").writeText("foreign"); assertThrows(IllegalArgumentException::class.java) { store.verify(m) }
        store.remove(m); assertTrue(store.list().isEmpty()); store.verify(store.importApk(fixture(root)))
    }
    @Test fun badImportsLeaveExistingEngineAndNoStagingFiles() = check { root, store ->
        val before = store.importApk(fixture(root))
        for (bad in listOf(fixture(root, kind = "game"), fixture(root, omit = "lib/arm64-v8a/libil2cpp.so"),
            fixture(root) { it.put("unity", "2021.3.11f1") }, fixture(root) { it.put("patchApi", 3) },
            fixture(root) { it.put("schemaVersion", 1.5) }, fixture(root) { it.put("architecture", "armeabi-v7a") },
            fixture(root) { it.put("interpretedPackages", false) }, fixture(root) { it.put("features", JSONArray()) },
            fixture(root, wrongAbi = true), fixture(root, badDex = true))) {
            assertThrows(Exception::class.java) { store.importApk(bad) }
            assertEquals(listOf(before), store.list())
            assertEquals(listOf(before.id), File(root, "engines").list()!!.toList())
            store.verify(before)
        }
    }
    @Test fun changedNativePayloadIsRejectedIncludingReimport() = check { root, store ->
        val apk = fixture(root); val module = store.importApk(apk)
        File(module.dir, "lib/libmain.so").apply { setWritable(true); writeText("oops") }
        assertThrows(IllegalArgumentException::class.java) { store.verify(module) }
        assertThrows(IllegalArgumentException::class.java) { store.importApk(apk) }
    }
    @Test fun changedApkOfSameLengthIsRejected() = check { root, store ->
        val module = store.importApk(fixture(root))
        val bytes = module.apk.readBytes().also { it[0] = 0 }
        module.apk.setWritable(true); module.apk.writeBytes(bytes)
        assertThrows(IllegalArgumentException::class.java) { store.verify(module) }
    }
    @Test fun extraExecutableAndSymlinksCannotEnterLoader() = check { root, store ->
        val module = store.importApk(fixture(root))
        val extra = File(module.dir, "dex/classes9.dex").apply { writeText("untracked") }
        assertThrows(IllegalArgumentException::class.java) { store.verify(module) }
        extra.delete(); store.verify(module)
        val dex = File(module.dir, "dex/classes.dex"); val outside = File(root, "outside.dex").apply { writeBytes(dex.readBytes()) }
        dex.delete(); Files.createSymbolicLink(dex.toPath(), outside.toPath())
        assertThrows(IllegalArgumentException::class.java) { store.verify(module) }
    }
    @Test fun keysCannotEscapeStore() = check { _, store ->
        for (key in listOf("engine:../x", "../x", "engine:", "engine:2021.3.29f1-1234", "engine:2021.3.29f1-abcdef0123456789/../x")) assertNull(store.get(key))
    }
    @Test fun exactMatchingNeverGuessesAcrossVersions() {
        assertTrue(EngineSupport.exact("2021.3.29f1", "2021.3.29f1"))
        assertTrue(EngineSupport.exact("6000.2.1f1", "6000.2.1f1"))
        assertFalse(EngineSupport.exact("2021.3.11f1", "2021.3.29f1"))
        assertFalse(EngineSupport.exact("2018.3.14f1", "2021.3.29f1"))
        assertFalse(EngineSupport.exact(null, null))
        assertFalse(EngineSupport.exact("unknown", "unknown"))
    }
}
