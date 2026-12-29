package dev.unidroid.ui

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ValueAnimator
import android.app.Activity
import android.app.ActivityManager
import android.app.ApplicationExitInfo
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import dev.unidroid.AppLog
import dev.unidroid.R
import dev.unidroid.hybrid.HybridPrep
import dev.unidroid.library.GameEntry
import dev.unidroid.library.GameLibrary
import dev.unidroid.player.GameActivity
import dev.unidroid.player.Rescue
import dev.unidroid.player.RunLog
import dev.unidroid.player.Trouble
import dev.unidroid.player.Ways
import dev.unidroid.ui.Look.ask
import dev.unidroid.ui.Look.muted
import dev.unidroid.ui.Look.night
import dev.unidroid.ui.Look.pad
import dev.unidroid.ui.Look.at
import dev.unidroid.ui.Look.pill
import dev.unidroid.ui.Look.sheet
import dev.unidroid.ui.Look.tell
import java.io.File

/** From "Continue" to the running game. */
object Play {
    fun play(a: Activity, g: GameEntry) {
        if (!HybridPrep.hasFileAccess()) { access(a, "Unidroid plays ${g.title} from its own folder on your phone. For that, Android asks you to allow access to files."); return }
        when (Preparing.ready(a, g)) {
            Ready.YES -> start(a, g)
            Ready.NEW, Ready.AGAIN -> { Preparing.wanted = g.id; Preparing.start(a, g) }
            Ready.NO_ENGINE -> a.tell("No engine inside", "This copy of Unidroid was built without its engine. Install the full app.")
            Ready.NEVER -> a.tell("${g.title} can't run here", g.blocker ?: "")
        }
    }

