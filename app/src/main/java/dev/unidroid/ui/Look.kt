package dev.unidroid.ui

import android.animation.ValueAnimator
import android.app.Activity
import android.app.Dialog
import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.view.WindowInsets
import android.view.accessibility.AccessibilityNodeInfo
import android.view.animation.PathInterpolator
import android.widget.Button
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Switch
import android.widget.TextView
import dev.unidroid.R
import kotlin.concurrent.thread

/** How every screen looks: sizes of type, buttons, rows, sheets. Android's own views only, so the app needs no UI library. */
object Look {
    private val main = Handler(Looper.getMainLooper())
    fun onMain(work: () -> Unit) { main.post(work) }
    fun later(ms: Long, work: () -> Unit) { main.postDelayed(work, ms) }
    fun background(work: () -> Unit) { thread(name = "unidroid-bg") { work() } }

    fun Context.dp(v: Number): Int = Math.round(v.toFloat() * resources.displayMetrics.density)
    val Context.night: Boolean get() = resources.configuration.uiMode and android.content.res.Configuration.UI_MODE_NIGHT_MASK == android.content.res.Configuration.UI_MODE_NIGHT_YES
    /** Held sideways: the card and the list stand beside each other. */
    val Context.wide: Boolean get() = resources.configuration.let { it.screenWidthDp >= 600 && it.screenWidthDp > it.screenHeightDp }
    val EASE = PathInterpolator(0.16f, 1f, 0.3f, 1f)
    /** Off when "Remove animations" is on in Android's settings. */
    val moves: Boolean get() = Build.VERSION.SDK_INT < 26 || ValueAnimator.areAnimatorsEnabled()

    // ---- type ---------------------------------------------------------------------------------------------------

    enum class Type(val sp: Float, val weight: Int) { CARD(28f, 800), HEADLINE(24f, 800), TITLE(20f, 700), ITEM(16f, 500), BODY(16f, 400), SUPPORT(14f, 400), LABEL(14f, 600) }

    fun face(weight: Int): Typeface = if (Build.VERSION.SDK_INT >= 28) Typeface.create(Typeface.DEFAULT, weight, false)
        else if (weight >= 700) Typeface.DEFAULT_BOLD else if (weight >= 500) Typeface.create("sans-serif-medium", Typeface.NORMAL) else Typeface.DEFAULT

    fun Context.text(text: CharSequence, type: Type = Type.BODY, color: Int = getColor(R.color.text), lines: Int = 0) = TextView(this).apply {
        this.text = text; textSize = type.sp; typeface = face(type.weight); setTextColor(color)
        if (type == Type.BODY || type == Type.SUPPORT) setLineSpacing(0f, 1.12f)
        if (type.weight == 800) letterSpacing = -0.01f
        if (lines > 0) { maxLines = lines; ellipsize = TextUtils.TruncateAt.END }
        if (type == Type.CARD || type == Type.HEADLINE || type == Type.TITLE) { if (Build.VERSION.SDK_INT >= 28) isAccessibilityHeading = true; if (Build.VERSION.SDK_INT >= 29) breakStrategy = android.graphics.text.LineBreaker.BREAK_STRATEGY_BALANCED }
    }
    fun Context.muted(text: CharSequence, lines: Int = 0) = text(text, Type.SUPPORT, getColor(R.color.muted), lines)

    // ---- arranging ----------------------------------------------------------------------------------------------

