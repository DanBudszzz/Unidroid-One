package dev.unidroid.player

import java.io.File
import java.text.SimpleDateFormat
import java.util.Locale

/** What a player can say is wrong. [form]: the words for it in a report. */
enum class Wrong(val key: String, val title: String, val form: String) {
    PICTURE("picture", "The picture", "The picture is wrong"), SOUND("sound", "The sound", "The sound is wrong or missing"), SLOW("slow", "It is slow or stutters", "It is slow or stutters"),
    TEXT("text", "The text", "The text is wrong or missing"), TOUCH("touch", "Touch or buttons", "Touch or buttons don't work"), STOPS("stops", "It stops or doesn't start", "It stops or doesn't start"), OTHER("other", "Something else", "Something else");

    companion object {
        fun of(key: String) = entries.firstOrNull { it.key == key } ?: OTHER
        /** For what Unidroid found by itself ([Trouble.Kind] and the kinds in GameActivity). */
        fun found(kind: String) = when (kind) { "picture", "empty", "pink" -> PICTURE; "slow" -> SLOW; "stopped", "stuck", "memory" -> STOPS; else -> OTHER }
    }
}

/**
 * The log of every start, in a folder of its own beside the game's prepared files: runs/<when>/run.txt. It begins with what was
 * true for that run (versions, phone, settings), then comes a line with figures every ten seconds and one for each thing that
 * happened. The game's process and the engine bridge (PcRun.cs) write it; a report is made out of it (ui/Reports.kt).
 *   key=value                                    the head, up to the first empty line
 *   12s now fps=58 slow=16.9 mem=812 free=2100   figures of the app; "in" instead of "now": figures of the engine
 *   15s wrong=sound by=player pic=wrong-1.jpg    anything else is an event
 */
object RunLog {
    const val FOLDER = "runs"; const val FILE = "run.txt"; const val ENGINE = "engine.log"; const val ANDROID = "android.log"
    /** There once the player has seen to what was noted in this run. */
    const val TOLD = "told"
    private const val KEEP = 5; private const val MOST = 1L shl 20
    private val NAME = Regex("\\d{8}-\\d{6}(-\\d+)?")

    /** The newest first. */
    fun all(dir: File): List<File> = File(dir, FOLDER).listFiles { f -> f.isDirectory && NAME.matches(f.name) }.orEmpty().sortedByDescending { it.name }
    fun newest(dir: File): File? = all(dir).firstOrNull()

    /** Before each start. What the engine wrote in the run before goes into that run's folder, and the oldest runs go. */
    fun begin(dir: File, head: List<Pair<String, String>>, now: Long = System.currentTimeMillis()): File {
        val had = all(dir); val engine = File(dir, "runner.log")
        had.firstOrNull()?.let { last -> if (engine.isFile && !File(last, ENGINE).exists() && engine.lastModified() >= read(last).began - 2000) engine.renameTo(File(last, ENGINE)) }
        had.drop(KEEP - 1).forEach { it.deleteRecursively() }
        val name = SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(java.util.Date(now)); var f = File(File(dir, FOLDER), name); var n = 1; while (!f.mkdirs() && n < 9) f = File(File(dir, FOLDER), "$name-${n++}")
        File(f, FILE).writeText((head + ("began" to "$now")).joinToString("") { (k, v) -> "$k=${v.replace('\n', ' ')}\n" } + "\n"); return f
    }

    /** One line, with the time since the start. [began]: as in the head. */
    fun add(run: File, began: Long, text: String, now: Long = System.currentTimeMillis()) { val f = File(run, FILE); if (f.length() < MOST) runCatching { f.appendText("${(now - began).coerceAtLeast(0) / 1000}s ${text.replace('\n', ' ')}\n") } }
    /** After the run is over: it belongs to its end, however much later it is written. */
    fun add(run: File, text: String) { val r = read(run); add(run, r.began, text, r.began + r.seconds * 1000L) }
    fun mark(what: Wrong, by: String, picture: String? = null, why: String = "") = "wrong=${what.key} by=$by${if (picture != null) " pic=$picture" else ""}${if (why.isNotBlank()) " $why" else ""}"

    fun read(run: File): Run = parse(runCatching { File(run, FILE).readText() }.getOrDefault(""))
    fun parse(text: String): Run {
        val l = text.lines(); val head = LinkedHashMap<String, String>(); var i = 0
        while (i < l.size && l[i].isNotEmpty()) { head[l[i].substringBefore('=')] = l[i].substringAfter('=', ""); i++ }
        return Run(head, l.drop(i + 1).mapNotNull { x -> LINE.matchEntire(x)?.let { Line(it.groupValues[1].toInt(), it.groupValues[2]) } })
    }
    private val LINE = Regex("(\\d{1,8})s (.+)")
    class Line(val at: Int, val text: String)

