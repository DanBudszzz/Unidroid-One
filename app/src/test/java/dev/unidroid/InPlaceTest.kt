package dev.unidroid

import dev.unidroid.assets.Bin
import dev.unidroid.assets.BinOut
import dev.unidroid.assets.Lz4
import dev.unidroid.assets.TreeNode
import dev.unidroid.assets.UnityBundle
import dev.unidroid.hybrid.InPlace
import org.junit.Assert.*
import org.junit.Test

class InPlaceTest {
    private fun n(type: String, name: String, level: Int, size: Int, meta: Int = 0) = TreeNode(type, name, level, size, 1, 0, meta)
    private fun text(name: String, level: Int) = listOf(n("string", name, level, -1), n("Array", "Array", level + 1, -1, 0x4000), n("int", "size", level + 2, 4), n("char", "data", level + 2, 1))
    private fun picture(wide: Boolean) = listOf(n("Texture2D", "Base", 0, -1)) + text("m_Name", 1) + n("int", "m_Width", 1, 4) + n("StreamingInfo", "m_StreamData", 1, -1) +
        (if (wide) n("UInt64", "offset", 2, 8) else n("unsigned int", "offset", 2, 4)) + n("unsigned int", "size", 2, 4) + text("path", 2)
    private val sound = listOf(n("AudioClip", "Base", 0, -1)) + text("m_Name", 1) + n("StreamedResource", "m_Resource", 1, -1) + text("m_Source", 2) +
        n("FileSize", "m_Offset", 2, 8) + n("UInt64", "m_Size", 2, 8) + n("int", "m_CompressionFormat", 1, 4)
    private fun BinOut.words(s: String) { val b = s.toByteArray(); i32(b.size); bytes(b); align(4) }

    @Test fun aPictureNamesItsPlaceInTheGamesFile() {
        for (wide in listOf(false, true)) {
            val data = BinOut().apply { words("hero"); i32(64); if (wide) i64(500) else i32(500); i32(4096); words("archive:/CAB-1/CAB-1.resS") }.toByteArray()
            val b = InPlace("/sdcard/Games/遊戯/cg", mapOf("CAB-1.resS" to 1_000_000L)); val out = b.rewrite(picture(wide), data)!!
            val r = Bin(out, 0, false); assertEquals("hero", r.str()); assertEquals(64, r.i32())
            assertEquals(1_000_500L, if (wide) r.i64() else r.u32()); assertEquals(4096, r.i32()); assertEquals("/sdcard/Games/遊戯/cg", r.str()); assertEquals(out.size, r.pos)
            assertTrue(b.leavesOut("CAB-1.resS")); assertFalse(b.leavesOut("CAB-1.resource")); assertEquals(1, b.moved)
        }
    }

    @Test fun whatComesAfterASoundStaysAsItWas() {
        val data = BinOut().apply { words("voice1"); words("CAB-2.resource"); i64(5_000_000_000L); i64(77); i32(9) }.toByteArray()
        val r = Bin(InPlace("/a/b", mapOf("CAB-2.resource" to 10L)).rewrite(sound, data)!!, 0, false)
        assertEquals("voice1", r.str()); assertEquals("/a/b", r.str()); assertEquals(5_000_000_010L, r.i64()); assertEquals(77L, r.i64()); assertEquals(9, r.i32())
    }

    @Test fun whatCannotBeNamedStaysInTheConvertedBundle() {
        fun picture(offset: Int, path: String) = BinOut().apply { words("x"); i32(1); i32(offset); i32(8); words(path) }.toByteArray()
        val far = InPlace("/a", mapOf("c.resS" to 0xFFFFFFF0L)); assertNull("old pictures count to 4 GB only", far.rewrite(picture(false), picture(100, "archive:/c/c.resS"))); assertFalse(far.leavesOut("c.resS"))
        val packed = InPlace("/a", mapOf("c.resS" to 1L)); assertNull(packed.rewrite(picture(false), picture(0, "archive:/d/d.resS"))); assertTrue(packed.leavesOut("c.resS")); assertFalse(packed.leavesOut("d.resS"))
        assertNull("a picture with its own data", packed.rewrite(picture(false), picture(0, "")))
        packed.all = true; assertFalse(packed.leavesOut("c.resS"))
        assertFalse(InPlace.concerns(listOf(n("Sprite", "Base", 0, -1), n("int", "m_Resource", 1, 4)))); assertTrue(InPlace.concerns(sound))
    }

    @Test fun aBundleKnowsWhereItsUnpackedFilesLie() {
        val a = ByteArray(300) { 1 }; val b = ByteArray(700) { (it % 91).toByte() }; val c = ByteArray(500) { 5 }; val all = a + b + c
        val parts = listOf(all.copyOfRange(0, 200), all.copyOfRange(200, 600), all.copyOfRange(600, 1100), all.copyOfRange(1100, 1500)); val last = Lz4.compress(parts[3])
        val info = BinOut(0, true); info.bytes(ByteArray(16)); info.i32(4)
        for (k in 0..3) { info.i32(parts[k].size); info.i32(if (k == 3) last.size else parts[k].size); info.i16(if (k == 3) 2 else 0) }
        info.i32(3); var at = 0L; for ((name, x) in listOf("a" to a, "b.resS" to b, "c.resS" to c)) { info.i64(at); info.i64(x.size.toLong()); info.i32(if (name == "a") 4 else 0); info.cstr(name); at += x.size }
        val ib = info.toByteArray(); val h = BinOut(0, true); h.cstr("UnityFS"); h.i32(6); h.cstr("5.x.x"); h.cstr("2018.3.14f1"); h.i64(0); h.i32(ib.size); h.i32(ib.size); h.i32(0x40); h.bytes(ib)
        val file = h.toByteArray() + parts[0] + parts[1] + parts[2] + last
        val u = UnityBundle.open({ file.inputStream() }, file.size.toLong()); val p = u.place(u.nodes[1])!!.toInt()
        assertArrayEquals(b, file.copyOfRange(p, p + b.size)); assertNull("packed", u.place(u.nodes[2])); assertNotNull(u.place(u.nodes[0]))
    }
}
