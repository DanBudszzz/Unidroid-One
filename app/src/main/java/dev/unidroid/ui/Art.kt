package dev.unidroid.ui

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.BitmapShader
import android.graphics.Canvas
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Shader
import android.util.LruCache
import android.view.View
import dev.unidroid.assets.EngineTrees
import dev.unidroid.core.GameScanner
import dev.unidroid.io.FileNode
import dev.unidroid.io.GameNode
import dev.unidroid.io.PackedData
import dev.unidroid.library.ExeIcon
import dev.unidroid.library.Field
import dev.unidroid.library.GameEntry
import dev.unidroid.library.GameLibrary
import dev.unidroid.library.TitlePicture
import dev.unidroid.ui.Look.dp
import java.io.File
import java.util.concurrent.Executors

/** The pictures of a game: the reader's last scene, else the game's title picture, else the icon of its .exe. */
object Art {
    private const val LOOK = "2"   // raised when a second look at every game is worth it
    const val SCENE = "scene.jpg"; private const val TITLE = "title.jpg"; private const val ICON = "icon.png"
    fun dir(context: Context, id: String) = File(GameLibrary.get(context).gamesRoot, "$id/art")

    class Shown(val picture: File?, val icon: File?, val field: Field)
    private val fields = java.util.concurrent.ConcurrentHashMap<String, Field.Companion.Tone>()

