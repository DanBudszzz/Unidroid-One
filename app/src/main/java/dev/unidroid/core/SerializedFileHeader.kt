package dev.unidroid.core

import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * Header of a Unity SerializedFile (globalgamemanagers, level0, *.assets ...).
 * Only formats 9+ (Unity 5 and newer) are handled; that covers every Unity
 * version that has an Android player we can host.
 */
class SerializedFileHeader(
    val format: Int,
    val bigEndianMetadata: Boolean,
    val unityVersion: String,
    val targetPlatform: Int,
    /** Byte offset of the target platform field inside the file. */
    val platformOffset: Int,
) {
    fun patchPlatform(buf: ByteArray, platform: Int) {
        ByteBuffer.wrap(buf, platformOffset, 4)
            .order(if (bigEndianMetadata) ByteOrder.BIG_ENDIAN else ByteOrder.LITTLE_ENDIAN)
            .putInt(platform)
    }

    companion object {
        /** Bytes needed to read any supported header. */
        const val PROBE_SIZE = 256

        /**
         * @param actualSize real file length if known (makes detection much stricter), or -1.
         */
        fun parse(buf: ByteArray, len: Int, actualSize: Long = -1): SerializedFileHeader? {
            if (len < 20) return null
            val bb = ByteBuffer.wrap(buf, 0, len).order(ByteOrder.BIG_ENDIAN)
            var metadataSize = bb.getInt(0).toLong() and 0xFFFFFFFFL
            var fileSize = bb.getInt(4).toLong() and 0xFFFFFFFFL
            val format = bb.getInt(8)
            var dataOffset = bb.getInt(12).toLong() and 0xFFFFFFFFL
            if (format < 9 || format > 64) return null
            val endian = buf[16].toInt()
            if (endian != 0 && endian != 1) return null
            var pos = 20
            if (format >= 22) {
                if (len < 48) return null
                metadataSize = bb.getInt(20).toLong() and 0xFFFFFFFFL
                fileSize = bb.getLong(24)
                dataOffset = bb.getLong(32)
                pos = 48
            }
            if (fileSize <= 0 || metadataSize <= 0 || metadataSize > fileSize || dataOffset > fileSize) return null
            if (actualSize >= 0 && actualSize != fileSize) return null

            val start = pos
            while (pos < len && buf[pos] != 0.toByte()) pos++
            if (pos >= len || pos - start > 40) return null
            val version = String(buf, start, pos - start, Charsets.US_ASCII)
            if (!version.matches(Regex("""\d+\.\d+\.\d+.*"""))) return null
            pos++
            if (pos + 4 > len) return null
            val platform = ByteBuffer.wrap(buf, pos, 4)
                .order(if (endian == 1) ByteOrder.BIG_ENDIAN else ByteOrder.LITTLE_ENDIAN)
                .int
            return SerializedFileHeader(format, endian == 1, version, platform, pos)
        }
    }
}

/** UnityFS / UnityWeb / UnityRaw bundle header (used by data.unity3d and AssetBundles). */
object BundleHeader {
    fun engineVersion(buf: ByteArray, len: Int): String? {
        var pos = 0
        fun cstr(): String? {
            val s = pos
            while (pos < len && buf[pos] != 0.toByte()) pos++
            if (pos >= len) return null
            return String(buf, s, pos++ - s, Charsets.US_ASCII)
        }
        val sig = cstr() ?: return null
        if (sig != "UnityFS" && sig != "UnityWeb" && sig != "UnityRaw") return null
        pos += 4 // format version
        cstr() ?: return null // "5.x.x"
        return cstr()
    }
}

/** Unity BuildTarget values we care about. */
object BuildTarget {
    const val STANDALONE_OSX = 2
    const val STANDALONE_WINDOWS = 5
    const val ANDROID = 13
    const val STANDALONE_LINUX = 17
    const val STANDALONE_WINDOWS64 = 19
    const val STANDALONE_LINUX64 = 24
    const val STANDALONE_LINUX_UNIVERSAL = 25

    fun name(v: Int) = when (v) {
        STANDALONE_OSX, 27 -> "macOS"
        STANDALONE_WINDOWS -> "Windows (32-bit)"
        STANDALONE_WINDOWS64 -> "Windows (64-bit)"
        STANDALONE_LINUX, STANDALONE_LINUX64, STANDALONE_LINUX_UNIVERSAL -> "Linux"
        ANDROID -> "Android"
        -1 -> "Unknown"
        else -> "Platform #$v"
    }

    fun isLinux(v: Int) = v == STANDALONE_LINUX || v == STANDALONE_LINUX64 || v == STANDALONE_LINUX_UNIVERSAL
    fun isMac(v: Int) = v == STANDALONE_OSX || v == 27
}
