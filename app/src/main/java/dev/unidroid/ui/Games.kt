package dev.unidroid.ui

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Environment
import android.os.StatFs
import android.widget.LinearLayout
import dev.unidroid.AppLog
import dev.unidroid.R
import dev.unidroid.core.Backend
import dev.unidroid.core.GameInfo
import dev.unidroid.core.GameScanner
import dev.unidroid.core.Severity
import dev.unidroid.hybrid.HybridPrep
import dev.unidroid.io.FileNode
import dev.unidroid.io.GameArchive
import dev.unidroid.io.GameNode
import dev.unidroid.io.GameZip
import dev.unidroid.io.SafNode
import dev.unidroid.library.Finder
import dev.unidroid.library.GameEntry
import dev.unidroid.library.GameLibrary
import dev.unidroid.library.GameSettings
import dev.unidroid.library.Saves
import dev.unidroid.ui.Look.at
import dev.unidroid.ui.Look.dp
import dev.unidroid.ui.Look.column
import dev.unidroid.ui.Look.muted
import dev.unidroid.ui.Look.note
import dev.unidroid.ui.Look.pad
import dev.unidroid.ui.Look.pill
import dev.unidroid.ui.Look.row
import dev.unidroid.ui.Look.sheet
import dev.unidroid.ui.Look.tell
import java.io.File

/** Bringing games in and taking them out. */
object Games {
    /** Where games that came as a ZIP are unpacked, and where a folder copied to the phone is found. */
    val HOME: String by lazy { Environment.getExternalStorageDirectory().path + "/Unidroid" }
    const val ZIP = 3; const val FOLDER = 1; const val FIND = 4

    /** What an activity that adds games does in between: its pending wish while Android's settings are open. */
    var pending: Int? = null

    fun ask(a: Activity) = a.sheet("Add a game") { s ->
        val here = a.column(); addView(here); if (HybridPrep.hasFileAccess()) list(a, here, s) else addView(a.row(R.drawable.ic_search, "Find games on this phone", "Unidroid looks through your folders and packed files.") { s.close(); choose(a, FIND) })
        addView(a.row(R.drawable.ic_zip, "Choose a ZIP, RAR or 7z file", "As you downloaded it. Unidroid unpacks it for you.") { s.close(); choose(a, ZIP) })
        addView(a.row(R.drawable.ic_folder, "Choose a folder", "Already unpacked. It is played from there.") { s.close(); choose(a, FOLDER) })
        addView(a.muted("Unity games for Windows, made with Unity 5.5 or newer.").pad(24, 12, 24, 4))
    }.let { }

    // ---- games that are on the phone already ---------------------------------------------------------------------

    /** What the last look at the phone's storage found; null before the first one. */
    @Volatile private var found: List<Finder.Found>? = null
    @Volatile private var looking = false
    private fun storage() = Environment.getExternalStorageDirectory()
    private fun offered(a: Context) = a.getSharedPreferences("found", Context.MODE_PRIVATE)
    /** Found and not in the library yet. */
    fun waiting(context: Context): List<Finder.Found> { val lib = GameLibrary.get(context); return found.orEmpty().filter { lib.from(it.file.path) == null && it.file.path !in homes && it.file.exists() && !(it.zip && File(HOME, GameArchive.plain(it.file.name)).isDirectory) } }
    /** The folders the library's games really are in: someone may have chosen the folder around one, and its neighbours are still news. */
    @Volatile private var homes: Set<String> = emptySet()
    /** Those the library may point out by itself: they run, and nobody has looked at them in the list yet. */
    fun news(context: Context): List<Finder.Found> { val seen = offered(context).getStringSet("seen", emptySet())!!; return waiting(context).filter { it.runs && it.file.path !in seen } }

