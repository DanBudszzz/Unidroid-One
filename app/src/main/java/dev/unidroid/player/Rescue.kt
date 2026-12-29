package dev.unidroid.player

import java.io.File

/**
 * What a game was doing when it ended by itself, as native/src/watch.cpp wrote it down. [functions]: the game's own, the one
 * it was in first and then who called it, each "DLL|class|function|kinds of its parameters".
 */
class Trouble(val kind: Kind, val library: String = "", val loop: String? = null, val thread: String = "", val functions: List<String> = emptyList()) {
    enum class Kind { STOPPED, STUCK, MEMORY, PICTURE }

    companion object {
        /** Android's, the engine's and Unidroid's own code is never at fault in a way that leaving it out would help. */
        private val OURS = Regex("^(mscorlib|netstandard|System|Mono|UnityEngine|Unidroid|HybridCLR|I18N|__Generated)([.|].*)?$", RegexOption.IGNORE_CASE)
        private fun own(f: String) = f.count { it == '|' } == 3 && !OURS.matches(f.substringBefore('|').removeSuffix(".dll"))

        fun stopped(text: String): Trouble {
            fun first(of: String) = text.lineSequence().firstOrNull { it.startsWith("$of ") }?.substring(of.length + 1)
            return Trouble(Kind.STOPPED, first("in")?.substringBeforeLast(' ') ?: "", first("loop"), first("thread") ?: "", games(text.lines()).asReversed())
        }
        /** Looked at a few times in a row: what is there each time is what it hangs in, whatever that calls comes and goes. */
        fun stuck(text: String): Trouble {
            val looks = text.split("sample\n").drop(1).map { games(it.lines()) }; var same = looks.firstOrNull().orEmpty()
            for (l in looks) same = same.zip(l).takeWhile { (a, b) -> a == b }.map { it.first }
            return Trouble(Kind.STUCK, functions = same.asReversed())
        }
        private fun games(lines: List<String>) = lines.filter { it.startsWith("game ") }.map { it.substring(5) }.filter(::own)
    }
}

/** What is done differently for one game, and what was seen so far. The bridge reads the same file (PcWays.cs). */
class Ways(val left: List<String> = emptyList(), val slow: List<String> = emptyList(), val off: List<String> = emptyList(), val seen: List<String> = emptyList(), val tries: Int = 0, val app: String = "") {
    val any get() = left.isNotEmpty() || slow.isNotEmpty() || off.isNotEmpty()
    fun with(left: String? = null, slow: String? = null, off: String? = null) = Ways(this.left + listOfNotNull(left), this.slow + listOfNotNull(slow), this.off + listOfNotNull(off), seen, tries + 1, app)
    fun saw(what: String) = Ways(left, slow, off, seen + what, tries, app)
    fun text() = (listOf("app=$app", "tries=$tries") + left.map { "left=$it" } + slow.map { "slow=$it" } + off.map { "off=$it" } + seen.map { "seen=$it" }).joinToString("\n") + "\n"

    /** In the reader's words, for the game's page. */
    fun words(): List<String> = buildList {
        if (left.isNotEmpty()) add(if (left.size == 1) "One small part of the game that stopped it is skipped." else "${left.size} small parts of the game that stopped it are skipped.")
        if ("loops" in off) add("Its calculations take the slow, safe way.") else if (slow.isNotEmpty()) add("One of its calculations takes the slow, safe way.")
        if ("shaders" in off) add("Its own picture effects are replaced by plain ones.")
        if ("pipeline" in off) add("It is drawn the simple way.")
        if ("twins" in off) add("Moving characters (Live2D and others) are left out.")
        if ("detail" in off) add("Large pictures have less detail, to save memory.")
    }

    companion object {
        const val FILE = "ways.txt"
        fun read(text: String): Ways {
            val l = text.lines().filter { '=' in it }.map { it.substringBefore('=') to it.substringAfter('=') }; fun all(k: String) = l.filter { it.first == k }.map { it.second }
            return Ways(all("left"), all("slow"), all("off"), all("seen"), all("tries").firstOrNull()?.toIntOrNull() ?: 0, all("app").firstOrNull() ?: "")
        }
        fun of(dir: File): Ways = runCatching { read(File(dir, FILE).readText()) }.getOrDefault(Ways())
        /** Nobody asks for the old way to be tried again after an update, so the update does: what stopped a game may be mended by then. */
        fun afterUpdate(dir: File, app: String) { val w = of(dir); if (File(dir, FILE).isFile && w.app != app) keep(dir, Ways(app = app)) }
        fun keep(dir: File, w: Ways) {
            val before = of(dir); val f = File(dir, FILE); if (w.any || w.seen.isNotEmpty() || w.tries > 0) f.writeText(w.text()) else f.delete()
            // the game's code was fitted to the phone without knowing this
            if (before.left != w.left || before.slow != w.slow || ("loops" in before.off) != ("loops" in w.off) || ("twins" in before.off) != ("twins" in w.off)) { File(dir, "patched").deleteRecursively(); File(dir, "bridge/loops").deleteRecursively() }
        }
    }
}

/**
 * A game nobody tested can stop on something nobody thought of. Instead of waiting for an update, Unidroid looks at what the
 * game was doing at that moment, takes exactly that away and starts it again; each step is remembered for this game alone.
 */
object Rescue {
    /** After so many other ways it is a case for a report. */
    const val MOST = 12
    private val PICTURE = listOf("shaders", "pipeline"); private val GRAPHICS = Regex("^(libGL|libEGL|libvulkan|vulkan\\.|libgsl|libllvm|libmali|libIMG|libsrv|libPVR|libusc).*", RegexOption.IGNORE_CASE)
    private val TWINS = Regex("^lib(purismcore\\d|unidroidwebp|unidroidshader)\\.so$")

    /**
     * What to try next; null: nothing is left. [sure]: it happened while the game started, so it will happen again each time.
     * Later on it may have been chance, and a part of the game is only left out once it has stopped there twice.
     */
    fun next(w: Ways, t: Trouble, sure: Boolean): Ways? {
        if (w.tries >= MOST) return null
        fun off(vararg order: String) = order.firstOrNull { it !in w.off }?.let { w.with(off = it) }
        if (t.kind == Trouble.Kind.MEMORY) return off("detail", "preload")
        if (t.kind == Trouble.Kind.PICTURE) return off(*PICTURE.toTypedArray())
        if (t.loop != null) return if (t.loop !in w.slow) w.with(slow = t.loop) else off("loops")
        if (TWINS.matches(t.library)) off("twins")?.let { return it }
        // the phone's graphics driver, or the thread that feeds it: something the game draws with
        if (GRAPHICS.matches(t.library) || t.functions.isEmpty() && t.thread.startsWith("UnityGfx")) { if (!sure && "picture" !in w.seen) return w.saw("picture"); off(*PICTURE.toTypedArray())?.let { return it } }
        val at = t.functions.take(4).firstOrNull { it !in w.left }
        if (at != null) return if (sure || at in w.seen) w.with(left = at) else w.saw(at)
        return if (!sure && "?" !in w.seen) w.saw("?") else off("loops", "shaders", "pipeline", "twins", "preload")
    }
}
