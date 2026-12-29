package dev.unidroid.ui

import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.os.Bundle
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.view.WindowManager
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import dev.unidroid.R
import dev.unidroid.core.Severity
import dev.unidroid.hybrid.HybridPrep
import dev.unidroid.library.Field
import dev.unidroid.library.GameEntry
import dev.unidroid.library.GameLibrary
import dev.unidroid.player.Noticed
import dev.unidroid.player.RunLog
import dev.unidroid.player.Ways
import dev.unidroid.player.Wrong
import dev.unidroid.runtime.UniversalEngine
import dev.unidroid.ui.Look.ask
import dev.unidroid.ui.Look.at
import dev.unidroid.ui.Look.column
import dev.unidroid.ui.Look.dp
import dev.unidroid.ui.Look.edgeToEdge
import dev.unidroid.ui.Look.heading
import dev.unidroid.ui.Look.icon
import dev.unidroid.ui.Look.iconButton
import dev.unidroid.ui.Look.line
import dev.unidroid.ui.Look.muted
import dev.unidroid.ui.Look.night
import dev.unidroid.ui.Look.note
import dev.unidroid.ui.Look.pad
import dev.unidroid.ui.Look.pill
import dev.unidroid.ui.Look.row
import dev.unidroid.ui.Look.shape
import dev.unidroid.ui.Look.sheet
import dev.unidroid.ui.Look.switchRow
import dev.unidroid.ui.Look.tell
import dev.unidroid.ui.Look.text
import java.io.File
import dev.unidroid.ui.Look.wide

