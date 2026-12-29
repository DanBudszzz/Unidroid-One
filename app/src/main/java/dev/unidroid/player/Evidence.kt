package dev.unidroid.player

import java.security.MessageDigest

/** Finds in the logs of a run what someone who wants to mend it looks for first. Nothing here touches Android. */
object Evidence {
    /** An error the game or the engine reported. [where]: the first place in the code that isn't the engine's. */
    class Fault(val what: String, val where: String, val at: String, var times: Int = 1)
    private val ENTRY = Regex("\\s*(\\d+\\.\\d+)s \\[(\\w+)] (.*)"); private val CALL = Regex("\\s*(?:at )?([\\w.`+<>\\[\\],/|$]+[.:][\\w.`<>|$]+) ?\\(.*")

    fun faults(log: String): List<Fault> {
        val found = LinkedHashMap<String, Fault>(); val l = log.lines(); var i = 0
        while (i < l.size) {
            val m = ENTRY.matchEntire(l[i++]) ?: continue; if (m.groupValues[2] !in setOf("Exception", "Error", "Assert")) continue
            var where = ""; while (i < l.size && !ENTRY.matches(l[i])) { val c = CALL.matchEntire(l[i++])?.groupValues?.get(1); if (where.isEmpty() && c != null && OWN.none { c.startsWith(it) }) where = c }
            val what = m.groupValues[3].trim().take(300); val key = plain(what) + where
            found[key]?.let { it.times++ } ?: run { found[key] = Fault(what, where, m.groupValues[1]) }
        }
        return found.values.toList()
    }
    private val OWN = listOf("UnityEngine.", "UnityEngine:", "Unidroid", "System.", "HybridCLR")
    /** The same error with other numbers in it is the same error. */
    fun plain(s: String) = s.replace(Regex("0x[0-9a-fA-F]+|\\d+"), "#")

    private val PREPARING = Regex("\\s*\\d+\\.\\d+s \\[Log] \\[Unidroid] ( |patching |patched |loading |loaded |engine bridge: [^:]+: .*(machine code|class names in|fitted to the phone|do nothing here)).*")
    /** Without the hundreds of lines about how the game's code was fitted to the phone. */
    fun quiet(log: String): String { var left = 0; val rest = log.lines().filter { l -> !PREPARING.matches(l).also { if (it) left++ } }; return (if (left > 0) "($left lines about getting the game's code ready are only in the whole log)\n" else "") + rest.joinToString("\n") }

    /** What Android wrote when the game's process broke down: the reason and the calls that led there. */
    fun crash(android: String, most: Int = 30): List<String> {
        val l = android.lines(); val from = l.indexOfLast { CRASH.containsMatchIn(it) && ("Fatal signal" in it || "FATAL EXCEPTION" in it || "*** ***" in it) }; if (from < 0) return emptyList()
        return l.drop(from).filter { CRASH.containsMatchIn(it) }.map { it.substringAfter(CRASH.find(it)!!.value).trimStart(':', ' ').trimEnd() }.filter { it.isNotBlank() && !NOISE.containsMatchIn(it) }.take(most)
    }
    private val CRASH = Regex(" [FE] (DEBUG|libc|CRASH|AndroidRuntime) *:"); private val NOISE = Regex("^(x\\d+|lr|r\\d+|sp|\\*\\*\\*|Build fingerprint|ABI|Timestamp|Process uptime|uid|tagged_addr|esr)\\b|^\\*{3}")
    /** The first of these calls, without the numbers that differ from phone to phone. */
    fun place(crash: List<String>): String = crash.firstOrNull { it.startsWith("#00") || it.startsWith("at ") }?.let { c -> if (c.startsWith("at ")) c.substringBefore('(') else plain(c.substringAfterLast('/').substringBefore(" (BuildId").substringBefore('+')) } ?: ""

    /**
     * The same for everybody who has the same trouble with the same game, so that reports about it find each other. Only a game
     * that stops has a [place] that says more than what it is.
     */
    fun code(game: String, what: Wrong, place: String = ""): String {
        val h = MessageDigest.getInstance("SHA-256").digest(listOf(game.trim().lowercase(), what.key, if (what == Wrong.STOPS) plain(place) else "").joinToString("|").toByteArray())
        return "U-" + (0 until 6).map { "ABCDEFGHJKMNPQRSTUVWXYZ23456789"[(h[it].toInt() and 255) % 31] }.joinToString("")
    }

    private val PATH = Regex("(?:file://)?/(?:storage|sdcard|data|mnt)/(?:[^\"'<>|:*?\\n]|'(?=\\w))*")
    /** For what will be public: of a place on the phone only its end, and nobody's name for a folder. */
    fun scrub(s: String): String = PATH.replace(s) { m -> val p = m.value.trimEnd(); val i = Regex("[^/]*_Data/|StreamingAssets/").find(p)?.range?.first; "…/" + (if (i != null) scrub(p.substring(i)) else p.substringAfterLast('/')) + m.value.substring(p.length) }
}
