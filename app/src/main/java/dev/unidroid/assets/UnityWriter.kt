package dev.unidroid.assets

import java.io.ByteArrayOutputStream
import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder

/** Little-endian output that knows its absolute position (Unity aligns to the file start). */
class BinOut(private val base: Int = 0, var bigEndian: Boolean = false) {
    private val out = ByteArrayOutputStream()
    val pos get() = base + out.size()
    private fun put(n: Int, f: (ByteBuffer) -> Unit) {
        val b = ByteBuffer.allocate(n).order(if (bigEndian) ByteOrder.BIG_ENDIAN else ByteOrder.LITTLE_ENDIAN); f(b); out.write(b.array())
    }
    fun u8(v: Int) = out.write(v and 0xFF)
    fun i16(v: Int) = put(2) { it.putShort(v.toShort()) }
    fun i32(v: Int) = put(4) { it.putInt(v) }
    fun i64(v: Long) = put(8) { it.putLong(v) }
    fun f32(v: Float) = put(4) { it.putFloat(v) }
    fun f64(v: Double) = put(8) { it.putDouble(v) }
    fun bytes(b: ByteArray) = out.write(b)
    fun cstr(s: String) { out.write(s.toByteArray(Charsets.UTF_8)); out.write(0) }
    fun str0(s: String) { val b = s.toByteArray(Charsets.UTF_8); i32(b.size); out.write(b) }
    fun align(n: Int = 4) { while (pos % n != 0) out.write(0) }
    fun toByteArray(): ByteArray = out.toByteArray()
}

/**
 * Full metadata of a Unity SerializedFile (formats 17–22, including Unity 2021 and Unity 6), kept as raw
 * sections so it can be re-emitted with different external references / platform while the
 * object data is copied untouched.
 */
