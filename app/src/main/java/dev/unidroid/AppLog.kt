package dev.unidroid

import android.content.Context
import android.os.Build
import android.util.Log
import java.io.File
import java.io.PrintWriter
import java.io.StringWriter
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * The session log: everything noteworthy since the app was opened. It starts
 * empty on every launch; a crash is kept in a separate file so it can still be
 * read (and copied) after reopening the app.
 */
object AppLog {
    private var file: File? = null
    private var crashFile: File? = null
    private val time = SimpleDateFormat("HH:mm:ss.SSS", Locale.US)
    private const val MAX_BYTES = 4L shl 20

    /** Call once per app start in the main process. */
    fun start(context: Context) {
        val dir = context.filesDir
        file = File(dir, "session.log")
        crashFile = File(dir, "last-crash.log")
        val version = runCatching { context.packageManager.getPackageInfo(context.packageName, 0).versionName }.getOrNull() ?: "?"
        runCatching {
            file!!.writeText("Unidroid $version — session started ${SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).format(Date())}\n" +
                "Device: ${Build.MANUFACTURER} ${Build.MODEL} (${Build.HARDWARE}), Android ${Build.VERSION.RELEASE} / API ${Build.VERSION.SDK_INT}\n" +
                "ABIs: ${Build.SUPPORTED_ABIS.joinToString()} · this app runs as ${if (android.os.Process.is64Bit()) "64" else "32"}-bit (${System.getProperty("os.arch")})\n\n")
        }
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { t, e ->
            runCatching {
                val trace = stack(e)
                append("CRASH", "in thread ${t.name}: $trace")
                crashFile?.writeText("Crash at ${SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).format(Date())} in thread ${t.name}\n$trace\n\n--- session log up to the crash ---\n" + (file?.readText() ?: ""))
            }
            previous?.uncaughtException(t, e)
        }
    }

    fun i(tag: String, msg: String) { Log.i("Unidroid/$tag", msg); append(tag, msg) }
    fun w(tag: String, msg: String) { Log.w("Unidroid/$tag", msg); append("$tag ⚠", msg) }
    fun e(tag: String, msg: String, t: Throwable? = null) {
        Log.e("Unidroid/$tag", msg, t)
        append("$tag ✗", if (t != null) "$msg\n${stack(t)}" else msg)
    }

    @Synchronized private fun append(tag: String, msg: String) {
        val f = file ?: return
        runCatching {
            if (f.length() > MAX_BYTES) return
            f.appendText("${time.format(Date())} [$tag] $msg\n")
        }
    }

    fun text(): String = runCatching { file?.readText() }.getOrNull() ?: "(no log yet)"
    fun lastCrash(): String? = runCatching { crashFile?.takeIf { it.isFile }?.readText() }.getOrNull()
    fun clearCrash() { runCatching { crashFile?.delete() } }

    private fun stack(t: Throwable): String = StringWriter().also { t.printStackTrace(PrintWriter(it)) }.toString().take(6000)
}
