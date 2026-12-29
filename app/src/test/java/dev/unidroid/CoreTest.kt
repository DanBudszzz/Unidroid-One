package dev.unidroid

import dev.unidroid.core.BuildTarget
import dev.unidroid.core.BundleHeader
import dev.unidroid.core.SerializedFileHeader
import dev.unidroid.core.UnityVersion
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder

class CoreTest {

    @Test fun parsesVersions() {
        val v = UnityVersion.parse("2019.4.40f1")!!
        assertEquals(2019, v.major)
        assertEquals(40, v.patch)
        assertEquals("2019.4.40f1", v.toString())
        assertTrue(UnityVersion.parse("2020.3.1f1")!! > UnityVersion.parse("2020.3.0f1")!!)
        assertTrue(v.sameStream(UnityVersion.parse("2019.4.1f1")!!))
        assertNull(UnityVersion.parse("0.0.0"))
        assertEquals(6000, UnityVersion.parse("6000.0.23f1")!!.major)
    }

    private fun serialized(format: Int, version: String, platform: Int): ByteArray {
        val meta = version.toByteArray() + 0 + ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN).putInt(platform).array()
        val headerLen = if (format >= 22) 48 else 20
        val total = headerLen + meta.size + 32
        val b = ByteBuffer.allocate(total).order(ByteOrder.BIG_ENDIAN)
        if (format >= 22) {
            b.putInt(0).putInt(0).putInt(format).putInt(0)
            b.put(0).put(0).put(0).put(0)
            b.putInt(meta.size).putLong(total.toLong()).putLong((headerLen + meta.size).toLong()).putLong(0)
        } else {
            b.putInt(meta.size).putInt(total).putInt(format).putInt(headerLen + meta.size)
            b.put(0).put(0).put(0).put(0)
        }
        b.put(meta)
        return b.array()
    }

    @Test fun readsAndPatchesSerializedHeaders() {
        for (format in listOf(17, 21, 22)) {
            val bytes = serialized(format, "2021.3.5f1", BuildTarget.STANDALONE_WINDOWS64)
            val h = SerializedFileHeader.parse(bytes, bytes.size, bytes.size.toLong())!!
            assertEquals("2021.3.5f1", h.unityVersion)
            assertEquals(BuildTarget.STANDALONE_WINDOWS64, h.targetPlatform)
            h.patchPlatform(bytes, BuildTarget.ANDROID)
            assertEquals(BuildTarget.ANDROID, SerializedFileHeader.parse(bytes, bytes.size)!!.targetPlatform)
            // Wrong size => not a serialized file.
            assertNull(SerializedFileHeader.parse(bytes, bytes.size, bytes.size + 1L))
        }
        assertNull(SerializedFileHeader.parse(ByteArray(64), 64))
    }

    @Test fun readsBundleVersion() {
        val out = ByteArrayOutputStream()
        out.write("UnityFS".toByteArray()); out.write(0)
        out.write(byteArrayOf(0, 0, 0, 7))
        out.write("5.x.x".toByteArray()); out.write(0)
        out.write("2019.4.31f1".toByteArray()); out.write(0)
        val b = out.toByteArray()
        assertEquals("2019.4.31f1", BundleHeader.engineVersion(b, b.size))
    }
}
