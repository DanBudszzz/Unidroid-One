package dev.unidroid.ui

import android.app.Activity
import android.content.Intent
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import dev.unidroid.R
import dev.unidroid.library.Field
import dev.unidroid.library.GameEntry
import dev.unidroid.library.GameLibrary
import dev.unidroid.ui.Look.at
import dev.unidroid.ui.Look.column
import dev.unidroid.ui.Look.dp
import dev.unidroid.ui.Look.edgeToEdge
import dev.unidroid.ui.Look.icon
import dev.unidroid.ui.Look.iconButton
import dev.unidroid.ui.Look.line
import dev.unidroid.ui.Look.muted
import dev.unidroid.ui.Look.night
import dev.unidroid.ui.Look.note
import dev.unidroid.ui.Look.pad
import dev.unidroid.ui.Look.pill
import dev.unidroid.ui.Look.space
import dev.unidroid.ui.Look.text
import dev.unidroid.ui.Look.wide

/** The library. It opens on the card of the story someone left; everything else is below. */
class MainActivity : Screen() {
    private var card: Card? = null
    private val tiles = HashMap<String, TextView>()
    private var seen = ""
    private val watch: (Boolean) -> Unit = { big -> if (big) build(true) else tick() }

    private var fresh = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState); fresh = savedInstanceState == null
        window.setBackgroundDrawableResource(R.color.ground)   // the sign's ground was only for the moment the app opens
        // the engine ships inside the app: unpacked once, before the first game needs it
        Look.background { runCatching { dev.unidroid.hybrid.HybridPrep.ensureEngine(applicationContext) }.onFailure { dev.unidroid.AppLog.e("Engine", "built-in engine", it) }; Look.onMain { if (!isDestroyed) build(false) }
            if (dev.unidroid.hybrid.HybridPrep.hasFileAccess() && runCatching { Art.catchUp(applicationContext) }.getOrDefault(false)) Look.onMain { if (!isDestroyed) build(true) }
            if (dev.unidroid.hybrid.HybridPrep.hasFileAccess() && runCatching { Games.lookAgain(applicationContext) }.getOrDefault(false)) Look.onMain { if (!isDestroyed) build(true) }
            if (!Play.alive(applicationContext)) runCatching { dev.unidroid.library.Saves.keepAll(applicationContext) }
            dev.unidroid.updates.Fixes.daily(applicationContext)?.let { f -> Look.onMain { if (!isDestroyed) note("Fix ${f.number} is in use: ${f.repairs.firstOrNull() ?: ""}") } } }
    }
    override fun onResume() { super.onResume(); Preparing.watchers.add(watch); build(true); Games.resumePending(this); val back = Play.unfinished(this); Play.comeBack(this) { build(true) }
        Look.background { if (!Play.alive(applicationContext)) runCatching { Reports.due(applicationContext); dev.unidroid.library.Saves.keepAll(applicationContext) } }
        Intro.over(this, plain = !fresh || back); if (fresh) { fresh = false; Games.find(this) { if (!isDestroyed) build(false) } } }
    override fun onPause() { Preparing.watchers.remove(watch); super.onPause() }

    @Deprecated("Activity result API needs androidx; this is fine for a framework-only app.")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) { super.onActivityResult(requestCode, resultCode, data); if (resultCode == RESULT_OK) data?.data?.let { Games.chosen(this, requestCode, it) } }

    private fun openSettings() = startActivity(Intent(this, SettingsActivity::class.java))
    private fun state(g: GameEntry): String = Preparing.of(g).let { s -> when {
        g.blocker != null -> "Can't run here"; s?.error != null -> "Needs your attention"; s != null -> if (s.share > 0) "Getting ready, ${(s.share * 100).toInt()} %" else "Getting ready"
        g.lastPlayed > 0 -> Look.ago(g.lastPlayed).replaceFirstChar { it.uppercase() }; else -> "New" } }
    private fun tick() { card?.tick(); val lib = GameLibrary.get(this); tiles.forEach { (id, t) -> lib.get(id)?.let { t.text = state(it) } } }

    private fun build(always: Boolean) {
        val games = GameLibrary.get(this).all()
        if (Preparing.any) window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON) else window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        // someone pressed Continue here and waited: now it is ready
        games.firstOrNull { it.id == Preparing.wanted && Preparing.of(it) == null && Preparing.ready(this, it) == Ready.YES }?.let { if (hasWindowFocus()) { Play.play(this, it); return } }
        val now = games.joinToString { "${it.id}${it.title}${it.lastPlayed}${Preparing.ready(this, it)}${Preparing.running(it)}${Art.of(this, it, night).picture?.lastModified()}" } + Games.news(this).size + if (games.isEmpty()) Games.waiting(this).size else ""
        if (!always && now == seen) return; seen = now; tiles.clear(); card = null
        if (games.isEmpty()) return empty()
        val first = games.firstOrNull { it.blocker == null } ?: games[0]
        val c = Card(this, first, { f -> bar(f) }, { Games.open(this, first) }) { f -> Card.round(this, R.drawable.ic_tune, "Options for ${first.title}", f) { Games.open(this, first) } }; card = c
        val rest = shelf(games.filter { it !== first }); if (Verdict.asks(this, first)) rest.addView(notice(R.drawable.ic_check, "Did “${first.title}” work?", "Someone with a phone like yours may want to know.", "Say whether ${first.title} worked", if (wide) 12 else 14) { Games.open(this, first) }, 0)
        val root = FrameLayout(this).apply { setBackgroundColor(getColor(R.color.ground)) }; val strip = View(this).apply { setBackgroundColor(c.field.ground) }
        fun scroller(v: View) = ScrollView(this).apply { addView(v); isVerticalScrollBarEnabled = false; clipToPadding = false }
        val list = if (wide) scroller(rest) else scroller(column(c.view, rest))
        val dark = Field.contrast(c.field.ground, -1) > 3f
        if (wide) {
            val left = scroller(c.view).apply { setBackgroundColor(c.field.ground); isFillViewport = true }; root.addView(line(left.at(0, MATCH_PARENT, 0.44f), list.at(0, MATCH_PARENT, 0.56f)), FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
            val over = View(this).apply { setBackgroundColor(c.field.ground) }; root.addView(over, FrameLayout.LayoutParams(MATCH_PARENT, 0))   // the system's signs stand on one colour, all the way across
            edgeToEdge(root, lightBars = !dark) { l, t, r, b -> c.beside(l); left.setPadding(0, t, 0, b); list.setPadding(0, t, r, b + dp(24)); over.layoutParams.height = t; over.requestLayout() }
        } else {
            root.addView(list, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT)); root.addView(strip, FrameLayout.LayoutParams(MATCH_PARENT, 0)); var inset = 0; var under = false
            edgeToEdge(root, lightBars = !dark) { _, t, _, b -> inset = t; c.view.setPadding(0, t, 0, 0); list.setPadding(0, 0, 0, b + dp(24)); strip.layoutParams.height = t; strip.requestLayout() }
            // the system's clock stands on the card's colour, and on the plain ground once the card is scrolled away
            list.setOnScrollChangeListener { _, _, y, _, _ -> val gone = y > c.view.height - inset - c.slant; if (gone != under) { under = gone; strip.setBackgroundColor(if (gone) getColor(R.color.ground) else c.field.ground)
                @Suppress("DEPRECATION") window.decorView.systemUiVisibility = window.decorView.systemUiVisibility.let { v -> if (if (gone) !night else !dark) v or View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR else v and View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR.inv() } } }
        }
        val y = (if (always) (findViewById<FrameLayout>(android.R.id.content)?.findViewWithTag<View>("list")?.scrollY ?: 0) else 0); list.tag = "list"
        setContentView(root); if (y > 0) list.post { list.scrollTo(0, y) }
    }

    private fun bar(f: Field): LinearLayout = line(text("Unidroid", Look.Type.TITLE, f.over).apply { typeface = Look.face(800) }.at(0, WRAP_CONTENT, 1f), iconButton(R.drawable.ic_gear, "Settings", f.over) { openSettings() }).pad(20, 4, 8, 4)

    private fun shelf(games: List<GameEntry>): LinearLayout = column().apply {
        // beside the heading and not floating over the list, where it would cover a title
        addView(line(text("More stories", Look.Type.TITLE).at(0, WRAP_CONTENT, 1f), pill("Add game", R.drawable.ic_add, ground = getColor(R.color.field), over = getColor(R.color.on_field)) { Games.ask(this@MainActivity) }.at(WRAP_CONTENT, 48)).pad(20, if (wide) 12 else 14, 20, 10))
        Games.news(this@MainActivity).let { new -> if (new.isNotEmpty()) addView(found(new)) }
        if (games.isEmpty()) { addView(muted("This is your only one so far.").pad(20, 4, 20, 0)); return@apply }
        val width = resources.configuration.screenWidthDp * (if (wide) 0.56f else 1f); val n = maxOf(2, (width / 210).toInt())
        games.chunked(n).forEach { row -> addView(line().apply { gravity = Gravity.TOP; pad(12, 0, 12, 12); row.forEach { addView(tile(it).at(0, WRAP_CONTENT, 1f)) }; repeat(n - row.size) { addView(space(1).at(0, 1, 1f)) } }) }
    }

    /** Games on the phone that aren't in the library: pointed out once, until someone has looked at them. */
    private fun found(new: List<dev.unidroid.library.Finder.Found>): View = notice(R.drawable.ic_search, if (new.size == 1) "A new game is on this phone" else "${new.size} new games are on this phone",
        new.joinToString { Games.niceTitle(it.info.title, dev.unidroid.io.GameArchive.plain(it.file.name)) }, "Look at the new games on this phone", 2) { Games.ask(this@MainActivity) }

    private fun notice(sign: Int, title: String, more: String, spoken: String, above: Int, action: () -> Unit): View = line(icon(sign, getColor(R.color.text)), column(text(title, Look.Type.ITEM, getColor(R.color.text)).apply { typeface = Look.face(600) },
        text(more, Look.Type.SUPPORT, getColor(R.color.muted), 2).at(t = 2)).at(0, WRAP_CONTENT, 1f, l = 14), icon(R.drawable.ic_next, getColor(R.color.text))).pad(16, 14, 12, 14).apply {
        val s = Look.shape(getColor(R.color.tonal), dp(18).toFloat()); background = Look.pressable(s, getColor(R.color.text)); isFocusable = true; contentDescription = spoken; setOnClickListener { action() } }.at(l = 20, t = above, r = 20, b = 14)

    private fun tile(g: GameEntry): View {
        val s = muted(state(g), 1); tiles[g.id] = s
        return column(ArtView(this, Art.of(this, g, night), g.title, dp(14).toFloat(), dim = g.blocker != null).at(), text(g.title, Look.Type.ITEM, lines = 2).apply { typeface = Look.face(600) }.pad(0, 8, 0, 0), s.pad(0, 1, 0, 0)).pad(8, 8, 8, 8).apply {
            background = Look.pressable(null, getColor(R.color.text), Look.shape(-1, dp(18).toFloat())); isFocusable = true; contentDescription = "${g.title}, ${state(g)}"; setOnClickListener { Games.open(this@MainActivity, g) }
        }
    }

    /** Nothing here yet: the whole screen says what to do. Whoever has a novel on the phone doesn't have to know where. */
    private fun empty() {
        val f = Field.own(night); val root = FrameLayout(this).apply { setBackgroundColor(f.ground) }; val there = Games.waiting(this).filter { it.runs }
        val say = when { there.size == 1 -> "“${Games.niceTitle(there[0].info.title, dev.unidroid.io.GameArchive.plain(there[0].file.name))}” is on this phone already."; there.isNotEmpty() -> "${there.size} of them are on this phone already."
            else -> "Unidroid plays Unity games made for Windows. It finds them on this phone, unpacked or still in a ZIP, RAR or 7z file." }
        val words = column(text("Bring a visual novel", Look.Type.CARD, f.over).apply { textSize = 36f }, text(say, Look.Type.BODY, f.quiet).at(t = 12),
            pill(if (there.isEmpty()) "Find games on this phone" else if (there.size == 1) "Add it" else "See them", if (there.size == 1) R.drawable.ic_add else R.drawable.ic_search, height = 56, ground = f.over, over = f.ground) { Games.choose(this, Games.FIND) }.at(t = 28),
            pill("Choose a ZIP, RAR or 7z", R.drawable.ic_zip, Look.Kind.PLAIN, 56, over = f.over) { Games.choose(this, Games.ZIP) }.at(t = 6), pill("Choose a folder", R.drawable.ic_folder, Look.Kind.PLAIN, 56, over = f.over) { Games.choose(this, Games.FOLDER) }).pad(24, 0, 24, 24)
        val all = column(bar(f), FrameLayout(this).apply { addView(words, FrameLayout.LayoutParams(minOf(dp(560), resources.displayMetrics.widthPixels), WRAP_CONTENT, Gravity.CENTER)) }.at(MATCH_PARENT, 0, 1f))
        val s = ScrollView(this).apply { isFillViewport = true; addView(all) }; root.addView(s, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT)); setContentView(root)
        edgeToEdge(root, lightBars = true, lightBottom = true) { l, t, r, b -> root.setPadding(l, t, r, b) }
    }
}
