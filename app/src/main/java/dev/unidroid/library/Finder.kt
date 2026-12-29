package dev.unidroid.library

import dev.unidroid.core.GameInfo
import dev.unidroid.core.GameScanner
import dev.unidroid.io.FileNode
import dev.unidroid.io.GameArchive
import dev.unidroid.io.GameZip
import dev.unidroid.io.ZipNode
import java.io.File

/**
 * Finds the Unity games that are already on the phone, unpacked or still in a ZIP, RAR or 7z file, so that nobody has to look for them in a
 * file picker. It only reads names until it meets a game, and it stays out of places where no download ends up.
 */
object Finder {
    /** [info] says what the game is called and whether it can run here. */
    class Found(val file: File, val info: GameInfo) {
        val zip get() = file.isFile
        val runs get() = !info.blocked
    }

    private val DATA = setOf("globalgamemanagers", "maindata", "data.unity3d")
    /** Android's own folders, and those only pictures, music or an app's private things are in. */
    private val ELSEWHERE = setOf("android", "dcim", "pictures", "movies", "music", "ringtones", "notifications", "alarms", "podcasts", "audiobooks", "recordings", "miui", "system volume information", "\$recycle.bin", "lost.dir")
    private const val DEEP = 6; private const val FOLDERS = 8000; private const val ZIPS = 80; private const val SMALLEST_ZIP = 2L shl 20

    /**
     * Everything below [root], nearest first. [known]: places the library already has a game from. [home]: Unidroid's own folder,
     * a ZIP that is already unpacked there is left out. [stop] is asked again and again, [each] told as soon as one is found.
     */
    fun look(root: File, known: Set<String>, home: File, stop: () -> Boolean = { false }, each: (Found) -> Unit = {}): List<Found> {
        val found = ArrayList<Found>(); val zips = ArrayList<File>(); val line = ArrayDeque<Pair<File, Int>>(); line.add(root to 0); var seen = 0
        fun add(f: File, i: GameInfo?) { if (i != null) Found(f, i).let { found += it; each(it) } }
        while (line.isNotEmpty() && seen++ < FOLDERS && !stop()) {
            val (dir, depth) = line.removeFirst(); if (dir.path in known) continue
            val all = dir.listFiles() ?: continue
            if (all.any { it.name.endsWith("_Data", true) && isData(it) }) { add(dir, runCatching { GameScanner.scan(FileNode(dir)) }.getOrNull()); continue }
            for (f in all.sortedBy { it.name.lowercase() }) {
                if (f.name.startsWith(".")) continue
                if (f.name.endsWith(".zip", true) || GameArchive.begins(f.name) && f.isFile) { if (f.length() >= SMALLEST_ZIP) zips += f; continue }
                if (depth >= DEEP || depth == 0 && f.name.lowercase() in ELSEWHERE || f.parentFile == home && f.name == "native") continue
                if ('.' in f.name && f.isFile || !f.isDirectory) continue
                line.add(f to depth + 1)
            }
        }
        for (z in zips.sortedByDescending { it.lastModified() }.take(ZIPS)) {
            if (stop()) break
            if (File(home, GameArchive.plain(z.name)).isDirectory) continue
            if (!z.name.endsWith(".zip", true)) { add(z, runCatching { packed(z) }.getOrNull()); continue }
            add(z, runCatching { GameZip.open(z).use { zip -> if (zip.entries().asSequence().none { e -> e.name.substringAfterLast('/').substringAfterLast('\\').lowercase() in DATA }) null else GameScanner.scan(ZipNode.of(zip)) } }.getOrNull())
        }
        return found
    }

    /** Of a 7z or RAR file only the names are known; the game is called like the file then. */
    private fun packed(f: File): GameInfo? { val i = GameArchive.look(GameArchive.parts(f)); return if (GameScanner.findDataDir(i.root) == null) null else GameScanner.scan(i.root)?.let { g -> GameInfo(GameArchive.plain(f.name), g.company, g.dataDir, null, null, g.backend, g.targetPlatform, g.frameworks, g.nativePlugins, g.findings.filter { it.severity == dev.unidroid.core.Severity.BLOCKER }, i.bytes, i.files) } }

    private fun isData(d: File) = d.isDirectory && (d.list() ?: emptyArray()).any { it.lowercase() in DATA }

    /** Where it lies, in few words: the folder it is in, seen from the top of the phone's storage. */
    fun place(f: File, root: File): String = f.parentFile?.path?.removePrefix(root.path)?.trim('/')?.replace("/", " › ")?.takeIf { it.isNotEmpty() } ?: "Top of the storage"
}
