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
import dev.unidroid.player.RunLog
import dev.unidroid.player.Wrong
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
    private var case: Reports.Case? = null
    /** Chosen here for a game that has no log of a run yet. */
    private var said: Wrong? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState); val lib = GameLibrary.get(this)
        game = intent.getStringExtra(GameDetailActivity.EXTRA_ID)?.let { lib.get(it) } ?: lib.all().firstOrNull { it.lastPlayed > 0 }
        build(null); read()
    }
    private fun read(then: () -> Unit = {}) = Look.background { val k = game?.let { Reports.Case(this, it, said) }; val f = findings(k); val w = Reports.words(this, game); Look.onMain { if (!isDestroyed) { case = k; log = w; build(f); then() } } }

    private fun findings(k: Reports.Case?): List<RepairAdvisor.Finding> = game?.let { RepairAdvisor.analyze(Reports.tail(File(HybridPrep.dir(this, it), "preparation-error.json"), 16384) + "\n" + (k?.engine ?: "")) }.orEmpty()

    private fun build(found: List<RepairAdvisor.Finding>?) {
        val g = game; val run = case?.run; val what = case?.what
        page("Report a problem", column().apply {
            addView(text(if (g != null) "About ${g.title}" else "About Unidroid", Look.Type.TITLE).pad(20, 8, 20, 4))
            if (found == null) addView(muted("Reading what was written down").pad(20, 4, 20, 8))
            else if (g == null) addView(muted("Play a game first if the problem is in one.").pad(20, 4, 20, 8))
            else if (run != null) addView(muted("Its last run was ${Look.ago(run.began).replaceFirstChar { it.lowercase() }} and took ${RunLog.long(run.seconds)}. Unidroid wrote down what happened in it.").pad(20, 4, 20, 8))
            if (run?.muted == true) addView(row(R.drawable.ic_sound, "The phone was silent", "Its media volume was at 0 during the whole run."))
            found?.forEach { f -> addView(row(R.drawable.ic_warning, f.summary, f.action)) }
            if (found != null && g != null) addView(row(R.drawable.ic_info, "What was wrong?", what?.title ?: "Say it here, so that the report shows where to look.", icon(R.drawable.ic_next, getColor(R.color.muted))) { ask() })
            addView(line(pill("Share report", R.drawable.ic_share) { share() }.at(0, 48, 1f), pill("Copy", R.drawable.ic_copy, Look.Kind.SOFT) { copy() }.at(0, 48, 1f, l = 10)).at(l = 20, r = 20, t = 16))
            addView(muted("It holds what the engine and Unidroid wrote, versions, your phone's model and a picture of the last scene. No game files and no saves.").pad(20, 12, 20, 8))
            if (found != null) addView(row(R.drawable.ic_share, "Report it on GitHub", "A form opens with the rest filled in, and the report waits in Downloads.", icon(R.drawable.ic_next, getColor(R.color.muted))) { if (g != null && what == null) ask { github() } else github() })
            addView(heading("Reports made by themselves"))
            addView(switchRow(R.drawable.ic_text, "When something goes wrong", "Unidroid puts a report with a picture into Downloads. It is never sent anywhere by itself.", Reports.byItself(this@ReportActivity)) { Reports.byItself(this@ReportActivity, it) })
            if (log.isNotEmpty()) {
                addView(pill(if (whole) "Hide what's inside" else "Show what's inside", kind = Look.Kind.PLAIN) { whole = !whole; build(found) }.at(l = 12, r = 12))
                if (whole) addView(HorizontalScrollView(this@ReportActivity).apply { background = shape(getColor(R.color.surface), dp(14).toFloat()); addView(muted(log.take(40000)).apply { typeface = Typeface.MONOSPACE; textSize = 11f; setTextIsSelectable(true) }.pad(14)) }.at(l = 20, r = 20, t = 8))
            }
        })
    }

    /** What the player says goes into the log of the run it is about. */
    private fun ask(then: () -> Unit = {}) = sheet("What was wrong?") { s ->
        for ((w, icon) in listOf(Wrong.PICTURE to R.drawable.ic_screen, Wrong.SOUND to R.drawable.ic_sound, Wrong.SLOW to R.drawable.ic_slow, Wrong.TEXT to R.drawable.ic_text, Wrong.TOUCH to R.drawable.ic_tap, Wrong.STOPS to R.drawable.ic_warning, Wrong.OTHER to R.drawable.ic_more))
            addView(row(icon, w.title, trailing = if (w == case?.what) icon(R.drawable.ic_check) else null) {
                s.close(); val folder = case?.folder; said = w
                Look.background { if (folder != null && w != case?.what) RunLog.add(folder, RunLog.mark(w, "player", null, "said afterwards")); read(then) }
            })
    }

    /** The report goes into Downloads first, where the browser finds it. */
    private fun github() = Look.background {
        val g = game; val k = case; val ended = g?.let { Play.endedBadly(this, it) }
        val f = if (HybridPrep.hasFileAccess()) runCatching { Reports.toDownloads(this, g, ended) }.onFailure { dev.unidroid.AppLog.e("Report", "for GitHub", it) }.getOrNull() else null
        val address = Verdict.trouble(this, g, k, ended ?: "")
        Look.onMain { if (!isDestroyed) sheet("Report it on GitHub") { s ->
            addView(muted(if (f != null) "The report is in Downloads › ${Reports.FOLDER.name}: “${f.name}”. Attach it in the form, so that the cause can be found." else "Say what you saw. A report from “Share report” can be attached there too.").pad(24, 0, 24, 8))
            addView(muted("GitHub asks for an account, and what you submit is public. That goes for what the ZIP holds too, such as the picture and the folder the game is in.").pad(24, 0, 24, 16))
            addView(pill("Open the form", height = 56) { s.close(); told(k); Verdict.open(this@ReportActivity, address) }.at(l = 24, r = 24))
            if (g != null) addView(pill("See what others reported", kind = Look.Kind.SOFT, height = 56) { Verdict.open(this@ReportActivity, Verdict.known(g)) }.at(l = 24, t = 8, r = 24))
            addView(pill("Not now", kind = Look.Kind.PLAIN, height = 56) { s.close() }.at(l = 24, t = 4, r = 24, b = 8))
        } }
    }
    /** The game's page needn't offer it any more. */
    private fun told(k: Reports.Case?) { k?.folder?.let { runCatching { File(it, RunLog.TOLD).createNewFile() } } }

    private fun copy() { (getSystemService(CLIPBOARD_SERVICE) as ClipboardManager).setPrimaryClip(ClipData.newPlainText("Unidroid report", log.take(200_000))); note("Copied") }

    private fun share() = Look.background {
        val r = runCatching {
            val dir = File(cacheDir, "patch-exports").apply { mkdirs() }; dir.listFiles().orEmpty().filter { System.currentTimeMillis() - it.lastModified() > 86_400_000 }.forEach { it.delete() }
            val target = File(dir, "unidroid-report-${System.currentTimeMillis()}.zip"); Reports.write(this, game, target)
            target
        }
        Look.onMain { if (!isDestroyed) r.onSuccess { told(case); sendZip(this, it, "Share report") }.onFailure { tell("The report could not be made", Look.why(it)) } }
    }

    companion object {
        fun sendZip(a: Activity, f: File, title: String) {
            val uri = Uri.Builder().scheme("content").authority(a.packageName + ".patches").appendPath(f.name).build()
            val send = Intent(Intent.ACTION_SEND).setType("application/zip").putExtra(Intent.EXTRA_STREAM, uri).apply { clipData = ClipData.newRawUri(title, uri); addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION) }
            runCatching { a.startActivity(Intent.createChooser(send, title)) }.onFailure { a.tell("Nothing to share with", Look.why(it)) }
        }
    }
}
