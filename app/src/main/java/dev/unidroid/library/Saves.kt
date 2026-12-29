package dev.unidroid.library

import android.content.Context
import android.os.Environment
import dev.unidroid.AppLog
import dev.unidroid.hybrid.HybridPrep
import dev.unidroid.io.GameArchive
import dev.unidroid.io.GameNode
import dev.unidroid.io.GameZip
import org.json.JSONObject
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream

/**
 * What someone has played. After each time a copy is laid beside the games ("Unidroid/saves"), which also outlives the app: a game
 * that is added again finds it. A copy can be put into Downloads by hand, and saves from a PC can be brought in.
 */
object Saves {
    private val storage get() = Environment.getExternalStorageDirectory()
    val DOWNLOADS: File get() = File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS), "Unidroid saves")
    private const val ABOUT = "unidroid-saves.json"; private const val KEEP = 6; private const val LARGEST = 256L shl 20

    /** The engine's own files, which it makes anew. */
    private val ENGINE = setOf("il2cpp", "Unity", "UnityCache", "cache")
    private fun home(c: Context, g: GameEntry) = File(HybridPrep.dir(c, g), "saves/external")
    private fun files(c: Context, g: GameEntry): List<File> { val h = home(c, g); return h.listFiles().orEmpty().filter { it.name !in ENGINE }.flatMap { it.walkTopDown().filter { f -> f.isFile } }.sortedBy { it.path } }
    private fun prefs(c: Context, g: GameEntry): List<File> = File(c.applicationInfo.dataDir, "shared_prefs").listFiles { f -> f.name.startsWith("game_${g.id}_") && f.name.endsWith(".xml") }.orEmpty().sortedBy { it.name }
    /** The settings every game gets from the engine say nothing about having played. */
    private fun worth(f: File) = runCatching { f.readText() }.getOrDefault("").lines().any { it.trimStart().startsWith("<") && "name=" in it && !Regex("name=\"(Screenmanager|unity\\.|__UNITY)").containsMatchIn(it) }
    fun has(c: Context, g: GameEntry) = files(c, g).isNotEmpty() || prefs(c, g).any(::worth)

    private fun clean(s: String) = s.map { if (it.code < 32 || it in "\\/:*?\"<>|") ' ' else it }.joinToString("").trim().trim('.').take(60).ifEmpty { "Game" }
    private fun folder(g: GameEntry) = File(storage, "Unidroid/saves/" + clean(listOfNotNull(g.company?.ifBlank { null }, g.product.ifEmpty { g.title }).joinToString(" ")))
    /** The copies made by themselves, the newest first. */
    fun points(g: GameEntry): List<File> = folder(g).listFiles { f -> f.name.endsWith(".zip") }.orEmpty().sortedByDescending { it.name }

    private fun write(c: Context, g: GameEntry, target: File) {
        target.parentFile!!.mkdirs(); val part = File(target.path + ".part"); val h = home(c, g)
        ZipOutputStream(part.outputStream().buffered(1 shl 16)).use { z ->
            fun one(name: String, f: File) { z.putNextEntry(ZipEntry(name).apply { time = f.lastModified() }); f.inputStream().use { it.copyTo(z) }; z.closeEntry() }
            z.putNextEntry(ZipEntry(ABOUT)); z.write(JSONObject().put("title", g.title).put("company", g.company ?: "").put("product", g.product).put("unity", g.unityVersion ?: "").toString(1).toByteArray()); z.closeEntry()
            for (f in files(c, g)) one("files/" + f.relativeTo(h).invariantSeparatorsPath, f)
            for (f in prefs(c, g)) one("prefs/" + f.name.removePrefix("game_${g.id}_"), f)
        }
        check(part.renameTo(target)) { "Can't write ${target.path}" }
    }
    private fun stamp() = java.text.SimpleDateFormat("yyyy-MM-dd HH-mm-ss", java.util.Locale.US).format(java.util.Date())

    /** A copy, if something is new since the last one. */
    @Synchronized fun keep(c: Context, g: GameEntry): Boolean = runCatching {
        if (!has(c, g)) return false; val f = files(c, g); if (f.sumOf { it.length() } > LARGEST) return false
        val now = (f + prefs(c, g)).joinToString("\n") { "${it.name} ${it.length()} ${it.lastModified()}" }.hashCode().toString(); val to = folder(g); val last = File(to, "last.txt"); if (runCatching { last.readText() }.getOrNull() == now) return false
        write(c, g, File(to, stamp() + ".zip")); last.writeText(now); points(g).drop(KEEP).forEach { it.delete() }; true
    }.onFailure { AppLog.e("Saves", g.title, it) }.getOrDefault(false)
    /** After playing. [busy]: the game that is running right now. */
    /** Games whose name on the PC is known; it names the folder ([dev.unidroid.ui.Games.lookAgain]). */
    fun keepAll(c: Context) { if (HybridPrep.hasFileAccess()) for (g in GameLibrary.get(c).all()) if (g.lastPlayed > 0 && g.product.isNotEmpty()) keep(c, g) }
    /** A game that was here before and comes back without its saves gets the newest copy. */
    fun findAgain(c: Context, g: GameEntry): Boolean = runCatching { if (has(c, g)) return false; val p = points(g).firstOrNull() ?: return false; bring(c, g, p); AppLog.i("Saves", "${g.title}: back from ${p.name}"); true }.onFailure { AppLog.e("Saves", g.title, it) }.getOrDefault(false)
    fun forget(g: GameEntry) { folder(g).deleteRecursively() }

    fun toDownloads(c: Context, g: GameEntry): File { check(has(c, g)) { "This game has no saves yet." }; val f = File(DOWNLOADS, "${clean(g.title)} ${stamp()}.zip"); write(c, g, f); return f }

    // ---- bringing them in ------------------------------------------------------------------------------------------------

    /** One of Unidroid's own copies: everything is as it was then. */
    fun bring(c: Context, g: GameEntry, zip: File) = ZipFile(zip).use { z ->
        val h = home(c, g); val all = z.entries().toList().filter { !it.isDirectory }; require(all.any { it.name == ABOUT }) { "This is not a copy made by Unidroid." }
        h.mkdirs(); files(c, g).forEach { it.delete() }; val dir = File(c.applicationInfo.dataDir, "shared_prefs").apply { mkdirs() }; prefs(c, g).forEach { it.delete() }
        for (e in all) { val p = GameZip.parts(e.name) ?: continue; val to = when (p[0]) { "files" -> File(h, p.drop(1).joinToString("/")); "prefs" -> if (p.size == 2 && p[1].endsWith(".xml")) File(dir, "game_${g.id}_${p[1]}") else continue; else -> continue }
            to.parentFile!!.mkdirs(); z.getInputStream(e).use { i -> to.outputStream().use { i.copyTo(it) } }; if (e.time > 0) to.setLastModified(e.time) }
        all.size - 1
    }
    fun isOwn(zip: File) = runCatching { ZipFile(zip).use { it.getEntry(ABOUT) != null } }.getOrDefault(false)

    /** Saves from a PC: files and exported registry entries below [root]. How many were taken over. What is here now is copied first. */
    fun bringPc(c: Context, g: GameEntry, root: GameNode, pack: String): Int {
        keep(c, g); val all = root.walkFiles().toList(); val h = home(c, g); val there = files(c, g).map { it.relativeTo(h).invariantSeparatorsPath }
        require(all.size < 5000 && all.sumOf { it.second.size } < 1L shl 30) { "That is more than saves can be. Choose the folder with the saves only." }
        val byName = all.toMap(); var n = 0; val places = PcSaves.places(all.map { it.first }, there, g.company ?: "", g.product.ifEmpty { g.title }, pack)
        for ((from, to) in places) { val p = GameZip.parts(to) ?: continue; val f = File(h, p.joinToString("/")); f.parentFile!!.mkdirs(); byName[from]!!.open().use { i -> f.outputStream().use { i.copyTo(it) } }; n++ }
        val values = all.filter { it.first.endsWith(".reg", true) && it.second.size < 32 shl 20 }.fold(LinkedHashMap<String, Any>()) { m, (_, f) -> m.putAll(PcSaves.registry(f.open().use { it.readBytes() })); m }
        if (values.isNotEmpty()) {
            val f = prefs(c, g).firstOrNull { it.name.endsWith(".v2.playerprefs.xml") } ?: File(c.applicationInfo.dataDir, "shared_prefs/game_${g.id}_${c.packageName}.v2.playerprefs.xml")
            f.parentFile!!.mkdirs(); f.writeText(PcSaves.merge(if (f.isFile) f.readText() else null, values)); n += values.size
        }
        require(n > 0) { "There are no saves in it that Unidroid knows." }
        AppLog.i("Saves", "${g.title}: $n from a PC, " + places.entries.take(4).joinToString { "${it.key} -> ${it.value}" }); return n
    }
    /** Packed files of any kind as a folder; 7z and RAR are unpacked beside [near] for that. */
    fun <T> opened(f: File, name: String, near: File, work: (GameNode) -> T): T {
        val head = f.inputStream().use { i -> ByteArray(8).let { b -> b.copyOf(maxOf(i.read(b), 0)) } }
        return when (GameZip.kind(head)) {
            "zip" -> GameZip.open(f).use { work(dev.unidroid.io.ZipNode.of(it)) }
            "rar", "7z" -> { val to = File(near, "saves-unpacked"); to.deleteRecursively(); try { val i = GameArchive.look(listOf(f)); require(i.bytes < 1L shl 30) { "That is more than saves can be." }; GameArchive.unpack(listOf(f), to, i.bytes + 1000) { true }; work(dev.unidroid.io.FileNode(to)) } finally { to.deleteRecursively() } }
            else -> work(Single(f, name))
        }
    }
    private class Single(val f: File, override val name: String) : GameNode {
        override val isDirectory = true; override val size = 0L; override fun open() = error("a folder")
        override fun children(): List<GameNode> = listOf(object : GameNode { override val name = this@Single.name; override val isDirectory = false; override val size = f.length(); override fun children() = emptyList<GameNode>(); override fun open() = f.inputStream() })
    }
}
