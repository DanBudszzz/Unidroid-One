package dev.unidroid

import dev.unidroid.core.GameScanner
import dev.unidroid.io.GameZip
import dev.unidroid.io.ZipNode
import java.io.File
import java.nio.charset.Charset
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class GameZipTest {
    private val dir = File.createTempFile("zip", "").let { it.delete(); it.mkdirs(); it }

    private fun zip(name: String, charset: String, vararg files: Pair<String, ByteArray>) = File(dir, name).also { f ->
        ZipOutputStream(f.outputStream(), Charset.forName(charset)).use { z -> for ((n, b) in files) { z.putNextEntry(ZipEntry(n)); z.write(b); z.closeEntry() } }
    }

    @Test fun aDownloadedGameIsFoundAndUnpacked() {
        val data = ByteArray(300_000) { (it * 31).toByte() }
        val f = zip("My Novel.zip", "UTF-8", "My Novel/Novel.exe" to byteArrayOf(1), "My Novel/Novel_Data/globalgamemanagers" to data, "My Novel/Novel_Data/Managed/Assembly-CSharp.dll" to byteArrayOf(2))
        assertEquals("zip", GameZip.kind(f.readBytes()))
        GameZip.open(f).use { z ->
            assertEquals("Novel_Data", GameScanner.findDataDir(ZipNode.of(z))?.name)
            assertEquals(300_002L, GameZip.unpackedSize(z))
            val to = GameZip.folderFor(dir, "My Novel.zip")
            GameZip.unpack(z, to) { _, _ -> true }
            assertArrayEquals(data, File(to, "My Novel/Novel_Data/globalgamemanagers").readBytes())
            assertEquals("My Novel (2)", GameZip.folderFor(dir, "My Novel.zip").name)
        }
    }

    @Test fun namesFromAJapaneseOrChinesePcAreRead() {
        val jp = zip("jp.zip", "windows-31j", "物語/立ち絵.png" to byteArrayOf(1))
        GameZip.open(jp).use { assertEquals("物語/立ち絵.png", it.entries().nextElement().name) }
        val cn = zip("cn.zip", "GB18030", "视觉小说/语音/说话.ogg" to byteArrayOf(1))
        GameZip.open(cn).use { assertEquals("视觉小说/语音/说话.ogg", it.entries().nextElement().name) }
        // these bytes are also valid Japanese ("ﾖﾐﾎﾄ")
        val both = zip("both.zip", "GB18030", "中文/背景.png" to byteArrayOf(1))
        GameZip.open(both).use { assertEquals("中文/背景.png", it.entries().nextElement().name) }
    }

    @Test fun nothingLandsOutsideTheGamesFolder() {
        assertNull(GameZip.parts("../../evil")); assertNull(GameZip.parts("/etc/evil")); assertNull(GameZip.parts("a/../../b")); assertNull(GameZip.parts("C:\\evil"))
        assertEquals(listOf("Game_Data", "level0"), GameZip.parts("Game_Data\\level0"))
        val f = zip("bad.zip", "UTF-8", "../escaped.txt" to byteArrayOf(1), "ok.txt" to byteArrayOf(2))
        GameZip.open(f).use { z -> GameZip.unpack(z, File(dir, "bad")) { _, _ -> true } }
        assertFalse(File(dir, "escaped.txt").exists()); assertTrue(File(dir, "bad/ok.txt").isFile)
    }

    @Test fun stoppingLeavesNothingBehind() {
        val f = zip("stop.zip", "UTF-8", "a" to ByteArray(10), "b" to ByteArray(10))
        GameZip.open(f).use { z ->
            try { GameZip.unpack(z, File(dir, "stop")) { done, _ -> done < 15 }; fail() } catch (e: InterruptedException) { assertNotNull(e.message) }
        }
        assertEquals(listOf("stop.zip"), dir.list()!!.filter { "stop" in it })
    }

    @Test fun aBrokenDownloadIsSaidToBeBroken() {
        val f = zip("cut.zip", "UTF-8", "a" to ByteArray(5000) { it.toByte() })
        f.writeBytes(f.readBytes().copyOf(300))
        try { GameZip.open(f); fail() } catch (e: java.io.IOException) { assertTrue("damaged" in e.message!!) }
    }
}