class SerializedLayout private constructor(
    val format: Int,
    val version: String,
    val platform: Int,
    val enableTypeTree: Boolean,
    /** raw bytes of each type entry, as stored */
    val typeEntries: List<ByteArray>,
    val classIds: List<Int>,
    val objects: List<Obj>,
    val externals: List<External>,
    private val meta: ByteArray,            // metadata bytes (after the format-specific header)
    private val externalsStart: Int,         // offsets inside meta
    private val externalsEnd: Int,
    private val platformAt: Int,
    val dataOffset: Long,
    val fileSize: Long,
    private val typeOffsets: List<Int> = emptyList(),   // offset of each type entry inside meta
    /** script-type index of each type entry (-1: none) */
    val typeScriptIndex: List<Int> = emptyList(),
    /** the file's script-type table: (file index, path id) of each MonoScript; file index 0 = this file */
    val scriptTypes: List<Pair<Int, Long>> = emptyList(),
    private val objectEntryOffsets: List<Int> = emptyList(),   // offset (in meta) of each object's byteStart field
) {
    class Obj(val pathId: Long, val start: Long, val size: Long, val typeIndex: Int)
    class External(val tempEmpty: String, val guid: ByteArray, val type: Int, val path: String)

    private val headerSize get() = headerSize(format)

    fun classOf(o: Obj) = classIds.getOrElse(o.typeIndex) { -1 }

    /** New header + metadata with replaced externals/platform; object data follows at the returned data offset. */
    /** Script id (hex of the 16-byte hash in a MonoBehaviour type entry) of each type, null for engine classes. */
    fun scriptIds(): List<String?> = typeOffsets.mapIndexed { i, o ->
        if (classIds[i] == 114) meta.copyOfRange(o + 7, o + 23).joinToString("") { "%02x".format(it) } else null
    }

    /**
     * [scriptIdentity]: for a MonoBehaviour type entry (by index), the (script id, type hash) the runner
     * expects, or null to keep it. Unity rejects type-tree-less files whose script ids/hashes differ from
     * the player's, even when the layouts are the same (the runner is built from the game's own DLLs, so
     * they are); both are swapped in place.
     */
    fun rewrite(newExternals: List<External>, newPlatform: Int = platform, newVersion: String = version,
                scriptIdentity: (Int) -> Pair<ByteArray, ByteArray>? = { null },
                newObjects: List<Pair<Long, Long>>? = null, newDataLen: Long = fileSize - dataOffset): Pair<ByteArray, Long> {
        val m = meta.copyOf()
        // moved/resized objects: (byteStart, byteSize) per object, same order as [objects]
        if (newObjects != null) newObjects.forEachIndexed { i, (st, sz) ->
            require(st >= 0 && sz in 0..0xFFFFFFFFL) { "invalid object range" }
            val bb = ByteBuffer.wrap(m, objectEntryOffsets[i], if (format >= 22) 12 else 8).order(ByteOrder.LITTLE_ENDIAN)
            if (format >= 22) bb.putLong(st) else { require(st <= 0xFFFFFFFFL); bb.putInt(st.toInt()) }
            bb.putInt(sz.toInt())
        }
        for (i in typeOffsets.indices) {
            if (classIds[i] != 114) continue
            val (sid, hash) = scriptIdentity(i) ?: continue
            System.arraycopy(sid, 0, m, typeOffsets[i] + 7, 16)
            System.arraycopy(hash, 0, m, typeOffsets[i] + 23, 16)
        }
        // Files without type trees only load in the exact Unity version written in them; the runner's
        // version string has the same length, so it can be replaced in place (no alignment changes).
        if (newVersion != version) {
            val nv = newVersion.toByteArray(Charsets.US_ASCII)
            require(nv.size == version.length) { "can't change version $version -> $newVersion (different length)" }
            System.arraycopy(nv, 0, m, 0, nv.size)
        }
        ByteBuffer.wrap(m, platformAt, 4).order(ByteOrder.LITTLE_ENDIAN).putInt(newPlatform)
        val ext = BinOut(headerSize + externalsStart)
        ext.i32(newExternals.size)
        for (e in newExternals) { ext.cstr(e.tempEmpty); ext.bytes(e.guid); ext.i32(e.type); ext.cstr(e.path) }
        val newMeta = m.copyOfRange(0, externalsStart) + ext.toByteArray() + m.copyOfRange(externalsEnd, m.size)
        val dataStart = ((headerSize.toLong() + newMeta.size + 15) / 16) * 16
        val dataLen = newDataLen
        val out = header(format, newMeta.size, dataStart, dataLen) + newMeta
        return out + ByteArray((dataStart - out.size).toInt()) to dataStart
    }

    /**
     * Like [rewrite], but writes the file WITH type trees ([trees] gives one per type entry). A player that
     * wasn't built with the game's scripts (a version runner) only loads script data it can read through
     * type trees, and with them Unity also accepts data from an older Unity version. Only for files that
     * have none (PC builds strip them); object data is unchanged, only the metadata grows.
     */
    fun rewriteWithTrees(trees: (Int) -> List<TreeNode>, newExternals: List<External>, newPlatform: Int = platform,
                         newObjects: List<Pair<Long, Long>>? = null, newDataLen: Long = fileSize - dataOffset,
                         references: List<Referenced> = emptyList()): Pair<ByteArray, Long> {
        require(!enableTypeTree) { "file already has type trees" }
        val m = BinOut(headerSize(format))
        m.cstr(version); m.i32(newPlatform); m.u8(1)
        m.i32(typeEntries.size)
        for (i in typeEntries.indices) { m.bytes(typeEntries[i]); m.bytes(TreeBlob.encode(trees(i), format, references.indices.filter { i in references[it].users })) }
        m.i32(objects.size)
        objects.forEachIndexed { i, o ->
            val (st, sz) = newObjects?.get(i) ?: (o.start to o.size)
            m.align(4); m.i64(o.pathId); objectStart(m, format, st); m.i32(sz.toInt()); m.i32(o.typeIndex)
        }
        m.i32(scriptTypes.size)
        for ((fi, pid) in scriptTypes) { m.i32(fi); m.align(4); m.i64(pid) }
        m.i32(newExternals.size)
        for (e in newExternals) { m.cstr(e.tempEmpty); m.bytes(e.guid); m.i32(e.type); m.cstr(e.path) }
        // The table of [SerializeReference] classes. The game's own can't be copied: without type trees it says neither
        // names nor layouts, and an entry kept as it is would make the whole file unreadable.
        if (format >= 20) {
            m.i32(references.size)
            for (r in references) {
                m.i32(-1); m.u8(0); m.i16(-1)                  // no class number, not stripped, no script
                val id = java.security.MessageDigest.getInstance("MD5").digest("${r.assembly} ${r.namespace} ${r.cls}".toByteArray())
                m.bytes(id); m.bytes(id)                        // script id and layout hash: with no class number the engine reads both
                m.bytes(TreeBlob.tree(r.fields, format)); m.cstr(r.cls); m.cstr(r.namespace); m.cstr(r.assembly)
            }
        }
        m.cstr("")                                            // user information
        val newMeta = m.toByteArray()
        val dataStart = ((headerSize.toLong() + newMeta.size + 15) / 16) * 16
        val out = header(format, newMeta.size, dataStart, newDataLen) + newMeta
        return out + ByteArray((dataStart - out.size).toInt()) to dataStart
    }

    /** A type entry of a file with type trees: what comes before the tree, the tree, and the entries of the [SerializeReference] table it needs. */
    class Entry(val head: ByteArray, val nodes: List<TreeNode>, val uses: List<Int>)
    fun entry(i: Int): Entry {
        check(enableTypeTree) { "file has no type trees" }
        val b = Bin(typeEntries[i], if (classIds[i] == 114) 39 else 23, false)
        val head = typeEntries[i].copyOfRange(0, b.pos); val nodes = TreeBlob.read(b, format)
        return Entry(head, nodes, if (format >= 21) List(b.i32()) { b.i32() } else emptyList())
    }

    /** What follows the external files: the table of [SerializeReference] classes, their DLLs called what [names] says, and the user information. */
    fun tail(names: Map<String, String> = emptyMap()): ByteArray {
        val end = meta.copyOfRange(externalsEnd, meta.size)
        if (format < 20 || !enableTypeTree || names.isEmpty()) return end
        val b = Bin(end, 0, false); val o = BinOut(); val n = b.i32(); o.i32(n)
        repeat(n) {
            val from = b.pos; val cid = b.i32(); b.u8(); val script = b.i16()
            b.skip(if (cid == 114 || cid == -1 || script >= 0) 32 else 16)
            TreeBlob.read(b, format); b.cstr(); b.cstr(); o.bytes(end.copyOfRange(from, b.pos))
            val asm = b.cstr(); o.cstr(names[asm] ?: asm)
        }
        o.bytes(end.copyOfRange(b.pos, end.size))
        return o.toByteArray()
    }

    /** The same file with other type entries and a new [tail]; it has type trees before and after. */
    fun rebuilt(entries: List<ByteArray>, tail: ByteArray, newPlatform: Int, newObjects: List<Pair<Long, Long>>? = null, newDataLen: Long = fileSize - dataOffset,
                newExternals: List<External> = externals): ByteArray {
        require(enableTypeTree && entries.size == typeEntries.size) { "file has no type trees" }
        val m = BinOut(headerSize(format))
        m.cstr(version); m.i32(newPlatform); m.u8(1); m.i32(entries.size); entries.forEach(m::bytes)
        m.i32(objects.size)
        objects.forEachIndexed { i, o ->
            val (st, sz) = newObjects?.get(i) ?: (o.start to o.size)
            m.align(4); m.i64(o.pathId); objectStart(m, format, st); m.i32(sz.toInt()); m.i32(o.typeIndex)
        }
        m.i32(scriptTypes.size)
        for ((fi, pid) in scriptTypes) { m.i32(fi); m.align(4); m.i64(pid) }
        m.i32(newExternals.size)
        for (e in newExternals) { m.cstr(e.tempEmpty); m.bytes(e.guid); m.i32(e.type); m.cstr(e.path) }
        m.bytes(tail)
        val newMeta = m.toByteArray()
        val dataStart = ((headerSize.toLong() + newMeta.size + 15) / 16) * 16
        val out = header(format, newMeta.size, dataStart, newDataLen) + newMeta
        return out + ByteArray((dataStart - out.size).toInt())
    }

    /** A class some object keeps through [SerializeReference]; [users] are the type entries (by index) of those objects. */
    class Referenced(val cls: String, val namespace: String, val assembly: String, val fields: List<TreeNode>, val users: MutableSet<Int> = sortedSetOf())

    companion object {
        /** The highest number seen so far (Unity 6000.7). A change that matters would show as a header that doesn't add up. */
        const val NEWEST = 40

        private fun headerSize(format: Int): Int {
            require(format in 17..22) { "serialized format $format not supported" }
            return if (format >= 22) 48 else 20
        }

        private fun objectStart(out: BinOut, format: Int, start: Long) {
            require(start >= 0 && (format >= 22 || start <= 0xFFFFFFFFL)) { "object offset exceeds serialized format capacity" }
            if (format >= 22) out.i64(start) else out.i32(start.toInt())
        }

        private fun header(format: Int, metaSize: Int, dataStart: Long, dataLen: Long): ByteArray {
            headerSize(format)
            require(metaSize >= 0 && dataStart >= 0 && dataLen >= 0 && dataLen <= Long.MAX_VALUE - dataStart)
            val total = dataStart + dataLen
            require(format >= 22 || total <= 0xFFFFFFFFL) { "file exceeds serialized format capacity" }
            val h = BinOut(0, bigEndian = true)
            h.i32(if (format >= 22) 0 else metaSize); h.i32(if (format >= 22) 0 else total.toInt())
            h.i32(format); h.i32(if (format >= 22) 0 else dataStart.toInt()); h.i32(0)
            if (format >= 22) { h.i32(metaSize); h.i64(total); h.i64(dataStart); h.i64(0) }
            return h.toByteArray()
        }

        /** [head] must contain at least the header and metadata. */
        fun parse(head: ByteArray, fileSize: Long): SerializedLayout {
            val h = Bin(head, 0, true)
            require(head.size >= 20) { "truncated serialized header" }
            var metaSize = h.u32(); h.u32(); val written = h.i32(); var dataOffset = h.u32()
            // Unity 6.5 and 6.7 count on to 23 and 26: the same header, some bytes more at its very end, which are left out here
            require(written <= NEWEST) { "serialized format $written not supported" }
            val format = minOf(written, 22)
            val endian = head[16].toInt()
            val headerSize = headerSize(format)
            require(head.size >= headerSize) { "truncated serialized header" }
            if (format >= 22) { h.pos = 20; metaSize = h.u32(); h.i64(); dataOffset = h.i64(); h.i64() }
            require(metaSize <= head.size.toLong() - headerSize && dataOffset >= headerSize + metaSize && dataOffset <= fileSize) { "invalid serialized metadata range" }
            require(endian == 0) { "big-endian data not supported" }
            val b = Bin(head, headerSize, false)
            val version = b.cstr()
            val platformAt = b.pos - headerSize
            val platform = b.i32()
            val tree = b.bool()
            val types = ArrayList<ByteArray>(); val classIds = ArrayList<Int>(); val typeOffsets = ArrayList<Int>()
            val typeScript = ArrayList<Int>()
            repeat(b.i32()) {
                val s = b.pos
                typeOffsets += s - headerSize
                val cid = b.i32(); b.u8(); typeScript += b.i16()
                if (cid == 114) b.skip(16)
                b.skip(16)
                if (tree) {
                    val nodes = b.i32(); val strs = b.i32()
                    b.skip(nodes * (if (format >= 19) 32 else 24) + strs)
                    if (format >= 21) b.skip(4 * b.i32())
                }
                types += head.copyOfRange(s, b.pos); classIds += cid
            }
            val objs = ArrayList<Obj>(); val objOffsets = ArrayList<Int>()
            repeat(b.i32()) {
                b.align(4)
                val pid = b.i64(); objOffsets += b.pos - headerSize
                objs += Obj(pid, if (format >= 22) b.i64() else b.u32(), b.u32(), b.i32())
            }
            val scripts = ArrayList<Pair<Int, Long>>()
            repeat(b.i32()) { val fi = b.i32(); b.align(4); scripts += fi to b.i64() }   // script types
            val extStart = b.pos - headerSize
            val ext = ArrayList<External>()
            repeat(b.i32()) { ext += External(b.cstr(), b.bytes(16), b.i32(), b.cstr()) }
            val extEnd = b.pos - headerSize
            if (written > 22) {
                repeat(b.i32()) {
                    val cid = b.i32(); b.u8(); val script = b.i16()
                    if (cid == 114 || script >= 0) b.skip(16)
                    b.skip(16)
                    if (tree) { val nodes = b.i32(); val strs = b.i32(); b.skip(nodes * 32 + strs); repeat(3) { b.cstr() } }
                }
                b.cstr()                                   // user information
                require(b.pos <= headerSize + metaSize) { "invalid serialized metadata" }
                metaSize = (b.pos - headerSize).toLong()
            }
            return SerializedLayout(format, version, platform, tree, types, classIds, objs, ext,
                head.copyOfRange(headerSize, headerSize + metaSize.toInt()), extStart, extEnd, platformAt, dataOffset, fileSize, typeOffsets, typeScript, scripts, objOffsets)
        }

        /** Header + metadata of a small new file with one object of the given (raw) type entry. */
        fun build(format: Int, version: String, platform: Int, typeEntry: ByteArray, withTypeTree: Boolean,
                  objectData: ByteArray, externals: List<External>): ByteArray {
            val m = BinOut(headerSize(format))
            m.cstr(version); m.i32(platform); m.u8(if (withTypeTree) 1 else 0)
            m.i32(1); m.bytes(typeEntry)
            m.i32(1); m.align(4); m.i64(1L); objectStart(m, format, 0); m.i32(objectData.size); m.i32(0)
            m.i32(0)                                   // script types
            m.i32(externals.size)
            for (e in externals) { m.cstr(e.tempEmpty); m.bytes(e.guid); m.i32(e.type); m.cstr(e.path) }
            if (format >= 20) m.i32(0)                 // ref types
            m.cstr("")                                 // user information
            val meta = m.toByteArray()
            val dataStart = ((headerSize(format) + meta.size + 15) / 16) * 16
            val pre = header(format, meta.size, dataStart.toLong(), objectData.size.toLong()) + meta
            return pre + ByteArray(dataStart - pre.size) + objectData
        }

        /** Header + metadata + data of a new file with several objects: (path id, index into [typeEntries], data). */
        fun buildMulti(format: Int, version: String, platform: Int, typeEntries: List<ByteArray>, withTypeTree: Boolean,
                       objects: List<Triple<Long, Int, ByteArray>>, externals: List<External>): ByteArray {
            val m = BinOut(headerSize(format))
            m.cstr(version); m.i32(platform); m.u8(if (withTypeTree) 1 else 0)
            m.i32(typeEntries.size); for (t in typeEntries) m.bytes(t)
            val starts = ArrayList<Int>(); var cursor = 0
            for ((_, _, d) in objects) { cursor = (cursor + 7) / 8 * 8; starts += cursor; cursor += d.size }
            m.i32(objects.size)
            objects.forEachIndexed { i, (pid, ti, d) -> m.align(4); m.i64(pid); objectStart(m, format, starts[i].toLong()); m.i32(d.size); m.i32(ti) }
            m.i32(0)                                   // script types
            m.i32(externals.size)
            for (e in externals) { m.cstr(e.tempEmpty); m.bytes(e.guid); m.i32(e.type); m.cstr(e.path) }
            if (format >= 20) m.i32(0)                 // ref types
            m.cstr("")                                 // user information
            val meta = m.toByteArray()
            val dataStart = ((headerSize(format) + meta.size + 15) / 16) * 16
            val data = ByteArray(cursor)
            objects.forEachIndexed { i, (_, _, d) -> System.arraycopy(d, 0, data, starts[i], d.size) }
            val pre = header(format, meta.size, dataStart.toLong(), data.size.toLong()) + meta
            return pre + ByteArray(dataStart - pre.size) + data
        }

        fun external(path: String) = External("", ByteArray(16), 0, path)
    }
}

