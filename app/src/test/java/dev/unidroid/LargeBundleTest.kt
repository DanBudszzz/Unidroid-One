package dev.unidroid

import dev.unidroid.assets.BinOut
import dev.unidroid.assets.Lz4
import dev.unidroid.assets.UnityBundle
import org.junit.Assert.*
import org.junit.Test
import java.io.InputStream

class LargeBundleTest {
    @Test fun readsAndStreamsUncompressedBlockBeyondTwoGiBWithoutAllocatingIt() {
        val size = 2_250_981_056L
        val info = BinOut(0, true)
        info.bytes(ByteArray(16)); info.i32(1); info.i32(size.toInt()); info.i32(size.toInt()); info.i16(64)
        info.i32(1); info.i64(0); info.i64(size); info.i32(4); info.cstr("CAB-test")
        val ib = info.toByteArray()
        val h = BinOut(0, true); h.cstr("UnityFS"); h.i32(8); h.cstr("5.x.x"); h.cstr("2021.3.29f1")
        h.i64(0); h.i32(ib.size); h.i32(ib.size); h.i32(0x240); h.align(16); h.bytes(ib); h.align(16)
        val prefix = h.toByteArray()
        var readBytes = 0L
        val opener = {
            object : InputStream() {
                var position = 0L
                override fun skip(n: Long): Long {
                    val skipped = minOf(n, prefix.size + size - position); position += skipped; return skipped
                }
                override fun read(): Int {
                    if (position >= prefix.size + size) return -1
                    val value = if (position < prefix.size) prefix[position.toInt()].toInt() and 255 else ((position - prefix.size) % 251).toInt()
                    position++; readBytes++; return value
                }
                override fun read(bytes: ByteArray, off: Int, len: Int): Int {
                    if (position >= prefix.size + size) return -1
                    val count = minOf(len.toLong(), prefix.size + size - position).toInt()
                    repeat(count) { bytes[off + it] = read().toByte() }; return count
                }
            }
        }
        val bundle = UnityBundle.open(opener, prefix.size + size)
        assertEquals(size, bundle.nodes.single().size)
        val offset = Int.MAX_VALUE.toLong() + 123
        val bytes = bundle.read(bundle.nodes.single(), offset, 70)
        assertArrayEquals(ByteArray(70) { ((offset + it) % 251).toByte() }, bytes)
        val out = java.io.ByteArrayOutputStream()
        bundle.copy(bundle.nodes.single(), size - 9, 9, out)
        assertArrayEquals(ByteArray(9) { ((size - 9 + it) % 251).toByte() }, out.toByteArray())
        assertTrue("Reader unexpectedly streamed the whole movie block", readBytes < 10000)
    }

    /** Unity 6000.7 (format 9) says where each block is and starts every block at a round place. */
    @Test fun readsBlocksWithRoomBetweenThem() {
        val plain = ByteArray(5000) { (it / 7 % 50).toByte() }; val parts = listOf(0 until 2000, 2000 until 3001, 3001 until 5000).map { plain.sliceArray(it) }
        val stored = listOf(Lz4.compress(parts[0]) to 2, parts[1] to 0, Lz4.compress(parts[2]) to 2)
        val data = BinOut(0, true); val places = stored.map { (b, _) -> data.align(16); data.pos.toLong().also { data.bytes(b) } }
        assertTrue("the test has gaps", places[2] > places[1] + 1001)
        val info = BinOut(0, true); info.bytes(ByteArray(16)); info.i32(3)
        for (k in 0..2) { info.i32(parts[k].size); info.i32(stored[k].first.size); info.i16(stored[k].second); info.i64(places[k]) }
        info.i32(2); info.i64(0); info.i64(1500); info.i32(4); info.cstr("a"); info.i64(1500); info.i64(3500); info.i32(0); info.cstr("b")
        val ib = info.toByteArray()
        val h = BinOut(0, true); h.cstr("UnityFS"); h.i32(9); h.cstr("5.x.x"); h.cstr("6000.7.0f1"); h.i64(0); h.i32(ib.size); h.i32(ib.size); h.i32(0x240); h.align(16); h.bytes(ib); h.align(16)
        val file = h.toByteArray() + data.toByteArray()
        val bundle = UnityBundle.open({ file.inputStream() }, file.size.toLong()); val (a, b) = bundle.nodes
        assertArrayEquals(plain.copyOfRange(0, 1500), bundle.readAll(a)); assertArrayEquals(plain.copyOfRange(1500, 5000), bundle.readAll(b))
        for (from in listOf(0, 499, 500, 1500, 1501, 3400)) assertArrayEquals("from $from", plain.copyOfRange(1500 + from, 1600 + from), bundle.read(b, from.toLong(), 100))
        assertArrayEquals(plain.copyOfRange(1500, 5000), bundle.stream(b).use { it.readBytes() })
        assertArrayEquals(plain.copyOfRange(4800, 5000), bundle.stream(b).use { UnityBundle.skipFully(it, 3300); it.readBytes() })
    }
}
