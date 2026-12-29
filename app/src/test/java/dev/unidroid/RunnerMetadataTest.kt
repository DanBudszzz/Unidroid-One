package dev.unidroid

import dev.unidroid.assets.BinOut
import dev.unidroid.hybrid.RunnerMetadata
import org.junit.Assert.*
import org.junit.Test

class RunnerMetadataTest {
    private fun header(format: Int, version: String): ByteArray {
        val h = BinOut(0, true)
        h.i32(100); h.i32(1024); h.i32(format); h.i32(512); h.i32(0)
        if (format >= 22) { h.i32(100); h.i64(1024); h.i64(512); h.i64(0) }
        h.cstr(version)
        return h.toByteArray()
    }
    @Test fun detectsExtendedHeaderVersion() {
        assertEquals("2021.3.29f1", RunnerMetadata.versionFromHeader(header(22, "2021.3.29f1")))
    }
    @Test fun preservesOlderHeaderSupport() {
        assertEquals("2019.4.40f1", RunnerMetadata.versionFromHeader(header(21, "2019.4.40f1")))
    }
    @Test fun refusesTruncatedAndInvalidMetadata() {
        assertNull(RunnerMetadata.versionFromHeader(header(22, "2021.3.29f1").copyOf(28)))
        assertNull(RunnerMetadata.versionFromHeader(header(21, "not-a-version")))
    }
    @Test fun readsUnityFsVersion() {
        val h = BinOut(0, true); h.cstr("UnityFS"); h.i32(7); h.cstr("5.x.x"); h.cstr("2021.3.29f1")
        assertEquals("2021.3.29f1", RunnerMetadata.versionFromHeader(h.toByteArray()))
    }
}