/**
 * Writes a UnityFS archive (asset bundle) in blocks compressed with LZ4, as Unity's own "chunk based" ones: a PC game's data is
 * usually compressed too, and written out plainly it took five times the room and as much more to read. Contents are streamed,
 * so large files never sit in memory; several threads compress. Sound and films stay as they are: they are compressed already,
 * and Android's player reads films straight from the file.
 */
object BundleWriter {
    class Node(val path: String, val size: Long, val serialized: Boolean, val write: (OutputStream) -> Unit)
    private const val BLOCK = 128 shl 10
    private const val LZ4 = 2

    /** [xorKey]: write the archive behind the same one-byte XOR some games use for their bundles (0 = plain). */
    fun write(out: File, format: Int, engineVersion: String, nodes: List<Node>, xorKey: Int = 0) {
        val total = nodes.sumOf { it.size }; val count = ((total + BLOCK - 1) / BLOCK).toInt()
        val plain = BooleanArray(count)   // blocks with a part of a sound or film
        var off = 0L; for (nd in nodes) { if (nd.path.endsWith(".resource", true) && nd.size > 0) for (k in (off / BLOCK).toInt()..((off + nd.size - 1) / BLOCK).toInt()) plain[k] = true; off += nd.size }
        val sizes = IntArray(count); val packed = BooleanArray(count)
        fun head(): ByteArray {
            val info = BinOut(0, bigEndian = true); info.bytes(ByteArray(16)); info.i32(count); var data = 0L
            for (k in 0 until count) { info.i32(minOf(BLOCK.toLong(), total - k.toLong() * BLOCK).toInt()); info.i32(sizes[k]); info.i16(if (packed[k]) LZ4 else 0); data += sizes[k] }
            info.i32(nodes.size); var at = 0L
            for (nd in nodes) { info.i64(at); info.i64(nd.size); info.i32(if (nd.serialized) 4 else 0); info.cstr(nd.path); at += nd.size }
            val infoBytes = info.toByteArray(); val h = BinOut(0, bigEndian = true)
            h.cstr("UnityFS"); h.i32(format); h.cstr("5.x.x"); h.cstr(engineVersion); val sizeAt = h.pos
            h.i64(0); h.i32(infoBytes.size); h.i32(infoBytes.size); h.i32(0x40)   // the list of blocks: as it is, together with the list of files, at the front
            if (format >= 7) h.align(16)
            val b = h.toByteArray(); ByteBuffer.wrap(b, sizeAt, 8).order(ByteOrder.BIG_ENDIAN).putLong(b.size + infoBytes.size + data)
            return b + infoBytes
        }
        out.parentFile?.mkdirs(); val first = head()
        val raw = out.outputStream().buffered(1 shl 20)
        (if (xorKey != 0) XorOut(raw, xorKey) else raw).use { os ->
            os.write(first)   // filled in below, once the sizes are known
            Blocks(os, plain) { k, n, small -> sizes[k] = n; packed[k] = small }.use { blocks ->
                for (nd in nodes) {
                    val counting = CountingStream(blocks); nd.write(counting)
                    require(counting.count == nd.size) { "${nd.path}: wrote ${counting.count} bytes, expected ${nd.size}" }
                }
            }
        }
        val last = head(); check(last.size == first.size)
        if (xorKey != 0) for (i in last.indices) last[i] = (last[i].toInt() xor xorKey).toByte()
        java.io.RandomAccessFile(out, "rw").use { it.write(last) }
    }

