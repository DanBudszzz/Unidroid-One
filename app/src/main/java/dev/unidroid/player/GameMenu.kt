package dev.unidroid.player

import android.annotation.SuppressLint
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.res.ColorStateList
import android.content.res.Configuration
import android.text.InputFilter
import android.view.ContextThemeWrapper
import android.view.Gravity
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.view.accessibility.AccessibilityNodeInfo
import android.view.inputmethod.EditorInfo
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.RadioButton
import android.widget.SeekBar
import android.widget.TextView
import dev.unidroid.R
import dev.unidroid.controls.ControlKeys
import dev.unidroid.controls.ControlLayout
import dev.unidroid.controls.ControlLayout.Element
import dev.unidroid.controls.ControlOverlay
import dev.unidroid.runtime.GamePictures
import dev.unidroid.ui.Look
import dev.unidroid.ui.Look.at
import dev.unidroid.ui.Look.dp
import dev.unidroid.ui.Look.heading
import dev.unidroid.ui.Look.icon
import dev.unidroid.ui.Look.iconButton
import dev.unidroid.ui.Look.line
import dev.unidroid.ui.Look.muted
import dev.unidroid.ui.Look.pad
import dev.unidroid.ui.Look.pill
import dev.unidroid.ui.Look.pressable
import dev.unidroid.ui.Look.row
import dev.unidroid.ui.Look.shape
import dev.unidroid.ui.Look.switchRow
import dev.unidroid.ui.Look.text
import java.io.File
import java.util.UUID

/**
 * Everything with words in it over a game: its menu, arranging the buttons, and what one of them does. It is all one panel at the
 * edge of the screen, so that the game stays in sight. [keys]: where the engine writes down what the game listens to.
 */
@SuppressLint("ViewConstructor", "SetTextI18n")
class GameMenu(private val a: Activity, private val over: ControlOverlay, private val title: String, private val keys: File?, private val leave: () -> Unit, private val mark: ((Wrong) -> String?)? = null, private val another: (() -> Unit)? = null) : ControlOverlay.Screens {
    /** Dark, whatever the phone is set to: a light panel over a night scene hurts. */
    val c: Context = ContextThemeWrapper(a, R.style.Theme_Unidroid_Game).apply { applyOverrideConfiguration(Configuration().apply { fontScale = 0f; uiMode = a.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK.inv() or Configuration.UI_MODE_NIGHT_YES }) }
    val panel = SidePanel(c)
    /** The menu came or went: the game doesn't have the player's attention meanwhile. */
    var onMenu: (Boolean) -> Unit = {}
    private var said: TextView? = null; private var saidMore: TextView? = null
    private var asking = false
    private fun col(id: Int) = c.getColor(id)

