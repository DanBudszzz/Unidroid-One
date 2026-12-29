package dev.unidroid.ui

import android.content.Context
import android.os.Build
import android.os.Environment
import dev.unidroid.AppLog
import dev.unidroid.hybrid.HybridPrep
import dev.unidroid.library.GameEntry
import dev.unidroid.library.GameLibrary
import dev.unidroid.player.Evidence
import dev.unidroid.player.LowEnd
import dev.unidroid.player.Noticed
import dev.unidroid.player.RunLog
import dev.unidroid.player.RunWatch
import dev.unidroid.player.Wrong
import org.json.JSONObject
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/**
 * A report is one ZIP about a game's last run: its log (player/RunLog.kt), what the engine, the game and Android wrote, and a
 * picture of the moment. The two runs before are in it as well, to compare. When something goes wrong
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

    /** The same thing about the same game is only reported once for each version of the app. [logged]: the run's log says it already. */
    fun automatic(c: Context, g: GameEntry, kind: String, why: String, logged: Boolean = false): File? {
        val dir = HybridPrep.dir(c, g); if (!logged) RunLog.newest(dir)?.let { RunLog.add(it, RunLog.mark(Wrong.found(kind), "unidroid", null, why)) }
        if (!byItself(c) || !HybridPrep.hasFileAccess() || "reported=$kind" in Noticed.of(dir).lines) return null
        return runCatching { toDownloads(c, g, why).also { Noticed.add(dir, "reported=$kind"); AppLog.i("Report", "$kind: ${it.name}") } }.onFailure { AppLog.e("Report", g.title, it) }.getOrNull()
    }

    /** The report in Downloads. There is one for each run: asked for again it is the same file, made anew only if the log has grown since. */
    fun toDownloads(c: Context, g: GameEntry?, why: String?): File {
        FOLDER.mkdirs(); val run = g?.let { RunLog.newest(HybridPrep.dir(c, it)) }
        val name = (g?.title ?: "app").map { if (it.code < 32 || it in "\\/:*?\"<>|") ' ' else it }.joinToString("").trim().take(50).ifEmpty { "game" }
        val f = File(FOLDER, "$PREFIX$name ${run?.name ?: SimpleDateFormat("yyyyMMdd", Locale.US).format(Date())}.zip"); if (run != null && fresh(f, run)) return f
        val part = File(FOLDER, f.name + ".part"); try { write(c, g, part, why); f.delete(); if (!part.renameTo(f)) error("The report could not be put into Downloads") } finally { part.delete() }
        // only its own ones, and never more than a few
        FOLDER.listFiles { x -> x.name.startsWith(PREFIX) && x.name.endsWith(".zip") }.orEmpty().sortedByDescending { it.lastModified() }.drop(KEEP).forEach { it.delete() }
        return f
    }
    fun fresh(report: File, run: File) = report.isFile && report.lastModified() >= File(run, RunLog.FILE).lastModified()

    /** What games asked for while they ran. Call it in the background. */
    fun due(c: Context) { for (g in GameLibrary.get(c).all()) { val f = File(HybridPrep.dir(c, g), DUE); if (!f.isFile) continue; val l = runCatching { f.readLines() }.getOrDefault(emptyList()); f.delete(); if (l.size > 1) automatic(c, g, l[0], l[1], RunLog.newest(f.parentFile!!) != null) } }

    fun write(c: Context, g: GameEntry?, target: File, why: String? = null) {
        val root = g?.let { HybridPrep.dir(c, it) }; val runs = root?.let { RunLog.all(it).take(3) }.orEmpty(); val run = runs.firstOrNull()
        val files = root?.let { d -> arrayListOf(File(d, "runner.json"), File(d, "preparation-error.json"), File(d, "ways.txt"), File(d, Noticed.FILE), File(d, "play.txt"), File(d, "last-stopped.txt"), File(d, "last-stuck.txt")).apply {
            if (run == null) add(File(d, "runner.log"))
            File(d, "diagnostics").listFiles().orEmpty().maxByOrNull { it.name }?.let { add(File(it, "events.jsonl")) }
            runCatching { add(File(File(JSONObject(File(d, "runner.json").readText()).getString("bundles")).parentFile, "preflight.json")) } } }.orEmpty()
        val seen = run?.let { r -> r.listFiles { x -> x.name.endsWith(".jpg") }.orEmpty().toList() }.orEmpty()
        val picture = g?.let { x -> (seen + listOf(File(root, PICTURE), File(Art.dir(c, x.id), Art.SCENE))).filter { it.isFile }.maxByOrNull { it.lastModified() } }
        ZipOutputStream(target.outputStream()).use { zip ->
            fun one(name: String, f: File, most: Int = 6 shl 20) { zip.putNextEntry(ZipEntry(name)); if (f.length() <= most) f.inputStream().use { it.copyTo(zip) } else { zip.write(head(f, most / 8)); zip.write("\n\n(${f.length() shr 10} KB in all, the middle is left out)\n\n".toByteArray()); zip.write(tail(f, most - most / 8).toByteArray()) }; zip.closeEntry() }
            zip.putNextEntry(ZipEntry("report.txt")); zip.write(words(c, g, why).toByteArray()); zip.closeEntry()
            if (picture != null) one("screen.jpg", picture)
            runs.forEachIndexed { i, r -> val to = if (i == 0) "run" else "earlier/${r.name}"; val most = if (i == 0) 6 shl 20 else 1 shl 20
                for (f in r.listFiles().orEmpty().sortedBy { it.name }) if (f.isFile && f.name != RunLog.TOLD && f.name != RunLog.ENGINE && (i == 0 || !f.name.endsWith(".jpg"))) one("$to/${f.name}", f, most)
                RunLog.engine(root!!, r).takeIf { it.isFile }?.let { one("$to/${RunLog.ENGINE}", it, most) } }
            for (f in files.filter { it.isFile && it.canonicalPath.startsWith(root!!.canonicalPath + File.separator) }) one(f.relativeTo(root!!).invariantSeparatorsPath, f)
        }
    }

    private fun head(f: File, bytes: Int) = f.inputStream().use { s -> val b = ByteArray(bytes); var n = 0; while (n < bytes) { val k = s.read(b, n, bytes - n); if (k < 0) break; n += k }; b.copyOf(n) }
    fun tail(f: File, bytes: Int) = if (!f.isFile) "" else runCatching { java.io.RandomAccessFile(f, "r").use { r -> val n = minOf(r.length(), bytes.toLong()).toInt(); r.seek(r.length() - n); ByteArray(n).also { r.readFully(it) }.decodeToString() } }.getOrDefault("")

    /** The last run of a game, taken apart. */
    class Case(c: Context, g: GameEntry, said: Wrong? = null) {
        private val root = HybridPrep.dir(c, g); val folder = RunLog.newest(root); val run = folder?.let { RunLog.read(it) }
        val engine: String by lazy { tail(RunLog.engine(root, folder), 1 shl 20) }
        val faults by lazy { Evidence.faults(engine) }
        val crash by lazy { folder?.let { Evidence.crash(tail(File(it, RunLog.ANDROID), 512 shl 10)) }.orEmpty() }
        /** What it is about: what the player said last, or else what Unidroid found. */
        val what: Wrong? = said ?: run?.marks?.let { m -> m.lastOrNull { it.player } ?: m.lastOrNull() }?.what
        val code by lazy { Evidence.code(g.product.ifEmpty { g.title }, what ?: Wrong.OTHER, run?.events?.lastOrNull { it.text.startsWith("place ") }?.text?.substring(6) ?: Evidence.place(crash)) }
        /** The short form: enough to see what it is without the ZIP. */
        fun facts(faultsShown: Int = 5, crashShown: Int = 10): String = buildString {
            append("Report $code\n"); val r = run ?: return@buildString
            for (m in r.marks) append("${RunLog.clock(m.at)}  ${m.what.form}${if (m.player) ", says the player" else ", found by Unidroid"}${if (m.why.isEmpty()) "" else ": ${m.why}"}${m.picture?.takeIf { File(folder, it).isFile }?.let { " ($it)" } ?: ""}\n")
            r.summary().forEach { append(it).append('\n') }; append('\n')
            for ((k, v) in r.head) if (k != "began" && k != "game") append("$k: $v\n")
            if (crash.isNotEmpty()) append("\nHow it broke down\n").append(crash.take(crashShown).joinToString("\n")).append('\n')
            if (faults.isNotEmpty()) { append("\nErrors in the log: ${faults.sumOf { it.times }}\n"); for (f in faults.take(faultsShown)) append("${if (f.times > 1) "${f.times}x " else ""}${f.what}${if (f.where.isEmpty()) "" else "  in ${f.where}"}  (at ${f.at} s)\n") }
            val n = Noticed.of(root).lines.filter { !it.startsWith("app=") && !it.startsWith("reported=") }; if (n.isNotEmpty()) append("\nNoticed: ${n.joinToString("; ")}\n")
            val last = r.lines.takeLast(8); if (last.isNotEmpty()) append("\nThe end of the run\n").append(last.joinToString("\n") { "${RunLog.clock(it.at)}  ${it.text}" }).append('\n')
        }
    }

    fun words(c: Context, g: GameEntry?, why: String? = null): String = buildString {
        if (why != null) append("$why\n\n"); val case = g?.let { Case(c, it) }
        if (case?.run != null) append("${g.title}\n").append(case.facts(20, 30))
        else { val p = LowEnd.phone(c); val version = runCatching { c.packageManager.getPackageInfo(c.packageName, 0).versionName }.getOrNull() ?: "?"
            append("Unidroid ${dev.unidroid.updates.Fixes.version(c, version)}\n${RunWatch.phone()}, Android ${Build.VERSION.RELEASE}${if (Build.VERSION.SDK_INT >= 31) ", ${Build.SOC_MODEL}" else ""}, ${LowEnd.chipName(p.chip)}, ${p.memory} MB of memory\n"); if (g != null) append("${g.title}, Unity ${g.unityVersion}\n") }
        if (g != null && case != null) { val root = HybridPrep.dir(c, g)
            for ((f, t) in listOf("last-stopped.txt" to "Where it stopped", "last-stuck.txt" to "What it hung in", "ways.txt" to "What Unidroid does differently for it")) tail(File(root, f), 6000).takeIf { it.isNotEmpty() }?.let { append("\n== $t\n").append(it) }
            case.folder?.let { append("\n== The run\n").append(tail(File(it, RunLog.FILE), 40000)) }
            append("\n== What the engine and the game wrote (the end of it)\n").append(Evidence.quiet(case.engine).takeLast(60000).ifEmpty { "Nothing written yet.\n" }) }
        AppLog.lastCrash()?.let { append("\n== Unidroid's last crash\n").append(it) }
        append("\n== Unidroid since it was opened\n").append(AppLog.text())
    }
}
