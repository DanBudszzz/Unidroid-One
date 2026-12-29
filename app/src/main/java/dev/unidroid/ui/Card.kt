package dev.unidroid.ui

import android.app.Activity
import android.graphics.drawable.LayerDrawable
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.LinearLayout
import android.widget.TextView
import dev.unidroid.R
import dev.unidroid.library.Field
import dev.unidroid.library.GameEntry
import dev.unidroid.ui.Look.at
import dev.unidroid.ui.Look.column
import dev.unidroid.ui.Look.dp
import dev.unidroid.ui.Look.iconButton
import dev.unidroid.ui.Look.line
import dev.unidroid.ui.Look.night
import dev.unidroid.ui.Look.pad
import dev.unidroid.ui.Look.pill
import dev.unidroid.ui.Look.shape
import dev.unidroid.ui.Look.text
import dev.unidroid.ui.Look.wide

/** The title card of a game: its last scene on its own colour, its name, and the one button that matters. The library opens with it, and so does the game's page. */
class Card(private val a: Activity, val game: GameEntry, private val top: (Field) -> LinearLayout, private val onPicture: (() -> Unit)?, private val side: ((Field) -> View)?) {
    val art = Art.of(a, game, a.night); val field get() = art.field
    private val state = a.column(); private var step: TextView? = null; private var bar: Bar? = null
    val slant = if (a.wide) 0f else a.dp(26).toFloat()

    /** Sideways a phone is low: the picture gives way so that the button is always there. */
    private val ratio = if (art.picture == null) 0.42f else if (!a.wide) 9f / 16 else a.resources.configuration.let { (it.screenHeightDp - 290) / (it.screenWidthDp * 0.44f) }.coerceIn(0.24f, 9f / 16)
    private val head = top(field); private val first = head.paddingLeft; private val name = a.text(game.title, Look.Type.CARD, field.over, 2)

    val view: LinearLayout = a.column().apply {
        background = FieldDrawable(field.ground, slant); addView(head)
        addView(ArtView(a, art, game.title, ratio = ratio).apply { if (onPicture != null) { contentDescription = "Open ${game.title}"; importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_YES; setOnClickListener { onPicture.invoke() } } }.at())
        addView(name); addView(state); beside(0); fill()
    }
    /** Keeps the words clear of a camera hole at the left edge; the picture runs under it. */
    fun beside(left: Int) { val l = a.dp(20) + left; name.setPadding(l, a.dp(if (art.picture != null) 16 else 4), a.dp(20), a.dp(2)); state.setPadding(l, 0, a.dp(20), a.dp(if (slant > 0) 44 else 16)); head.setPadding(first + left, head.paddingTop, head.paddingRight, head.paddingBottom) }

    fun when_(): String = if (game.lastPlayed > 0) "Paused ${Look.ago(game.lastPlayed)}" else "Not started yet"

    /** Anew after something began or ended. */
    fun fill() {
        state.removeAllViews(); step = null; bar = null; val run = Preparing.of(game); val ready = Preparing.ready(a, game)
        fun line(t: String) = a.text(t, Look.Type.SUPPORT, field.quiet).also { state.addView(it) }
        when {
            ready == Ready.NEVER -> line(game.blocker ?: "").pad(0, 2, 0, 12)
            run != null && run.error == null -> {
                step = line(run.step); bar = Bar(a, field.over, Field.mix(field.ground, field.over, 0.25f)).at(h = 8, t = 14, b = 10); state.addView(bar)
                line(if (Preparing.wanted == game.id) "This happens once. The game starts by itself afterwards." else "This happens once. Keep Unidroid open meanwhile."); tick()
            }
            else -> {
                if (run?.error != null) line("It could not be made ready. ${run.error}")
                else line(when (ready) { Ready.NEW -> if (game.lastPlayed > 0) when_() else "Not started yet. The first start takes a little longer."; Ready.AGAIN -> "${when_()}. The next start takes a little longer once, your saves stay."; Ready.NO_ENGINE -> "This copy of Unidroid was built without its engine."; else -> when_() })
                val play = a.pill(if (run?.error != null) "Try again" else if (game.lastPlayed > 0) "Continue" else "Start", if (run?.error != null) R.drawable.ic_refresh else R.drawable.ic_play, height = 56, ground = field.over, over = field.ground) { Preparing.forget(game); Play.play(a, game) }
                state.addView(a.line(play.at(0, 56, 1f)).apply { side?.let { addView(it(field).at(56, 56, l = 10)) } }.at(t = 16))
            }
        }
    }
    /** Only how far it is. */
    fun tick() { val s = Preparing.of(game) ?: return; if (bar == null) return fill(); step?.text = s.step; bar?.share = s.share }

    companion object {
        fun round(a: Activity, icon: Int, says: String, f: Field, onClick: () -> Unit): View = a.iconButton(icon, says, f.over) { onClick() }.apply { background = Look.pressable(shape(Field.mix(f.ground, f.over, 0.14f), a.dp(28).toFloat()), f.over) }
    }
}
