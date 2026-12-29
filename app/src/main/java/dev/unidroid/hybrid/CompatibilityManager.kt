package dev.unidroid.hybrid

import android.content.Context
import android.os.Environment
import dev.unidroid.library.GameEntry
import dev.unidroid.patches.CompatibilityPack
import dev.unidroid.patches.PatchStore
import org.json.JSONObject
import java.io.File
import java.util.zip.ZipFile

object CompatibilityManager {
    fun root() = File(Environment.getExternalStorageDirectory(), "Unidroid/compatibility/packs")
    fun capabilities(apk: File): JSONObject = ZipFile(apk).use { z ->
        val entry = z.getEntry("assets/unidroid/capabilities.json") ?: return JSONObject()
        require(entry.size in 1..(1024 * 1024)) { "Runner capability manifest is too large" }
        JSONObject(z.getInputStream(entry).bufferedReader().use { it.readText() })
    }
    fun packs(context: Context, game: GameEntry, engine: String, fingerprint: String, capabilities: JSONObject, enableId: String? = null): List<CompatibilityPack.Pack> {
        val dirs = listOf(root(), File(HybridPrep.dir(context, game), "patches")).flatMap { dir ->
            PatchStore(dir, compatibilityOnly = dir == root()).list().filter { it.enabled || it.id == enableId }.map { patch ->
                require(patch.problem == null) { "${patch.name}: ${patch.problem}" }; patch.dir
            }
        }
        return CompatibilityPack.resolve(dirs, engine, fingerprint, CompatibilityPack.strings(capabilities.optJSONArray("features")).toSet(), enableId)
    }
    fun layout(packs: List<CompatibilityPack.Pack>, engine: String): File? {
        val candidates = packs.flatMap { p -> CompatibilityPack.objects(p.meta.optJSONArray("layouts")).filter {
            it.getString("unity") == engine
        }.map { p to it } }
        if (candidates.isEmpty()) return null
        val contents = candidates.map { (p, layout) ->
            CompatibilityPack.file(p.dir, layout.getString("file")).also {
                require(it.length() <= 16L * 1024 * 1024) { "Layout is too large" }
                require(SceneLayout.parse(it.readBytes()).format == layout.getInt("format")) { "Layout format differs from its manifest" }
            }
        }
        require(contents.map(CompatibilityPack::hash).distinct().size == 1) { "Active layout packs disagree; disable one before preparing" }
        return contents.first()
    }
}
