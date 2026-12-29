package dev.unidroid.player

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ValueAnimator
import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Path
import android.os.Build
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import dev.unidroid.R
import dev.unidroid.ui.Look
import dev.unidroid.ui.Look.at
import dev.unidroid.ui.Look.dp
import dev.unidroid.ui.Look.fade
import dev.unidroid.ui.Look.iconButton
import dev.unidroid.ui.Look.line
import dev.unidroid.ui.Look.pad
import dev.unidroid.ui.Look.text

/**
 * A panel at one edge of the screen, over a game. It is part of the game's own window: a window of its own would take the
 * full screen apart for a moment and be scaled up in the middle of the picture. It is uncovered where it stands by the same slanted cut as
 * everything else in Unidroid; nothing inside it moves, so that a phone that draws this without its graphics chip can keep up.
 * [context] is the dark one: over a game it is always dark.
 */
@SuppressLint("ViewConstructor")
class SidePanel(context: Context) : FrameLayout(context) {
    /** What stands on one page. [top] and [foot] stay where they are, what is between them can be scrolled. */
    class Page(val title: String?, val foot: (LinearLayout.() -> Unit)? = null, val top: (LinearLayout.() -> Unit)? = null, val fill: LinearLayout.() -> Unit) { internal var scrolled = 0 }

