package dev.unidroid.hybrid

import java.nio.ByteBuffer
import java.nio.ByteOrder

/** Validates the complete USH1 envelope before TypeTree allocates from its counts. */
object SceneLayout {
    data class Entries(val format: Int, val preload: ByteArray, val bundle: ByteArray)
    fun parse(data: ByteArray): Entries {
        require(data.size in 12..(16 * 1024 * 1024) && data.copyOfRange(0, 4).contentEquals("USH1".toByteArray())) { "Invalid scene-layout pack" }
        fun int(at: Int): Int { require(at >= 0 && at.toLong() + 4 <= data.size); return ByteBuffer.wrap(data, at, 4).order(ByteOrder.LITTLE_ENDIAN).int }
        val format = int(4); require(format in 17..22 && int(8) == 2) { "Unsupported layout format or missing types" }
        var offset = 12; val entries = HashMap<Int, ByteArray>()
        repeat(2) {
            val id = int(offset); val size = int(offset + 4); offset += 8
            require(id in setOf(142, 150) && !entries.containsKey(id) && size >= 31 && offset.toLong() + size <= data.size) { "Invalid layout entry" }
            require(int(offset) == id) { "Layout class mismatch" }
            val nodes = int(offset + 23); val strings = int(offset + 27)
            require(nodes in 1..100000 && strings >= 0) { "Invalid layout tree counts" }
            var end = offset.toLong() + 31 + nodes.toLong() * (if (format >= 19) 32 else 24) + strings
            require(end <= offset.toLong() + size) { "Truncated layout tree" }
            if (format >= 21) { val dependencies = int(end.toInt()); require(dependencies >= 0); end += 4L + dependencies.toLong() * 4 }
            require(end == offset.toLong() + size) { "Invalid layout tree size" }
            entries[id] = data.copyOfRange(offset, offset + size); offset += size
        }
        require(offset == data.size) { "Trailing scene-layout data" }
        return Entries(format, entries.getValue(150), entries.getValue(142))
    }
}