    fun Context.column(vararg views: View) = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; views.forEach { addView(it) } }
    fun Context.line(vararg views: View) = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; views.forEach { addView(it) } }
    fun <V : View> V.pad(l: Number, t: Number = l, r: Number = l, b: Number = t): V = apply { val c = context; setPadding(c.dp(l), c.dp(t), c.dp(r), c.dp(b)) }
    /** Width and height in dp (or MATCH_PARENT / WRAP_CONTENT), for a parent that is a LinearLayout. */
    fun <V : View> V.at(w: Int = MATCH_PARENT, h: Int = WRAP_CONTENT, weight: Float = 0f, l: Number = 0, t: Number = 0, r: Number = 0, b: Number = 0): V = apply {
        val c = context; layoutParams = LinearLayout.LayoutParams(if (w > 0) c.dp(w) else w, if (h > 0) c.dp(h) else h, weight).apply { setMargins(c.dp(l), c.dp(t), c.dp(r), c.dp(b)) }
    }
    fun Context.space(h: Int) = View(this).at(1, h)

    fun shape(color: Int, radius: Float, stroke: Int = 0, strokeColor: Int = 0) = GradientDrawable().apply { cornerRadius = radius; setColor(color); if (stroke > 0) setStroke(stroke, strokeColor) }
    fun fade(color: Int, share: Float) = Color.argb(Math.round(255 * share), Color.red(color), Color.green(color), Color.blue(color))
    fun pressable(back: Drawable?, over: Int, mask: Drawable? = back) = RippleDrawable(ColorStateList.valueOf(fade(over, 0.16f)), back, mask ?: shape(Color.WHITE, 0f))

    // ---- icons and buttons --------------------------------------------------------------------------------------

    fun Context.icon(id: Int, tint: Int = getColor(R.color.text), size: Int = 24) = ImageView(this).apply {
        setImageResource(id); imageTintList = ColorStateList.valueOf(tint); importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
    }.at(size, size)

    /** A round 48 dp button that is only an icon. */
    fun Context.iconButton(id: Int, says: String, tint: Int = getColor(R.color.text), onClick: (View) -> Unit) = ImageView(this).apply {
        setImageResource(id); imageTintList = ColorStateList.valueOf(tint); contentDescription = says; scaleType = ImageView.ScaleType.CENTER
        background = pressable(null, tint, shape(Color.WHITE, dp(24).toFloat())); isFocusable = true; setOnClickListener { onClick(it) }
        if (Build.VERSION.SDK_INT >= 26) tooltipText = says
        accessibilityDelegate = ROLE_BUTTON
    }.at(48, 48)

    private val ROLE_BUTTON = object : View.AccessibilityDelegate() {
        override fun onInitializeAccessibilityNodeInfo(host: View, info: AccessibilityNodeInfo) { super.onInitializeAccessibilityNodeInfo(host, info); info.className = Button::class.java.name }
    }

    enum class Kind { MAIN, SOFT, PLAIN }
    /** A pill. [ground] and [over] are its own colour and what is written on it. */
    fun Context.pill(label: String, icon: Int = 0, kind: Kind = Kind.MAIN, height: Int = 48, ground: Int = getColor(if (kind == Kind.MAIN) R.color.ink else R.color.tonal),
                     over: Int = getColor(if (kind == Kind.MAIN) R.color.on_ink else R.color.text), onClick: () -> Unit): LinearLayout = LinearLayout(this).apply {
        gravity = Gravity.CENTER; minimumHeight = dp(height); val r = dp(height) / 2f
        background = pressable(if (kind == Kind.PLAIN) null else shape(ground, r), over, shape(Color.WHITE, r)); isFocusable = true
        if (icon != 0) addView(this@pill.icon(icon, over, if (height >= 56) 26 else 20).also { (it.layoutParams as LinearLayout.LayoutParams).marginEnd = dp(8) })
        addView(TextView(this@pill).apply { text = label; textSize = if (height >= 56) 18f else 15f; typeface = face(if (height >= 56) 700 else 600); setTextColor(over); gravity = Gravity.CENTER; importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO }.at(WRAP_CONTENT, WRAP_CONTENT))
        pad(if (icon != 0) 18 else 22, 8, if (icon != 0) 22 else 22, 8); contentDescription = label; accessibilityDelegate = ROLE_BUTTON
        setOnClickListener { onClick() }
    }

    // ---- lists --------------------------------------------------------------------------------------------------

    fun Context.heading(label: String) = text(label, Type.TITLE).pad(20, 28, 20, 8)

    fun Context.row(icon: Int, title: String, support: CharSequence? = null, trailing: View? = null, tint: Int = getColor(R.color.text), onClick: (() -> Unit)? = null): LinearLayout = line().apply {
        minimumHeight = dp(if (support == null) 56 else 72); pad(20, 10, 16, 10)
        if (icon != 0) addView(this@row.icon(icon, if (tint == getColor(R.color.text)) getColor(R.color.muted) else tint).also { (it.layoutParams as LinearLayout.LayoutParams).marginEnd = dp(18) })
        addView(column(text(title, Type.ITEM, tint)).apply { if (support != null) addView(muted(support).at(t = 2)) }.at(0, WRAP_CONTENT, 1f))
        if (trailing != null) addView(trailing.apply { if (layoutParams == null) at(WRAP_CONTENT, WRAP_CONTENT); (layoutParams as LinearLayout.LayoutParams).marginStart = dp(14) })
        if (onClick != null) { background = pressable(null, getColor(R.color.text)); isFocusable = true; contentDescription = listOfNotNull(title, support).joinToString(". "); accessibilityDelegate = ROLE_BUTTON; setOnClickListener { onClick() } }
    }

    fun Context.switchRow(icon: Int, title: String, support: CharSequence?, on: Boolean, usable: Boolean = true, onChange: (Boolean) -> Unit): LinearLayout {
        val knob = Knob(this, on).at(52, 32).apply { if (!usable) alpha = 0.4f }
        return row(icon, title, support, knob) { if (usable) { knob.on = !knob.on; onChange(knob.on) } }.apply {
            accessibilityDelegate = object : View.AccessibilityDelegate() {
                override fun onInitializeAccessibilityNodeInfo(host: View, info: AccessibilityNodeInfo) { super.onInitializeAccessibilityNodeInfo(host, info); info.className = Switch::class.java.name; info.isCheckable = true; info.isChecked = knob.on; info.isEnabled = usable }
            }
        }
    }

    // ---- screens ------------------------------------------------------------------------------------------------

    /** Draws behind the bars of the system; [onInsets] gets what to keep clear (left, top, right, bottom). */
    @Suppress("DEPRECATION")
    fun Activity.edgeToEdge(root: View, lightBars: Boolean = !night, lightBottom: Boolean = !night, onInsets: (Int, Int, Int, Int) -> Unit) {
        window.decorView.systemUiVisibility = View.SYSTEM_UI_FLAG_LAYOUT_STABLE or View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN or View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION or
            (if (lightBars) View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR else 0) or (if (lightBottom && Build.VERSION.SDK_INT >= 26) View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR else 0)
        if (Build.VERSION.SDK_INT >= 29) { window.isNavigationBarContrastEnforced = false; window.isStatusBarContrastEnforced = false }
        if (Build.VERSION.SDK_INT >= 28) window.attributes = window.attributes.apply { layoutInDisplayCutoutMode = android.view.WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES }
        root.setOnApplyWindowInsetsListener { _, i ->
            if (Build.VERSION.SDK_INT >= 30) i.getInsets(WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout() or WindowInsets.Type.ime()).let { onInsets(it.left, it.top, it.right, it.bottom) }
            else onInsets(i.systemWindowInsetLeft, i.systemWindowInsetTop, i.systemWindowInsetRight, i.systemWindowInsetBottom)
            i
        }
        root.requestApplyInsets()
    }

    /** A plain screen: back arrow, title, a scrolling column no wider than is good to read. [bottom] stays in place under it. */
    fun Activity.page(title: String, content: LinearLayout, action: View? = null, bottom: View? = null, scroll: ScrollView = ScrollView(this)) {
        val bar = line(iconButton(R.drawable.ic_back, "Back") { onBackPressed() }, text(title, Type.HEADLINE, lines = 1).at(0, WRAP_CONTENT, 1f, l = 4)).pad(4, 8, 8, 8)
        if (action != null) bar.addView(action)
        val inner = FrameLayout(this).apply { addView(content, FrameLayout.LayoutParams(minOf(dp(680), resources.displayMetrics.widthPixels), WRAP_CONTENT, Gravity.CENTER_HORIZONTAL)) }
        scroll.apply { removeAllViews(); addView(inner); clipToPadding = false; isVerticalScrollBarEnabled = false }
        val root = column(bar, scroll.at(MATCH_PARENT, 0, 1f)).apply { setBackgroundColor(getColor(R.color.ground)); if (bottom != null) addView(bottom) }
        setContentView(root)
        edgeToEdge(root) { l, t, r, b -> root.setPadding(l, t, r, if (bottom != null) b else 0); scroll.setPadding(0, 0, 0, if (bottom == null) b + dp(24) else dp(16)) }
    }

    // ---- sheets, questions, short notes -------------------------------------------------------------------------

    class Sheet(val dialog: Dialog, val body: LinearLayout) { fun close() = runCatching { dialog.dismiss() }.let { } }
    private var last: Triple<String, Long, java.lang.ref.WeakReference<Sheet>>? = null
    /** Comes up from the bottom edge. A tap beside it or Back closes it, unless it is [held]. */
    fun Activity.sheet(title: String, held: Boolean = false, fill: LinearLayout.(Sheet) -> Unit): Sheet {
        val now = android.os.SystemClock.uptimeMillis(); last?.let { (name, at, s) -> s.get()?.let { if (name == title && now - at < 500 && it.dialog.isShowing) return it } }   // a quick second tap
        val body = column().apply { background = GradientDrawable().apply { setColor(getColor(R.color.surface)); val r = dp(28).toFloat(); cornerRadii = floatArrayOf(r, r, r, r, 0f, 0f, 0f, 0f) }; pad(0, 24, 0, 16) }
        body.addView(text(title, Type.TITLE).pad(24, 0, 24, 8))
        val scroll = ScrollView(this).apply { addView(body); isVerticalScrollBarEnabled = false }
        val d = Dialog(this, if (night) android.R.style.Theme_Material_Dialog_NoActionBar else android.R.style.Theme_Material_Light_Dialog_NoActionBar).apply { setContentView(scroll); setCancelable(!held); setCanceledOnTouchOutside(!held) }
        d.window?.apply { setBackgroundDrawable(android.graphics.drawable.ColorDrawable(0)); setGravity(Gravity.BOTTOM); setLayout(minOf(dp(640), resources.displayMetrics.widthPixels), WRAP_CONTENT); setDimAmount(0.5f); if (moves) setWindowAnimations(android.R.style.Animation_InputMethod)
            decorView.setPadding(0, 0, 0, 0); decorView.setOnApplyWindowInsetsListener { _, i -> @Suppress("DEPRECATION") body.setPadding(0, dp(24), 0, dp(16) + i.systemWindowInsetBottom); i } }
        val s = Sheet(d, body); body.fill(s); d.show(); last = Triple(title, now, java.lang.ref.WeakReference(s)); return s
    }

    /** Something to know; [then] once it is read. */
    fun Activity.tell(title: String, message: CharSequence, then: (() -> Unit)? = null) {
        dev.unidroid.AppLog.w("Tell", "$title: $message")
        sheet(title) { s -> addView(muted(message).pad(24, 0, 24, 20)); addView(pill("OK", kind = Kind.SOFT) { s.close() }.at(l = 24, r = 24)); if (then != null) s.dialog.setOnDismissListener { then() } }
    }
    /** A question with one way on. [more]: something to choose along with it. */
    fun Activity.ask(title: String, message: CharSequence?, yes: String, danger: Boolean = false, more: View? = null, action: () -> Unit) = sheet(title) { s ->
        if (message != null) addView(muted(message).pad(24, 0, 24, 12)); if (more != null) addView(more)
        addView(pill(yes, ground = getColor(if (danger) R.color.bad else R.color.ink), over = getColor(if (danger) R.color.surface else R.color.on_ink)) { s.close(); action() }.at(l = 24, r = 24, t = 12))
        addView(pill("Cancel", kind = Kind.PLAIN) { s.close() }.at(l = 24, r = 24, t = 4))
    }.let { }
    /** What went wrong, in words where there are some. */
    fun why(t: Throwable): String = generateSequence(t) { it.cause }.take(5).let { all ->
        if (all.any { it is java.net.UnknownHostException || it is java.net.ConnectException || it is java.net.SocketTimeoutException }) "This phone has no connection to the internet right now."
        else t.message?.takeIf { it.isNotBlank() } ?: t.javaClass.simpleName }

    /** A short note at the bottom that goes away by itself. */
    fun Activity.note(message: String, action: String? = null, onAction: () -> Unit = {}) {
        val root = findViewById<FrameLayout>(android.R.id.content) ?: return; root.findViewWithTag<View>("note")?.let { root.removeView(it) }
        val v = line(text(message, Type.SUPPORT, getColor(R.color.ground)).at(0, WRAP_CONTENT, 1f)).pad(16, 14, 12, 14).apply { tag = "note"; background = shape(getColor(R.color.text), dp(12).toFloat()); if (Build.VERSION.SDK_INT >= 19) accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE }
        if (action != null) v.addView(pill(action, kind = Kind.PLAIN, over = if (night) getColor(R.color.on_ink) else getColor(R.color.field)) { root.removeView(v); onAction() })
        @Suppress("DEPRECATION") val below = root.rootWindowInsets?.systemWindowInsetBottom ?: 0
        root.addView(v, FrameLayout.LayoutParams(minOf(dp(600), root.width.takeIf { it > 0 } ?: resources.displayMetrics.widthPixels) - dp(32), WRAP_CONTENT, Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL).apply { bottomMargin = below + dp(16) })
        later(if (action == null) 4000 else 8000) { root.removeView(v) }
    }

    fun size(b: Long): String = when {
        b >= 1L shl 30 -> "%.1f GB".format(b / (1L shl 30).toDouble()); b >= 1L shl 20 -> "${b shr 20} MB"; b >= 1024 -> "${b shr 10} KB"; else -> "$b bytes"
    }
    fun ago(time: Long, now: Long = System.currentTimeMillis()): String {
        val m = (now - time) / 60000
        return when { m < 1 -> "just now"; m < 60 -> if (m == 1L) "1 minute ago" else "$m minutes ago"; m < 24 * 60 -> (m / 60).let { if (it == 1L) "1 hour ago" else "$it hours ago" }
            m < 48 * 60 -> "yesterday"; m < 14 * 24 * 60 -> "${m / 1440} days ago"; else -> "on " + java.text.DateFormat.getDateInstance(java.text.DateFormat.MEDIUM).format(java.util.Date(time)) }
    }
}