    /** Where the engine's own log of a run is: the one still being written lies beside the prepared files. */
    fun engine(dir: File, run: File?): File = run?.let { File(it, ENGINE) }?.takeIf { it.isFile || newest(dir) != run } ?: File(dir, "runner.log")

    fun long(seconds: Int) = if (seconds < 120) "$seconds seconds" else "${seconds / 60} minutes"
    fun clock(seconds: Int) = if (seconds >= 3600) "%d:%02d:%02d".format(Locale.US, seconds / 3600, seconds / 60 % 60, seconds % 60) else "%d:%02d".format(Locale.US, seconds / 60, seconds % 60)
}

/** One run as it was written down. */
class Run(val head: Map<String, String>, val lines: List<RunLog.Line>) {
    class Mark(val at: Int, val what: Wrong, val player: Boolean, val picture: String?, val why: String)
    val began: Long get() = head["began"]?.toLongOrNull() ?: 0L
    val seconds: Int get() = lines.lastOrNull()?.at ?: 0
    private fun figures(l: RunLog.Line) = l.text.startsWith("now ") || l.text.startsWith("in ")
    val events get() = lines.filter { !figures(it) }
    fun numbers(key: String): List<Pair<Int, Float>> = lines.filter(::figures).mapNotNull { l -> l.text.split(' ').firstOrNull { it.startsWith("$key=") }?.substring(key.length + 1)?.toFloatOrNull()?.let { l.at to it } }

    val marks: List<Mark> get() = events.filter { it.text.startsWith("wrong=") }.map { l ->
        val p = l.text.split(' ', limit = 4); val pic = p.firstOrNull { it.startsWith("pic=") }?.substring(4); val named = 2 + (if (pic != null) 1 else 0)
        Mark(l.at, Wrong.of(p[0].substring(6)), "by=player" in p, pic, l.text.split(' ', limit = named + 1).getOrElse(named) { "" }) }
    val end: String? get() = events.lastOrNull { it.text.startsWith("ended") }?.text?.removePrefix("ended")?.trim()
    val first: Int? get() = events.firstOrNull { it.text.startsWith("first picture") }?.at
    /** The phone's media volume was off all the time. */
    val muted: Boolean get() = numbers("volume").let { v -> v.isNotEmpty() && v.all { it.second == 0f } }
    val heard: Boolean? get() = (numbers("sound") + numbers("own")).takeIf { it.isNotEmpty() }?.any { it.second > 0.002f }

    /** The run in a few lines, for whoever reads the report first. */
    fun summary(): List<String> = buildList {
        fun f(x: Float) = "%.0f".format(Locale.US, x)
        add("It ran for ${RunLog.clock(seconds)}${first?.let { ", the first picture came after $it s" } ?: ", no picture of the game came"}${end?.let { ", ended $it" } ?: ", no end was written"}.")
        val slow = numbers("slow").map { it.second }.filter { it > 0 }.sorted(); val from = (first ?: 0) + 11   // getting started takes long, and that is no stutter
        val wait = numbers("longest").filter { it.first >= from }.maxByOrNull { it.second }
        if (slow.isNotEmpty()) add("Speed while something moves: ${f(1000 / slow[slow.size / 2])} pictures a second, ${f(1000 / slow.last())} at the slowest${wait?.let { ". The longest wait was ${f(it.second)} ms, at ${RunLog.clock(it.first)}" } ?: ""}.")
        val mem = numbers("mem"); val free = numbers("free"); if (mem.isNotEmpty()) add("Memory: ${f(mem.maxOf { it.second })} MB used at most${if (free.isNotEmpty()) ", ${f(free.minOf { it.second })} MB free at least" else ""}${numbers("swap").maxOfOrNull { it.second }?.takeIf { it > 50 }?.let { ", ${f(it)} MB moved out" } ?: ""}.")
        if (muted) add("Sound: the phone's media volume was at 0.") else heard?.let { h -> add(if (h) "Sound: something was heard." else if (numbers("playing").any { it.second > 0 }) "Sound: the game played something, but it stayed silent." else "Sound: the game played nothing.") }
        numbers("hot").maxOfOrNull { it.second }?.takeIf { it >= 2 }?.let { add("The phone got hot (${f(it)} of 6), so Android slowed it down.") }
        numbers("errors").lastOrNull()?.takeIf { it.second > 0 }?.let { add("Errors in the game's code: ${f(it.second)}.") }
    }
}
