package dev.unidroid.ui

import android.content.Context
import android.os.StatFs
import dev.unidroid.AppLog
import dev.unidroid.hybrid.HybridPrep
import dev.unidroid.io.FileNode
import dev.unidroid.library.GameEntry
import dev.unidroid.runtime.UniversalEngine
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArraySet
import java.util.concurrent.Executors

/** Whether a game can be played right now. */
enum class Ready { YES, NEW, AGAIN, NO_ENGINE, NEVER }

/** The first start of a game converts its data. It belongs to the app, not to a screen: leaving the page doesn't stop it. */
object Preparing {
    /** [share] < 0: not known. [error]: it stopped, and why. */
    class State(val step: String, val share: Float, val error: String? = null)
    private val states = ConcurrentHashMap<String, State>()
    private val line = Executors.newSingleThreadExecutor()
    /** Called on the main thread; true when something began or ended, false when it only went on. */
    val watchers = CopyOnWriteArraySet<(Boolean) -> Unit>()
    /** The game someone pressed Play on while it wasn't ready: it starts as soon as it is, if they are still there. */
    @Volatile var wanted: String? = null

    fun of(g: GameEntry): State? = states[g.id]
    fun running(g: GameEntry) = states[g.id]?.let { it.error == null } ?: false
    val any: Boolean get() = states.values.any { it.error == null }
    fun forget(g: GameEntry) { states.remove(g.id) }

    fun ready(context: Context, g: GameEntry): Ready {
        if (g.blocker != null) return Ready.NEVER
        val engine = HybridPrep.runnerPackage(context, g) ?: return if (UniversalEngine.inside(context)) Ready.NEW else Ready.NO_ENGINE   // still being unpacked after the installation
        if (!HybridPrep.runnerJson(context, g).isFile) return Ready.NEW
        val before = HybridPrep.preparedFor(context, g)
        return if (before != null && before != engine || HybridPrep.outdated(context, g)) Ready.AGAIN else Ready.YES
    }

    fun start(context: Context, g: GameEntry) {
        val app = context.applicationContext; if (running(g)) return
        states[g.id] = State("Waiting for its turn", -1f); tell(true)
        line.execute {
            val done = runCatching {
                set(g, "Reading the game", 0.02f); HybridPrep.ensureEngine(app)
                val root = HybridPrep.realPath(g.source); val data = root?.let { HybridPrep.dataPath(it) }
                if (data == null) error(if (root != null && HybridPrep.isOldLayout(root)) HybridPrep.OLD_LAYOUT_MESSAGE else "The game's folder can't be opened${root?.let { " ($it)" } ?: ""}. If you moved or deleted it, remove the game here and add it again.")
                fun free() = StatFs(android.os.Environment.getExternalStorageDirectory().path).availableBytes
                val need = HybridPrep.spaceNeeded(data); if (free() < need) HybridPrep.makeRoom(app, g)
                free().let { if (it < need) error("Not enough free space. Converting needs up to ${Look.size(need)}, and ${Look.size(it)} are free.") }
                HybridPrep.prepare(app, g, FileNode(File(data)), data) { raw -> plain(raw)?.let { (step, share) -> set(g, step, share) } }
                set(g, "Almost there", 0.98f); Art.fetchTitle(app, g, data)
            }
            done.onSuccess { states.remove(g.id) }.onFailure { AppLog.e("Prepare", g.title, it); states[g.id] = State("", 0f, Look.why(it)); if (wanted == g.id) wanted = null }
            tell(true)
        }
    }

    private fun set(g: GameEntry, step: String, share: Float) { val s = states[g.id]; states[g.id] = State(step, maxOf(share, s?.share ?: 0f)); tell(false) }
    private fun tell(big: Boolean) = Look.onMain { watchers.forEach { it(big) } }

    private val PART = Regex("^Converting (scene|pictures and sounds, part) (\\d+) of (\\d+)$")
    /** What the converter reports, in the reader's words and as a share of the whole; null for its notes to itself. */
    internal fun plain(raw: String): Pair<String, Float>? {
        PART.find(raw)?.destructured?.let { (what, i, n) -> val part = i.toFloat() / n.toFloat(); return if (what == "scene") "Converting scene $i of $n" to 0.65f + 0.2f * part else "Converting pictures and sounds, $i of $n" to 0.15f + 0.5f * part }
        return when {
            raw.startsWith("Reading ") -> "Reading the game" to 0.08f
            raw.startsWith("Downloading Unity") -> "Fetching what this Unity version needs" to 0.1f
            raw.startsWith("Converting shared data") -> "Converting pictures and sounds" to 0.15f
            raw.startsWith("Converting StreamingAssets") || raw.startsWith("Converting bundle") -> "Converting the game's extra files" to 0.88f
            raw.startsWith("Setting up the engine for this game") -> "Almost there" to 0.95f
            raw.startsWith("Setting up the engine") || raw.startsWith("Copying engine") -> "Unpacking the engine, only this once" to 0.04f
            else -> null
        }
    }
}