/** How far something is; runs back and forth while nobody knows ([share] < 0). */
class Bar(context: Context, private val color: Int, private val back: Int) : View(context) {
    var share = -1f; set(v) { field = v; if (v < 0 && isAttachedToWindow) run() ; invalidate() }
    private val p = Paint(Paint.ANTI_ALIAS_FLAG); private val r = RectF(); private var t = 0f; private var a: ValueAnimator? = null
    private fun run() { if (a == null && Look.moves) a = ValueAnimator.ofFloat(0f, 1f).apply { duration = 1400; repeatCount = ValueAnimator.INFINITE; addUpdateListener { t = it.animatedValue as Float; if (share < 0) invalidate() }; start() } }
    override fun onAttachedToWindow() { super.onAttachedToWindow(); if (share < 0) run() }
    override fun onDetachedFromWindow() { a?.cancel(); a = null; super.onDetachedFromWindow() }
    override fun onDraw(c: Canvas) {
        val h = height.toFloat(); val w = width.toFloat()
        p.color = back; r.set(0f, 0f, w, h); c.drawRoundRect(r, h / 2, h / 2, p); p.color = color
        if (share >= 0) r.set(0f, 0f, maxOf(h, w * share.coerceAtMost(1f)), h) else { val from = (t * 1.4f - 0.4f) * w; r.set(maxOf(0f, from), 0f, minOf(w, from + 0.4f * w), h) }
        if (r.width() > 0) c.drawRoundRect(r, h / 2, h / 2, p)
    }
}

