package dev.unidroid.player

import java.io.File

/**
 * What Unidroid saw while a game ran, one line for each thing. The engine bridge (PcLow.cs) and [Noticer] add lines, both in the
 * game's process; the next start and the game's page read them. An update of the app starts a new list: what was wrong may be mended.
 */
class Noticed(val lines: List<String>) {
    private fun all(key: String) = lines.filter { it.startsWith("$key=") }.map { it.substring(key.length + 1) }
    /** How often the picture was made smaller because the game was slow; back to 0 once it turned out not to help. */
    val step: Int get() = if (all("nohelp").isNotEmpty()) 0 else all("slow").size.coerceAtMost(2)
    /** How long a picture took (ms * 10) when it was slow the last time. */
    val pace: Int get() = all("slow").lastOrNull()?.toIntOrNull() ?: 0
    /** Nothing about being slow is left to try. */
    val slowForGood get() = all("nohelp").isNotEmpty() || all("slow").size > 2
    val plain get() = all("plain")

    /** In the reader's words, for the game's page. */
    fun words(): List<String> = buildList {
        if (plain.isNotEmpty()) add(if (plain.size == 1) "This phone can't draw one of the game's effects, so it came out pink. A plain one stands in for it." else "This phone can't draw ${plain.size} of the game's effects, so they came out pink. Plain ones stand in for them.")
        if (all("pinkstays").isNotEmpty()) add("Parts of the picture came out pink, and no other effect helped.")
        if (step > 0) add("It was slow, so it is drawn in a smaller size now.") else if (all("nohelp").isNotEmpty()) add("It was slow. A smaller picture didn't help, so it has its full size again.")
        if (all("empty").isNotEmpty()) add("Its picture stayed ${all("empty").last()} for a while.")
    }

    companion object {
        const val FILE = "noticed.txt"
        fun of(dir: File) = Noticed(runCatching { File(dir, FILE).readLines() }.getOrDefault(emptyList()))
        /** To be called before each start. */
        fun begin(dir: File, app: String) { val f = File(dir, FILE); if (runCatching { f.readLines().firstOrNull() }.getOrNull() != "app=$app") f.writeText("app=$app\n") }
        fun forget(dir: File) { File(dir, FILE).delete() }
        @Synchronized fun add(dir: File, line: String) { if (line !in of(dir).lines) runCatching { File(dir, FILE).appendText(line + "\n") } }
    }
}

/**
 * Weighs over time what the tiny copy of the screen shows (native/src/pictures.cpp): a picture that stays empty, one that comes
 * out pink, and a game that can't keep up. [earlier]: what earlier runs found. Nothing here touches Android, so it can be checked alone.
 */
class Noticer(private val earlier: Noticed) {
    /** ASK: say so and offer another way. ACT: take it, because nothing was shown yet and nobody touched the game. */
    enum class Word { ASK, ACT, PINK, SLOW }
    /** One look: shares are in thousandths, [pace] in tenths of a millisecond, [still] in milliseconds. */
    class Look(val looks: Int, val still: Int, val dark: Int, val white: Int, val pink: Int, val pace: Int)

    private var began = -1L; private var empty = -1L; private var shown = false; private var asked = false; private var acted = false; private var pink = 0; private var toldPink = false
    private var moving = 0; private var slow = 0; private var told = false; private val paces = ArrayList<Int>()
    /** What it was that stayed: "black" or "white". */
    var colour = ""; private set
    /** The line for "noticed.txt" that goes with SLOW. */
    var line = ""; private set

    /** To be called every [EACH] ms while the game's own picture is to be seen. [touched]: when somebody touched it last. */
    fun look(now: Long, l: Look, touched: Long): Word? {
        if (l.looks == 0) return null; if (began < 0) began = now
        if (l.dark >= FULL || l.white >= FULL) {
            colour = if (l.dark >= FULL) "black" else "white"; if (empty < 0) empty = now; val so = now - empty
            if (!asked && so >= (if (shown) LATER else SOON)) { asked = true; return Word.ASK }
            if (!shown && !acted && so >= GIVE_UP && touched < empty) { acted = true; return Word.ACT }
        } else { shown = true; empty = -1 }
        // the bridge looks for the effect that does it; what is still pink after that is worth a report
        if (l.pink >= 15) { if (++pink * EACH >= PINK && !toldPink) { toldPink = true; return Word.PINK } } else pink = 0
        if (l.still < 500 && l.pace > 0 && now - began > WARM) {
            moving++; paces += l.pace; if (l.pace > SLOW) slow++
            if (!told && slow * EACH >= SLOW_FOR && slow * 2 > moving) {
                told = true; val p = paces.sorted()[paces.size / 2]
                // a smaller picture that is no faster isn't worth it: then it isn't the drawing that takes so long
                line = if (earlier.step > 0 && p > earlier.pace * 9 / 10) "nohelp=$p" else "slow=$p"; return if (earlier.slowForGood) null else Word.SLOW
            }
        }
        return null
    }

    companion object {
        const val EACH = 2000L
        private const val FULL = 997; private const val SOON = 30_000L; private const val LATER = 60_000L; private const val GIVE_UP = 75_000L; private const val PINK = 60_000L
        /** Slower than about 20 pictures a second counts (ms * 10): films and some games run at 24 or 30 on purpose. */
        private const val SLOW = 500; private const val SLOW_FOR = 24_000L; private const val WARM = 15_000L
    }
}
