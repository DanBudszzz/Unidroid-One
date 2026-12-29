package dev.unidroid.player

import android.app.Activity
import android.view.Gravity
import android.view.View
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.FrameLayout
import dev.unidroid.R
import dev.unidroid.ui.Look
import dev.unidroid.ui.Look.at
import dev.unidroid.ui.Look.column
import dev.unidroid.ui.Look.dp
import dev.unidroid.ui.Look.muted
import dev.unidroid.ui.Look.pad
import dev.unidroid.ui.Look.pill
import dev.unidroid.ui.Look.shape
import dev.unidroid.ui.Look.text

/** Over a game that shows nothing new. It may only be loading, so nothing happens unless someone wants it to. */
object StuckSheet {
    fun on(a: Activity, over: FrameLayout, another: () -> Unit, close: () -> Unit) = show(a, over, "The game isn't answering", "It may still be loading. Unidroid can start it another way, around the part it hangs in. What you didn't save is lost.", "Start it another way", another, "Close the game", close)
    /** The game goes on, but nothing is to be seen. */
    fun empty(a: Activity, over: FrameLayout, colour: String, another: () -> Unit, stay: () -> Unit) = show(a, over, "Is the picture just $colour?", "That may be the game's own doing. If you hear or expect more, Unidroid can start it again and draw it another way. What you didn't save is lost.", "Draw it another way", another, "It's fine", stay)

    private fun show(a: Activity, over: FrameLayout, title: String, words: String, yes: String, another: () -> Unit, no: String, close: () -> Unit): View {
        val v = a.column(a.text(title, Look.Type.TITLE), a.muted(words).at(t = 6), a.pill(yes) { another() }.at(t = 16), a.pill(no, kind = Look.Kind.PLAIN) { close() }.at(t = 4)).pad(24, 22, 24, 12)
        v.background = shape(a.getColor(R.color.surface), a.dp(24).toFloat()); v.isClickable = true; if (android.os.Build.VERSION.SDK_INT >= 28) v.accessibilityPaneTitle = title
        over.addView(v, FrameLayout.LayoutParams(minOf(a.dp(440), a.resources.displayMetrics.widthPixels - a.dp(32)), WRAP_CONTENT, Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL).apply { bottomMargin = a.dp(16) })
        if (Look.moves) { v.translationY = a.dp(40).toFloat(); v.alpha = 0f; v.animate().translationY(0f).alpha(1f).setDuration(260).setInterpolator(Look.EASE).start() }
        return v
    }
}
