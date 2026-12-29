package dev.unidroid.hybrid

import org.json.JSONObject
import java.io.File
import kotlin.math.abs

/**
 * What the files of a game looked like when it was converted. A translation or an update put into the game's folder later
 * changes them, and what was converted then no longer fits: it even names places inside these files ([InPlace]).
 */
object GameFiles {
    private val DATA = Regex("(globalgamemanagers|resources|level\\d+|sharedassets\\d+|data|mainData)(\\..*)?", RegexOption.IGNORE_CASE)
    private const val QUARTER = 15 * 60_000L

    /** [found]: the bundles that were converted. The game's own data files come along by name. */
    fun of(data: File, found: Collection<File>): JSONObject {
        val own = data.listFiles().orEmpty().filter { it.isFile && DATA.matches(it.name) }
        return JSONObject().also { o -> for (f in own + found) if (f.isFile) o.put(f.path, "${f.length()} ${f.lastModified()}") }
    }

    /** The first file that isn't as it was, or null. Nothing written down (an older conversion) counts as unchanged. */
    fun changed(before: JSONObject?): String? = before?.keys()?.asSequence()?.firstOrNull { path ->
        val (size, time) = before.getString(path).split(' ').map { it.toLong() }; val f = File(path)
        // memory cards keep local time: after a journey or in summer every file seems to be some quarters of an hour older
        f.length() != size || abs(f.lastModified() - time).let { it % QUARTER != 0L || it > 26 * 4 * QUARTER }
    }
}