/** An on/off switch as Android draws it today; the row around it takes the tap and speaks for it. */
class Knob(context: Context, on: Boolean) : View(context) {
    var on = on; set(v) { field = v; if (Look.moves && isAttachedToWindow) ValueAnimator.ofFloat(t, if (v) 1f else 0f).apply { duration = 160; addUpdateListener { t = it.animatedValue as Float; invalidate() }; start() } else { t = if (v) 1f else 0f; invalidate() } }
    private var t = if (on) 1f else 0f; private val p = Paint(Paint.ANTI_ALIAS_FLAG); private val r = RectF()
    init { importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO }
    override fun onDraw(c: Canvas) {
        val h = height.toFloat(); val w = width.toFloat(); val line = h / 16; val dark = with(Look) { context.night }; fun mix(a: Int, b: Int) = dev.unidroid.library.Field.mix(a, b, t)
        val full = if (dark) context.getColor(R.color.field) else context.getColor(R.color.ink); val muted = context.getColor(R.color.muted)
        r.set(line / 2, line / 2, w - line / 2, h - line / 2); p.style = Paint.Style.FILL; p.color = mix(context.getColor(R.color.tonal), full); c.drawRoundRect(r, h / 2, h / 2, p)
        p.style = Paint.Style.STROKE; p.strokeWidth = line; p.color = mix(muted, full); c.drawRoundRect(r, h / 2, h / 2, p)
        p.style = Paint.Style.FILL; p.color = mix(muted, context.getColor(if (dark) R.color.on_field else R.color.field)); c.drawCircle(h / 2 + (w - h) * t, h / 2, h * (0.25f + 0.125f * t), p)
    }
}
