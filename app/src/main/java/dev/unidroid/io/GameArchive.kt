package dev.unidroid.io

import java.io.File
import java.io.IOException
import java.io.InputStream

/** 7z and RAR files, read from front to back (native/src/archive.c, libarchive). */
object PackedFile {
    val available: Boolean by lazy { runCatching { System.loadLibrary("unidroidarchive") }.isSuccess }
    @JvmStatic external fun open(parts: Array<String>): Long
    /** The next name in UTF-8, a folder's with a slash at its end; null after the last one or when [error] has something to say. */
    @JvmStatic external fun next(handle: Long): ByteArray?
    @JvmStatic external fun size(handle: Long): Long
    @JvmStatic external fun read(handle: Long, into: ByteArray): Int
    @JvmStatic external fun error(handle: Long): String?
    @JvmStatic external fun close(handle: Long)
}

/**
 * A game in a 7z or RAR file. Such a file is often packed as one long piece, so nothing in it can be read by itself: what is inside is
 * told by the names alone ([look]), and the rest comes out in one go ([unpack]).
 */
object GameArchive {
    private val PART = Regex("(?i)(.*\\.part)(\\d+)(\\.rar)"); private val NUMBERED = Regex("(?i)(.*\\.7z\\.)(\\d+)")
    /** A file to begin with: not the second part of something. */
    fun begins(name: String): Boolean = PART.matchEntire(name)?.let { it.groupValues[2].toInt() == 1 } ?: NUMBERED.matchEntire(name)?.let { it.groupValues[2].toInt() == 1 } ?: (name.endsWith(".rar", true) || name.endsWith(".7z", true))
    /** What the unpacked folder can be called. */
    fun plain(name: String): String = name.replace(Regex("(?i)(\\.part\\d+)?\\.rar$|\\.7z(\\.\\d+)?$|\\.zip$"), "")

    /** All files that belong together, in order, when large downloads were cut into parts. */
    fun parts(first: File): List<File> {
        fun row(head: String, digits: Int, tail: String) = generateSequence(1) { it + 1 }.map { File(first.parentFile, head + it.toString().padStart(digits, '0') + tail) }.takeWhile { it.isFile }.toList()
        val m = PART.matchEntire(first.name) ?: NUMBERED.matchEntire(first.name)
        if (m != null) return row(m.groupValues[1], m.groupValues[2].length, m.groupValues.getOrElse(3) { "" }).ifEmpty { listOf(first) }
        // the old way to count: game.rar, game.r00, game.r01
        val stem = first.name.dropLast(4); return if (!first.name.endsWith(".rar", true)) listOf(first) else listOf(first) + (0..99).map { File(first.parentFile, "$stem.r%02d".format(it)) }.takeWhile { it.isFile }
    }

    private fun <T> open(files: List<File>, work: (Long) -> T): T {
        if (!PackedFile.available) throw IOException("The part of Unidroid that unpacks these files is missing.")
        val h = PackedFile.open(files.map { it.path }.toTypedArray()); try { return work(h) } finally { PackedFile.close(h) }
    }
    private fun check(h: Long) { throw IOException(when (val e = PackedFile.error(h) ?: return) { "password" -> "It is protected with a password. Unpack it with your file manager, then add the folder."; else -> "It can't be read completely ($e). It may be damaged, or a part of the download is missing." }) }

    /** The names in it as folders, and how large everything is unpacked. */
    class Inside(val root: Listed, val bytes: Long, val files: Int)
    fun look(files: List<File>): Inside = open(files) { h ->
        val root = Listed("", true, 0); var bytes = 0L; var n = 0
        while (true) {
            val name = PackedFile.next(h)?.decodeToString() ?: break; val p = GameZip.parts(name) ?: continue; val folder = name.endsWith("/") || name.endsWith("\\"); val size = maxOf(PackedFile.size(h), 0L)
            root.add(p, folder, size); if (!folder) { bytes += size; n++ }
        }
        check(h); Inside(root, bytes, n)
    }

    /** Everything into [target], which must not exist yet and appears only when it is complete. [progress] gets the bytes written so far; false stops the work. */
    fun unpack(files: List<File>, target: File, most: Long, progress: (Long) -> Boolean) {
        val part = File(target.parentFile, ".${target.name}.part"); part.deleteRecursively()
        try {
            if (!part.mkdirs()) throw IOException("Can't create a folder in ${target.parent}")
            open(files) { h ->
                val b = ByteArray(1 shl 18); var done = 0L
                while (true) {
                    val name = PackedFile.next(h)?.decodeToString() ?: break; val p = GameZip.parts(name) ?: continue; val to = File(part, p.joinToString("/"))
                    if (name.endsWith("/") || name.endsWith("\\")) { to.mkdirs(); continue }
                    to.parentFile?.mkdirs()
                    to.outputStream().use { out -> while (true) { val n = PackedFile.read(h, b); if (n <= 0) break; out.write(b, 0, n); done += n
                        if (done > most) throw IOException("There is more in it than it says."); if (!progress(done)) throw InterruptedException("Stopped") } }
                    check(h)
                }
                check(h)
            }
            if (target.exists() || !part.renameTo(target)) throw IOException("Can't create ${target.path}")
        } catch (t: Throwable) { part.deleteRecursively(); throw t }
    }

    /** A name in such a file. Its contents can't be read here. */
    class Listed(override val name: String, override val isDirectory: Boolean, override val size: Long) : GameNode {
        private val inside = LinkedHashMap<String, Listed>()
        override fun children(): List<GameNode> = inside.values.toList()
        override fun open(): InputStream = ByteArray(0).inputStream()
        internal fun add(p: List<String>, folder: Boolean, size: Long) { var d = this; for ((i, n) in p.withIndex()) { val last = i == p.lastIndex; d = d.inside.getOrPut(n) { Listed(n, !last || folder, if (last) size else 0) } } }
    }
}
