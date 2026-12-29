package dev.unidroid.ui

import android.annotation.SuppressLint
import android.app.Activity
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PathMeasure
import android.os.Build
import android.view.Choreographer
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.accessibility.AccessibilityManager
import android.view.animation.PathInterpolator
import android.widget.FrameLayout
import dev.unidroid.R

/**
 * Unidroid's own eyecatch, when the app is opened afresh: the U of its sign is drawn in one stroke, a cut takes the end off its
 * right side, and the same cut then opens the screen onto the story someone left. The library is built underneath meanwhile,
 * so nobody waits for it; a tap goes straight to the opening.
 */
class Intro(context: Context) : View(context) {
    private val ground = context.getColor(R.color.splash); private val sign = context.getColor(R.color.on_splash)
    private val dp = resources.displayMetrics.density
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG); private val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; color = sign }
    private val name = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = sign; typeface = Look.face(800); textSize = 30 * resources.displayMetrics.scaledDensity; letterSpacing = -0.01f; textAlign = Paint.Align.CENTER }
    /** The sign as the icon has it (res/drawable/ic_launcher_fg.xml), the line its stroke follows, and the end that is cut off. */
    private val whole = Path().apply { moveTo(34f, 30f); lineTo(46f, 30f); lineTo(46f, 57f); arcTo(46f, 49f, 62f, 65f, 180f, -180f, false); lineTo(62f, 35f); lineTo(74f, 30f); lineTo(74f, 57f); arcTo(34f, 37f, 74f, 77f, 0f, 180f, false); close() }
    private val line = PathMeasure(Path().apply { moveTo(40f, 30f); lineTo(40f, 57f); arcTo(40f, 43f, 68f, 71f, 180f, -180f, false); lineTo(68f, TOP) }, false)
    private val end = Path().apply { moveTo(62f, TOP); lineTo(74f, TOP); lineTo(74f, 30f); lineTo(62f, 35f); close() }
    private val part = Path(); private val half = Path()

    /** Milliseconds since the first picture. */
    var at = 0f; set(v) { field = v; invalidate() }
    init { importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS; isClickable = true }

    private fun share(from: Float, to: Float, along: PathInterpolator = Look.EASE) = along.getInterpolation(((at - from) / (to - from)).coerceIn(0f, 1f))

    override fun onDraw(c: Canvas) {
        val w = width.toFloat(); val h = height.toFloat(); val u = minOf(2.8f * dp, h * 0.3f / 47); val x0 = w / 2 - 54 * u; val y0 = h * 0.45f - 53 * u
        // the cut, all the way across the screen
        val left = y0 + (32.5f + 68 * SLOPE) * u + x0 * SLOPE; val right = left - w * SLOPE; val open = share(OPEN, END, PULL)
        if (open <= 0f) { c.drawColor(ground); sign(c, x0, y0, u, w); return }
        for (up in listOf(true, false)) {
            c.save(); c.translate(0f, if (up) -(left + 8 * dp) * open else (h - right + 8 * dp) * open)
            half.rewind(); half.moveTo(0f, if (up) 0f else h); half.lineTo(w, if (up) 0f else h); half.lineTo(w, right); half.lineTo(0f, left); half.close()
            fill.color = ground; c.drawPath(half, fill)
            c.save(); c.clipPath(half); sign(c, x0, y0, u, w); c.restore()
            stroke.strokeWidth = 3 * dp; c.drawLine(0f, left, w, right, stroke); c.restore()
        }
    }

    private fun sign(c: Canvas, x0: Float, y0: Float, u: Float, w: Float) {
        c.save(); c.translate(x0, y0); c.scale(u, u)
        if (at < CUT) { part.rewind(); line.getSegment(0f, line.length * share(0f, DRAWN, STROKE), part, true); stroke.strokeWidth = 12f; c.drawPath(part, stroke) }
        else {
            fill.color = sign; c.drawPath(whole, fill)
            val t = ((at - CUT) / OFF).coerceIn(0f, 1f); val gone = share(CUT, CUT + OFF); if (t < 1f) { c.translate(15 * gone, -15 * SLOPE * gone); fill.alpha = Math.round(255 * (1 - t * t)); c.drawPath(end, fill); fill.alpha = 255 }
        }
        c.restore()
        val said = share(NAME, NAME + 540); if (said <= 0f) return
        val y = y0 + 77 * u + 26 * dp - name.ascent(); val wide = name.measureText(TITLE); val from = (w - wide) / 2 - 8 * dp; val lean = -name.ascent() * 0.5f; val to = from + (wide + 16 * dp + 2 * lean) * said
        c.save(); part.rewind(); part.moveTo(from, y + name.ascent()); part.lineTo(to, y + name.ascent()); part.lineTo(to - lean, y + name.descent()); part.lineTo(from, y + name.descent()); part.close(); c.clipPath(part)
        c.drawText(TITLE, w / 2, y, name); c.restore()
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(e: MotionEvent): Boolean { if (e.actionMasked == MotionEvent.ACTION_DOWN && at < OPEN) { at = OPEN; start() }; return true }

    /** Its own clock: a phone that is still busy opening the app shows it a little slower instead of leaving out half of it. */
    private val clock = object : Choreographer.FrameCallback {
        private var last = 0L
        override fun doFrame(now: Long) {
            if (last != 0L) at += minOf((now - last) / 1e6f, 34f); last = now
            if (at >= END) (parent as? ViewGroup)?.removeView(this@Intro) else if (parent != null) Choreographer.getInstance().postFrameCallback(this)
        }
    }
    private var going = false
    fun start() { if (!going) { going = true; Choreographer.getInstance().postFrameCallback(clock) } }

    companion object {
        private const val TITLE = "Unidroid"
        /** How steep the cut is, as in the icon; how far up the right side goes before it. */
        private const val SLOPE = 5f / 12; private const val TOP = 21f
        const val DRAWN = 950f; const val CUT = 1000f; const val NAME = 1060f; const val OPEN = 2100f; const val END = 2850f
        /** How long the end that was cut off is on its way. */
        private const val OFF = 560f
        /** A hand draws the sign: it sets out slowly and slows down again. What is cut open gives way and then goes by itself. */
        private val STROKE = PathInterpolator(0.5f, 0f, 0.3f, 1f); private val PULL = PathInterpolator(0.6f, 0f, 0.1f, 1f)
        private var shown = false

        /** Once each time the app is opened afresh. [plain]: there is something more urgent, or it only comes back to where it was. */
        fun over(a: Activity, plain: Boolean) {
            if (shown) return; shown = true
            if (plain || !Look.moves || (a.getSystemService(Context.ACCESSIBILITY_SERVICE) as? AccessibilityManager)?.isTouchExplorationEnabled == true) return
            val v = Intro(a); (a.window.decorView as ViewGroup).addView(v, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))
            // Android 12 and later lay a first screen of their own over the app and fade it out: it has the same ground, so it goes at once
            // and the sign is only drawn when nothing covers it. Without one (or if nobody says so) it starts by itself.
            if (Build.VERSION.SDK_INT >= 31) { runCatching { a.splashScreen.setOnExitAnimationListener { it.remove(); v.start() } }; v.postDelayed({ v.start() }, 500) } else v.start()
        }
    }
}
