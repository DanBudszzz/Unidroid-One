package dev.unidroid

import dev.unidroid.assets.NativeReadiness
import dev.unidroid.assets.Lz4
import dev.unidroid.assets.SerializedFile
import org.junit.Assert.assertEquals
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder

class AssetsTest {

    private fun hex(s: String) = ByteArray(s.length / 2) { s.substring(2 * it, 2 * it + 2).toInt(16).toByte() }

    @Test fun lz4Block() {
        // produced by python lz4.block.compress(store_size=False)
        val c = hex("3b6162630300c32068656c6c6f20776f726c640c0050776f726c64")
        val d = Lz4.decompress(c, 0, c.size, 42)
        assertEquals("abcabcabcabcabcabc hello world hello world", String(d))
    }

    private fun le(n: Int) = ByteBuffer.allocate(n).order(ByteOrder.LITTLE_ENDIAN)

    private fun ustr(s: String): ByteArray {
        val b = s.toByteArray()
        val pad = (4 - b.size % 4) % 4
        return le(4).putInt(b.size).array() + b + ByteArray(pad)
    }

    @Test fun parsesObjectTableAndMonoScript() {
        // MonoScript payload
        val script = ustr("NovelPlayer") + le(4).putInt(0).array() + ByteArray(16) +
            ustr("NovelPlayer") + ustr("UnidroidTest") + ustr("Assembly-CSharp.dll")

        // metadata (format 22, little endian, no type trees)
        val meta = ByteArrayOutputStream()
        meta.write("2021.3.45f1".toByteArray()); meta.write(0)
        meta.write(le(4).putInt(19).array())         // platform
        meta.write(0)                                 // no type trees
        meta.write(le(4).putInt(2).array())          // 2 types
        for (cid in intArrayOf(115, 28)) {
            meta.write(le(4).putInt(cid).array()); meta.write(0); meta.write(le(2).putShort(-1).array())
            meta.write(ByteArray(16))                // old type hash
        }
        meta.write(le(4).putInt(2).array())          // 2 objects
        fun obj(pid: Long, start: Long, size: Int, type: Int) {
            while ((48 + meta.size()) % 4 != 0) meta.write(0)
            meta.write(le(8).putLong(pid).array()); meta.write(le(8).putLong(start).array())
            meta.write(le(4).putInt(size).array()); meta.write(le(4).putInt(type).array())
        }
        obj(1, 0, script.size, 0)
        obj(2, 64, 10, 1)
        val m = meta.toByteArray()
        val dataOffset = 48L + m.size
        val total = dataOffset + 128
        val header = ByteBuffer.allocate(48).order(ByteOrder.BIG_ENDIAN)
            .putInt(0).putInt(0).putInt(22).putInt(0).put(0).put(0).put(0).put(0)
            .putInt(m.size).putLong(total).putLong(dataOffset).putLong(0).array()
        val file = header + m

        assertEquals(file.size, SerializedFile.metadataLength(file))
        val sf = SerializedFile.parse(file)
        assertEquals("2021.3.45f1", sf.unityVersion)
        assertEquals(2, sf.objects.size)
        assertEquals(115, sf.objects[0].classId)
        assertEquals(28, sf.objects[1].classId)
        assertEquals(dataOffset + 64, sf.objects[1].offset)
        val ms = NativeReadiness.parseMonoScript(script, false)!!
        assertEquals(Triple("NovelPlayer", "UnidroidTest", "Assembly-CSharp.dll"), ms)
    }
}

class UnwrapTest {
    @Test fun detectsXorWrappedBundle() {
        val key = 0x5A
        val plain = "UnityFS\u0000\u0000\u0000\u0000\u0008".toByteArray(Charsets.ISO_8859_1)
        val wrapped = ByteArray(plain.size) { (plain[it].toInt() xor key).toByte() }
        org.junit.Assert.assertEquals(key, dev.unidroid.assets.Unwrap.xorKey(wrapped))
        org.junit.Assert.assertNull(dev.unidroid.assets.Unwrap.xorKey(plain))
        val back = dev.unidroid.assets.Unwrap.XorStream(java.io.ByteArrayInputStream(wrapped), key).readBytes()
        org.junit.Assert.assertArrayEquals(plain, back)
    }
}
