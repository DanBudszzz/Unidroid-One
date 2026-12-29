package dev.unidroid.player

import java.io.File

/** What the story said, as the engine bridge writes it down (PcRead.cs): one line of the file for each, "who, tab, what". */
class Line(val who: String, val what: String) {
    companion object {
        const val FILE = "lines.txt"
        fun read(f: File, most: Int = 150): List<Line> = runCatching { f.readLines() }.getOrDefault(emptyList()).mapNotNull { of(it) }.let(::whole).takeLast(most)
        /** A line that was still being typed when it was written down gives way to the whole one. */
        private fun whole(l: List<Line>) = l.filterIndexed { i, x -> l.getOrNull(i + 1).let { n -> n == null || n.who != x.who || !n.what.startsWith(x.what) } }
        fun of(l: String): Line? { val t = l.indexOf('\t'); if (t < 0) return null; return Line(l.substring(0, t), plain(l.substring(t + 1))).takeIf { it.what.isNotBlank() } }
        private fun plain(s: String) = buildString { var i = 0; while (i < s.length) { val c = s[i++]; if (c != '\\' || i == s.length) append(c) else append(if (s[i] == 'n') '\n' else s[i]).also { i++ } } }
    }
}