    /** Looks through the phone's storage; [each] whenever there is one more, [done] at the end, both on the main thread. */
    fun find(context: Context, each: () -> Unit = {}, done: () -> Unit) {
        val app = context.applicationContext; if (!HybridPrep.hasFileAccess()) return
        Look.background {
            android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_BACKGROUND)
            if (looking) { while (looking) Thread.sleep(100) } else { looking = true
                try { val lib = GameLibrary.get(app); val new = java.util.Collections.synchronizedList(ArrayList<Finder.Found>())
                    homes = lib.all().mapNotNull { g -> HybridPrep.realPath(g.source)?.let { HybridPrep.dataPath(it) }?.let { File(it).parent } }.toSet()
                    found = Finder.look(storage(), homes, File(HOME)) { new += it; if (found == null || new.size > found!!.size) { found = synchronized(new) { new.toList() }; Look.onMain(each) } }
                } catch (e: Exception) { AppLog.e("Find", "games on this phone", e) } finally { looking = false } }
            Look.onMain(done)
        }
    }

    /** The found ones as rows, at once what is known and the rest as it comes. */
    private fun list(a: Activity, into: LinearLayout, s: Look.Sheet) {
        fun show(over: Boolean) {
            if (a.isDestroyed) return; into.removeAllViews(); val all = waiting(a); val run = all.filter { it.runs }
            for (f in run.sortedBy { it.zip } + all.filter { !it.runs }) into.addView(a.row(if (!f.runs) R.drawable.ic_close else if (f.zip) R.drawable.ic_zip else R.drawable.ic_add, niceTitle(f.info.title, GameArchive.plain(f.file.name)), if (f.runs) says(f) else "Can't run here  ·  ${Finder.place(f.file, storage())}") { s.close(); take(a, f) })
            val folders = run.filter { !it.zip }; if (over && folders.size > 1) into.addView(a.pill("Add all ${folders.size} unpacked games", R.drawable.ic_add) { s.close(); takeAll(a, folders) }.at(l = 24, t = 8, r = 24, b = 12))
            if (!over) into.addView(a.column(a.muted(if (all.isEmpty()) "Looking for games on this phone" else "Still looking"), Bar(a, a.getColor(R.color.ink), a.getColor(R.color.tonal)).at(h = 4, t = 10)).pad(24, 8, 24, 16))
            else if (all.isEmpty()) into.addView(a.muted("No new game found on this phone. Copy one here, as a folder or still packed, and it shows up by itself.").pad(24, 0, 24, 12))
            if (over && run.isNotEmpty()) offered(a).let { p -> p.edit().putStringSet("seen", p.getStringSet("seen", emptySet())!! + run.map { it.file.path }).apply() }
        }
        show(false); find(a, { if (s.dialog.isShowing) show(false) }) { if (s.dialog.isShowing) show(true) }
    }
    private fun says(f: Finder.Found) = listOfNotNull(if (f.zip) "Will be unpacked" else null, Finder.place(f.file, storage()), Look.size(f.info.totalBytes)).joinToString("  ·  ")
    private fun take(a: Activity, f: Finder.Found) = if (f.zip && f.runs) unpack(a, Uri.fromFile(f.file)) else if (f.zip) a.tell("${f.info.title} can't run here", f.info.findings.firstOrNull { it.severity == Severity.BLOCKER }?.text ?: HybridPrep.IL2CPP_MESSAGE) else read(a, FileNode(f.file), f.file.path)
    private fun takeAll(a: Activity, all: List<Finder.Found>) {
        val w = Work(a, "Adding ${all.size} games")
        Look.background {
            var n = 0; for (f in all) { if (w.stopped) break; w.say(f.info.title, n.toFloat() / all.size); runCatching { add(a.applicationContext, f.info, FileNode(f.file), f.file.path) }.onSuccess { n++; Preparing.start(a, it) }.onFailure { AppLog.e("Add", f.file.path, it) } }
            w.over { a.note(if (n == 1) "One game was added. It is getting ready." else "$n games were added. They are getting ready.") }
        }
    }

    fun choose(a: Activity, what: Int) {
        if (!HybridPrep.hasFileAccess()) { pending = what; Play.access(a, "Unidroid keeps games in the folder “Unidroid” on your phone and plays them from there. For that, Android asks you to allow access to files."); return }
        pending = null; if (what == FIND) { ask(a); return }
        val i = if (what == ZIP) Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("*/*")
            else Intent(Intent.ACTION_OPEN_DOCUMENT_TREE).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION)
        @Suppress("DEPRECATION") runCatching { a.startActivityForResult(i, what) }.onFailure { a.tell("No file picker", "This phone has no app for choosing files. Copy the game's folder to $HOME, then add it from there.") }
    }
    /** Back from Android's settings: goes on where it stopped. */
    fun resumePending(a: Activity) { val p = pending ?: return; if (HybridPrep.hasFileAccess()) choose(a, p) else pending = null }

    fun chosen(a: Activity, what: Int, uri: Uri) {
        if (what == ZIP) unpack(a, uri) else {
            runCatching { a.contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION) }
            val path = HybridPrep.realPath(uri.toString())?.let { File(it) }?.takeIf { it.isDirectory }
            if (path != null) read(a, FileNode(path), path.path) else read(a, SafNode.fromTree(a.contentResolver, uri), uri.toString())
        }
    }

    /** A sheet that stays until the work is done. */
    private class Work(val a: Activity, title: String) {
        @Volatile var stopped = false; private val bar = Bar(a, a.getColor(R.color.ink), a.getColor(R.color.tonal)); private val step = a.muted("One moment")
        val sheet = a.sheet(title, held = true) { addView(bar.at(h = 6, l = 24, t = 12, r = 24, b = 12)); addView(step.pad(24, 0, 24, 12)); addView(a.pill("Cancel", kind = Look.Kind.SOFT) { stopped = true; step.text = "Stopping" }.at(l = 24, r = 24)) }
        init { a.window.addFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON) }
        fun say(text: String, share: Float = -1f) = Look.onMain { if (!stopped) { step.text = text; bar.share = share } }
        fun over(then: () -> Unit) = Look.onMain { a.window.clearFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON); sheet.close(); if (!a.isDestroyed && !a.isFinishing) then() }
    }

    private fun unpack(a: Activity, uri: Uri) {
        val name = name(a, uri); val w = Work(a, "Adding ${GameArchive.plain(name)}")
        Look.background {
            val r = runCatching { unpackZip(a, uri, name, File(HOME), w) }
            w.over { r.onSuccess { if (it is File) read(a, FileNode(it), it.path) else a.tell("This can't be added", it.toString()) }.onFailure { if (it !is InterruptedException) { AppLog.e("Add", name, it); a.tell("The file could not be unpacked", Look.why(it)) } } }
        }
    }

    fun read(a: Activity, root: GameNode, source: String) {
        GameLibrary.get(a).from(source)?.let { a.note("${it.title} is already in your library"); open(a, it); return }
        val w = Work(a, "Reading the game")
        Look.background {
            val r = runCatching { GameScanner.scan(root) ?: GameScanner.detectOtherEngine(root) ?: "There is no Unity game in this folder. Choose the one with the game's .exe and its “_Data” folder in it." }
            val made = r.getOrNull()?.let { if (it is GameInfo && !it.blocked && it.backend != Backend.IL2CPP && !w.stopped) add(a, it, root, source) else null }
            w.over {
                if (w.stopped) return@over
                val x = r.getOrElse { AppLog.e("Add", source, it); a.tell("The folder could not be read", Look.why(it)); return@over }
                if (made != null) { Preparing.start(a, made); open(a, made) }
                else if (x is GameInfo) a.tell("${x.title} can't run here", x.findings.firstOrNull { it.severity == Severity.BLOCKER }?.text ?: HybridPrep.IL2CPP_MESSAGE)
                else a.tell("This can't be added", x.toString())
            }
        }
    }

    fun open(a: Activity, g: GameEntry) = a.startActivity(Intent(a, GameDetailActivity::class.java).putExtra(GameDetailActivity.EXTRA_ID, g.id))

    /** The game that just got its saves from before back, until someone was told. */
    @Volatile var back: String? = null
    private fun add(context: Context, info: GameInfo, root: GameNode, source: String): GameEntry {
        val lib = GameLibrary.get(context)
        val g = GameEntry(id = lib.idFor(source), title = niceTitle(info.title, root.name), company = info.company?.takeIf { it != "DefaultCompany" },
            unityVersion = info.unityVersion?.toString() ?: info.rawVersion, backend = info.backend, targetPlatform = info.targetPlatform, findings = info.findings,
            source = source, sizeBytes = info.totalBytes, addedAt = System.currentTimeMillis(), lastPlayed = 0, settings = GameSettings(),
            parts = info.frameworks, scanned = HybridPrep.appVersion(context), product = niceTitle(info.title, root.name))
        g.dir(lib).mkdirs(); lib.put(g); if (Saves.findAgain(context, g)) back = g.id; Art.fetchIcon(context, g, root); return g
    }

    /** What an older Unidroid said about a game may not be true any more: each game is looked at once by each version. True if a page has news. Call it in the background. */
    fun lookAgain(context: Context): Boolean {
        val lib = GameLibrary.get(context); val now = HybridPrep.appVersion(context); var news = false
        for (g in lib.all().filter { it.scanned != now }) {
            val path = HybridPrep.realPath(g.source)?.let { File(it) }?.takeIf { it.isDirectory } ?: continue
            val info = runCatching { GameScanner.scan(FileNode(path)) }.onFailure { AppLog.w("Look", "${g.title}: $it") }.getOrNull() ?: continue
            if (lib.get(g.id) !== g) continue
            news = news || g.findings != info.findings || g.parts != info.frameworks; g.findings = info.findings; g.parts = info.frameworks; g.backend = info.backend; g.product = niceTitle(info.title, path.name); if (g.company.isNullOrBlank()) g.company = info.company?.takeIf { it != "DefaultCompany" }; g.scanned = now; lib.put(g)
        }
        return news
    }

    private val UNNAMED = Regex("^(my project|new unity project|unity ?project|project|game|build|test|default ?product)[ _]*\\(?\\d*\\)?$", RegexOption.IGNORE_CASE)
    private val PLACES = Regex("^(build|builds|windows|win|win32|win64|x64|x86|release|game|bin|output|dist|pc)$", RegexOption.IGNORE_CASE)
    /** Many small games keep the name Unity suggests ("My project (4)"): then their folder says more. */
    fun niceTitle(own: String, folder: String): String = if (!UNNAMED.matches(own.trim())) own.trim() else folder.trim().takeIf { it.isNotEmpty() && !UNNAMED.matches(it) && !PLACES.matches(it) }?.replace('_', ' ') ?: own.trim()

    /** Takes a game out: what Unidroid made of it goes, its own folder stays. */
    fun remove(context: Context, g: GameEntry, keepSaves: Boolean) {
        val d = HybridPrep.dir(context, g); Preparing.forget(g)
        if (keepSaves) d.listFiles()?.filter { it.name != "saves" && it.name != "controls.json" }?.forEach { it.deleteRecursively() }
        else { Saves.forget(g); d.deleteRecursively(); File(context.applicationInfo.dataDir, "shared_prefs").listFiles { f -> f.name.startsWith("game_${g.id}_") }?.forEach { it.delete() } }
        GameLibrary.get(context).remove(g, keepSaves)
    }

    fun name(context: Context, uri: Uri): String = if (uri.scheme == "file") uri.lastPathSegment ?: "Game.zip" else context.contentResolver.query(uri, arrayOf(android.provider.OpenableColumns.DISPLAY_NAME), null, null, null)?.use { if (it.moveToFirst()) it.getString(0) else null } ?: "Game.zip"

    private fun checkSpace(dir: File, need: Long) { dir.mkdirs(); val free = StatFs(dir.path).availableBytes; if (free < need + (64L shl 20)) error("Not enough free space. It needs ${Look.size(need)}, and ${Look.size(free)} are free.") }

    /**
     * Unpacks a downloaded game into the shared Unidroid folder. The ZIP is looked at first: a String result says why nothing was unpacked.
     * The game is played from that folder, so the ZIP can be deleted afterwards.
     */
    private fun unpackZip(context: Context, uri: Uri, name: String, parent: File, w: Work): Any {
        val copy = File(context.getExternalFilesDir(null) ?: context.cacheDir, "import.zip")
        try {
            (context.contentResolver.openFileDescriptor(uri, "r") ?: error("$name can't be opened")).use { fd ->
                val direct = File("/proc/self/fd/${fd.fd}")
                val head = context.contentResolver.openInputStream(uri)!!.use { i -> ByteArray(8).let { b -> b.copyOf(maxOf(i.read(b), 0)) } }
                when (GameZip.kind(head)) {
                    "zip" -> Unit
                    "rar", "7z" -> return unpackOther(context, uri, name, parent, w, fd, copy)
                    else -> return "$name is not a ZIP, RAR or 7z file."
                }
                // a file on the phone is read where it is; one that a cloud app hands over has to be fetched first
                val here = runCatching { java.io.FileInputStream(direct).use { it.read() } >= 0 }.getOrDefault(false)
                if (!here) {
                    checkSpace(copy.parentFile!!, maxOf(fd.statSize, 0L)); fetch(context, uri, copy, w)
                }
                GameZip.open(if (here) direct else copy).use { zip ->
                    w.say("Looking inside")
                    val root = dev.unidroid.io.ZipNode.of(zip)
                    val info = GameScanner.scan(root) ?: return GameScanner.detectOtherEngine(root) ?: "There is no Unity game in $name (no “_Data” folder)."
                    if (info.backend == Backend.IL2CPP) return HybridPrep.IL2CPP_MESSAGE
                    if (info.blocked) return info.findings.first { it.severity == Severity.BLOCKER }.text
                    val total = GameZip.unpackedSize(zip); parent.mkdirs(); checkSpace(parent, total)
                    val target = GameZip.folderFor(parent, name); var shown = 0L
                    GameZip.unpack(zip, target) { done, _ ->
                        if (done - shown > (4L shl 20)) { shown = done; w.say("Unpacking ${Look.size(done)} of ${Look.size(total)}", done.toFloat() / maxOf(total, 1L)) }
                        !w.stopped
                    }
                    runCatching { File(target, ".nomedia").createNewFile() }   // the game's pictures stay out of the gallery
                    return target
                }
            }
        } finally { copy.delete() }
    }

    private fun fetch(context: Context, uri: Uri, to: File, w: Work) {
        w.say("Fetching the file")
        context.contentResolver.openInputStream(uri)!!.use { i -> to.outputStream().use { o -> val b = ByteArray(1 shl 18); while (true) { if (w.stopped) throw InterruptedException(); val n = i.read(b); if (n < 0) break; o.write(b, 0, n) } } }
    }

    /** The same for 7z and RAR files. Only names can be looked at before everything is unpacked, so the game is looked at again afterwards. */
    private fun unpackOther(context: Context, uri: Uri, name: String, parent: File, w: Work, fd: android.os.ParcelFileDescriptor, copy: File): Any {
        // its own place on the phone, because the other parts of a download that was cut lie beside it
        val link = "/proc/self/fd/${fd.fd}"; val own = runCatching { File(link).canonicalFile }.getOrNull()?.takeIf { it.canRead() && it.isFile }
        if (!GameArchive.begins(own?.name ?: name)) return "$name is only one part of a larger file. Choose the first part, with all others beside it."
        val here = own ?: File(link).takeIf { runCatching { java.io.FileInputStream(it).use { i -> i.read() } >= 0 }.getOrDefault(false) } ?: copy.also { checkSpace(it.parentFile!!, maxOf(fd.statSize, 0L)); fetch(context, uri, it, w) }
        val files = if (own != null) GameArchive.parts(own) else listOf(here)
        w.say("Looking inside"); val inside = GameArchive.look(files); if (w.stopped) throw InterruptedException()
        if (GameScanner.findDataDir(inside.root) == null) return GameScanner.detectOtherEngine(inside.root) ?: "There is no Unity game in $name (no “_Data” folder)."
        val info = GameScanner.scan(inside.root); if (info?.backend == Backend.IL2CPP) return HybridPrep.IL2CPP_MESSAGE
        parent.mkdirs(); checkSpace(parent, inside.bytes); val target = GameZip.folderFor(parent, GameArchive.plain(name)); var shown = 0L
        GameArchive.unpack(files, target, inside.bytes + (1L shl 20)) { done -> if (done - shown > (4L shl 20)) { shown = done; w.say("Unpacking ${Look.size(done)} of ${Look.size(inside.bytes)}", done.toFloat() / maxOf(inside.bytes, 1L)) }; !w.stopped }
        // nothing of a game that can't run is left behind
        val real = runCatching { GameScanner.scan(FileNode(target)) }.getOrNull(); if (real == null || real.blocked) { target.deleteRecursively(); return real?.findings?.firstOrNull { it.severity == Severity.BLOCKER }?.text ?: "There is no Unity game in $name." }
        runCatching { File(target, ".nomedia").createNewFile() }; return target
    }
}
