package dev.unidroid.player

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Color
import android.graphics.Matrix
import android.os.SystemClock
import android.view.InputDevice
import android.view.InputEvent
import android.view.MotionEvent
import android.view.SurfaceView
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout

/**
 * The size of a game's picture. A PC game is drawn as large as on a PC, whatever the phone: many place their menus in
 * fixed numbers of pixels. Android scales the finished picture to the screen.
 * [height] 0: as large as the screen. [width] 0: as wide as the screen is at this height.
 */
class Picture(val width: Int, val height: Int) {
    /** Where the picture goes on a screen of this size: its own shape, or everything if the difference isn't worth a black edge. */
    fun place(w: Int, h: Int): Pair<Int, Int> {
        if (width <= 0 || height <= 0 || w <= 0 || h <= 0) return w to h
        val shape = width.toFloat() / height; val now = w.toFloat() / h
        return when {
            now > shape * 1.01f -> Math.round(h * shape) to h
            now < shape / 1.01f -> w to Math.round(w / shape)
            else -> w to h
        }
    }
    /** How many pixels are drawn for a picture shown in this size. */
    fun pixels(w: Int, h: Int): Pair<Int, Int> = when {
        height <= 0 || w <= 0 || h <= 0 -> w to h
        width <= 0 -> Math.round(height * w.toFloat() / h) to height
        else -> width to height
    }
}

/**
 * Black, with the game's picture in the middle in the shape it was made for; everything else covers the whole screen.
 * The engine only knows the picture's own pixels, so everything that points somewhere is translated on its way in.
 */
class GameFrame(context: Context, private val game: View, private val picture: Picture, fingerMouse: Boolean, private val inject: (InputEvent) -> Boolean) : FrameLayout(context) {
    private val holder = Holder(context)
    private val mouse = if (fingerMouse) FingerMouse({ ms, what -> postDelayed(what, ms) }, ::sendMouse) else null
    private var pressedAt = 0L

    init {
        setBackgroundColor(Color.BLACK)
        (game.parent as? ViewGroup)?.removeView(game)
        holder.addView(game, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        addView(holder, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        // before the surface exists, so that the engine never sees another size
        if (picture.width > 0 && picture.height > 0) surface(game)?.holder?.setFixedSize(picture.width, picture.height)
    }

    override fun onMeasure(widthSpec: Int, heightSpec: Int) {
        super.onMeasure(widthSpec, heightSpec)
        val (w, h) = picture.place(measuredWidth, measuredHeight)
        holder.measure(MeasureSpec.makeMeasureSpec(w, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(h, MeasureSpec.EXACTLY))
    }

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        super.onLayout(changed, l, t, r, b)
        val x = (r - l - holder.measuredWidth) / 2; val y = (b - t - holder.measuredHeight) / 2
        holder.layout(x, y, x + holder.measuredWidth, y + holder.measuredHeight)
        val (w, h) = picture.pixels(holder.width, holder.height)
        if (picture.height > 0 && w > 0 && h > 0) surface(game)?.holder?.setFixedSize(w, h)
    }

    /** An event measured from the game view's corner, in the screen's pixels. */
    fun toGame(event: InputEvent): Boolean {
        if (event !is MotionEvent || event.source and InputDevice.SOURCE_CLASS_POINTER == 0) return inject(event)
        val (w, h) = picture.pixels(holder.width, holder.height)
        if (picture.height <= 0 || holder.width == 0 || w == holder.width && h == holder.height) return inject(event)
        val own = MotionEvent.obtain(event)
        return try {
            own.transform(Matrix().apply { setScale(w.toFloat() / holder.width, h.toFloat() / holder.height) }); inject(own)
        } finally { own.recycle() }
    }

    /** An event measured from the window's corner: what nothing on the screen took, such as a finger on the black edge. */
    fun fromWindow(event: MotionEvent): Boolean {
        if (event.source and InputDevice.SOURCE_CLASS_POINTER == 0) return inject(event)
        val at = IntArray(2); holder.getLocationInWindow(at)
        val own = MotionEvent.obtain(event)
        return try { own.offsetLocation(-at[0].toFloat(), -at[1].toFloat()); toGame(own) } finally { own.recycle() }
    }

    private fun sendMouse(what: FingerMouse.Action, x: Float, y: Float) {
        val now = SystemClock.uptimeMillis(); if (what == FingerMouse.Action.PRESS) pressedAt = now
        val button = what == FingerMouse.Action.PRESS || what == FingerMouse.Action.DRAG
        val p = MotionEvent.PointerProperties().apply { id = 0; toolType = MotionEvent.TOOL_TYPE_MOUSE }
        val c = MotionEvent.PointerCoords().apply { this.x = x; this.y = y; pressure = if (button) 1f else 0f; size = 1f }
        val action = when (what) {
            FingerMouse.Action.HOVER -> MotionEvent.ACTION_HOVER_MOVE; FingerMouse.Action.PRESS -> MotionEvent.ACTION_DOWN
            FingerMouse.Action.DRAG -> MotionEvent.ACTION_MOVE; FingerMouse.Action.RELEASE -> MotionEvent.ACTION_UP
        }
        val e = MotionEvent.obtain(if (what == FingerMouse.Action.HOVER) now else pressedAt, now, action, 1, arrayOf(p), arrayOf(c), 0,
            if (button) MotionEvent.BUTTON_PRIMARY else 0, 1f, 1f, 0, 0, InputDevice.SOURCE_MOUSE, 0)
        try { toGame(e) } finally { e.recycle() }
    }

    /** Stands before Unity's view, which would hand the engine the screen's positions. */
    private inner class Holder(context: Context) : FrameLayout(context) {
        override fun onInterceptTouchEvent(event: MotionEvent) = picture.height > 0 || mouse != null
        @SuppressLint("ClickableViewAccessibility")
        override fun onTouchEvent(event: MotionEvent): Boolean {
            val m = mouse
            if (m == null || event.source and InputDevice.SOURCE_MOUSE == InputDevice.SOURCE_MOUSE) { toGame(event); return true }
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> m.down(event.x, event.y, event.eventTime)
                MotionEvent.ACTION_MOVE -> m.move(event.x, event.y)
                MotionEvent.ACTION_UP -> m.up(event.x, event.y, event.eventTime)
                MotionEvent.ACTION_CANCEL -> m.cancel()
            }
            return true
        }
        override fun dispatchGenericMotionEvent(event: MotionEvent) =
            if (picture.height > 0 && event.source and InputDevice.SOURCE_CLASS_POINTER != 0) toGame(event) else super.dispatchGenericMotionEvent(event)
    }

    private fun surface(v: View): SurfaceView? {
        if (v is SurfaceView) return v
        if (v is ViewGroup) for (i in 0 until v.childCount) surface(v.getChildAt(i))?.let { return it }
        return null
    }
}
