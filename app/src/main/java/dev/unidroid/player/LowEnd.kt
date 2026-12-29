package dev.unidroid.player

import android.app.ActivityManager
import android.content.Context
import android.opengl.EGL14
import android.opengl.GLES20
import java.io.File

/**
 * Low-end mode: whether a game is played with it, how far it goes, and why. It packs the game's pictures while they are loaded
 * (native/src/pictures.cpp), makes drawing surfaces only once something is drawn on them, draws a smaller picture and tidies up in
 * quiet moments (PcLow.cs). By itself it is on where a phone needs it, and after a run that was too slow or ran out of memory.
 */
object LowEnd {
    enum class Mode(val key: String, val title: String) { AUTO("", "Automatic"), ON("on", "On"), OFF("off", "Off"); companion object { fun of(key: String?) = entries.firstOrNull { it.key == key } ?: AUTO } }
    enum class Why { ASKED, MEMORY, CHIP, SLOW, FULL }

    /** [memory] in MB, as Android counts it (a "4 GB" phone has about 3700). [short]: the shorter side of the screen in pixels. */
    class Phone(val memory: Int, val chip: String, val short: Int = 1080)
    /** [level] 0: off, 1: pictures are packed, 2: large ones are halved as well. [height]: what the game draws in, 0: as on a PC. */
    class Plan(val level: Int, val height: Int, val why: Why?)

    private const val TINY = 3300; private const val SMALL = 5900
    /** Chips that fall behind when a PC's picture is drawn in full size. */
    private val WEAK = Regex("Mali-(4\\d\\d|T\\d|G31|G5[1-7]\\b|G7[12]\\b|G310|G510)|Adreno.* ([345]\\d\\d|6[01]\\d|70\\d)\\b|PowerVR|IMG |Vivante|VideoCore", RegexOption.IGNORE_CASE)
    fun weak(chip: String) = WEAK.containsMatchIn(chip)

    fun decide(mode: Mode, p: Phone, w: Ways, n: Noticed): Plan {
        if (mode == Mode.OFF) return Plan(0, 0, null)
        val full = "detail" in w.off; val slow = n.step; val weak = weak(p.chip)
        val why = when { full -> Why.FULL; mode == Mode.ON -> Why.ASKED; p.memory in 1 until SMALL -> Why.MEMORY; weak -> Why.CHIP; slow > 0 -> Why.SLOW; else -> return Plan(0, 0, null) }
        val height = when { slow > 1 -> 540; slow == 1 || weak || p.short <= 800 || p.memory in 1 until TINY || mode == Mode.ON -> 720; else -> 900 }
        return Plan(if (full || p.memory in 1 until TINY) 2 else 1, height, why)
    }

    /** The size a game is drawn in that asks for [w] x [h]; 0 for the width stays "as wide as the screen". */
    fun fit(w: Int, h: Int, height: Int): Pair<Int, Int> = if (height <= 0 || h in 1..height) w to h else (if (w <= 0 || h <= 0) 0 else Math.round(w * height / h / 2f) * 2) to height

    /** For the settings and a game's page. */
    fun words(plan: Plan, p: Phone): String = if (plan.level == 0) "Off: this phone is strong enough." else when (plan.why) {
        Why.MEMORY -> "On: this phone has ${"%.0f".format(java.util.Locale.US, Math.ceil(p.memory / 1024.0))} GB of memory."
        Why.CHIP -> "On: made for graphics chips like this phone's (${chipName(p.chip)})."
        Why.SLOW -> "On: the game was slow without it."; Why.FULL -> "On: the game ran out of memory."; else -> "On."
    }
    fun chipName(chip: String) = chip.replace(Regex("\\((TM|R)\\)", RegexOption.IGNORE_CASE), "").replace(Regex("\\s+"), " ").trim().ifEmpty { "unknown" }

    // ---- what the player chose, and the phone ---------------------------------------------------------------------

    private fun prefs(c: Context) = c.getSharedPreferences("lowend", Context.MODE_PRIVATE)
    fun mode(c: Context) = Mode.of(prefs(c).getString("mode", ""))
    fun choose(c: Context, m: Mode) = prefs(c).edit().putString("mode", m.key).apply()
    /** While nothing on the screen moves, the game takes it slowly. */
    fun rests(c: Context) = prefs(c).getBoolean("rest", true)
    fun rest(c: Context, on: Boolean) = prefs(c).edit().putBoolean("rest", on).apply()

    fun phone(c: Context): Phone {
        val m = ActivityManager.MemoryInfo().also { (c.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager).getMemoryInfo(it) }; val d = c.resources.displayMetrics
        return Phone((m.totalMem shr 20).toInt(), chip(c), minOf(d.widthPixels, d.heightPixels))
    }
    /** The graphics chip's name. Only its driver knows it, so it is asked once and remembered until Android itself changes. */
    fun chip(c: Context): String {
        val p = prefs(c); val now = android.os.Build.FINGERPRINT; if (p.getString("chipFor", "") == now) return p.getString("chip", "")!!
        val name = runCatching { ask() }.getOrDefault(""); if (name.isNotEmpty()) p.edit().putString("chip", name).putString("chipFor", now).apply(); return name
    }
    private fun ask(): String {
        val d = EGL14.eglGetDisplay(EGL14.EGL_DEFAULT_DISPLAY); val v = IntArray(2); if (!EGL14.eglInitialize(d, v, 0, v, 1)) return ""
        val configs = arrayOfNulls<android.opengl.EGLConfig>(1)
        EGL14.eglChooseConfig(d, intArrayOf(EGL14.EGL_RENDERABLE_TYPE, EGL14.EGL_OPENGL_ES2_BIT, EGL14.EGL_SURFACE_TYPE, EGL14.EGL_PBUFFER_BIT, EGL14.EGL_NONE), 0, configs, 0, 1, v, 0); val config = configs[0] ?: return ""
        val context = EGL14.eglCreateContext(d, config, EGL14.EGL_NO_CONTEXT, intArrayOf(EGL14.EGL_CONTEXT_CLIENT_VERSION, 2, EGL14.EGL_NONE), 0)
        val surface = EGL14.eglCreatePbufferSurface(d, config, intArrayOf(EGL14.EGL_WIDTH, 1, EGL14.EGL_HEIGHT, 1, EGL14.EGL_NONE), 0)
        // the app's own windows use this display too, so it stays; only what was made here goes
        try { return if (EGL14.eglMakeCurrent(d, surface, surface, context)) GLES20.glGetString(GLES20.GL_RENDERER) ?: "" else "" }
        finally { EGL14.eglMakeCurrent(d, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_CONTEXT); EGL14.eglDestroySurface(d, surface); EGL14.eglDestroyContext(d, context); EGL14.eglReleaseThread() }
    }

    fun plan(c: Context, own: String, dir: File) = decide(Mode.of(own).takeIf { it != Mode.AUTO } ?: mode(c), phone(c), Ways.of(dir), Noticed.of(dir))
}