    fun access(a: Activity, why: String) = a.sheet("Allow access to files") { s ->
        addView(a.muted(why).pad(24, 0, 24, 16))
        addView(a.pill("Open Android's settings", height = 56) {
            s.close()
            if (Build.VERSION.SDK_INT >= 30) runCatching { a.startActivity(Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION, Uri.parse("package:${a.packageName}"))) }.onFailure { a.startActivity(Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION)) }
            else a.requestPermissions(arrayOf(android.Manifest.permission.READ_EXTERNAL_STORAGE, android.Manifest.permission.WRITE_EXTERNAL_STORAGE), 2)
        }.at(l = 24, r = 24, b = 8))
    }

    /** [again]: the game stopped by itself and starts another way at once; so many ways were tried. Its colour is there already then. */
    private fun start(a: Activity, g: GameEntry, again: Int = 0) {
        Preparing.wanted = null; val shown = Art.of(a, g, a.night); var intent: Result<Intent>? = null; var covered = false
        val root = a.window.decorView as ViewGroup; val wipe = root.findViewWithTag<Wipe>(COVER) ?: Wipe(a, shown.field.ground).also { it.tag = COVER; root.addView(it, FrameLayout.LayoutParams(-1, -1)) }
        fun go() {
            val r = intent ?: return; if (!covered) return
            r.onSuccess { i ->
                g.lastPlayed = System.currentTimeMillis(); GameLibrary.get(a).put(g); File(g.dir(GameLibrary.get(a)), RUNNING).apply { parentFile?.mkdirs() }.writeText("${g.lastPlayed}")
                val field = shown.field
                runCatching { a.startActivity(i.putExtra(GameActivity.CARD, intArrayOf(field.ground, field.over, field.quiet)).putExtra(GameActivity.ART, (shown.picture ?: shown.icon)?.path).putExtra(GameActivity.ART_DIR, Art.dir(a, g.id).path).putExtra(GameActivity.AGAIN, again)) }
                    .onFailure { root.removeView(wipe); a.tell("${g.title} didn't start", Look.why(it)) }
                @Suppress("DEPRECATION") a.overridePendingTransition(0, 0); Look.later(1500) { root.removeView(wipe) }
            }.onFailure { AppLog.e("Play", g.title, it); root.removeView(wipe); a.tell("${g.title} didn't start", Look.why(it)) }
        }
        Look.background {
            if (HybridPrep.changed(a, g)) { Look.onMain { root.removeView(wipe); Preparing.wanted = g.id; Preparing.start(a, g) }; return@background }
            intent = runCatching { HybridPrep.launchIntent(a, g) }; Look.onMain { go() }
        }
        if (!Look.moves || again > 0) { wipe.share = 1f; covered = true } else ValueAnimator.ofFloat(0f, 1f).apply { duration = 420; interpolator = Look.EASE; addUpdateListener { wipe.share = it.animatedValue as Float }
            addListener(object : AnimatorListenerAdapter() { override fun onAnimationEnd(x: Animator) { covered = true; go() } }); start() }
    }

    // ---- when a game ended by itself --------------------------------------------------------------------------

    /** There while a game runs: when it began, and when its first scene was there. The game takes it away when it is closed as it should be. */
    const val RUNNING = "running"
    /** What the library has to say about the last run, until someone read it. */
    private const val ENDED = "ended.txt"
    private const val COVER = "cover"
    /** Up to this long after the first scene a stop counts as "it doesn't start" (ms): it will happen again, and nothing was played yet. */
    private const val START = 90_000L

    /** A game was running when the library was seen last: what became of it comes first. */
    fun unfinished(a: Context) = GameLibrary.get(a).all().any { marks(a, it).isFile }
    private fun marks(a: Context, g: GameEntry) = File(g.dir(GameLibrary.get(a)), RUNNING)
    fun alive(a: Context) = runCatching { (a.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager).runningAppProcesses.orEmpty().any { it.processName == "${a.packageName}:game" } }.getOrDefault(false)

    /**
     * To be called when the library or a game's page is seen again. If a game stopped by itself, what it was doing decides what
     * is done differently (player/Rescue.kt); one that didn't even get going starts again at once. [then]: the page has news.
     */
    fun comeBack(a: Activity, then: () -> Unit) {
        val g = GameLibrary.get(a).all().firstOrNull { marks(a, it).isFile } ?: return
        val dir = HybridPrep.dir(a, g); val began = marks(a, g).let { m -> runCatching { m.readLines().first().toLong() }.getOrNull() ?: m.lastModified() }
        fun fresh(name: String) = File(dir, name).takeIf { it.isFile && it.lastModified() >= began - 2000 }
        val noted = fresh(GameActivity.STOPPED) != null || fresh(GameActivity.WISH) != null
        val root = a.window.decorView as ViewGroup
        // no look at the library in between when the game is about to start again
        if (noted && root.findViewWithTag<View>(COVER) == null) root.addView(Wipe(a, Art.of(a, g, a.night).field.ground).apply { tag = COVER; share = 1f }, FrameLayout.LayoutParams(-1, -1))
        fun uncover() { root.findViewWithTag<View>(COVER)?.let { root.removeView(it) } }
        Look.background {
            var n = 0; while (alive(a) && n++ < (if (noted) 25 else 3)) Thread.sleep(120)
            if (alive(a)) { Look.onMain { uncover() }; return@background }
            runCatching { Reports.due(a) }; runCatching { dev.unidroid.library.Saves.keep(a, g) }
            val r = runCatching { settle(a, g, dir, began, ::fresh) }.onFailure { AppLog.e("Play", "after ${g.title}", it) }.getOrNull()
            Look.onMain { if (a.isDestroyed) return@onMain; if (r != null && r > 0) start(a, g, r) else { uncover(); if (r != null) then() } }
        }
    }

    /** Works out what happened and what to do; the number of the next try if it should start again now, 0 if there is something to say, null if all is well. */
    private fun settle(a: Context, g: GameEntry, dir: File, began: Long, fresh: (String) -> File?): Int? {
        val mark = marks(a, g); val scene = runCatching { mark.readLines()[1].toLong() }.getOrNull(); val wish = fresh(GameActivity.WISH)?.readText()
        val stopped = fresh(GameActivity.STOPPED); val stuck = fresh(GameActivity.STUCK); val exit = if (Build.VERSION.SDK_INT >= 30) lastExit(a, began) else null
        RunLog.newest(dir)?.let { finish(it, exit) }
        var words: String; val sure: Boolean
        val trouble = when {
            wish == "picture" -> { sure = true; words = ""; Trouble(Trouble.Kind.PICTURE) }
            wish == "stuck" -> { sure = true; words = "It stopped answering."; Trouble.stuck(stuck?.readText() ?: "") }
            stopped != null -> { sure = scene == null || stopped.lastModified() - scene < START; words = "It stopped by itself."; Trouble.stopped(stopped.readText()) }
            Build.VERSION.SDK_INT >= 30 && exit != null && exit.reason == ApplicationExitInfo.REASON_LOW_MEMORY && exit.importance <= ActivityManager.RunningAppProcessInfo.IMPORTANCE_VISIBLE -> { sure = scene == null || exit.timestamp - scene < START; words = "Android closed it to free memory. Closing other apps first can help."; Trouble(Trouble.Kind.MEMORY) }
            Build.VERSION.SDK_INT >= 30 && exit != null && (exit.reason == ApplicationExitInfo.REASON_CRASH || exit.reason == ApplicationExitInfo.REASON_CRASH_NATIVE) -> { sure = scene == null || exit.timestamp - scene < START; words = "It stopped by itself."; Trouble(Trouble.Kind.STOPPED) }
            Build.VERSION.SDK_INT >= 30 && exit != null && exit.reason == ApplicationExitInfo.REASON_ANR -> { sure = false; words = "It stopped answering."; Trouble(Trouble.Kind.STUCK) }
            else -> { mark.delete(); return null }
        }
        // what it did is kept for a report; the files themselves must not count twice
        for (f in listOfNotNull(stopped, stuck)) runCatching { f.copyTo(File(dir, "last-${f.name}"), overwrite = true); f.delete() }; File(dir, GameActivity.WISH).delete(); mark.delete()
        mark.parentFile?.let { Verdict.startOver(it) }
        val had = Ways.of(dir); val next = Rescue.next(had, trouble, sure)
        if (next != null) Ways.keep(dir, Ways(next.left, next.slow, next.off, next.seen, next.tries, dev.unidroid.updates.Fixes.version(a, HybridPrep.appVersion(a))))
        AppLog.w("Rescue", "${g.title}: ${trouble.kind} in ${trouble.loop ?: trouble.functions.firstOrNull() ?: trouble.library}, sure $sure; ${next?.text()?.replace('\n', ' ') ?: "nothing left to try"}")
        val changed = next != null && next.tries > had.tries; (trouble.functions.firstOrNull() ?: trouble.library)?.let { p -> RunLog.newest(dir)?.let { RunLog.add(it, "place $p") } }
        // the first time tells most: later on the game already runs some other way
        val report = Reports.automatic(a, g, trouble.kind.name.lowercase(), if (trouble.kind == Trouble.Kind.PICTURE) "The picture looked wrong or stayed empty." else words); val where = if (report != null) " A report about it is in Downloads, in “${Reports.FOLDER.name}”." else ""
        if (sure && changed) return next!!.tries
        File(mark.parentFile, ENDED).writeText(when {
            trouble.kind == Trouble.Kind.PICTURE -> "There is no other way left to draw it. A report can help to fix that for every game like it."
            changed -> "$words Unidroid changed how it runs this game, so that it doesn't happen there again."
            next == null -> "$words Unidroid has tried every other way it knows. A report can help to fix that for every game like it."
            else -> "$words If it happens at the same place again, Unidroid plays around it."
        } + where)
        return 0
    }

    /** The run ended without a word of its own: Android knows more. */
    private fun finish(run: File, exit: ApplicationExitInfo?) {
        val r = RunLog.read(run); if (r.end != null) return
        if (Build.VERSION.SDK_INT < 30 || exit == null) { RunLog.add(run, r.began, "ended without a reason that Android knows", File(run, RunLog.FILE).lastModified()); return }
        val how = when (exit.reason) { ApplicationExitInfo.REASON_CRASH -> "with an error"; ApplicationExitInfo.REASON_CRASH_NATIVE -> "with an error in machine code"; ApplicationExitInfo.REASON_ANR -> "because it stopped answering"; ApplicationExitInfo.REASON_LOW_MEMORY -> "because Android needed the memory"
            ApplicationExitInfo.REASON_SIGNALED -> "by signal ${exit.status}"; ApplicationExitInfo.REASON_EXIT_SELF -> "by its own doing, code ${exit.status}"; ApplicationExitInfo.REASON_USER_REQUESTED, ApplicationExitInfo.REASON_USER_STOPPED -> "from outside, by the player"; else -> "by Android, reason ${exit.reason}" }
        RunLog.add(run, r.began, "ended $how, with ${exit.rss shr 10} MB in use${exit.description?.takeIf { it.isNotBlank() }?.let { " ($it)" } ?: ""}", exit.timestamp)
        if (exit.reason == ApplicationExitInfo.REASON_ANR) runCatching { exit.traceInputStream?.use { s -> File(run, "threads.txt").outputStream().use { o -> val b = ByteArray(1 shl 16); var n = 0; while (n < 1 shl 20) { val k = s.read(b); if (k < 0) break; o.write(b, 0, k); n += k } } } }
    }

    private fun lastExit(a: Context, began: Long): ApplicationExitInfo? = if (Build.VERSION.SDK_INT < 30) null else runCatching {
        (a.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager).getHistoricalProcessExitReasons(a.packageName, 0, 8).firstOrNull { it.processName == "${a.packageName}:game" && it.timestamp >= began } }.getOrNull()

    /** In words, if the game stopped by itself the last time. */
    fun endedBadly(context: Context, g: GameEntry): String? = runCatching { File(g.dir(GameLibrary.get(context)), ENDED).takeIf { it.isFile }?.readText() }.getOrNull()
    fun noted(context: Context, g: GameEntry) { File(g.dir(GameLibrary.get(context)), ENDED).delete() }
}
