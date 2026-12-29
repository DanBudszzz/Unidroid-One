package dev.unidroid.ui

import android.app.Activity
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.graphics.Typeface
import android.net.Uri
import android.os.Bundle
import android.widget.HorizontalScrollView
import dev.unidroid.R
import dev.unidroid.hybrid.HybridPrep
import dev.unidroid.library.GameEntry
import dev.unidroid.library.GameLibrary
import dev.unidroid.patches.RepairAdvisor
import dev.unidroid.ui.Look.at
import dev.unidroid.ui.Look.column
import dev.unidroid.ui.Look.dp
import dev.unidroid.ui.Look.heading
import dev.unidroid.ui.Look.icon
import dev.unidroid.ui.Look.line
import dev.unidroid.ui.Look.muted
import dev.unidroid.ui.Look.note
import dev.unidroid.ui.Look.pad
import dev.unidroid.ui.Look.page
import dev.unidroid.ui.Look.pill
import dev.unidroid.ui.Look.row
import dev.unidroid.ui.Look.shape
import dev.unidroid.ui.Look.sheet
import dev.unidroid.ui.Look.switchRow
import dev.unidroid.ui.Look.tell
import dev.unidroid.ui.Look.text
import java.io.File

/** What went wrong, as far as it is known, and one file with everything someone needs to find out more. */
class ReportActivity : Screen() {
    private var game: GameEntry? = null
    private var whole = false
    private var log = ""

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState); val lib = GameLibrary.get(this)
        game = intent.getStringExtra(GameDetailActivity.EXTRA_ID)?.let { lib.get(it) } ?: lib.all().firstOrNull { it.lastPlayed > 0 }
        build(null); Look.background { val f = findings(); log = Reports.words(this, game); Look.onMain { if (!isDestroyed) build(f) } }
    }

    private fun root(g: GameEntry) = HybridPrep.dir(this, g)
    private fun findings(): List<RepairAdvisor.Finding> = game?.let { RepairAdvisor.analyze(Reports.tail(File(root(it), "preparation-error.json"), 16384) + "\n" + Reports.tail(File(root(it), "runner.log"), 512 shl 10)) }.orEmpty()

    private fun build(found: List<RepairAdvisor.Finding>?) {
        val g = game
        page("Report a problem", column().apply {
            addView(text(if (g != null) "About ${g.title}" else "About Unidroid", Look.Type.TITLE).pad(20, 8, 20, 4))
            if (found == null) addView(muted("Reading what was written down").pad(20, 4, 20, 8))
            else if (found.isEmpty()) addView(muted(if (g == null) "Play a game first if the problem is in one." else "The last run shows no error Unidroid knows. If something still looked wrong, share the report and say what you saw.").pad(20, 4, 20, 8))
            else found.forEach { f -> addView(row(R.drawable.ic_warning, f.summary, f.action)) }
            addView(line(pill("Share report", R.drawable.ic_share) { share() }.at(0, 48, 1f), pill("Copy", R.drawable.ic_copy, Look.Kind.SOFT) { copy() }.at(0, 48, 1f, l = 10)).at(l = 20, r = 20, t = 16))
            addView(muted("It holds what the engine and Unidroid wrote, versions, your phone's model and a picture of the last scene. No game files and no saves.").pad(20, 12, 20, 8))
            if (found != null) addView(row(R.drawable.ic_share, "Report it on GitHub", "A form opens with the rest filled in, and the report waits in Downloads.", icon(R.drawable.ic_next, getColor(R.color.muted))) { github(found) })
            addView(heading("Reports made by themselves"))
            addView(switchRow(R.drawable.ic_text, "When something goes wrong", "Unidroid puts a report with a picture into Downloads. It is never sent anywhere by itself.", Reports.byItself(this@ReportActivity)) { Reports.byItself(this@ReportActivity, it) })
            if (log.isNotEmpty()) {
                addView(pill(if (whole) "Hide what's inside" else "Show what's inside", kind = Look.Kind.PLAIN) { whole = !whole; build(found) }.at(l = 12, r = 12))
                if (whole) addView(HorizontalScrollView(this@ReportActivity).apply { background = shape(getColor(R.color.surface), dp(14).toFloat()); addView(muted(log.takeLast(40000)).apply { typeface = Typeface.MONOSPACE; textSize = 11f; setTextIsSelectable(true) }.pad(14)) }.at(l = 20, r = 20, t = 8))
            }
        })
    }

    /** The report goes into Downloads first, where the browser finds it. */
    private fun github(found: List<RepairAdvisor.Finding>) = Look.background {
        val saw = (listOfNotNull(game?.let { Play.endedBadly(this, it) }) + found.map { it.summary }).joinToString("\n")
        val f = if (HybridPrep.hasFileAccess()) runCatching { Reports.toDownloads(this, game, saw.ifEmpty { null }) }.onFailure { dev.unidroid.AppLog.e("Report", "for GitHub", it) }.getOrNull() else null
        val address = Verdict.trouble(this, game, saw)
        Look.onMain { if (!isDestroyed) sheet("Report it on GitHub") { s ->
            addView(muted(if (f != null) "The report is in Downloads › ${Reports.FOLDER.name}: “${f.name}”. Attach it in the form, so that the cause can be found." else "Say what you saw. A report from “Share report” can be attached there too.").pad(24, 0, 24, 8))
            addView(muted("GitHub asks for an account, and what you submit is public. That goes for what the ZIP holds too, such as the picture and the folder the game is in.").pad(24, 0, 24, 16))
            addView(pill("Open the form", height = 56) { s.close(); Verdict.open(this@ReportActivity, address) }.at(l = 24, r = 24))
            addView(pill("Not now", kind = Look.Kind.PLAIN, height = 56) { s.close() }.at(l = 24, t = 4, r = 24, b = 8))
        } }
    }

    private fun copy() { (getSystemService(CLIPBOARD_SERVICE) as ClipboardManager).setPrimaryClip(ClipData.newPlainText("Unidroid report", log.takeLast(200_000))); note("Copied") }

    private fun share() = Look.background {
        val r = runCatching {
            val dir = File(cacheDir, "patch-exports").apply { mkdirs() }; dir.listFiles().orEmpty().filter { System.currentTimeMillis() - it.lastModified() > 86_400_000 }.forEach { it.delete() }
            val target = File(dir, "unidroid-report-${System.currentTimeMillis()}.zip"); Reports.write(this, game, target)
            target
        }
        Look.onMain { if (!isDestroyed) r.onSuccess { sendZip(this, it, "Share report") }.onFailure { tell("The report could not be made", Look.why(it)) } }
    }

    companion object {
        fun sendZip(a: Activity, f: File, title: String) {
            val uri = Uri.Builder().scheme("content").authority(a.packageName + ".patches").appendPath(f.name).build()
            val send = Intent(Intent.ACTION_SEND).setType("application/zip").putExtra(Intent.EXTRA_STREAM, uri).apply { clipData = ClipData.newRawUri(title, uri); addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION) }
            runCatching { a.startActivity(Intent.createChooser(send, title)) }.onFailure { a.tell("Nothing to share with", Look.why(it)) }
        }
    }
}
