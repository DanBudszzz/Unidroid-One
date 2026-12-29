package dev.unidroid.ui

import android.content.Context
import android.os.Build
import android.os.Environment
import dev.unidroid.AppLog
import dev.unidroid.hybrid.HybridPrep
import dev.unidroid.library.GameEntry
import dev.unidroid.library.GameLibrary
import dev.unidroid.player.LowEnd
import dev.unidroid.player.Noticed
import org.json.JSONObject
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/**
 * A report is one ZIP: what the engine, the game and Unidroid wrote, and a picture of the moment. When something goes wrong
 * Unidroid makes one by itself and puts it into Downloads; nothing is ever sent anywhere.
 */
object Reports {
    val FOLDER: File by lazy { File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS), "Unidroid reports") }
    /** What the game's own process leaves for the library: why there should be a report, and what was on the screen. */
    const val DUE = "report.txt"; const val PICTURE = "report.jpg"
    private const val KEEP = 10; private const val PREFIX = "Unidroid report "

    private fun prefs(c: Context) = c.getSharedPreferences("reports", Context.MODE_PRIVATE)
    fun byItself(c: Context) = prefs(c).getBoolean("auto", true)
    fun byItself(c: Context, on: Boolean) = prefs(c).edit().putBoolean("auto", on).apply()

    /** The same thing about the same game is only reported once for each version of the app. */
    fun automatic(c: Context, g: GameEntry, kind: String, why: String): File? {
        val dir = HybridPrep.dir(c, g); if (!byItself(c) || !HybridPrep.hasFileAccess() || "reported=$kind" in Noticed.of(dir).lines) return null
        return runCatching { toDownloads(c, g, why).also { Noticed.add(dir, "reported=$kind"); AppLog.i("Report", "$kind: ${it.name}") } }.onFailure { AppLog.e("Report", g.title, it) }.getOrNull()
    }

    /** A new report in Downloads. */
    fun toDownloads(c: Context, g: GameEntry?, why: String?): File {
        FOLDER.mkdirs(); val stamp = java.text.SimpleDateFormat("yyyy-MM-dd HH-mm-ss", java.util.Locale.US).format(java.util.Date())
        val name = (g?.title ?: "app").map { if (it.code < 32 || it in "\\/:*?\"<>|") ' ' else it }.joinToString("").trim().take(50).ifEmpty { "game" }
        val f = File(FOLDER, "$PREFIX$name $stamp.zip"); write(c, g, f, why)
        // only its own ones, and never more than a few
        FOLDER.listFiles { x -> x.name.startsWith(PREFIX) && x.name.endsWith(".zip") }.orEmpty().sortedByDescending { it.lastModified() }.drop(KEEP).forEach { it.delete() }
        return f
    }

    /** What games asked for while they ran. Call it in the background. */
    fun due(c: Context) { for (g in GameLibrary.get(c).all()) { val f = File(HybridPrep.dir(c, g), DUE); if (!f.isFile) continue; val l = runCatching { f.readLines() }.getOrDefault(emptyList()); f.delete(); if (l.size > 1) automatic(c, g, l[0], l[1]) } }

    fun write(c: Context, g: GameEntry?, target: File, why: String? = null) {
        val root = g?.let { HybridPrep.dir(c, it) }
        val files = root?.let { d -> arrayListOf(File(d, "runner.log"), File(d, "runner.json"), File(d, "preparation-error.json"), File(d, "ways.txt"), File(d, Noticed.FILE), File(d, "play.txt"), File(d, "last-stopped.txt"), File(d, "last-stuck.txt")).apply {
            File(d, "diagnostics").listFiles().orEmpty().sortedByDescending { it.name }.take(2).forEach { add(File(it, "events.jsonl")) }
            runCatching { add(File(File(JSONObject(File(d, "runner.json").readText()).getString("bundles")).parentFile, "preflight.json")) } } }.orEmpty()
        val picture = g?.let { x -> listOf(File(root, PICTURE), File(Art.dir(c, x.id), Art.SCENE)).filter { it.isFile }.maxByOrNull { it.lastModified() } }
        ZipOutputStream(target.outputStream()).use { zip ->
            fun one(name: String, f: File) { zip.putNextEntry(ZipEntry(name)); f.inputStream().use { it.copyTo(zip) }; zip.closeEntry() }
            zip.putNextEntry(ZipEntry("report.txt")); zip.write(words(c, g, why).toByteArray()); zip.closeEntry()
            if (picture != null) one("screen.jpg", picture)
            for (f in files.filter { it.isFile && it.length() <= 16L shl 20 && it.canonicalPath.startsWith(root!!.canonicalPath + File.separator) }) one(f.relativeTo(root!!).invariantSeparatorsPath, f)
        }
    }

    fun tail(f: File, bytes: Int) = if (!f.isFile) "" else runCatching { java.io.RandomAccessFile(f, "r").use { r -> val n = minOf(r.length(), bytes.toLong()).toInt(); r.seek(r.length() - n); ByteArray(n).also { r.readFully(it) }.decodeToString() } }.getOrDefault("")

    fun words(c: Context, g: GameEntry?, why: String? = null): String = buildString {
        val p = LowEnd.phone(c); val version = runCatching { c.packageManager.getPackageInfo(c.packageName, 0).versionName }.getOrNull() ?: "?"
        if (why != null) append("$why\n\n")
        append("Unidroid ${dev.unidroid.updates.Fixes.version(c, version)}\n${Build.MANUFACTURER} ${Build.MODEL}, Android ${Build.VERSION.RELEASE}${if (Build.VERSION.SDK_INT >= 31) ", ${Build.SOC_MODEL}" else ""}, ${LowEnd.chipName(p.chip)}, ${p.memory} MB of memory\n")
        g?.let { x -> val root = HybridPrep.dir(c, x)
            append("${x.title}, Unity ${x.unityVersion}\nLow-end mode: ${LowEnd.plan(c, x.settings.lowEnd, root).let { "level ${it.level}, height ${it.height}, ${it.why}" }}\n\n== The game's last run\n").append(tail(File(root, "runner.log"), 60000).ifEmpty { "Nothing written yet.\n" })
            for ((f, t) in listOf("last-stopped.txt" to "Where it stopped", "last-stuck.txt" to "What it hung in", "ways.txt" to "What Unidroid does differently for it", Noticed.FILE to "What Unidroid noticed")) tail(File(root, f), 6000).takeIf { it.isNotEmpty() }?.let { append("\n== $t\n").append(it) } }
        AppLog.lastCrash()?.let { append("\n== Unidroid's last crash\n").append(it) }
        append("\n== Unidroid since it was opened\n").append(AppLog.text())
    }
}