    private val card = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL; setBackgroundColor(context.getColor(R.color.ground)); isClickable = true }
    private var scroll: ScrollView? = null; private val pages = ArrayDeque<Page>(); private val cut = Path(); private var run: ValueAnimator? = null
    private var share = 0f; private var end = true; private var dim = true; private var closing = false; private val keep = IntArray(4)
    var onClosed: () -> Unit = {}
    val isOpen get() = visibility == VISIBLE && !closing
    /** How much of it is uncovered; for looking at it in between. */
    fun at(s: Float) { run?.removeAllListeners(); run?.cancel(); run = null; share = s; invalidate() }

    init {
        visibility = GONE; setWillNotDraw(false); isClickable = true; setOnClickListener { close() }; contentDescription = "Close"; addView(card)
        if (Build.VERSION.SDK_INT >= 28) { card.isScreenReaderFocusable = false; card.accessibilityPaneTitle = "Menu" }
    }

    /** What the camera and the like take away at the edges (left, top, right, bottom). */
    fun clear(l: Int, t: Int, r: Int, b: Int) { if (keep[0] == l && keep[1] == t && keep[2] == r && keep[3] == b) return; keep[0] = l; keep[1] = t; keep[2] = r; keep[3] = b; if (isOpen) room() }
    private fun room() {
        val c = context; val screen = (parent as? View)?.width?.takeIf { it > 0 } ?: resources.displayMetrics.widthPixels
        val wide = (screen * 0.44f).toInt().coerceIn(c.dp(340), c.dp(420)).coerceAtMost(screen - c.dp(56)); val gap = if (end) keep[2] else keep[0]
        card.layoutParams = LayoutParams(wide + gap, MATCH_PARENT, Gravity.TOP or if (end) Gravity.RIGHT else Gravity.LEFT); card.setPadding(if (end) 0 else gap, keep[1], if (end) gap else 0, 0)
    }

    /** [end]: at the right edge. [dim]: the game steps back behind it. */
    fun open(page: Page, end: Boolean = true, dim: Boolean = true) {
        val was = isOpen; closing = false; this.end = end; this.dim = dim; pages.clear(); pages += page; room(); build(); visibility = VISIBLE; bringToFront()
        if (!was) { others(false); move(1f, 280) {} } else invalidate()
    }
    fun go(page: Page) { scroll?.let { pages.lastOrNull()?.scrolled = it.scrollY }; pages += page; build() }
    /** One page back, or away. */
    fun back() { if (pages.size > 1) { pages.removeLast(); build() } else close() }
    /** The same page with what has changed since. */
    fun again() { scroll?.let { pages.lastOrNull()?.scrolled = it.scrollY }; build() }
    fun close(then: () -> Unit = {}) {
        if (!isOpen) { then(); return }
        closing = true; hideKeyboard(); others(true); onClosed(); then()
        move(0f, 180) { closing = false; visibility = GONE; card.removeAllViews(); pages.clear() }
    }
    /** Gone at once, because the game goes to the background. */
    fun drop() { if (visibility != VISIBLE) return; run?.cancel(); run = null; val was = !closing; closing = false; share = 0f; visibility = GONE; card.removeAllViews(); pages.clear(); if (was) { others(true); onClosed() } }

    private fun build() {
        val page = pages.lastOrNull() ?: return; val c = context; hideKeyboard(); card.removeAllViews()
        if (page.title != null) card.addView(c.line().apply {
            if (pages.size > 1) addView(c.iconButton(R.drawable.ic_back, "Back") { back() })
            addView(c.text(page.title, Look.Type.TITLE, lines = 2).at(0, WRAP_CONTENT, 1f, l = if (pages.size > 1) 4 else 20))
            addView(c.iconButton(R.drawable.ic_close, "Close") { close() })
        }.pad(4, 8, 8, 4))
        page.top?.let { fill -> card.addView(LinearLayout(c).apply { orientation = LinearLayout.VERTICAL; fill() }) }
        val inner = LinearLayout(c).apply { orientation = LinearLayout.VERTICAL; page.fill(this); if (page.foot == null) setPadding(0, 0, 0, keep[3] + c.dp(20)) }
        val s = object : ScrollView(c) { override fun getSolidColor() = c.getColor(R.color.ground) }.apply { addView(inner); isVerticalScrollBarEnabled = false; isVerticalFadingEdgeEnabled = true; setFadingEdgeLength(c.dp(28)); overScrollMode = OVER_SCROLL_NEVER }
        scroll = s; card.addView(s.at(MATCH_PARENT, 0, 1f)); if (page.scrolled > 0) s.post { s.scrollTo(0, page.scrolled) }
        page.foot?.let { fill -> card.addView(LinearLayout(c).apply { orientation = LinearLayout.VERTICAL; setBackgroundColor(c.getColor(R.color.surface)); fill(); setPadding(0, 0, 0, keep[3]) }) }
        if (Build.VERSION.SDK_INT >= 28 && page.title != null) card.accessibilityPaneTitle = page.title
        if (!isInTouchMode) card.post { card.requestFocus() }
    }

    /** While it is there, nothing behind it can be reached with a keyboard or read out. */
    private fun others(on: Boolean) {
        val over = parent as? ViewGroup ?: return; val game = over.parent as? ViewGroup
        for (g in listOfNotNull(over, game)) for (i in 0 until g.childCount) g.getChildAt(i).let { if (it !== this && it !== over) it.importantForAccessibility = if (on) IMPORTANT_FOR_ACCESSIBILITY_AUTO else IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS }
    }
    private fun hideKeyboard() { val f = card.findFocus() as? android.widget.EditText ?: return; f.clearFocus(); context.getSystemService(android.view.inputmethod.InputMethodManager::class.java)?.hideSoftInputFromWindow(windowToken, 0) }

    private fun move(to: Float, ms: Long, after: () -> Unit) {
        run?.removeAllListeners(); run?.cancel(); run = null
        if (!Look.moves || !isAttachedToWindow) { share = to; invalidate(); after(); return }
        // one picture of the panel for as long as it moves: the words are drawn once, not sixty times a second
        card.setLayerType(LAYER_TYPE_SOFTWARE, null)
        run = ValueAnimator.ofFloat(share, to).apply {
            duration = ms; interpolator = Look.EASE; addUpdateListener { share = it.animatedValue as Float; invalidate() }
            addListener(object : AnimatorListenerAdapter() { override fun onAnimationEnd(x: Animator) { run = null; card.setLayerType(LAYER_TYPE_NONE, null); after() } }); start()
        }
    }

    override fun onDraw(c: Canvas) { if (dim && share > 0) c.drawColor(fade(0xff0b0d10.toInt(), 0.6f * share)) }
    override fun drawChild(c: Canvas, child: View, time: Long): Boolean {
        if (child !== card || share >= 1f) return super.drawChild(c, child, time); if (share <= 0f) return false
        val w = card.width.toFloat(); val h = height.toFloat(); val lean = minOf(h * 0.42f, w * 0.6f); val way = (w + lean) * share; cut.rewind()
        if (end) { val x = width - way; cut.moveTo(x + lean, 0f); cut.lineTo(x, h); cut.lineTo(width.toFloat(), h); cut.lineTo(width.toFloat(), 0f) } else { cut.moveTo(way, 0f); cut.lineTo(way - lean, h); cut.lineTo(0f, h); cut.lineTo(0f, 0f) }
        cut.close(); val n = c.save(); c.clipPath(cut); val more = super.drawChild(c, child, time); c.restoreToCount(n); return more
    }
    override fun onDetachedFromWindow() { run?.cancel(); super.onDetachedFromWindow() }
}

/** As many beside each other as fit, then the next line. Lines touch: what stands in them is less high than it can be touched. */
class Flow(context: Context, private val gap: Int) : ViewGroup(context) {
    private fun go(w: Int, place: Boolean): Int {
        var x = 0; var y = 0; var line = 0
        for (i in 0 until childCount) { val v = getChildAt(i); if (x > 0 && x + v.measuredWidth > w) { x = 0; y += line; line = 0 }; if (place) v.layout(paddingLeft + x, paddingTop + y, paddingLeft + x + v.measuredWidth, paddingTop + y + v.measuredHeight); x += v.measuredWidth + gap; line = maxOf(line, v.measuredHeight) }
        return y + line
    }
    override fun onMeasure(ws: Int, hs: Int) {
        val w = MeasureSpec.getSize(ws); val inner = w - paddingLeft - paddingRight; for (i in 0 until childCount) getChildAt(i).measure(MeasureSpec.makeMeasureSpec(inner, MeasureSpec.AT_MOST), MeasureSpec.UNSPECIFIED)
        setMeasuredDimension(w, go(inner, false) + paddingTop + paddingBottom)
    }
    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) { go(r - l - paddingLeft - paddingRight, true) }
}