    /** Cuts what is written into blocks, has them compressed side by side and writes them in their order. */
    private class Blocks(private val o: OutputStream, private val plain: BooleanArray, private val done: (Int, Int, Boolean) -> Unit) : OutputStream() {
        private class Work(val number: Int, val data: ByteArray, var size: Int) { var packed: ByteArray? = null; var length = 0 }
        private val threads = Runtime.getRuntime().availableProcessors().coerceIn(1, 6)
        private val pool = java.util.concurrent.Executors.newFixedThreadPool(threads)
        private val tools = java.util.concurrent.ConcurrentLinkedQueue<Lz4.Compressor>(); private val buffers = java.util.concurrent.ConcurrentLinkedQueue<ByteArray>()
        private val waiting = ArrayDeque<java.util.concurrent.Future<Work>>(); private var number = 0; private var now = Work(0, ByteArray(BLOCK), 0)
        override fun write(b: Int) = write(byteArrayOf(b.toByte()), 0, 1)
        override fun write(b: ByteArray, off: Int, len: Int) {
            var i = 0; while (i < len) { val n = minOf(len - i, BLOCK - now.size); System.arraycopy(b, off + i, now.data, now.size, n); now.size += n; i += n; if (now.size == BLOCK) send() }
        }
        private fun send() {
            val w = now; number++
            waiting += pool.submit(java.util.concurrent.Callable {
                if (!plain[w.number]) { val c = tools.poll() ?: Lz4.Compressor(BLOCK); val n = c.compress(w.data, w.size, w.size - w.size / 32); if (n > 0) { w.packed = c.out.copyOf(n); w.length = n }; tools += c }
                w
            })
            while (waiting.size > threads * 3) take()
            now = Work(number, buffers.poll() ?: ByteArray(BLOCK), 0)
        }
        private fun take() {
            val w = try { waiting.removeFirst().get() } catch (e: java.util.concurrent.ExecutionException) { throw e.cause ?: e }
            w.packed?.let { o.write(it, 0, w.length); done(w.number, w.length, true) } ?: run { o.write(w.data, 0, w.size); done(w.number, w.size, false) }
            buffers += w.data
        }
        override fun close() { try { if (now.size > 0) send(); while (waiting.isNotEmpty()) take() } finally { pool.shutdownNow() } }
    }