    fun of(context: Context, g: GameEntry, night: Boolean): Shown {
        val d = dir(context, g.id); val picture = listOf(SCENE, TITLE).map { File(d, it) }.firstOrNull { it.isFile }; val icon = File(d, ICON).takeIf { it.isFile }
        val from = picture ?: icon
        val tone = if (from == null) Field.toneOf(g.title) else fields.getOrPut(from.path + from.lastModified()) { kept(d, from) ?: Field.toneOf(g.title) }
        return Shown(picture, icon, Field.of(tone, night))
    }
    private fun kept(d: File, from: File): Field.Companion.Tone? {
        val f = File(d, "tone.txt"); val key = "${from.name} ${from.lastModified()}"
        runCatching { f.readText().split("|") }.getOrNull()?.takeIf { it.size == 3 && it[0] == key }?.let { p -> return Field.Companion.Tone(p[1].toFloatOrNull() ?: return@let, p[2].toFloatOrNull() ?: return@let) }
        return tone(from)?.also { runCatching { f.writeText("$key|${it.hue}|${it.colour}") } }
    }
    private fun tone(f: File): Field.Companion.Tone? = runCatching {
        val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }; BitmapFactory.decodeFile(f.path, o); o.inJustDecodeBounds = false; o.inSampleSize = maxOf(1, o.outWidth / 96)
        val b = BitmapFactory.decodeFile(f.path, o)!!; val s = Bitmap.createScaledBitmap(b, 48, maxOf(1, 48 * b.height / b.width), true); val px = IntArray(s.width * s.height); s.getPixels(px, 0, s.width, 0, 0, s.width, s.height)
        Field.tone(px.filter { it ushr 24 > 200 }.toIntArray())
    }.getOrNull()

    /** Once for each game after an update that knows more: its icon, its title picture if it is converted, and what there is to know about it. */
    fun catchUp(context: Context): Boolean {
        var found = false
        for (g in GameLibrary.get(context).all()) {
            val d = dir(context, g.id); val mark = File(d, "looked.txt"); if (runCatching { mark.readText() }.getOrNull() == LOOK || g.blocker != null) continue
            val root = dev.unidroid.hybrid.HybridPrep.realPath(g.source)?.let { File(it) }?.takeIf { it.isDirectory } ?: continue
            if (!File(d, ICON).isFile) fetchIcon(context, g, FileNode(root))
            if (dev.unidroid.hybrid.HybridPrep.runnerJson(context, g).isFile) dev.unidroid.hybrid.HybridPrep.dataPath(root.path)?.let { fetchTitle(context, g, it) }
            runCatching { GameScanner.scan(FileNode(root)) }.getOrNull()?.let { if (it.findings.isNotEmpty() || g.findings.isNotEmpty()) { g.findings = it.findings; GameLibrary.get(context).put(g) } }
            d.mkdirs(); mark.writeText(LOOK); found = true
        }
        return found
    }

    /** Right after a game was added: what its .exe carries. */
    fun fetchIcon(context: Context, g: GameEntry, root: GameNode) = runCatching {
        val data = GameScanner.findDataDir(root) ?: return@runCatching; val home = homeOf(root, data) ?: root
        val i = ExeIcon.of(home, data.name) ?: return@runCatching
        val b = i.png?.let { BitmapFactory.decodeByteArray(it, 0, it.size) } ?: i.pixels?.let { Bitmap.createBitmap(it, i.size, i.size, Bitmap.Config.ARGB_8888) } ?: return@runCatching
        write(File(dir(context, g.id), ICON), b, Bitmap.CompressFormat.PNG)
    }.onFailure { dev.unidroid.AppLog.w("Art", "icon of ${g.title}: $it") }
    /** The folder the data folder is in. */
    private fun homeOf(n: GameNode, data: GameNode, depth: Int = 4): GameNode? = if (n.children().any { it === data || it.isDirectory && it.name == data.name && it.name.endsWith("_Data", true) }) n
        else if (depth == 0) null else n.children().filter { it.isDirectory && !it.name.startsWith(".") }.firstNotNullOfOrNull { homeOf(it, data, depth - 1) }

    /** Once the game is converted (the layouts of its Unity version are there then): the picture behind its title. */
    fun fetchTitle(context: Context, g: GameEntry, dataPath: String) = runCatching {
        val to = File(dir(context, g.id), TITLE); if (to.isFile) return@runCatching
        val p = TitlePicture.of(PackedData.open(FileNode(File(dataPath))), EngineTrees.load(File(context.filesDir, "unity-layouts"), g.unityVersion ?: return@runCatching)) ?: return@runCatching
        write(to, Bitmap.createBitmap(p.argb, p.width, p.height, Bitmap.Config.ARGB_8888), Bitmap.CompressFormat.JPEG)
    }.onFailure { dev.unidroid.AppLog.w("Art", "title picture of ${g.title}: $it") }

    /** The scene someone leaves; a black or blank screen (between two scenes) keeps the one before. */
    fun keepScene(dir: File, b: Bitmap): Boolean = runCatching {
        val s = Bitmap.createScaledBitmap(b, 32, 18, true); val px = IntArray(32 * 18); s.getPixels(px, 0, 32, 0, 0, 32, 18)
        val mean = px.map { Field.light(it) }.average(); if (px.map { Math.abs(Field.light(it) - mean) }.average() < 0.012) return false
        write(File(dir, SCENE), b, Bitmap.CompressFormat.JPEG); true
    }.getOrDefault(false)

    private fun write(f: File, b: Bitmap, format: Bitmap.CompressFormat) {
        f.parentFile!!.mkdirs(); val t = File(f.path + ".new"); t.outputStream().use { b.compress(format, 88, it) }; check(t.renameTo(f)) { "can't write ${f.name}" }
    }

    // ---- showing them -------------------------------------------------------------------------------------------

    private val cache = object : LruCache<String, Bitmap>(48 shl 20) { override fun sizeOf(k: String, v: Bitmap) = v.byteCount }
    private val loader = Executors.newFixedThreadPool(2)
    private fun key(f: File, w: Int) = "${f.path}|${f.lastModified()}|$w"
    fun ready(f: File, w: Int): Bitmap? = cache.get(key(f, w))
    fun load(f: File, w: Int, then: (Bitmap) -> Unit) { val k = key(f, w); loader.execute { (cache.get(k) ?: decode(f, w)?.also { cache.put(k, it) })?.let { b -> Look.onMain { then(b) } } } }
    fun decode(f: File, w: Int): Bitmap? = runCatching {
        val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }; BitmapFactory.decodeFile(f.path, o); o.inJustDecodeBounds = false
        o.inSampleSize = 1; while (o.outWidth / (o.inSampleSize * 2) >= w) o.inSampleSize *= 2
        BitmapFactory.decodeFile(f.path, o)
    }.getOrNull()
}

