package dev.unidroid.patches

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.file.Files
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class CompatibilityPackTest {
    private fun meta(id: String, version: String = "1") = JSONObject()
        .put("schemaVersion", 2).put("patchApi", 2).put("id", id).put("name", id).put("version", version)
        .put("target", JSONObject().put("unity", "2021.3.29f1")).put("files", JSONArray())
        .put("requires", JSONArray(listOf("patch.api/2")))
    private fun archive(meta: JSONObject, payload: String? = null): ByteArray {
        val bytes = ByteArrayOutputStream()
        ZipOutputStream(bytes).use { zip ->
            zip.putNextEntry(ZipEntry("patch.json")); zip.write(meta.toString().toByteArray()); zip.closeEntry()
            if (payload != null) { zip.putNextEntry(ZipEntry("patch.lua")); zip.write(payload.toByteArray()); zip.closeEntry() }
        }
        return bytes.toByteArray()
    }
    @Test fun updateAndRollbackDoNotChangeInstalledApks() {
        val root = Files.createTempDirectory("compat-test").toFile()
        try {
            val app = File(root, "app.apk").apply { writeText("installed application") }
            val runner = File(root, "runner.apk").apply { writeText("installed runner") }
            val hashes = listOf(app, runner).map(CompatibilityPack::hash)
            val store = PatchStore(File(root, "packs"))
            val one = store.import("pack.zip", ByteArrayInputStream(archive(meta("example"))))
            assertFalse(one.enabled); assertNull(one.problem)
            store.setEnabled(one, true)
            val first = CompatibilityPack.resolve(listOf(one.dir), "2021.3.29f1", "", CompatibilityPack.features).single()
            val two = store.import("pack.zip", ByteArrayInputStream(archive(meta("example", "2"))))
            assertFalse(two.enabled); store.setEnabled(two, true)
            val second = CompatibilityPack.resolve(listOf(two.dir), "2021.3.29f1", "", CompatibilityPack.features).single()
            assertNotEquals(first.digest, second.digest)
            val restored = store.restorePrevious(two); assertEquals("1", restored.version); assertFalse(restored.enabled)
            assertEquals(hashes, listOf(app, runner).map(CompatibilityPack::hash))
        } finally { root.deleteRecursively() }
    }
    @Test fun rejectChangedPayloadAndUnsupportedCapabilities() {
        val root = Files.createTempDirectory("compat-test").toFile()
        try {
            val script = "-- valid Lua"; val m = meta("example").put("files", JSONArray().put(JSONObject().put("path", "patch.lua").put("sha256", CompatibilityPack.hashText(script))))
            val store = PatchStore(File(root, "packs")); val p = store.import("pack.zip", ByteArrayInputStream(archive(m, script)))
            store.setEnabled(p, true)
            assertThrows(IllegalArgumentException::class.java) { CompatibilityPack.resolve(listOf(p.dir), "2021.3.29f1", "", emptySet()) }
            File(p.dir, "patch.lua").writeText("changed")
            assertThrows(IllegalArgumentException::class.java) { CompatibilityPack.parse(p.dir) }
            assertThrows(IllegalArgumentException::class.java) { CompatibilityPack.file(p.dir, "../escape") }
        } finally { root.deleteRecursively() }
    }
    @Test fun enforceTargetsDependenciesAndCycles() {
        val root = Files.createTempDirectory("compat-test").toFile()
        fun pack(id: String, dependency: String? = null): File = File(root, id).apply {
            mkdirs(); val m = meta(id).put("enabled", true)
            if (dependency != null) m.put("dependencies", JSONArray().put(JSONObject().put("id", dependency).put("version", "1")))
            File(this, "patch.json").writeText(m.toString())
        }
        try {
            val a = pack("a", "b"); val b = pack("b")
            assertEquals(listOf("b", "a"), CompatibilityPack.resolve(listOf(a, b), "2021.3.29f1", "", CompatibilityPack.features).map { it.id })
            assertTrue(CompatibilityPack.resolve(listOf(a, b), "2020.3.48f1", "", CompatibilityPack.features).isEmpty())
            assertThrows(IllegalStateException::class.java) { CompatibilityPack.resolve(listOf(a), "2021.3.29f1", "", CompatibilityPack.features) }
            pack("b", "a")
            assertThrows(IllegalArgumentException::class.java) { CompatibilityPack.resolve(listOf(a, b), "2021.3.29f1", "", CompatibilityPack.features) }
        } finally { root.deleteRecursively() }
    }
}
