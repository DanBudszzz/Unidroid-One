package dev.unidroid.player

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ValueAnimator
import android.content.Context
import android.view.Gravity
import android.view.ViewGroup
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.FrameLayout
import android.widget.TextView
import dev.unidroid.library.Field
import dev.unidroid.ui.Art
import dev.unidroid.ui.ArtView
import dev.unidroid.ui.Bar
import dev.unidroid.ui.Look
import dev.unidroid.ui.Look.at
import dev.unidroid.ui.Look.column
import dev.unidroid.ui.Look.dp
import dev.unidroid.ui.Look.line
import dev.unidroid.ui.Look.pad
import dev.unidroid.ui.Look.text
import dev.unidroid.ui.Wipe
import java.io.File
import java.io.RandomAccessFile

/** The game's title card while the engine starts; it wipes away once the game's first scene is there. The engine says how far it is in its own log. */
class LoadingCard(context: Context, title: String, private val field: Field, art: File?, private val log: File, private val again: Int, private val another: () -> Unit, private val shown: () -> Unit) : FrameLayout(context) {
    private val step: TextView = context.text(if (again > 0) "It stopped by itself. Trying another way" + (if (again > 1) ", number $again" else "") else "Starting", Look.Type.BODY, field.quiet); private var gone = false; private var moved = System.currentTimeMillis(); private var words: android.widget.LinearLayout? = null; private var offered = false; private val began = System.currentTimeMillis()

    init {
        setBackgroundColor(field.ground); isClickable = true
        val picture = art?.takeIf { it.isFile }; val icon = picture?.name == "icon.png"
        val s = Art.Shown(picture.takeIf { !icon }, picture.takeIf { icon }, field)
        val words = context.column(context.text(title, Look.Type.CARD, field.over, 3), step.at(t = 10), Bar(context, field.over, Field.mix(field.ground, field.over, 0.25f)).at(h = 8, t = 18)); this.words = words
        s.icon?.let { f -> Art.decode(f, context.dp(96))?.let { words.addView(android.widget.ImageView(context).apply { setImageBitmap(it) }.at(96, 96, b = 20), 0) } }
        if (s.picture != null) addView(context.line(ArtView(context, s, title, cut = 0.22f).at(0, MATCH_PARENT, 0.6f), words.pad(4, 24, 40, 24).at(0, WRAP_CONTENT, 0.4f)), LayoutParams(MATCH_PARENT, MATCH_PARENT))
        else addView(words, LayoutParams(minOf(context.dp(420), resources.displayMetrics.widthPixels - context.dp(48)), WRAP_CONTENT, Gravity.CENTER))
        setOnClickListener { if (System.currentTimeMillis() - began > 45_000) leave() }
        // what an earlier start wrote must not be taken for this one
        if (log.isFile) log.renameTo(File(log.parentFile, "runner.previous.log"))
        Look.background { follow() }
    }

    private fun follow() {
        var at = 0L; var rest = ""
        while (!gone) {
            Thread.sleep(250)
            val text = runCatching { RandomAccessFile(log, "r").use { r -> if (r.length() <= at) "" else { r.seek(at); val b = ByteArray((r.length() - at).coerceAtMost(1L shl 20).toInt()); r.readFully(b); at += b.size; b.decodeToString() } } }.getOrDefault("")
            if (text.isNotEmpty()) { moved = System.currentTimeMillis(); val all = rest + text; rest = all.takeLast(200); when (val s = stage(all)) { null -> Unit; DONE -> { Look.later(300) { leave() }; return }; else -> Look.onMain { if (again == 0) step.text = s } } }
            else if (System.currentTimeMillis() - began > 45_000) Look.onMain { step.text = "This takes longer than usual. Tap to look behind the card."; if (System.currentTimeMillis() - moved > 75_000) offer() }
        }
    }

    /** Nothing was heard from the engine for a long time. */
    private fun offer() { if (offered || gone) return; offered = true; with(Look) { words?.addView(context.pill("Start it another way", ground = field.over, over = field.ground) { another() }.at(WRAP_CONTENT, 48, t = 20)) } }

    fun leave() {
        if (gone) return; gone = true; shown(); val parent = parent as? ViewGroup ?: return
        if (!Look.moves) { parent.removeView(this); return }
        val w = Wipe(context, field.ground, leaving = true); parent.addView(w, parent.indexOfChild(this), LayoutParams(MATCH_PARENT, MATCH_PARENT)); parent.removeView(this)
        ValueAnimator.ofFloat(0f, 1f).apply { duration = 480; interpolator = Look.EASE; addUpdateListener { w.share = it.animatedValue as Float }; addListener(object : AnimatorListenerAdapter() { override fun onAnimationEnd(a: Animator) { parent.removeView(w) } }); start() }
    }

    companion object {
        const val DONE = ""
        /** What a piece of the engine's log means for someone waiting; [DONE]: the first scene is there. */
        fun stage(log: String): String? = when { "] started scene" in log || "Unidroid] started scene" in log -> DONE; "first start only" in log || "] patching " in log -> "Fitting the game to your phone, only this once"; "engine bridge:" in log -> "Reading the game"; else -> null }
    }
}