/** A game's picture, filling its place and loaded when it is first seen. Without one: the icon, or the first letters of the name, on the game's colour. */
class ArtView(context: Context, private val art: Art.Shown, private val title: String, private val radius: Float = 0f, private val ratio: Float = 9f / 16, private val dim: Boolean = false, private val cut: Float = 0f) : View(context) {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG); private var bitmap: Bitmap? = null; private var asked = false; private val box = RectF()
    init { importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO }
    override fun onMeasure(w: Int, h: Int) { val width = MeasureSpec.getSize(w); val given = MeasureSpec.getMode(h) == MeasureSpec.EXACTLY; setMeasuredDimension(width, if (given) MeasureSpec.getSize(h) else Math.round(width * ratio)) }
    override fun onDraw(c: Canvas) {
        val w = width.toFloat(); val h = height.toFloat(); box.set(0f, 0f, w, h); val f = art.picture ?: art.icon
        if (f != null && !asked) { asked = true; bitmap = Art.ready(f, width); if (bitmap == null) Art.load(f, width) { bitmap = it; invalidate() } }
        if (cut > 0) { c.save(); c.clipPath(Path().apply { moveTo(0f, 0f); lineTo(w, 0f); lineTo(w - h * cut * 2, h); lineTo(0f, h); close() }) }
        val b = bitmap; paint.shader = null; paint.alpha = 255; paint.color = if (art.picture != null) Field.mix(art.field.ground, art.field.over, 0.12f) else art.field.ground; c.drawRoundRect(box, radius, radius, paint)
        if (b != null && art.picture != null) cover(c, b, box, radius)
        else if (b != null) { val s = minOf(w, h) * 0.56f; cover(c, b, RectF((w - s) / 2, (h - s) / 2, (w + s) / 2, (h + s) / 2), s * 0.18f) }
        else if (f == null) { paint.color = art.field.over; paint.typeface = Look.face(800); paint.textSize = h * 0.5f; paint.textAlign = Paint.Align.CENTER; val m = paint.fontMetrics; c.drawText(initials(title), w / 2, h / 2 - (m.ascent + m.descent) / 2, paint) }
        if (dim) { paint.shader = null; paint.color = 0x73000000; c.drawRoundRect(box, radius, radius, paint) }
        if (cut > 0) c.restore()
    }
    private fun cover(c: Canvas, b: Bitmap, to: RectF, r: Float) {
        val s = maxOf(to.width() / b.width, to.height() / b.height); val m = Matrix(); m.setScale(s, s); m.postTranslate(to.centerX() - b.width * s / 2, to.centerY() - b.height * s / 2)
        paint.color = -1; paint.shader = BitmapShader(b, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP).apply { setLocalMatrix(m) }; c.drawRoundRect(to, r, r, paint); paint.shader = null
    }
    companion object { fun initials(t: String): String { val w = t.trim().split(Regex("[\\s_:.-]+")).filter { it.isNotEmpty() }; val a = w.firstOrNull() ?: return "?"
        return if (a[0].code > 0x2E80) a.take(1) else (a.take(1) + (w.getOrNull(1)?.take(1) ?: "")).uppercase() } }
}

/** The flat field of a title card, its lower edge cut at a slant: the sign of Unidroid. */
class FieldDrawable(var color: Int, private val slant: Float) : android.graphics.drawable.Drawable() {
    private val p = Paint(Paint.ANTI_ALIAS_FLAG); private val path = Path()
    override fun draw(c: Canvas) { val b = bounds; path.rewind(); path.moveTo(b.left.toFloat(), b.top.toFloat()); path.lineTo(b.right.toFloat(), b.top.toFloat()); path.lineTo(b.right.toFloat(), b.bottom - slant); path.lineTo(b.left.toFloat(), b.bottom.toFloat()); path.close(); p.color = color; c.drawPath(path, p) }
    override fun setAlpha(a: Int) {} ; override fun setColorFilter(f: android.graphics.ColorFilter?) {} ; @Deprecated("Deprecated in Java") override fun getOpacity() = android.graphics.PixelFormat.TRANSLUCENT
}

/** The field moving over the whole screen ([share] 0..1), with the same slanted edge in front; [leaving]: away again. */
class Wipe(context: Context, private val color: Int, private val leaving: Boolean = false) : View(context) {
    var share = 0f; set(v) { field = v; invalidate() }
    private val p = Paint(Paint.ANTI_ALIAS_FLAG); private val path = Path()
    init { isClickable = true }
    override fun onDraw(c: Canvas) {
        val w = width.toFloat(); val h = height.toFloat(); val lean = h * 0.22f; val front = -lean + (w + 2 * lean) * share; path.rewind()
        if (!leaving) { path.moveTo(0f, 0f); path.lineTo(front - lean, 0f); path.lineTo(front + lean, h); path.lineTo(0f, h) } else { path.moveTo(w, 0f); path.lineTo(front - lean, 0f); path.lineTo(front + lean, h); path.lineTo(w, h) }
        path.close(); p.color = color; c.drawPath(path, p)
    }
}
