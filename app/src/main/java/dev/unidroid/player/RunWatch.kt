package dev.unidroid.player

import android.app.ActivityManager
import android.content.Context
import android.media.AudioManager
import android.os.Build
import android.os.PowerManager
import dev.unidroid.library.GameEntry
import dev.unidroid.runtime.GameLibraries
import dev.unidroid.runtime.GamePictures
import java.io.File
import java.util.Locale

/** Writes the app's side of a run's log (RunLog.kt), in the game's own process. All of it happens on [on], away from the game. */
class RunWatch(private val c: Context, private val run: File, private val began: Long, private val on: android.os.Handler) {
    private var count = -1; private var at = 0L; private var due = 0L; private var touches = 0; private var over = false
    private val activities by lazy { c.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager }; private val audio by lazy { c.getSystemService(Context.AUDIO_SERVICE) as AudioManager }; private val power by lazy { c.getSystemService(Context.POWER_SERVICE) as PowerManager }

    fun event(text: String) { val now = System.currentTimeMillis(); if (!over) on.post { RunLog.add(run, began, text, now) } }
    /** The last line; written at once, because the process is about to go. */
    fun end(how: String) { if (over) return; over = true; RunLog.add(run, began, "ended $how") }
    fun touch() { touches++ }
    val volume: Int get() = runCatching { audio.getStreamVolume(AudioManager.STREAM_MUSIC) }.getOrDefault(-1)
    fun file(name: String) = File(run, name)

    /** Called every two seconds with the number of pictures so far; every fifth time a line comes of it. After a break it counts anew. */
    fun beat(pictures: Int, now: Long = android.os.SystemClock.uptimeMillis()) {
        if (count < 0 || pictures < count) { count = pictures; at = now; due = now + EACH; return }
        if (now < due) return
        val fps = (pictures - count) * 1000f / (now - at).coerceAtLeast(1); val pace = runCatching { GamePictures.look(GamePictures.PACE) }.getOrDefault(0); val taps = touches
        count = pictures; at = now; due = now + EACH; touches = 0; val time = System.currentTimeMillis(); if (!over) on.post { RunLog.add(run, began, line(fps, pace, taps), time) }
    }
    fun rest() { count = -1 }

    private fun line(fps: Float, pace: Int, taps: Int) = buildString {
        append("now fps=").append("%.0f".format(Locale.US, fps)); if (pace > 0) append(" slow=").append(pace / 10f)
        val m = memory(); append(" mem=").append(m.first); if (m.second > 0) append(" swap=").append(m.second)
        runCatching { ActivityManager.MemoryInfo().also { activities.getMemoryInfo(it) } }.getOrNull()?.let { append(" free=").append(it.availMem shr 20); if (it.lowMemory) append(" short=1") }
        if (Build.VERSION.SDK_INT >= 29) runCatching { power.currentThermalStatus }.getOrNull()?.let { append(" hot=").append(it) }
        append(" volume=").append(volume); GameLibraries.heard().let { if (it >= 0) append(" own=").append(it / 1000f) }; if (taps > 0) append(" taps=").append(taps)
    }

    companion object {
        private const val EACH = 9_500L
        /** What this process uses, and what of it Android moved out of the way (MB). */
        fun memory(): Pair<Int, Int> { var a = 0; var b = 0; runCatching { File("/proc/self/status").forEachLine { l -> if (l.startsWith("VmRSS:")) a = mb(l) else if (l.startsWith("VmSwap:")) b = mb(l) } }; return a to b }
        private fun mb(l: String) = (l.filter { it.isDigit() }.toLongOrNull() ?: 0L).shr(10).toInt()

        fun phone(): String { val maker = Build.MANUFACTURER.replaceFirstChar { it.uppercase() }; return if (Build.MODEL.startsWith(maker, true)) Build.MODEL else "$maker ${Build.MODEL}" }
        /** What is true for the run that is about to begin. A report made days later must not say what is true then. */
        fun head(c: Context, g: GameEntry, app: String, engine: String, plan: LowEnd.Plan, dir: File): List<Pair<String, String>> {
            val p = LowEnd.phone(c); val s = g.settings
            return listOf("app" to app, "game" to g.title, "unity" to (g.unityVersion ?: "unknown"), "engine" to engine, "parts" to g.parts.joinToString(", ").ifEmpty { "none known" },
                "phone" to phone(), "android" to "${Build.VERSION.RELEASE}${if (Build.VERSION.SDK_INT >= 31) ", ${Build.SOC_MANUFACTURER} ${Build.SOC_MODEL}" else ""}", "chip" to LowEnd.chipName(p.chip), "memory" to "${p.memory} MB", "storage" to "${dir.usableSpace shr 20} MB free",
                "language" to Locale.getDefault().toLanguageTag(), "lowend" to if (plan.level == 0) "off" else "level ${plan.level}, height ${plan.height}, because ${plan.why?.name?.lowercase()}",
                "settings" to listOfNotNull("fill the screen".takeIf { s.fillScreen }, "taps press keys".takeIf { s.tapKeys }, "finger as a mouse".takeIf { s.fingerMouse }, "larger text".takeIf { s.largerText }, "buttons on the screen".takeIf { s.keyOverlay }).joinToString(", ").ifEmpty { "none" },
                "ways" to Ways.of(dir).let { w -> if (w.any) w.text().replace('\n', ' ') else "normal" })
        }
    }
}
