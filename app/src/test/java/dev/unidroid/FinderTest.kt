package dev.unidroid

import dev.unidroid.library.Finder
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class FinderTest {
    private val root = File.createTempFile("finder", "").let { it.delete(); it.mkdirs(); it }; private val home = File(root, "Unidroid")
    @After fun away() { root.deleteRecursively() }

    private fun game(path: String, il2cpp: Boolean = false, version: String = "2021.3.1f1") {
        val d = File(root, "$path/Novel_Data"); d.mkdirs(); File(d, "globalgamemanagers").writeBytes(ByteArray(20) + version.toByteArray() + ByteArray(40)); File(d, "app.info").writeText("Someone\nThe ${File(path).name}")
        if (il2cpp) { File(d, "il2cpp_data").mkdirs(); File(root, "$path/GameAssembly.dll").writeText("x") } else { File(d, "Managed").mkdirs(); File(d, "Managed/Assembly-CSharp.dll").writeText("x") }
    }
    private fun zip(path: String, vararg names: String, size: Int = 3 shl 20) { val f = File(root, path); f.parentFile!!.mkdirs(); ZipOutputStream(f.outputStream()).use { z -> z.setMethod(ZipOutputStream.DEFLATED); z.setLevel(0); for (n in names) { z.putNextEntry(ZipEntry(n)); z.write("2021.3.1f1".toByteArray()); z.closeEntry() }; z.putNextEntry(ZipEntry("padding.bin")); z.write(ByteArray(size)); z.closeEntry() } }
    private fun look(vararg known: String) = Finder.look(root, known.map { File(root, it).path }.toSet(), home)
    private fun names(l: List<Finder.Found>) = l.map { it.file.relativeTo(root).path }.toSet()

    @Test fun gamesAreFoundWhereDownloadsEndUp() {
        game("Books/Summer"); game("Download/novels/2026/Winter"); game("Unidroid/Spring")
        assertEquals(setOf("Books/Summer", "Download/novels/2026/Winter", "Unidroid/Spring"), names(look()))
        assertEquals("The Summer", look().first { it.file.name == "Summer" }.info.title)
    }
    @Test fun whatTheLibraryHasIsLeftOut() { game("Books/Summer"); game("Books/Winter"); assertEquals(setOf("Books/Winter"), names(look("Books/Summer"))) }
    @Test fun privateAndHiddenPlacesAreLeftOut() {
        game("Android/data/x/Summer"); game("DCIM/Winter"); game("Books/.trash/Old"); game("Unidroid/native/abc")
        assertTrue(names(look()).isEmpty())
        game("Books/Music/Song"); assertEquals("only at the top such a name means something else", setOf("Books/Music/Song"), names(look()))
    }
    @Test fun zipsAreLookedInto() {
        zip("Download/Summer.zip", "Summer/Novel.exe", "Summer/Novel_Data/globalgamemanagers", "Summer/Novel_Data/Managed/Assembly-CSharp.dll")
        zip("Download/papers.zip", "a.txt"); zip("Download/tiny.zip", "Novel_Data/globalgamemanagers", size = 10); File(root, "Download/broken.zip").writeBytes(ByteArray(3 shl 20))
        val l = look(); assertEquals(setOf("Download/Summer.zip"), names(l)); assertTrue(l[0].zip)
    }
    @Test fun aZipThatIsUnpackedAlreadyIsNotOfferedAgain() {
        zip("Download/Summer.zip", "Novel_Data/globalgamemanagers", "Novel_Data/Managed/Assembly-CSharp.dll"); game("Unidroid/Summer")
        assertEquals(setOf("Unidroid/Summer"), names(look()))
    }
    @Test fun aGameThatCannotRunIsNamedAsSuch() { game("Books/Hard", il2cpp = true); game("Books/Easy"); val l = look(); assertFalse(l.first { it.file.name == "Hard" }.runs); assertTrue(l.first { it.file.name == "Easy" }.runs) }
    @Test fun itCanBeStopped() { repeat(20) { game("Books/g$it") }; var n = 0; Finder.look(root, emptySet(), home, { n >= 3 }) { n++ }; assertEquals(3, n) }
    @Test fun aPlaceIsSaidInFewWords() { assertEquals("Books", Finder.place(File(root, "Books/Summer"), root)); assertEquals("Download › novels", Finder.place(File(root, "Download/novels/x"), root)); assertEquals("Top of the storage", Finder.place(File(root, "x"), root)) }
}