    init {
        over.addView(panel, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT)); read()
        panel.onClosed = { over.choose(null); onMenu(false) }
        panel.setOnApplyWindowInsetsListener { _, i -> if (android.os.Build.VERSION.SDK_INT >= 28) i.displayCutout.let { panel.clear(it?.safeInsetLeft ?: 0, it?.safeInsetTop ?: 0, it?.safeInsetRight ?: 0, it?.safeInsetBottom ?: 0) }; i }
        over.setScreens(this)
    }

    /** The engine adds to it while the game runs. */
    private fun read() { keys?.let { over.setHeard(ControlKeys.heard(it)) } }
    val isOpen get() = panel.isOpen
    /** Back means something here. */
    val busy get() = panel.isOpen || over.isTrying || over.isArranging && !over.isPreview
    /** Android's Back; false: there was nothing to go back from. */
    fun back(): Boolean = when { panel.isOpen -> { asking = false; panel.back(); true }; over.isTrying -> { over.endTry(); true }; over.isArranging && !over.isPreview -> { over.done(); true }; else -> false }
    private fun open(page: SidePanel.Page, end: Boolean = true, dim: Boolean = true) { onMenu(true); panel.open(page, end, dim) }

    // ---- the menu ------------------------------------------------------------------------------------------------

    override fun menu() { over.releaseInputs(); read(); asking = false; open(main) }

    private val main: SidePanel.Page = SidePanel.Page(null, foot = { foot() }, top = {
        addView(c.text(title, Look.Type.TITLE, lines = 2).pad(24, 18, 24, 12))
        addView(c.pill("Carry on", R.drawable.ic_play, height = 52, ground = col(R.color.field), over = col(R.color.on_field)) { panel.close() }.at(l = 20, r = 20, b = 6))
    }) {
        val can = runCatching { GamePictures.look(GamePictures.CAN) }.getOrDefault(0)
        if (can > 0) addView(c.line().apply {
            if (can and 1 != 0) addView(c.pill("Quick save", R.drawable.ic_download, Look.Kind.SOFT) { quick(1) }.at(0, WRAP_CONTENT, 1f))
            if (can and 2 != 0) addView(c.pill("Quick load", R.drawable.ic_undo, Look.Kind.SOFT) { quick(2) }.at(0, WRAP_CONTENT, 1f, l = if (can and 1 != 0) 8 else 0))
        }.pad(20, 4, 20, 4))
        if (lines.isFile) addView(c.row(R.drawable.ic_text, "Read again, look up words", null, c.icon(R.drawable.ic_next, col(R.color.muted))) { panel.go(reading) }.low())
        addView(c.muted("Press a key once").pad(24, 10, 24, 0)); addView(once())
        // the names on them; if nobody has touched them yet, those that will be there once they are switched on
        val l = over.layout(); val names = (if (over.heard().size > 1 && l.untouched()) ControlLayout.fitted(over.heard()) else l.current()).elements.map { it.label }
        addView(c.switchRow(R.drawable.ic_buttons, "Buttons on the screen", few(names, 2).ifEmpty { "None in this set yet" }, l.visible) { over.show(it); panel.again() }.low())
        addView(c.row(R.drawable.ic_layout, "Arrange the buttons") { panel.close { over.arrange() } }.low())
        if (mark != null) addView(c.row(R.drawable.ic_warning, "Something is wrong", null, c.icon(R.drawable.ic_next, col(R.color.muted))) { panel.go(wrong) }.low())
        else if (another != null) addView(c.row(R.drawable.ic_fix, "The picture looks wrong") { panel.go(differently) }.low())
    }
    /** The game does it itself, as with its own button; the menu only passes it on. */
    private fun quick(what: Int) { panel.close(); over.postDelayed({ runCatching { GamePictures.wish(what) }; note(if (what == 1) "Quick save" else "Quick load") }, 260) }

    // ---- reading -------------------------------------------------------------------------------------------------

    private val lines get() = File(keys?.parentFile, Line.FILE)
    private val size get() = a.getSharedPreferences("reading", Context.MODE_PRIVATE)
    private val reading: SidePanel.Page = SidePanel.Page("What was said") {
        val all = Line.read(lines); if (all.isEmpty()) addView(c.muted("Nothing yet.").pad(24, 4, 24, 0))
        for (l in all.asReversed()) addView(LinearLayout(c).apply { orientation = LinearLayout.VERTICAL; if (l.who.isNotEmpty()) addView(c.text(l.who, Look.Type.LABEL, col(R.color.muted))); addView(c.text(l.what)); background = pressable(null, col(R.color.text)); isFocusable = true; minimumHeight = c.dp(48); setOnClickListener { panel.go(line(l)) } }.pad(24, 9, 24, 9))
    }
    private fun line(l: Line) = SidePanel.Page(l.who.ifEmpty { "This line" }) {
        val t = c.text(l.what).apply { textSize = size.getFloat("sp", 22f); setTextIsSelectable(true); setLineSpacing(0f, 1.25f) }.pad(24, 4, 24, 8); addView(t)
        slider("Size", t.textSize / resources.displayMetrics.scaledDensity, 16, 40) { t.textSize = it.toFloat(); size.edit().putFloat("sp", it.toFloat()).apply() }
        addView(c.pill("Translate or look up", R.drawable.ic_search) { hand(l.what) }.at(l = 20, r = 20, t = 12))
        addView(c.pill("Copy", R.drawable.ic_copy, Look.Kind.SOFT) { a.getSystemService(android.content.ClipboardManager::class.java)?.setPrimaryClip(android.content.ClipData.newPlainText("", l.what)); note("Copied") }.at(l = 20, r = 20, t = 8))
        addView(c.muted("Hold a word in the line to choose only that. It is handed to a dictionary or translator on this phone, for example Google Translate.").pad(24, 12, 24, 0))
    }
    /** Dictionaries and translators announce themselves for chosen text; which one is up to the player. */
    private fun hand(text: String) {
        val i = Intent(Intent.ACTION_PROCESS_TEXT).setType("text/plain").putExtra(Intent.EXTRA_PROCESS_TEXT, text).putExtra(Intent.EXTRA_PROCESS_TEXT_READONLY, true)
        val none = runCatching { a.packageManager.queryIntentActivities(i, 0).isEmpty() }.getOrDefault(false)
        runCatching { a.startActivity(Intent.createChooser(if (none) Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, text) else i, "Translate or look up")) }.onFailure { note("There is no app for that on this phone") }
    }

    private fun LinearLayout.low() = apply { minimumHeight = c.dp(52); setPadding(c.dp(24), c.dp(6), c.dp(20), c.dp(6)) }

    /** Leaving can't be taken back, so it asks; the yes comes where the finger is already. */
    private fun LinearLayout.foot() {
        if (!asking) { addView(c.row(R.drawable.ic_leave, "Back to the library") { asking = true; panel.again() }.low().apply { minimumHeight = c.dp(56) }); return }
        addView(c.muted("What you didn't save in the game is lost.").pad(24, 12, 24, 0))
        addView(c.line(c.pill("Close the game", kind = Look.Kind.SOFT) { leave() }.at(0, WRAP_CONTENT, 1f), c.pill("Stay", kind = Look.Kind.PLAIN) { asking = false; panel.again() }.at(WRAP_CONTENT, WRAP_CONTENT, l = 4)).pad(20, 8, 20, 8))
    }

    /** For a key that needs no button of its own: it is pressed as soon as the menu is gone. */
    private fun once(): View {
        val known = over.heard().filter { it != "click:left" && it.removePrefix("key:").toIntOrNull() !in HELD }
        val list = if (known.size > 3) known else known + (listOf("key:111", "key:66", "key:62", "click:right", "wheel:up", "wheel:down", "key:61") - known.toSet())
        val line = c.line().pad(20, 4, 20, 4); for (b in list.take(16)) line.addView(chip(ControlKeys.label(b)) { panel.close(); over.postDelayed({ over.press(b); note("Pressed ${ControlKeys.label(b)}") }, 260) }.at(WRAP_CONTENT, WRAP_CONTENT, r = 8))
        return object : HorizontalScrollView(c) { override fun getSolidColor() = col(R.color.ground) }.apply { addView(line); isHorizontalScrollBarEnabled = false; isHorizontalFadingEdgeEnabled = true; setFadingEdgeLength(c.dp(28)); overScrollMode = View.OVER_SCROLL_NEVER }
    }

    private val wrong: SidePanel.Page = SidePanel.Page("What is wrong?") {
        addView(c.muted("Unidroid keeps this moment and a picture of it for a report.").pad(24, 0, 24, 8))
        for ((w, icon) in listOf(Wrong.PICTURE to R.drawable.ic_screen, Wrong.SOUND to R.drawable.ic_sound, Wrong.SLOW to R.drawable.ic_slow, Wrong.TEXT to R.drawable.ic_text, Wrong.TOUCH to R.drawable.ic_tap, Wrong.OTHER to R.drawable.ic_more))
            addView(c.row(icon, w.title) { val says = mark?.invoke(w); panel.back(); panel.go(kept(w, says)) }.low())
    }
    private fun kept(w: Wrong, says: String?) = SidePanel.Page("It's in the log") {
        if (says != null) addView(c.text(says).pad(24, 4, 24, 8))
        addView(c.muted("You can report it from the game's page once you leave. Play on, and note more if you see it.").pad(24, 4, 24, 20))
        addView(c.pill("Carry on", R.drawable.ic_play) { panel.close() }.at(l = 20, r = 20))
        if (w == Wrong.PICTURE && another != null) addView(c.pill("Draw it another way", kind = Look.Kind.SOFT) { panel.go(differently) }.at(l = 20, r = 20, t = 8))
    }
    private val differently = SidePanel.Page("Draw it another way") {
        addView(c.text("If it is black or pink or has parts missing, Unidroid can draw it another way.").pad(24, 4, 24, 0))
        addView(c.muted("The game starts again for that, so save first. You can go back to the normal way on the game's page.").pad(24, 10, 24, 20))
        addView(c.pill("Start again") { another?.invoke() }.at(l = 20, r = 20)); addView(c.pill("Not now", kind = Look.Kind.PLAIN) { panel.back() }.at(l = 20, r = 20, t = 4))
    }

    /** Something only the player can decide. */
    fun ask(title: String, message: String, yes: String, no: String, action: () -> Unit) = open(SidePanel.Page(title) {
        addView(c.text(message).pad(24, 4, 24, 20)); addView(c.pill(yes) { action() }.at(l = 20, r = 20)); addView(c.pill(no, kind = Look.Kind.PLAIN) { panel.close() }.at(l = 20, r = 20, t = 4))
    })

    // ---- arranging ------------------------------------------------------------------------------------------------

    /** In the middle, where hardly anybody wants a button, and behind the buttons, so that one can still be put there. */
    override fun mode() {
        over.setUnder(null); said = null; saidMore = null; read()
        val v = LinearLayout(c).apply { orientation = LinearLayout.VERTICAL; background = shape(col(R.color.surface), c.dp(28).toFloat()); isClickable = true }
        if (over.isTrying) {
            v.minimumWidth = c.dp(380)   // the same for every key, or it jumps with each press
            v.addView(c.text("Press the buttons", Look.Type.TITLE).also { said = it }); v.addView(c.muted("Each says here what it presses. The game doesn't get it.").at(WRAP_CONTENT, WRAP_CONTENT, t = 4).also { saidMore = it })
            v.addView(c.pill("Back to arranging", kind = Look.Kind.SOFT) { over.endTry() }.at(WRAP_CONTENT, WRAP_CONTENT, t = 14)); said?.accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
        } else if (over.isArranging) {
            v.addView(c.text("Arrange the buttons", Look.Type.TITLE)); v.addView(c.muted("Drag to move, drag the corner to resize, tap to change.").at(WRAP_CONTENT, WRAP_CONTENT, t = 4))
            v.addView(c.line(c.pill("Done", R.drawable.ic_check, ground = col(R.color.field), over = col(R.color.on_field)) { if (over.isPreview) leave() else over.done() }.at(WRAP_CONTENT, WRAP_CONTENT, r = 8),
                c.pill("Add a button", R.drawable.ic_add, Look.Kind.SOFT) { add() }.at(WRAP_CONTENT, WRAP_CONTENT, r = 4), c.iconButton(R.drawable.ic_more, "More") { open(more, dim = false) }).at(t = 14))
        } else return
        over.setUnder(v.pad(24, 20, 20, 18))
    }
    override fun tried(binding: String, down: Boolean) {
        if (!down) return; said?.text = ControlKeys.label(binding)
        saidMore?.text = when { over.heard().isEmpty() -> "It works. Start the game once, and it says here whether the game listens to it."; ControlKeys.answers(binding, over.heard()) -> "This game listens to it."; else -> "This game hasn't asked for it so far." }
    }

    private val more = SidePanel.Page("All buttons") {
        val heard = over.heard()
        if (heard.size > 1) addView(c.row(R.drawable.ic_fix, "Fit them to this game", "It listens to ${words(heard)}.") { val p = over.layout().current(); p.elements.clear(); p.elements.addAll(ControlLayout.fitted(heard).elements); over.changed(); panel.close() })
        addView(c.row(R.drawable.ic_buttons, "Sets of buttons", over.layout().current().name, c.icon(R.drawable.ic_next, col(R.color.muted))) { panel.go(sets) })
        addView(c.row(R.drawable.ic_tap, "Try them", "Shows what each one presses.") { panel.close { over.tryOut() } })
        if (over.differs()) addView(c.row(R.drawable.ic_undo, "Undo my changes", "Everything as it was before you began.") { over.undo(); panel.close() })
        val all = over.layout().current().elements
        if (all.isNotEmpty()) slider("How solid they are", all.map { it.opacity }.average().toFloat() * 100, 15, 100, "%") { n -> all.forEach { it.opacity = n / 100f } }
    }

    private val sets: SidePanel.Page = SidePanel.Page("Sets of buttons") {
        val l = over.layout()
        for (p in l.profiles) addView(c.row(0, p.name, "${p.elements.size} " + if (p.elements.size == 1) "button" else "buttons", if (p.id == l.selected) c.icon(R.drawable.ic_check, col(R.color.field)) else null) { l.selected = p.id; over.changed(); panel.again() }.radio(p.id == l.selected))
        if (l.profiles.size < ControlLayout.MAX_PROFILES) {
            addView(c.heading("New set").pad(24, 20, 20, 6)); addView(flow((if (over.heard().size > 1) listOf("For this game") else emptyList()) + listOf("Visual novel", "WASD", "Arrow keys", "Empty")) { name ->
                val p = if (name == "For this game") ControlLayout.fitted(over.heard()) else ControlLayout.preset(name); p.name = free(p.name, l); l.profiles += p; l.selected = p.id; over.changed(); panel.again() })
        }
        addView(c.heading("This set").pad(24, 20, 20, 0)); addView(field(l.current().name, 40, "Name of the set") { l.current().name = it; over.changed() })
        val now = l.current(); addView(c.line(c.pill("Copy", R.drawable.ic_copy, Look.Kind.SOFT) { if (l.profiles.size < ControlLayout.MAX_PROFILES) { val p = copy(now); p.name = free(now.name, l); l.profiles += p; l.selected = p.id; over.changed(); panel.again() } else note("There is room for ${ControlLayout.MAX_PROFILES} sets.") }.at(0, WRAP_CONTENT, 1f, r = 8),
            c.pill("Remove", R.drawable.ic_trash, Look.Kind.SOFT, over = col(if (l.profiles.size > 1) R.color.bad else R.color.muted)) { if (l.profiles.size > 1) { l.profiles.remove(now); l.selected = l.profiles[0].id; over.changed(); panel.again() } else note("One set has to stay.") }.at(0, WRAP_CONTENT, 1f)).pad(20, 14, 20, 0))
    }
    private fun copy(p: ControlLayout.Profile) = ControlLayout.Profile().apply { for (e in p.elements) elements += twin(e) }
    private fun twin(e: Element) = Element().apply { val own = id; label = e.label; type = e.type; binding = e.binding; mode = e.mode; shape = e.shape; directions = e.directions.clone(); x = e.x; y = e.y; width = e.width; height = e.height; opacity = e.opacity; id = own.ifEmpty { UUID.randomUUID().toString() } }
    private fun free(name: String, l: ControlLayout): String { val all = l.profiles.map { it.name }; if (name !in all) return name; val root = name.take(35).replace(Regex(" \\d+$"), ""); return generateSequence(2) { it + 1 }.map { "$root $it" }.first { it !in all } }

    // ---- one button ------------------------------------------------------------------------------------------------

    override fun button(e: Element) { read(); val right = over.onTheRight(e); open(one(e), end = !right, dim = false); over.choose(e) }

    private fun add() {
        val l = over.layout().current(); if (l.elements.size >= ControlLayout.MAX_CONTROLS) { note("There is room for ${ControlLayout.MAX_CONTROLS} buttons."); return }
        open(picker("What should it press?", null, pad = true) { b ->
            val e = Element(); if (b == PAD) { e.type = "dpad"; e.binding = "none"; e.label = "Arrows"; e.width = 144f; e.height = 144f } else {
                e.binding = b; e.label = ControlKeys.brief(b); if (b == "key:113") e.mode = "toggle" }
            val spots = if (b == PAD) listOf(.04f, .96f, .14f, .86f, .22f, .78f).flatMap { x -> listOf(.86f, .5f, .1f).map { x to it } } else listOf(.98f, .02f, .88f, .12f).flatMap { x -> listOf(.36f, .54f, .72f, .90f, .18f).map { x to it } }
            (spots.firstOrNull { over.isFree(e, it.first, it.second) } ?: (.5f to .1f)).let { e.x = it.first; e.y = it.second }
            l.elements += e; over.changed(); button(e)
        }, dim = false)
    }

    private fun one(e: Element): SidePanel.Page {
        val pad = e.type == "dpad"
        return SidePanel.Page(if (pad) "Arrows" else "Button") {
            if (pad) for ((i, n) in listOf("Up", "Right", "Down", "Left").withIndex()) addView(c.row(0, "$n presses ${ControlKeys.label(e.directions[i])}", null, c.icon(R.drawable.ic_next, col(R.color.muted))) { panel.go(picker(n, e.directions[i], keysOnly = true) { b -> e.directions[i] = b; over.changed(); panel.back() }) }.low())
            else {
                addView(c.row(R.drawable.ic_tap, if (e.binding == "none") "Presses nothing" else "Presses ${ControlKeys.label(e.binding)}", when { over.heard().isEmpty() || e.binding == "none" -> "Tap to choose something else."; ControlKeys.answers(e.binding, over.heard()) -> "This game listens to it."; else -> "This game hasn't asked for it so far." }, c.icon(R.drawable.ic_next, col(R.color.muted))) {
                    panel.go(picker("What should it press?", e.binding) { b -> if (e.label.equals(ControlKeys.brief(e.binding), true) || e.label.isBlank()) e.label = ControlKeys.brief(b); e.binding = b; over.changed(); over.choose(e); panel.back() }) })
                sub("Name"); addView(field(e.label, 24, "Name on the button") { e.label = it; over.changed(); over.choose(e) })
                if (e.binding.startsWith("key:") || e.binding.startsWith("click:")) { sub("How it presses"); addView(choice(listOf("hold" to "While held", "tap" to "Once", "toggle" to "On and off"), e.mode) { e.mode = it; over.changed(); over.choose(e) }) }
                sub("Shape"); addView(choice(listOf("rounded" to "Rounded", "circle" to "Round", "rectangle" to "Square"), e.shape) { e.shape = it; over.changed(); over.choose(e) })
            }
            slider("How solid it is", e.opacity * 100, 15, 100, "%") { e.opacity = it / 100f }
            if (pad) slider("Size", e.width, 96, 240) { e.width = it.toFloat(); e.height = it.toFloat() } else { slider("Width", e.width, 40, 240) { e.width = it.toFloat() }; slider("Height", e.height, 40, 240) { e.height = it.toFloat() } }
            addView(c.line(c.pill("Copy", R.drawable.ic_copy, Look.Kind.SOFT) { val l = over.layout().current().elements; if (l.size < ControlLayout.MAX_CONTROLS) { val t = twin(e); t.x = if (e.x > .9f) e.x - .1f else e.x + .1f; l += t; over.changed(); button(t) } }.at(0, WRAP_CONTENT, 1f, r = 8),
                c.pill("Remove", R.drawable.ic_trash, Look.Kind.SOFT, over = col(R.color.bad)) { over.layout().current().elements.remove(e); over.changed(); panel.close() }.at(0, WRAP_CONTENT, 1f)).pad(20, 18, 20, 0))
        }
    }

    private fun picker(title: String, now: String?, keysOnly: Boolean = false, pad: Boolean = false, chosen: (String) -> Unit) = SidePanel.Page(title) {
        fun group(name: String, list: List<String>) { if (list.isEmpty()) return; sub(name); addView(flow(list.map { ControlKeys.label(it) }, now?.let { ControlKeys.label(it) }) { l -> chosen(list.first { ControlKeys.label(it) == l }) }) }
        val heard = over.heard().filter { !keysOnly || it.startsWith("key:") }; group("This game listens to", heard)
        group("Often used", ControlKeys.often() - heard.toSet()); if (pad) { sub("For walking"); addView(flow(listOf("Four arrows")) { chosen(PAD) }) }; if (!keysOnly) group("Mouse", ControlKeys.mouse() - heard.toSet())
        group("Letters", ControlKeys.letters()); group("Numbers", ControlKeys.numbers()); group("F keys", ControlKeys.functions()); group("Two at once", ControlKeys.together()); if (now != null) group("Or", listOf("none"))
    }

    // ---- parts ------------------------------------------------------------------------------------------------------

    /** "Esc, Ctrl, H and the mouse wheel" */
    private fun words(heard: List<String>): String { val l = heard.filter { it != "wheel:down" }.map { if (it == "wheel:up") "the mouse wheel" else if (it == "click:right") "the right mouse button" else ControlKeys.label(it) }; return few(l, 4) }
    private fun few(l: List<String>, most: Int) = if (l.size > most + 1) l.take(most).joinToString(", ") + " and ${l.size - most} more" else if (l.size < 2) l.joinToString() else l.dropLast(1).joinToString(", ") + " and " + l.last()
    private fun LinearLayout.sub(name: String) { addView(c.text(name, Look.Type.LABEL, col(R.color.muted)).pad(24, 16, 24, 6)) }
    private fun View.radio(on: Boolean) = apply { accessibilityDelegate = object : View.AccessibilityDelegate() { override fun onInitializeAccessibilityNodeInfo(host: View, info: AccessibilityNodeInfo) { super.onInitializeAccessibilityNodeInfo(host, info); info.className = RadioButton::class.java.name; info.isCheckable = true; info.isChecked = on } } }

    /** 48 dp to touch, a little less to see. */
    private fun chip(label: String, on: Boolean = false, press: () -> Unit): TextView = c.text(label, Look.Type.LABEL, col(if (on) R.color.on_ink else R.color.text), 1).apply {
        gravity = Gravity.CENTER; minWidth = c.dp(48); minHeight = c.dp(48); setPadding(c.dp(16), 0, c.dp(16), 0); val r = c.dp(20).toFloat(); val b = shape(col(if (on) R.color.ink else R.color.tonal), r)
        background = android.graphics.drawable.InsetDrawable(pressable(b, col(R.color.text), shape(-1, r)), 0, c.dp(4), 0, c.dp(4)); setPadding(c.dp(16), 0, c.dp(16), 0); isFocusable = true; setOnClickListener { press() }; radio(on)
    }
    private fun flow(list: List<String>, now: String? = null, press: (String) -> Unit): View = Flow(c, c.dp(8)).apply { for (l in list) addView(chip(l, l == now) { press(l) }) }.let { it.setPadding(c.dp(20), 0, c.dp(20), 0); it }

    private fun choice(list: List<Pair<String, String>>, now: String, press: (String) -> Unit): View {
        val l = c.line(); l.background = shape(col(R.color.tonal), c.dp(24).toFloat())
        fun fill(on: String) { l.removeAllViews(); for ((key, name) in list) l.addView(c.text(name, Look.Type.LABEL, col(if (key == on) R.color.on_ink else R.color.text), 2).apply { gravity = Gravity.CENTER; minimumHeight = c.dp(48); setPadding(c.dp(6), c.dp(4), c.dp(6), c.dp(4)); val r = c.dp(24).toFloat()
            background = pressable(if (key == on) shape(col(R.color.ink), r) else null, col(R.color.text), shape(-1, r)); isFocusable = true; radio(key == on); setOnClickListener { fill(key); press(key) } }.at(0, WRAP_CONTENT, 1f)) }
        fill(now); return FrameLayout(c).apply { addView(l); setPadding(c.dp(20), 0, c.dp(20), 0) }
    }

    private fun LinearLayout.slider(name: String, value: Float, min: Int, max: Int, unit: String = "", moved: (Int) -> Unit) {
        val says = c.text("", Look.Type.LABEL, col(R.color.text)); fun say(n: Int) { says.text = "$n$unit" }; val from = Math.round(value).coerceIn(min, max); say(from)
        addView(c.line(c.text(name, Look.Type.LABEL, col(R.color.muted)).at(0, WRAP_CONTENT, 1f), says).pad(24, 16, 24, 0))
        addView(SeekBar(c).apply {
            this.max = max - min; progress = from - min; contentDescription = name; minimumHeight = c.dp(48); setPadding(c.dp(24), 0, c.dp(24), 0); splitTrack = false
            progressTintList = ColorStateList.valueOf(col(R.color.field)); progressBackgroundTintList = ColorStateList.valueOf(col(R.color.muted)); thumbTintList = ColorStateList.valueOf(col(R.color.field))
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(b: SeekBar, n: Int, user: Boolean) { say(n + min); if (user) { moved(n + min); over.restyle() } }
                override fun onStartTrackingTouch(b: SeekBar) {}
                override fun onStopTrackingTouch(b: SeekBar) { moved(b.progress + min); over.keep() }
            })
        }.at(MATCH_PARENT, 48))
    }

    private fun field(value: String, most: Int, says: String, done: (String) -> Unit): View = EditText(c).apply {
        setText(value); isSingleLine = true; textSize = Look.Type.ITEM.sp; setTextColor(col(R.color.text)); filters = arrayOf(InputFilter.LengthFilter(most)); contentDescription = says; setSelectAllOnFocus(true); imeOptions = EditorInfo.IME_ACTION_DONE or EditorInfo.IME_FLAG_NO_EXTRACT_UI or EditorInfo.IME_FLAG_NO_FULLSCREEN
        background = shape(col(R.color.tonal), c.dp(14).toFloat()); minHeight = c.dp(48); setPadding(c.dp(16), c.dp(8), c.dp(16), c.dp(8)); var kept = value
        fun keep() { val t = text.toString().trim(); if (t.isNotEmpty() && t != kept) { kept = t; done(t) } }
        setOnFocusChangeListener { _, on -> if (!on) keep() }; setOnEditorActionListener { v, _, _ -> keep(); v.clearFocus(); c.getSystemService(android.view.inputmethod.InputMethodManager::class.java)?.hideSoftInputFromWindow(v.windowToken, 0); true }
    }.at(MATCH_PARENT, WRAP_CONTENT, l = 20, r = 20)

    /** A few words at the top that go away by themselves. */
    override fun note(text: String) {
        over.findViewWithTag<View>(NOTE)?.let { over.removeView(it) }
        val v = c.text(text, Look.Type.LABEL, col(R.color.text)).pad(18, 11, 18, 11).apply { tag = NOTE; background = shape(col(R.color.surface), c.dp(20).toFloat(), c.dp(1), col(R.color.outline)); accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE; maxWidth = c.dp(420) }
        over.addView(v, FrameLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT, Gravity.TOP or Gravity.CENTER_HORIZONTAL).apply { topMargin = c.dp(12) }); v.postDelayed({ over.removeView(v) }, 2600)
    }

    private companion object { const val PAD = "pad"; const val NOTE = "note"; val HELD = setOf(113, 114, 59, 60, 57, 58) }
}
