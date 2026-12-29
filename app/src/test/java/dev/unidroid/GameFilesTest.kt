package dev.unidroid

import dev.unidroid.hybrid.GameFiles
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.io.File
import java.nio.file.Files

class GameFilesTest {
    @Test fun changesAreNoticed() {
        val d = Files.createTempDirectory("game").toFile(); val day = 1_700_000_000_000L
        try {
            fun file(name: String, text: String) = File(d, name).apply { parentFile!!.mkdirs(); writeText(text); setLastModified(day) }
            val level = file("level0", "abc"); val bundle = file("StreamingAssets/scene1", "pictures"); val log = file("output_log.txt", "x")
            val before = JSONObject(GameFiles.of(d, listOf(bundle, File(d, "not there"))).toString())
            assertEquals(setOf(level.path, bundle.path), before.keys().asSequence().toSet())
            assertNull(GameFiles.changed(before)); assertNull(GameFiles.changed(null))
            log.writeText("the game writes here"); assertNull(GameFiles.changed(before))
            bundle.setLastModified(day + 3_600_000); assertNull("another time zone", GameFiles.changed(before))
            bundle.setLastModified(day + 60_000); assertEquals(bundle.path, GameFiles.changed(before))
            bundle.writeText("pictures in English"); bundle.setLastModified(day); assertEquals(bundle.path, GameFiles.changed(before))
            file("StreamingAssets/scene1", "pictures"); assertNull(GameFiles.changed(before))
            level.delete(); assertEquals(level.path, GameFiles.changed(before))
        } finally { d.deleteRecursively() }
    }
}
