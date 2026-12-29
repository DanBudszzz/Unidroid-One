package dev.unidroid.patches

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.io.File
import java.nio.file.Files

class PreparedStoreTest {
    @Test fun failedPreparationPreservesActiveAndRollbackRestoresPrevious() {
        val root = Files.createTempDirectory("prepared-test").toFile(); var free = 100L shl 30; val store = PreparedStore(root) { free }
        fun generation(name: String): File = store.stage().apply {
            File(this, "bundles").mkdirs(); File(this, "bundles/level0.bundle").writeText(name)
            File(this, "runner.json").writeText(JSONObject().put("bundles", File(this, "bundles").path).put("levels", JSONArray(listOf("level0"))).toString())
        }
        try {
            val saves = File(root, "Save").apply { mkdirs() }; File(saves, "slot1").writeText("player progress")
            val first = generation("one"); store.activate(first); val original = File(root, "runner.json").readText()
            val failed = store.stage(); assertThrows(Exception::class.java) { store.activate(failed) }; store.abandon(failed)
            val incomplete = generation("missing"); File(incomplete, "bundles/level0.bundle").delete()
            assertThrows(IllegalArgumentException::class.java) { store.activate(incomplete) }; store.abandon(incomplete)
            assertEquals(original, File(root, "runner.json").readText())
            val second = generation("two"); store.activate(second); assertTrue(store.hasPrevious())
            store.abandon(second); store.abandon(first)
            assertTrue(first.isDirectory); assertTrue(second.isDirectory)
            store.rollback(); assertEquals(original, File(root, "runner.json").readText())
            assertEquals("player progress", File(saves, "slot1").readText())
            assertEquals("one", File(first, "bundles/level0.bundle").readText())
            assertEquals("two", File(second, "bundles/level0.bundle").readText())
        } finally { root.deleteRecursively() }
    }

    @Test fun oldConversionsDoNotStayWhenTheyAreOfNoUseOrSpaceIsShort() {
        val root = Files.createTempDirectory("prepared-test").toFile(); var free = 100L shl 30; val store = PreparedStore(root) { free }
        fun generation(conversion: Int): File = store.stage().apply {
            File(this, "bundles").mkdirs(); File(this, "bundles/level0.bundle").writeText("x")
            File(this, "runner.json").writeText(JSONObject().put("bundles", File(this, "bundles").path).put("conversion", conversion).put("levels", JSONArray(listOf("level0"))).toString())
        }
        try {
            val saves = File(root, "saves").apply { mkdirs() }; File(saves, "slot1").writeText("player progress")
            val old = generation(18); store.activate(old)
            val a = generation(19); store.activate(a); assertFalse(old.exists()); assertFalse(store.hasPrevious())      // made by an older version of the app
            val b = generation(19); store.activate(b); assertTrue(a.isDirectory); assertTrue(store.hasPrevious())
            free = 1L shl 30; val c = generation(19); store.activate(c); assertFalse(a.exists()); assertFalse(b.exists()); assertFalse(store.hasPrevious())
            free = 100L shl 30; val d = generation(19); store.activate(d); store.clear(all = false); assertTrue(d.isDirectory); assertFalse(c.exists()); assertTrue(File(root, "runner.json").isFile)
            store.clear(all = true); assertFalse(d.exists()); assertFalse(File(root, "runner.json").exists())
            assertEquals("player progress", File(saves, "slot1").readText())
        } finally { root.deleteRecursively() }
    }
}
