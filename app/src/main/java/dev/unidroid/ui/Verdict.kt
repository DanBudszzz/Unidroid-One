package dev.unidroid.ui

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import dev.unidroid.hybrid.HybridPrep
import dev.unidroid.library.GameEntry
import dev.unidroid.library.GameLibrary
import dev.unidroid.player.LowEnd
import dev.unidroid.ui.Look.at
import dev.unidroid.ui.Look.muted
import dev.unidroid.ui.Look.pad
import dev.unidroid.ui.Look.pill
import dev.unidroid.ui.Look.sheet
import dev.unidroid.ui.Look.tell
import dev.unidroid.updates.Fixes
import java.io.File
import java.net.URLEncoder

/**
 * "Did it work?", asked once about a game that was really played, and the forms on GitHub where others find the answer.
 * A form opens in the browser with what Unidroid knows filled in. Unidroid itself sends nothing.
 */
object Verdict {
    /** How long the game was on the screen, all in all (seconds); the game's own process adds to it. */
    const val PLAYED = "played.txt"
    private const val SAID = "said.txt"
    /** Before that hardly more than the menu was seen. */
    const val ENOUGH = 300L

    fun played(dir: File) = runCatching { File(dir, PLAYED).readText().trim().toLong() }.getOrDefault(0L)
    fun add(dir: File, seconds: Long) { if (seconds > 0) runCatching { File(dir, PLAYED).writeText("${played(dir) + seconds}") } }
    /** After a bad end a game has to run for a while again before anyone is asked. */
    fun startOver(dir: File) { File(dir, PLAYED).delete() }
    fun asks(dir: File) = played(dir) >= ENOUGH && !File(dir, SAID).exists()
    /** [what]: "works", "not quite" or "don't ask". */
    fun said(dir: File, what: String) { runCatching { dir.mkdirs(); File(dir, SAID).writeText(what) } }

    fun asks(c: Context, g: GameEntry) = g.blocker == null && asks(g.dir(GameLibrary.get(c))) && Play.endedBadly(c, g) == null
    fun said(c: Context, g: GameEntry, what: String) = said(g.dir(GameLibrary.get(c)), what)

    // ---- the forms (.github/ISSUE_TEMPLATE in the public repository) -------------------------------------------------------

    /** The address of a form with its fields filled in; empty ones are left out, and long ones cut so that a browser takes the address. */
    fun form(template: String, vararg fields: Pair<String, String>) = "https://github.com/${Fixes.REPO}/issues/new?template=$template.yml" +
        fields.filter { it.second.isNotBlank() }.joinToString("") { (k, v) -> "&$k=" + URLEncoder.encode(v.trim().take(1200), "UTF-8").replace("+", "%20") }

    private fun phone(): String { val maker = Build.MANUFACTURER.replaceFirstChar { it.uppercase() }; return if (Build.MODEL.startsWith(maker, true)) Build.MODEL else "$maker ${Build.MODEL}" }
    private fun version(c: Context) = Fixes.version(c, runCatching { c.packageManager.getPackageInfo(c.packageName, 0).versionName }.getOrNull() ?: "?")

    fun works(c: Context, g: GameEntry) = form("game-works", "title" to "${g.title} works", "game" to g.title, "phone" to "${phone()}, ${LowEnd.chipName(LowEnd.phone(c).chip)}",
        "lowend" to if (LowEnd.plan(c, g.settings.lowEnd, HybridPrep.dir(c, g)).level > 0) "On" else "Off", "unity" to (g.unityVersion ?: ""), "version" to version(c))
    fun trouble(c: Context, g: GameEntry?, saw: String) = form("game", "title" to (g?.title ?: "Unidroid"), "game" to (g?.let { "${it.title} (Unity ${it.unityVersion ?: "version unknown"})" } ?: "None, it is about the app itself"),
        "more" to saw, "phone" to "${phone()}, ${LowEnd.chipName(LowEnd.phone(c).chip)}, Android ${Build.VERSION.RELEASE}, Unidroid ${version(c)}")

    fun open(a: Activity, address: String) = runCatching { a.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(address))) }.onFailure { a.tell("No browser found", "The form is a page on GitHub: github.com/${Fixes.REPO}, under Issues.") }

    fun tellOthers(a: Activity, g: GameEntry) = a.sheet("Tell others it works") { s ->
        addView(a.muted("A form opens in your browser. The game, your phone and the versions are filled in already; you say how far you got and submit it. GitHub asks for an account, and what you submit is public.").pad(24, 0, 24, 16))
        addView(a.pill("Open the form", height = 56) { s.close(); Look.background { val u = works(a, g); Look.onMain { if (!a.isDestroyed) open(a, u) } } }.at(l = 24, r = 24))
        addView(a.pill("Not now", kind = Look.Kind.PLAIN, height = 56) { s.close() }.at(l = 24, t = 4, r = 24, b = 8))
    }
}
