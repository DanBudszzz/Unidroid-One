package dev.unidroid.ui

import android.app.Activity
import android.content.Intent
import android.net.Uri
import dev.unidroid.AppLog
import dev.unidroid.R
import dev.unidroid.hybrid.HybridPrep
import dev.unidroid.io.FileNode
import dev.unidroid.io.SafNode
import dev.unidroid.library.GameEntry
import dev.unidroid.library.Saves
import dev.unidroid.ui.Look.ask
import dev.unidroid.ui.Look.muted
import dev.unidroid.ui.Look.note
import dev.unidroid.ui.Look.pad
import dev.unidroid.ui.Look.row
import dev.unidroid.ui.Look.sheet
import dev.unidroid.ui.Look.tell
import java.io.File

/** A game's saves: a copy of them, earlier ones, and those from a PC. */
object SavesSheet {
    const val FILE = 11; const val FOLDER = 12

    fun words(g: GameEntry): String = Saves.points(g).let { p -> if (p.isEmpty()) "Copied by themselves after each time you play." else "Copied by themselves, the last time ${Look.ago(p[0].lastModified())}." }

    fun ask(a: Activity, g: GameEntry, then: () -> Unit) = a.sheet("Saves") { s ->
        fun entry(icon: Int, title: String, support: String, action: () -> Unit) = addView(a.row(icon, title, support) { s.close(); if (Play.alive(a)) a.tell("Close the game first", "While a game runs, its saves can't be changed.") else action() })
        entry(R.drawable.ic_download, "Put a copy into Downloads", "For another phone, or to be on the safe side.") { copy(a, g) }
        val p = Saves.points(g); if (p.isNotEmpty()) entry(R.drawable.ic_undo, "Go back to earlier saves", if (p.size == 1) "One copy, from ${Look.ago(p[0].lastModified())}." else "${p.size} copies, the oldest from ${Look.ago(p.last().lastModified())}.") { earlier(a, g, then) }
        entry(R.drawable.ic_zip, "Bring in a file", "A copy from Unidroid, or the PC's saves as a ZIP.") { pick(a, Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("*/*"), FILE) }
        entry(R.drawable.ic_folder, "Bring in a folder", "The PC's save folder, copied to this phone.") { pick(a, Intent(Intent.ACTION_OPEN_DOCUMENT_TREE).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION), FOLDER) }
        addView(a.muted("On a PC most games save in\nC:\\Users\\you\\AppData\\LocalLow\\${g.company?.ifBlank { null } ?: "maker"}\\${g.product.ifEmpty { g.title }}\nSome use the registry instead: export HKEY_CURRENT_USER\\Software\\${g.company?.ifBlank { null } ?: "maker"} as a .reg file and put it in the same ZIP.").pad(24, 12, 24, 4))
    }.let { }

    @Suppress("DEPRECATION") private fun pick(a: Activity, i: Intent, what: Int) { runCatching { a.startActivityForResult(i, what) }.onFailure { a.tell("No file picker", "This phone has no app for choosing files.") } }

    private fun copy(a: Activity, g: GameEntry) = Look.background { val r = runCatching { Saves.toDownloads(a, g) }; Look.onMain { if (!a.isDestroyed) r.onSuccess { a.tell("The copy is in Downloads", "${Saves.DOWNLOADS.name}/${it.name}\n\nOn another phone, choose “Bring in a file” on this game's page.") }.onFailure { a.tell("There is no copy", Look.why(it)) } } }

    private fun earlier(a: Activity, g: GameEntry, then: () -> Unit) = a.sheet("Earlier saves") { s ->
        for (f in Saves.points(g)) addView(a.row(R.drawable.ic_undo, java.text.DateFormat.getDateTimeInstance(java.text.DateFormat.MEDIUM, java.text.DateFormat.SHORT).format(java.util.Date(f.lastModified())), "${Look.ago(f.lastModified())}, ${Look.size(f.length())}") { s.close()
            a.ask("Go back to these saves?", "Everything you played in ${g.title} since then is undone. What is here now is copied first.", "Go back") { work(a, then) { Saves.keep(a, g); Saves.bring(a, g, f); "The saves are back" } } })
    }.let { }

    fun chosen(a: Activity, g: GameEntry, what: Int, uri: Uri, then: () -> Unit) = work(a, then) {
        val name: String
        val n = if (what == FOLDER) { val path = HybridPrep.realPath(uri.toString())?.let { File(it) }?.takeIf { it.isDirectory }; val node = if (path != null) FileNode(path) else SafNode.fromTree(a.contentResolver, uri); Saves.bringPc(a, g, node, node.name) }
        else { name = Games.name(a, uri); val copy = File(a.cacheDir, "saves-in"); try {
            a.contentResolver.openInputStream(uri)!!.use { i -> copy.outputStream().use { i.copyTo(it) } }
            if (Saves.isOwn(copy)) { Saves.keep(a, g); Saves.bring(a, g, copy) } else Saves.opened(copy, name, a.cacheDir) { Saves.bringPc(a, g, it, dev.unidroid.io.GameArchive.plain(name)) } } finally { copy.delete() } }
        if (n == 1) "One save was brought in" else "$n files and settings were brought in"
    }

    private fun work(a: Activity, then: () -> Unit, what: () -> String) = Look.background { val r = runCatching(what); Look.onMain { if (!a.isDestroyed) { r.onSuccess { then(); a.note(it) }.onFailure { AppLog.e("Saves", "not brought in", it); a.tell("The saves could not be brought in", Look.why(it)) } } } }
}