/** One game: its card, how it is played, and what there is to know about it. */
class GameDetailActivity : Screen() {
    private lateinit var lib: GameLibrary
    private lateinit var game: GameEntry
    private var card: Card? = null
    private val watch: (Boolean) -> Unit = { big -> if (big) build() else card?.tick() }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState); lib = GameLibrary.get(this)
        game = lib.get(intent.getStringExtra(EXTRA_ID) ?: "") ?: run { finish(); return }
    }
    override fun onResume() {
        super.onResume()
        // the buttons may have been switched inside the game
        runCatching { controls().load(game.settings.keyOverlay).visible }.onSuccess { if (game.settings.keyOverlay != it) { game.settings.keyOverlay = it; lib.put(game) } }
        Preparing.watchers.add(watch); build(); lower(); if (Games.back == game.id) { Games.back = null; note("Your saves from before are back.") }; Play.comeBack(this) { build() }
    }
    override fun onPause() { Preparing.watchers.remove(watch); super.onPause() }

    private fun controls() = dev.unidroid.controls.ControlStore(dev.unidroid.controls.ControlFiles.forGame(game.id))
    private fun save() = lib.put(game)

    private fun build() {
        val g = game
        if (Preparing.running(g)) window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON) else window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        if (Preparing.wanted == g.id && Preparing.of(g) == null && Preparing.ready(this, g) == Ready.YES && hasWindowFocus()) { Play.play(this, g); return }
        val c = Card(this, g, { f -> line(iconButton(R.drawable.ic_back, "Back", f.over) { onBackPressed() }, View(this).at(0, 1, 1f), iconButton(R.drawable.ic_more, "More", f.over) { more() }).pad(4, 4, 4, 4) }, null, null); card = c
        val rest = column(); val bad = Play.endedBadly(this, g); if (bad != null) rest.addView(ended(bad)) else if (marked.isNotEmpty()) rest.addView(marked()) else if (Verdict.asks(this, g)) rest.addView(verdict())
        if (g.blocker == null) rest.addView(playing()); rest.addView(about())
        fun scroller(v: View) = ScrollView(this).apply { addView(v); isVerticalScrollBarEnabled = false; clipToPadding = false }
        val root = FrameLayout(this).apply { setBackgroundColor(getColor(R.color.ground)) }; val dark = Field.contrast(c.field.ground, -1) > 3f; val list = if (wide) scroller(rest) else scroller(column(c.view, rest))
        val y = findViewById<FrameLayout>(android.R.id.content)?.findViewWithTag<View>("list")?.scrollY ?: 0; list.tag = "list"
        if (wide) { val left = scroller(c.view).apply { setBackgroundColor(c.field.ground); isFillViewport = true }; root.addView(line(left.at(0, MATCH_PARENT, 0.44f), list.at(0, MATCH_PARENT, 0.56f)), FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT)); val over = View(this).apply { setBackgroundColor(c.field.ground) }; root.addView(over, FrameLayout.LayoutParams(MATCH_PARENT, 0)); edgeToEdge(root, !dark) { l, t, r, b -> c.beside(l); left.setPadding(0, t, 0, b); list.setPadding(0, t, r, b + dp(24)); over.layoutParams.height = t; over.requestLayout() } }
        else { val strip = View(this).apply { setBackgroundColor(c.field.ground) }; root.addView(list, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT)); root.addView(strip, FrameLayout.LayoutParams(MATCH_PARENT, 0)); var inset = 0
            edgeToEdge(root, !dark) { _, t, _, b -> inset = t; c.view.setPadding(0, t, 0, 0); list.setPadding(0, 0, 0, b + dp(24)); strip.layoutParams.height = t; strip.requestLayout() }
            list.setOnScrollChangeListener { _, _, n, _, _ -> val gone = n > c.view.height - inset - c.slant; strip.setBackgroundColor(if (gone) getColor(R.color.ground) else c.field.ground); @Suppress("DEPRECATION") window.decorView.systemUiVisibility = window.decorView.systemUiVisibility.let { v -> if (if (gone) !night else !dark) v or View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR else v and View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR.inv() } } }
        setContentView(root); if (y > 0) list.post { list.scrollTo(0, y) }
    }

    private fun ended(what: String): View = column(line(icon(R.drawable.ic_warning, getColor(R.color.warn)), text(what, Look.Type.ITEM).at(0, WRAP_CONTENT, 1f, l = 14)),
        line(pill("See what happened", kind = Look.Kind.SOFT) { Play.noted(this, game); report() }.at(WRAP_CONTENT, WRAP_CONTENT), pill("Dismiss", kind = Look.Kind.PLAIN) { Play.noted(this, game); build() }.at(WRAP_CONTENT, WRAP_CONTENT, l = 4)).at(t = 12, l = 38))
        .pad(16, 16, 16, 12).apply { background = shape(getColor(R.color.surface), dp(18).toFloat(), dp(1), getColor(R.color.outline)) }.at(l = 16, r = 16, t = 16)

    /** What the player noted from the game's menu during the last run, until it is reported or dismissed. */
    private var marked: List<Wrong> = emptyList()
    private fun marks(): List<Wrong> = RunLog.newest(HybridPrep.dir(this, game))?.takeIf { !File(it, RunLog.TOLD).exists() }?.let { r -> RunLog.read(r).marks.filter { it.player }.map { it.what }.distinct() }.orEmpty()
    private fun marked(): View = column(line(icon(R.drawable.ic_info, getColor(R.color.muted)), column(text("You noted something wrong", Look.Type.ITEM), muted(marked.joinToString(", ") { it.title } + ". Unidroid kept the log and a picture.").at(t = 2)).at(0, WRAP_CONTENT, 1f, l = 14)),
        line(pill("Report it", kind = Look.Kind.SOFT) { report() }.at(WRAP_CONTENT, WRAP_CONTENT), pill("Dismiss", kind = Look.Kind.PLAIN) { marked = emptyList(); RunLog.newest(HybridPrep.dir(this, game))?.let { runCatching { File(it, RunLog.TOLD).createNewFile() } }; build() }.at(WRAP_CONTENT, WRAP_CONTENT, l = 4)).at(t = 12, l = 38))
        .pad(16, 16, 16, 12).apply { background = shape(getColor(R.color.surface), dp(18).toFloat(), dp(1), getColor(R.color.outline)) }.at(l = 16, r = 16, t = 16)

    private fun answer(what: String) { Verdict.said(this, game, what); build() }
    private fun verdict(): View = column(line(column(text("Did it work?", Look.Type.ITEM), muted("Someone with a phone like yours may want to know.").at(t = 2)).at(0, WRAP_CONTENT, 1f), iconButton(R.drawable.ic_close, "Don't ask") { answer("don't ask") }).apply { gravity = android.view.Gravity.TOP },
        line(pill("It works", R.drawable.ic_check, Look.Kind.SOFT) { answer("works"); Verdict.tellOthers(this, game) }.at(WRAP_CONTENT, WRAP_CONTENT), pill("Not quite", kind = Look.Kind.SOFT) { answer("not quite"); report() }.at(WRAP_CONTENT, WRAP_CONTENT, l = 8)).at(t = 14))
        .pad(16, 12, 6, 16).apply { background = shape(getColor(R.color.surface), dp(18).toFloat(), dp(1), getColor(R.color.outline)) }.at(l = 16, r = 16, t = 16)

    private fun playing(): LinearLayout = column(heading("How you play")).apply {
        val s = game.settings
        addView(switchRow(R.drawable.ic_screen, "Fill the screen", "Parts of some menus may be cut off.", s.fillScreen) { s.fillScreen = it; save() })
        addView(switchRow(R.drawable.ic_tap, "A tap also presses keys", "For “press Space to continue”.", s.tapKeys) { s.tapKeys = it; save() })
        addView(switchRow(R.drawable.ic_pointer, "Finger as a mouse", "For buttons that only react once the pointer is on them.", s.fingerMouse) { s.fingerMouse = it; save() })
        addView(switchRow(R.drawable.ic_text, "Larger story text", "As large as the game's own box for it allows.", s.largerText) { s.largerText = it; save() })
        addView(switchRow(R.drawable.ic_buttons, "Buttons on the screen", "Skip, backlog, Esc and others over the picture.", s.keyOverlay) { on -> runCatching { controls().setVisible(on) }.onSuccess { s.keyOverlay = on; save() }.onFailure { tell("The buttons were not saved", Look.why(it)) }; build() })
        Ways.of(HybridPrep.dir(this@GameDetailActivity, game)).takeIf { it.any }?.let { w -> addView(row(R.drawable.ic_fix, "Runs another way", w.words().joinToString(" ") + " Tap to try the normal way again.") {
            ask("Try the normal way again?", "${game.title} didn't run well that way. If it stops again, Unidroid finds another way as before.", "Try again") { Ways.keep(HybridPrep.dir(this@GameDetailActivity, game), Ways()); build() } }) }
        val dir = HybridPrep.dir(this@GameDetailActivity, game)
        addView(row(R.drawable.ic_tune, "Low-end mode", low ?: "Less memory, faster drawing", icon(R.drawable.ic_next, getColor(R.color.muted))) { LowEndSheet.ask(this@GameDetailActivity, game) { lower() } })
        Noticed.of(dir).words().takeIf { it.isNotEmpty() }?.let { w -> addView(row(R.drawable.ic_info, "Unidroid noticed", w.joinToString(" ") + " Tap to start over.") {
            ask("Forget what Unidroid noticed?", "The next start is the normal one again, and Unidroid looks anew.", "Start over") { Noticed.forget(dir); lower() } }) }
        if (s.keyOverlay) addView(row(R.drawable.ic_layout, "Arrange the buttons", "Move, resize and choose what they do.", icon(R.drawable.ic_next, getColor(R.color.muted))) { startActivity(Intent(this@GameDetailActivity, ControlsActivity::class.java).putExtra(ControlsActivity.EXTRA_ID, game.id)) })
    }

    /** What low-end mode comes to for this game; asking for the graphics chip's name takes a moment the first time. */
    private var low: String? = null
    private fun lower() { Look.background { val t = runCatching { LowEndSheet.now(this, game) }.getOrNull(); val m = runCatching { marks() }.getOrDefault(emptyList()); Look.onMain { if (!isDestroyed) { low = t; marked = m; build() } } } }

    @Deprecated("Activity result API needs androidx; this is fine for a framework-only app.")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) { super.onActivityResult(requestCode, resultCode, data); if (resultCode == RESULT_OK && requestCode in SavesSheet.FILE..SavesSheet.FOLDER) data?.data?.let { SavesSheet.chosen(this, game, requestCode, it) { build() } } }

    private fun about(): LinearLayout = column(heading("About this game")).apply {
        val g = game; val moving = g.parts.filter { it == "E-mote" || it.startsWith("Live2D") || it == "Spine" }
        if (g.blocker == null && moving.isNotEmpty()) addView(row(R.drawable.ic_check, "Moving characters", "Made with ${moving.joinToString(" and ")}, which Unidroid plays."))
        g.parts.filter { it in TOOLS }.takeIf { it.isNotEmpty() }?.let { addView(row(R.drawable.ic_text, "Story", "Told with ${it.joinToString(" and ")}.")) }
        for (f in g.findings.filter { it.severity == Severity.WARN }) addView(row(R.drawable.ic_info, "Good to know", f.text))
        if (g.blocker == null) addView(row(R.drawable.ic_download, "Saves", SavesSheet.words(g), icon(R.drawable.ic_next, getColor(R.color.muted))) { SavesSheet.ask(this@GameDetailActivity, g) { build() } })
        val folder = HybridPrep.realPath(g.source); addView(row(R.drawable.ic_folder, "Folder", folder ?: "Outside the phone's own storage"))
        addView(muted(listOfNotNull(g.company?.ifBlank { null }, "Unity ${g.unityVersion ?: "version unknown"}", Look.size(g.sizeBytes)).joinToString("  ·  ")).pad(20, 12, 20, 8))
    }

    // ---- what is rarely needed ----------------------------------------------------------------------------------

    private fun more() = sheet(game.title) { s ->
        fun entry(icon: Int, title: String, support: String? = null, tint: Int = getColor(R.color.text), action: () -> Unit) = addView(row(icon, title, support, tint = tint) { s.close(); action() })
        entry(R.drawable.ic_edit, "Rename") { rename() }
        if (game.blocker == null) {
            if (HybridPrep.runnerJson(this@GameDetailActivity, game).isFile && !Preparing.running(game)) entry(R.drawable.ic_refresh, "Convert again", "If the game looks wrong. Your saves stay.") { Preparing.start(this@GameDetailActivity, game) }
            entry(R.drawable.ic_fix, "Patches for this game", PatchesActivity.summary(this@GameDetailActivity, game)) { startActivity(Intent(this@GameDetailActivity, PatchesActivity::class.java).putExtra(PatchesActivity.EXTRA_ID, game.id)) }
            HybridPrep.runnerChoices(this@GameDetailActivity).let { all -> if (all.size > 1) entry(R.drawable.ic_engine, "Engine", all.firstOrNull { it.first == HybridPrep.runnerPackage(this@GameDetailActivity, game) }?.second) { engine(all) } }
            if (game.lastPlayed > 0) entry(R.drawable.ic_check, "Tell others it works") { Verdict.tellOthers(this@GameDetailActivity, game) }
            entry(R.drawable.ic_share, "Report a problem") { report() }
        }
        entry(R.drawable.ic_trash, "Remove from library", tint = getColor(R.color.bad)) { remove() }
    }

    private fun report() = startActivity(Intent(this, ReportActivity::class.java).putExtra(EXTRA_ID, game.id))

    private fun rename() {
        val input = EditText(this).apply { setText(game.title); setSingleLine(); setSelection(text.length) }
        AlertDialog.Builder(this).setTitle("Rename").setView(FrameLayout(this).apply { pad(20, 8, 20, 0); addView(input) }).setPositiveButton("Save") { _, _ -> input.text.toString().trim().takeIf { it.isNotEmpty() }?.let { game.title = it; save(); build() } }.setNegativeButton("Cancel", null).show()
    }

    private fun engine(all: List<Pair<String, String>>) {
        val now = all.indexOfFirst { it.first == HybridPrep.runnerPackage(this, game) }
        AlertDialog.Builder(this).setTitle("Engine").setSingleChoiceItems(all.map { (id, label) -> label + when (HybridPrep.fit(this, id, game)) { UniversalEngine.Fit.EXACT -> "\nThe game's own version"; UniversalEngine.Fit.BRIDGED -> "\nFits the game to itself"; UniversalEngine.Fit.NONE -> "\nCan't run this game" } }.toTypedArray(), now) { d, i ->
            d.dismiss(); if (i != now) { HybridPrep.setRunnerPackage(this, game, all[i].first); build(); note("The next start converts the game for this engine.") }
        }.setNegativeButton("Cancel", null).show()
    }

    private fun remove() {
        var keep = true; val g = game
        ask("Remove ${g.title}?", "What Unidroid converted is deleted. The game's own folder stays on your phone.", "Remove", danger = true, more = switchRow(0, "Keep my saves", "They are there again if you add the game again.", keep) { keep = it }.pad(24, 10, 24, 10)) {
            Look.background { runCatching { Games.remove(applicationContext, g, keep) }.onFailure { dev.unidroid.AppLog.e("Remove", g.title, it) }; Look.onMain { finish() } }
        }
    }

    companion object { const val EXTRA_ID = "id"; private val TOOLS = setOf("Naninovel", "Fungus", "Utage", "Yarn Spinner", "ink", "Dialogue System") }
}