    private class XorOut(private val o: OutputStream, private val key: Int) : OutputStream() {
        private val buf = ByteArray(1 shl 16)
        override fun write(b: Int) = o.write(b xor key)
        override fun write(b: ByteArray, off: Int, len: Int) {
            var i = 0
            while (i < len) {
                val n = minOf(buf.size, len - i)
                for (j in 0 until n) buf[j] = (b[off + i + j].toInt() xor key).toByte()
                o.write(buf, 0, n); i += n
            }
        }
        override fun flush() = o.flush()
        override fun close() = o.close()
    }

    private class CountingStream(private val o: OutputStream) : OutputStream() {
        var count = 0L
        override fun write(b: Int) { o.write(b); count++ }
        override fun write(b: ByteArray, off: Int, len: Int) { o.write(b, off, len); count += len }
    }

    /** Copies exactly [n] bytes from [input] (after skipping [skip]) to [out]. */
    fun copy(input: InputStream, skip: Long, n: Long, out: OutputStream) {
        UnityBundle.skipFully(input, skip)
        val buf = ByteArray(1 shl 16); var left = n
        while (left > 0) {
            val r = input.read(buf, 0, minOf(left, buf.size.toLong()).toInt())
            if (r < 0) error("unexpected end of file")
            out.write(buf, 0, r); left -= r
        }
    }
}
