package dev.unidroid

import dev.unidroid.assets.Bin
import dev.unidroid.assets.TextureDecoder
import dev.unidroid.assets.TypeTree
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder

class ArtDecodeTest {
    private fun n(type: String, name: String, size: Int, level: Int, meta: Int = 0) = TypeTree.Node(type, name, size, level, meta)

    @Test fun typeTreeReadsStringsArraysMapsAndBlobs() {
        val t = TypeTree(listOf(
            n("Texture2D", "Base", -1, 0),
            n("string", "m_Name", -1, 1, 0x8000), n("Array", "Array", -1, 2, 0x4000), n("int", "size", 4, 3), n("char", "data", 1, 3),
            n("int", "m_Width", 4, 1),
            n("float", "m_Scale", 4, 1),
            n("vector", "m_Ids", -1, 1), n("Array", "Array", -1, 2), n("int", "size", 4, 3), n("SInt64", "data", 8, 3),
            n("map", "m_Container", -1, 1), n("Array", "Array", -1, 2, 0x4000), n("int", "size", 4, 3),
            n("pair", "data", -1, 3), n("string", "first", -1, 4), n("Array", "Array", -1, 5, 0x4000), n("int", "size", 4, 6), n("char", "data", 1, 6),
            n("PPtr<Object>", "second", -1, 4), n("int", "m_FileID", 4, 5), n("SInt64", "m_PathID", 8, 5),
            n("TypelessData", "image data", -1, 1, 0x4000), n("int", "size", 4, 2), n("UInt8", "data", 1, 2),
            n("bool", "m_Done", 1, 1),
        ))
        val bb = ByteBuffer.allocate(256).order(ByteOrder.LITTLE_ENDIAN)
        bb.putInt(2); bb.put("ab".toByteArray()); bb.put(0); bb.put(0)       // aligned string
        bb.putInt(7); bb.putFloat(1.5f)
        bb.putInt(2); bb.putLong(10); bb.putLong(-3)
        bb.putInt(1); bb.putInt(3); bb.put("x/y".toByteArray()); bb.put(0); bb.putInt(0); bb.putLong(42)
        bb.putInt(3); bb.put(byteArrayOf(1, 2, 3)); bb.put(0)
        bb.put(1)
        val m = t.read(Bin(bb.array(), 0, false))
        assertEquals("ab", m["m_Name"]); assertEquals(7, m["m_Width"]); assertEquals(1.5f, m["m_Scale"])
        assertEquals(listOf(10L, -3L), m["m_Ids"])
        val c = m["m_Container"] as List<*>
        assertEquals("x/y", (c[0] as Pair<*, *>).first)
        assertEquals(42L, ((c[0] as Pair<*, *>).second as Map<*, *>)["m_PathID"])
        assertArrayEquals(byteArrayOf(1, 2, 3), m["image data"] as ByteArray)
        assertEquals(true, m["m_Done"])
    }

    @Test fun dxt1AndDxt5() {
        // DXT1 4x4: color0 white, color1 black, index 1 (black) for the first pixel only
        val d1 = byteArrayOf(0xFF.toByte(), 0xFF.toByte(), 0, 0, 1, 0, 0, 0)
        val p1 = TextureDecoder.decode(10, 4, 4, d1)!!
        // Unity rows are bottom-up: block pixel 0 (x0,y0) lands on the last output row
        assertEquals(0xFF000000.toInt(), p1[12]); assertEquals(0xFFFFFFFF.toInt(), p1[0])
        // DXT5: alpha 255/0, all alpha index 1 (=0) -> fully transparent white
        val bits = 0x249249249249L   // index 1 for all 16 pixels (3 bits each)
        val a = ByteArray(8); a[0] = 0xFF.toByte(); a[1] = 0
        for (k in 0 until 6) a[2 + k] = ((bits shr (8 * k)) and 0xFF).toByte()
        val p5 = TextureDecoder.decode(12, 4, 4, a + byteArrayOf(0xFF.toByte(), 0xFF.toByte(), 0, 0, 0, 0, 0, 0))!!
        assertEquals(0x00FFFFFF, p5[5])
    }

    @Test fun rgba32FlipsRows() {
        val d = byteArrayOf(255.toByte(), 0, 0, 255.toByte(), 0, 0, 255.toByte(), 255.toByte())  // 1x2: bottom red, top blue
        val p = TextureDecoder.decode(4, 1, 2, d)!!
        assertEquals(0xFF0000FF.toInt(), p[0]); assertEquals(0xFFFF0000.toInt(), p[1])
    }
}
