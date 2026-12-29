package dev.unidroid.assets

import org.tukaani.xz.LZMAInputStream
import java.io.ByteArrayInputStream
import java.io.InputStream

/**
 * Reader for UnityFS bundles (data.unity3d, AssetBundles, Addressables).
 * Decompresses only as many blocks as needed to read each inner file's head.
 */
class UnityBundle private constructor(
    val engineVersion: String,
    val nodes: List<Node>,
    private val blocks: List<Block>,
    private val dataStart: Long,
    private val opener: () -> InputStream,
    /** Written by Unidroid itself, not by Unity, which always packs the list of blocks and marks unpacked blocks. */
    val ours: Boolean,
) {
    class Node(val offset: Long, val size: Long, val flags: Int, val path: String)
    /** [gap]: unused bytes in the file before this block. */
    private class Block(val uSize: Long, val cSize: Long, val flags: Int, val gap: Long = 0)

    /** Up to [max] bytes from the start of an inner file. */
    fun head(node: Node, max: Int): ByteArray = read(node, 0, minOf(node.size, max.toLong()).toInt())

    /** The whole inner file. */
    fun readAll(node: Node): ByteArray {
        require(node.size < Int.MAX_VALUE) { "file too large" }
        return read(node, 0, node.size.toInt())
    }

    /** Streams only the requested range. Uncompressed blocks may be larger than 2 GiB. */
    fun copy(node: Node, from: Long, len: Long, out: java.io.OutputStream) {
        require(from >= 0 && len >= 0 && from <= node.size && len <= node.size - from) { "bundle node range out of bounds" }
        val start = Math.addExact(node.offset, from)
        val end = Math.addExact(start, len)
        var copied = 0L
        opener().use { input ->
            skipFully(input, dataStart)
            var position = 0L
            for (block in blocks) {
                if (position >= end) break
                val blockEnd = Math.addExact(position, block.uSize)
                skipFully(input, block.gap)
                if (blockEnd <= start) skipFully(input, block.cSize)
                else {
                    val first = maxOf(start, position) - position
                    val last = minOf(end, blockEnd) - position
                    if (block.flags and 0x3F == 0) {
                        require(block.cSize == block.uSize) { "invalid uncompressed block sizes" }
                        skipFully(input, first)
                        val buffer = ByteArray(64 shl 10)
                        var left = last - first
                        while (left > 0) {
                            val count = input.read(buffer, 0, minOf(left, buffer.size.toLong()).toInt())
                            check(count > 0) { "unexpected end of bundle data" }
                            out.write(buffer, 0, count); left -= count
                        }
                        if (blockEnd < end) skipFully(input, block.cSize - last)
                    } else {
                        require(block.cSize <= Int.MAX_VALUE && block.uSize <= Int.MAX_VALUE) { "compressed bundle block exceeds supported size" }
                        val plain = decompress(readFully(input, block.cSize.toInt()), block.uSize.toInt(), block.flags and 0x3F)
                        out.write(plain, first.toInt(), (last - first).toInt())
                    }
                    copied += last - first
                }
                position = blockEnd
            }
        }
        check(copied == len) { "bundle block table does not cover requested data" }
    }

    fun read(node: Node, from: Long, len: Int): ByteArray {
        require(len >= 0)
        val out = java.io.ByteArrayOutputStream(len)
        copy(node, from, len.toLong(), out)
        return out.toByteArray()
    }

    /** Where in the bundle's own file this inner file starts, if it lies there in one piece and unpacked; else null. */
    fun place(node: Node): Long? {
        if (node.size == 0L) return null
        val end = Math.addExact(node.offset, node.size); var position = 0L; var file = dataStart; var found: Long? = null
        for (b in blocks) {
            if (position >= end) break
            file += b.gap; val blockEnd = position + b.uSize
            if (blockEnd > node.offset) {
                if (b.flags and 0x3F != 0 || b.cSize != b.uSize) return null
                if (found == null) found = file + (node.offset - position) else if (b.gap != 0L) return null
            }
            position = blockEnd; file += b.cSize
        }
        return found.takeIf { position >= end }
    }

    /** An inner file as a stream; only the blocks that are read are decompressed. */
    fun stream(node: Node): InputStream = object : InputStream() {
        private val input = opener().also { skipFully(it, dataStart) }
        private var pos = node.offset
        private val end = Math.addExact(node.offset, node.size)
        private var index = -1               // block [blockStart, blockEnd) is the current one
        private var blockStart = 0L; private var blockEnd = 0L
        private var plain: ByteArray? = null // its contents, or null while it is read straight through
        private var rawRead = 0L

        private fun seek() {
            while (pos >= blockEnd) {
                if (index >= 0) skipFully(input, blocks[index].cSize - rawRead)
                index++; check(index < blocks.size) { "bundle block table does not cover ${node.path}" }
                skipFully(input, blocks[index].gap)
                blockStart = blockEnd; blockEnd = Math.addExact(blockStart, blocks[index].uSize); plain = null; rawRead = 0
            }
            val b = blocks[index]
            if (b.flags and 0x3F == 0) { val at = pos - blockStart; if (rawRead < at) { skipFully(input, at - rawRead); rawRead = at } }
            else if (plain == null) {
                require(b.cSize <= Int.MAX_VALUE && b.uSize <= Int.MAX_VALUE) { "compressed bundle block exceeds supported size" }
                plain = large?.takeIf { it.first == index }?.second ?: decompress(readFully(input, b.cSize.toInt()).also { rawRead = b.cSize }, b.uSize.toInt(), b.flags and 0x3F)
                    .also { if (b.uSize > (1 shl 20)) large = index to it }
            }
        }
        override fun read(): Int { val one = ByteArray(1); return if (read(one, 0, 1) < 0) -1 else one[0].toInt() and 0xFF }
        override fun read(b: ByteArray, off: Int, len: Int): Int {
            if (len == 0) return 0
            if (pos >= end) return -1
            seek()
            val n = minOf(len.toLong(), end - pos, blockEnd - pos).toInt()
            val p = plain
            val got = if (p != null) { System.arraycopy(p, (pos - blockStart).toInt(), b, off, n); n } else input.read(b, off, n).also { if (it > 0) rawRead += it }
            check(got > 0) { "unexpected end of bundle data" }
            pos += got
            return got
        }
        override fun skip(n: Long): Long { val k = n.coerceIn(0, end - pos); pos += k; return k }
        override fun available() = minOf(end - pos, Int.MAX_VALUE.toLong()).toInt()
        override fun close() = input.close()
    }
    /** Whole-file compression makes one huge block: keep the last one instead of unpacking it for every inner file. */
    @Volatile private var large: Pair<Int, ByteArray>? = null

    companion object {
        private const val PLACED = 9

        fun isBundle(head: ByteArray) = head.size > 8 && String(head, 0, 7, Charsets.US_ASCII) == "UnityFS"

        fun open(opener: () -> InputStream, fileSize: Long): UnityBundle {
            val headBytes = opener().use { readUpTo(it, 4096) }
            val b = Bin(headBytes, 0, true)
            require(b.cstr() == "UnityFS") { "not a UnityFS bundle" }
            val format = b.i32()
            b.cstr()                                   // "5.x.x"
            val engine = b.cstr()
            b.i64()                                    // total size
            val cInfo = b.u32().toInt()
            val uInfo = b.u32().toInt()
            val flags = b.u32().toInt()
            if (format >= 7) b.align(16)
            val infoAtEnd = flags and 0x80 != 0
            val infoRaw: ByteArray
            var dataStart: Long
            if (infoAtEnd) {
                infoRaw = opener().use { s -> skipFully(s, fileSize - cInfo); readFully(s, cInfo) }
                dataStart = b.pos.toLong()
            } else {
                infoRaw = opener().use { s -> skipFully(s, b.pos.toLong()); readFully(s, cInfo) }
                dataStart = b.pos.toLong() + cInfo
            }
            if (flags and 0x200 != 0) dataStart = (dataStart + 15) / 16 * 16
            val info = Bin(decompress(infoRaw, uInfo, flags and 0x3F), 0, true)
            info.skip(16)                              // data hash
            var end = 0L
            val blocks = List(info.i32()) {
                val u = info.u32(); val c = info.u32(); val how = info.u16()
                val at = if (format >= PLACED) info.i64() else end   // Unity 6000.7 says where each block is and leaves room between them
                require(at >= end) { "bundle blocks aren't in order" }
                Block(u, c, how, at - end).also { end = Math.addExact(at, c) }
            }
            val nodes = List(info.i32()) { Node(info.i64(), info.i64(), info.i32(), info.cstr()) }
            return UnityBundle(engine, nodes, blocks, dataStart, opener, flags and 0x3F == 0 && blocks.all { it.flags == 0 })
        }

        fun decompress(raw: ByteArray, uSize: Int, kind: Int): ByteArray = when (kind) {
            0 -> raw
            1 -> {   // LZMA: 5 property bytes, then raw stream
                val props = raw[0].toInt() and 0xFF
                var dict = 0
                for (i in 0 until 4) dict = dict or ((raw[1 + i].toInt() and 0xFF) shl (8 * i))
                LZMAInputStream(ByteArrayInputStream(raw, 5, raw.size - 5), uSize.toLong(), props.toByte(), dict).use { readFully(it, uSize) }
            }
            2, 3 -> Lz4.decompress(raw, 0, raw.size, uSize)
            else -> throw IllegalStateException("unsupported bundle compression $kind")
        }

        fun readFully(s: InputStream, n: Int): ByteArray {
            val b = ByteArray(n)
            var o = 0
            while (o < n) { val r = s.read(b, o, n - o); if (r < 0) break; o += r }
            if (o != n) throw IllegalStateException("unexpected end of data")
            return b
        }

        fun readUpTo(s: InputStream, n: Int): ByteArray {
            val b = ByteArray(n)
            var o = 0
            while (o < n) { val r = s.read(b, o, n - o); if (r < 0) break; o += r }
            return b.copyOf(o)
        }

        fun skipFully(s: InputStream, n: Long) {
            var left = n
            while (left > 0) {
                val k = s.skip(left)
                if (k <= 0) { if (s.read() < 0) throw IllegalStateException("unexpected end of data"); left-- } else left -= k
            }
        }
    }
}
