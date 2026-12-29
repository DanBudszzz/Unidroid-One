package dev.unidroid.runtime

import android.content.Context
import dev.unidroid.patches.CompatibilityPack
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.UUID

/**
 * One engine for every game. A game made with another Unity version runs through the engine bridge: its data is read
 * through type trees of its own Unity version, and the bridge (tools/compatibility-packs/engine-bridge) gives its code
 * the engine functions this engine doesn't have. A game of the engine's own version needs none of that, but its shaders
 * and render pipeline were still made for a PC, and the bridge sets those up as well.
 */
object UniversalEngine {
    enum class Fit { EXACT, BRIDGED, NONE }

    const val PACK_ID = "unidroid.engine-bridge"
    private const val ASSEMBLY = "Unidroid.Compat.EngineBridge"
    private const val BRIDGE_ASSET = "engine-bridge/$ASSEMBLY.dll"
    private const val ENGINE_ASSETS = "engine"
    private val lock = Any()

    /** [versionEngine]: loads the game's code from its folder (not built for one game). */
    fun fit(source: String?, engine: String?, versionEngine: Boolean, capabilities: JSONObject): Fit = when {
        EngineSupport.exact(source, engine) -> Fit.EXACT
        source == null || engine == null || !takesBridge(versionEngine, capabilities) -> Fit.NONE
        else -> Fit.BRIDGED
    }
    fun takesBridge(versionEngine: Boolean, capabilities: JSONObject) = versionEngine && capabilities.optInt("patchApi") == 2 &&
        "modules.managed/1" in CompatibilityPack.strings(capabilities.optJSONArray("features"))

    /** A game of the engine's own version with a pack made for it (its fingerprint is in it) keeps running the way that pack was tested. */
    fun wantsBridge(fit: Fit, versionEngine: Boolean, capabilities: JSONObject, packs: List<CompatibilityPack.Pack>) =
        fit != Fit.NONE && takesBridge(versionEngine, capabilities) && !(fit == Fit.EXACT && packs.any { it.gameHash != null })

    /** The engine to use for a game: its own version if there is one, otherwise the newest (it has the fewest gaps). */
    fun <T> choose(source: String?, engines: List<Pair<T, String?>>, fit: (T) -> Fit): T? =
        engines.firstOrNull { EngineSupport.exact(source, it.second) && fit(it.first) == Fit.EXACT }?.first
            ?: engines.filter { fit(it.first) == Fit.BRIDGED }.maxWithOrNull { a, b -> compare(a.second, b.second) }?.first

    /** Unity versions in release order: 2019.4.9f1 < 2019.4.10f1 < 6000.0.1f1. */
    fun compare(a: String?, b: String?): Int {
        fun parts(v: String?) = Regex("\\d+").findAll(v ?: "").map { it.value.toLongOrNull() ?: 0L }.toList()
        val x = parts(a); val y = parts(b)
        for (i in 0 until maxOf(x.size, y.size)) { val c = x.getOrElse(i) { 0 }.compareTo(y.getOrElse(i) { 0 }); if (c != 0) return c }
        return 0
    }

    /** Puts the bridge into a game's own pack folder, for exactly this engine; does nothing if it is there already. */
    fun installBridge(patches: File, engine: String, dll: ByteArray, version: String) {
        val target = File(patches, PACK_ID)
        val meta = manifest(engine, dll, version)
        val file = File(target, "$ASSEMBLY.dll"); val json = File(target, "patch.json")
        if (json.isFile && file.isFile && json.readText() == meta && file.readBytes().contentEquals(dll)) return
        patches.mkdirs()
        val stage = File(patches, ".bridge-${UUID.randomUUID()}"); require(stage.mkdir()) { "Cannot write to ${patches.path}" }
        try {
            File(stage, "$ASSEMBLY.dll").writeBytes(dll); File(stage, "patch.json").writeText(meta)
            target.deleteRecursively()
            require(stage.renameTo(target)) { "Cannot install the engine bridge" }
        } finally { stage.deleteRecursively() }
    }

    /** A game on an engine built for it, or on a pack made for it, runs without the bridge. */
    fun removeBridge(patches: File) { File(patches, PACK_ID).deleteRecursively() }

    fun manifest(engine: String, dll: ByteArray, version: String): String {
        val sha = java.security.MessageDigest.getInstance("SHA-256").digest(dll).joinToString("") { "%02x".format(it) }
        return JSONObject().put("schemaVersion", 2).put("patchApi", 2).put("id", PACK_ID).put("name", "Engine bridge").put("version", version)
            .put("description", "Built in. Runs games made with other Unity versions on this engine.")
            .put("enabled", true).put("target", JSONObject().put("unity", engine))
            .put("requires", JSONArray(listOf("patch.api/2", "modules.managed/1")))
            .put("files", JSONArray().put(JSONObject().put("path", "$ASSEMBLY.dll").put("sha256", sha)))
            .put("modules", JSONArray().put(JSONObject().put("file", "$ASSEMBLY.dll").put("assembly", ASSEMBLY).put("type", "$ASSEMBLY.EngineBridgeModule")))
            .toString(2)
    }

    fun bridge(context: Context): ByteArray = dev.unidroid.updates.Fixes.part(context, "bridge.dll") ?: context.assets.open(BRIDGE_ASSET).use { it.readBytes() }

    /** The engine, checked. The one that came with the app is unpacked again if something is wrong with it; nobody has to know. */
    fun checked(context: Context, store: EngineModuleStore, key: String): EngineModuleStore.Module {
        val module = store.get(key) ?: error("The engine chosen for this game isn't there any more. Choose another one in the menu of its page.")
        val wrong = runCatching { store.verify(module) }.exceptionOrNull() ?: return module
        dev.unidroid.AppLog.w("Engine", "$key: $wrong")
        val mark = File(context.filesDir, "built-in-engine.txt")
        if (runCatching { mark.readLines().getOrNull(1) }.getOrNull() != key) error("The engine added for this game is damaged. Add it again under Settings, Engines, or choose the one inside Unidroid.")
        synchronized(lock) { store.remove(module); mark.delete() }
        val again = ensureBuiltIn(context, store) ?: error("This copy of Unidroid was built without its engine.")
        store.verify(again); return again
    }

    fun inside(context: Context) = context.assets.list(ENGINE_ASSETS).orEmpty().any { it.endsWith(".apk") }

    /** The engine inside this app, unpacked on first use. Null when the app was built without one. */
    fun ensureBuiltIn(context: Context, store: EngineModuleStore, progress: (String) -> Unit = {}): EngineModuleStore.Module? = synchronized(lock) {
        val name = context.assets.list(ENGINE_ASSETS).orEmpty().filter { it.endsWith(".apk") }.maxWithOrNull(::compare) ?: return null
        val length = context.assets.openFd("$ENGINE_ASSETS/$name").use { it.length }
        val mark = File(context.filesDir, "built-in-engine.txt")
        val want = "$name $length"
        runCatching { mark.readLines() }.getOrNull()?.takeIf { it.size == 2 && it[0] == want }?.let { store.get(it[1])?.let { m -> return m } }
        progress("Setting up the engine (first start only)")
        val copy = File(context.cacheDir, "engine-${UUID.randomUUID()}.apk")
        try {
            context.assets.open("$ENGINE_ASSETS/$name").use { EngineModuleStore.copyBounded(it, copy) }
            val module = store.importApk(copy, progress)
            mark.writeText(want + "\n" + module.key)
            return module
        } finally { copy.delete() }
    }
}
