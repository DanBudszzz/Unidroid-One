package dev.unidroid

import dev.unidroid.io.GameArchive
import dev.unidroid.io.GameArchive.begins
import dev.unidroid.io.GameArchive.plain
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class GameArchiveTest {
    @get:Rule val folder = TemporaryFolder()

    @Test fun names() {
        assertEquals("My Game", plain("My Game.rar")); assertEquals("My Game", plain("My Game.part1.rar")); assertEquals("My Game", plain("My Game.7z")); assertEquals("My Game", plain("My Game.7z.001")); assertEquals("My Game", plain("My Game.ZIP")); assertEquals("v1.7", plain("v1.7"))
        for (n in listOf("a.rar", "a.RAR", "a.part1.rar", "a.part01.rar", "a.part001.rar", "a.7z", "a.7z.001")) assertTrue(n, begins(n))
        for (n in listOf("a.part2.rar", "a.part10.rar", "a.7z.002", "a.r00", "a.zip", "rar")) assertFalse(n, begins(n))
    }
    @Test fun partsThatBelongTogether() {
        for (n in listOf("a.part1.rar", "a.part2.rar", "a.part3.rar", "a.part5.rar", "b.rar", "b.r00", "b.r01", "c.7z.001", "c.7z.002", "d.7z", "e.part01.rar", "e.part02.rar")) folder.newFile(n)
        fun of(n: String) = GameArchive.parts(folder.root.resolve(n)).map { it.name }
        assertEquals(listOf("a.part1.rar", "a.part2.rar", "a.part3.rar"), of("a.part1.rar")); assertEquals(listOf("b.rar", "b.r00", "b.r01"), of("b.rar")); assertEquals(listOf("c.7z.001", "c.7z.002"), of("c.7z.001")); assertEquals(listOf("d.7z"), of("d.7z")); assertEquals(listOf("e.part01.rar", "e.part02.rar"), of("e.part01.rar"))
    }
    /** Needs the native part (java.library.path): only then the files in UNIDROID_ARCHIVES are read. */
    @Test fun realFiles() {
        val dir = System.getenv("UNIDROID_ARCHIVES")?.let { java.io.File(it) }; org.junit.Assume.assumeTrue(dir != null && dev.unidroid.io.PackedFile.available)
        for (f in dir!!.listFiles()!!.filter { begins(it.name) }.sortedBy { it.name }) {
            val said = runCatching { val i = GameArchive.look(GameArchive.parts(f)); val to = folder.root.resolve(f.name + ".out"); GameArchive.unpack(GameArchive.parts(f), to, i.bytes + 1000) { true }
                val all = to.walk().filter { it.isFile }.toList(); val crc = java.util.zip.CRC32().also { c -> all.sortedBy { it.path }.forEach { c.update(it.readBytes()) } }; "${i.files} files, ${i.bytes} bytes; unpacked ${all.size}, ${all.sumOf { it.length() }}, ${"%08x".format(crc.value)}, ${all.first().name}" }
            println("${f.name}: ${said.getOrElse { it.message }}")
        }
    }
}
