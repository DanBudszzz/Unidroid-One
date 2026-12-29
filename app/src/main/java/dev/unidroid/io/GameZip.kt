package dev.unidroid.io

import java.io.File
import java.io.IOException
import java.nio.charset.Charset
import java.util.zip.ZipEntry
import java.util.zip.ZipException
import java.util.zip.ZipFile

/**
 * A game as it is downloaded: one ZIP file. It can be looked at like a folder ([ZipNode.of]) before anything is written,
 * and unpacked into a folder. The file comes from anywhere, so nothing in it decides where files land.
 */
object GameZip {
    /** Names in a ZIP without the UTF-8 mark are in the code page of the PC that packed it: the strictest one that reads them all is used. */
    private val NAMES = listOf("UTF-8", "windows-31j", "GB18030")

    fun open(file: File): ZipFile {
        var first: Exception? = null
        for ((i, name) in NAMES.withIndex()) {
            val charset = runCatching { Charset.forName(name) }.getOrNull() ?: continue
            var zip: ZipFile? = null
            try {
                zip = ZipFile(file, charset)
                val names = zip.entries().asSequence().map { it.name }.toList()
                if (names.any { '\uFFFD' in it }) throw ZipException("name not in $name")
                // Chinese names read as Japanese turn into rows of half-width katakana, which real names hardly ever have
                if (i == 1 && names.any { n -> n.any { it in '\uFF61'..'\uFF9F' } } && readsAs(file, NAMES[2])) { zip.close(); continue }
                return zip
            } catch (e: Exception) {
                if (e !is IllegalArgumentException && e !is IOException) throw e
                zip?.close()
                if (first == null) first = e
            }
        }
        throw IOException("This ZIP file can't be opened. It may be damaged or not completely downloaded.", first)
    }

    private fun readsAs(file: File, charset: String): Boolean = runCatching {
        ZipFile(file, Charset.forName(charset)).use { z -> z.entries().asSequence().none { '\uFFFD' in it.name } }
    }.getOrDefault(false)

    /** What kind of archive a file really is, by its first bytes. */
    fun kind(head: ByteArray): String? {
        fun starts(vararg b: Int) = head.size >= b.size && b.indices.all { head[it] == b[it].toByte() }
        return when {
            starts(0x50, 0x4B, 3, 4) || starts(0x50, 0x4B, 5, 6) -> "zip"
            starts(0x52, 0x61, 0x72, 0x21) -> "rar"
            starts(0x37, 0x7A, 0xBC, 0xAF) -> "7z"
            else -> null
        }
    }

    /** The path of an entry in pieces, or null when it points outside the folder it is unpacked to. */
    fun parts(name: String): List<String>? {
        if (name.startsWith("/") || name.startsWith("\\") || '\u0000' in name) return null
        val p = name.split('/', '\\').filter { it.isNotEmpty() && it != "." }
        return p.takeIf { it.isNotEmpty() && it.none { s -> s == ".." || s.endsWith(":") } }
    }

    fun files(zip: ZipFile): List<ZipEntry> = zip.entries().asSequence().filter { !it.isDirectory && !it.name.endsWith("\\") && parts(it.name) != null }.toList()

    fun unpackedSize(zip: ZipFile): Long = files(zip).sumOf { maxOf(it.size, 0L) }

    /** A folder name for the game that isn't taken yet. */
    fun folderFor(parent: File, zipName: String): File {
        val plain = zipName.replace(Regex("(?i)\\.zip$"), "").map { if (it.code < 32 || it in "\\/:*?\"<>|") ' ' else it }.joinToString("").trim().trim('.', ' ').take(80).ifEmpty { "Game" }
        return generateSequence(1) { it + 1 }.map { File(parent, if (it == 1) plain else "$plain ($it)") }.first { !it.exists() }
    }

    /**
     * Unpacks everything to [target], which must not exist yet. It appears only when it is complete.
     * [progress] gets the bytes written and the file being written; returning false stops the work.
     */
    fun unpack(zip: ZipFile, target: File, progress: (Long, String) -> Boolean) {
        val part = File(target.parentFile, ".${target.name}.part")
        part.deleteRecursively()
        try {
            if (!part.mkdirs()) throw IOException("Can't create a folder in ${target.parent}")
            val buf = ByteArray(1 shl 18)
            var done = 0L
            for (e in files(zip)) {
                val to = File(part, parts(e.name)!!.joinToString("/"))
                to.parentFile?.mkdirs()
                var left = if (e.size >= 0) e.size else Long.MAX_VALUE
                zip.getInputStream(e).use { input ->
                    to.outputStream().use { out ->
                        while (true) {
                            val n = input.read(buf); if (n < 0) break
                            left -= n
                            if (left < 0) throw IOException("${e.name} is larger than the ZIP file says")
                            out.write(buf, 0, n); done += n
                            if (!progress(done, to.name)) throw InterruptedException("Stopped")
                        }
                    }
                }
            }
            if (target.exists() || !part.renameTo(target)) throw IOException("Can't create ${target.path}")
        } catch (t: Throwable) {
            part.deleteRecursively()
            throw t
        }
    }
}
