package dev.unidroid.patches

import org.json.JSONObject
import java.io.File
import java.util.UUID

/** Versioned outputs: activation changes one manifest, never the working bundles or saves. */
class PreparedStore(private val root: File, private val free: () -> Long = { root.usableSpace }) {
    private val generations = File(root, "generations")
    private val active = File(root, "runner.json")
    private val previous = File(root, "runner.previous.json")
    fun stage(): File = File(generations, UUID.randomUUID().toString()).apply { check(mkdirs()) { "Cannot create preparation generation" } }
    fun abandon(stage: File) {
        require(stage.parentFile?.canonicalFile == generations.canonicalFile)
        // Never remove a committed generation, including when a caller fails
        // while updating UI or cleaning up after activation.
        for (manifest in listOf(active, previous).filter { it.isFile }) {
            val generation = File(JSONObject(manifest.readText()).getString("bundles")).parentFile?.canonicalFile
            if (stage.canonicalFile == generation) return
        }
        stage.deleteRecursively()
    }
    private fun write(file: File, text: String) {
        file.parentFile?.mkdirs()
        val temp = File(file.parentFile, file.name + ".new")
        temp.outputStream().use { stream -> stream.write(text.toByteArray(Charsets.UTF_8)); stream.fd.sync() }
        check(temp.renameTo(file)) { "Cannot atomically activate ${file.name}" }
    }
    fun activate(stage: File) {
        require(stage.parentFile?.canonicalFile == generations.canonicalFile) { "Invalid preparation generation" }
        val manifest = File(stage, "runner.json"); val text = manifest.readText(); val json = JSONObject(text)
        require(File(json.getString("bundles")).canonicalFile == File(stage, "bundles").canonicalFile) { "Prepared bundles are outside their generation" }
        require(File(stage, "bundles").isDirectory && json.getJSONArray("levels").length() > 0) { "Prepared generation is incomplete" }
        validateOutputs(json)
        write(File(stage, "complete.json"), JSONObject().put("manifestSha256", CompatibilityPack.hash(manifest)).toString())
        val before = active.takeIf { it.isFile }?.readText()
        // Going back to it only makes sense if this version of the app can still play it, and it takes as much room as the game itself.
        val worth = before != null && free() > ROOMY && runCatching { JSONObject(before).optInt("conversion", 0) == json.optInt("conversion", 0) }.getOrDefault(false)
        if (worth) write(previous, before!!)
        write(active, text)
        if (!worth) previous.delete()
        // Retain only the active generation and the previous one. Legacy outputs
        // outside generations remain untouched until migrated by a later prepare.
        runCatching {
        val keep = listOf(active, previous).filter { it.isFile }.mapNotNull {
            runCatching { File(JSONObject(it.readText()).getString("bundles")).parentFile?.canonicalFile }.getOrNull()
        }.toSet()
        generations.listFiles().orEmpty().filter { it.canonicalFile !in keep }.forEach { it.deleteRecursively() }
        } // Activation is committed. Cleanup failure must not undo it.
    }
    fun hasPrevious(): Boolean = previous.isFile

    /** Makes room for a new conversion: the previous one goes, and with [all] the present one too, for when it has to be made again anyway. Saves are elsewhere. */
    fun clear(all: Boolean) {
        val keep = if (all) null else active.takeIf { it.isFile }?.let { File(JSONObject(it.readText()).getString("bundles")).parentFile?.canonicalFile }
        previous.delete(); if (all) active.delete()
        generations.listFiles().orEmpty().filter { it.canonicalFile != keep }.forEach { it.deleteRecursively() }
    }
    private fun validateOutputs(json: JSONObject) {
        val bundles = File(json.getString("bundles"))
        for (name in CompatibilityPack.strings(json.optJSONArray("levels")) + CompatibilityPack.strings(json.optJSONArray("preload"))) {
            require(Regex("[A-Za-z0-9._-]+").matches(name)) { "Invalid bundle name" }
            val file = File(bundles, "$name.bundle")
            require(file.isFile && file.length() > 0) { "Prepared bundle is missing: $name" }
        }
        for (mapping in CompatibilityPack.objects(json.optJSONArray("pathOverrides"))) {
            val file = File(mapping.getString("destination"))
            require(file.canonicalPath.startsWith(bundles.parentFile!!.canonicalPath + File.separator) && file.isFile) { "Prepared overlay is missing or outside its generation" }
        }
    }
    fun rollback() {
        require(previous.isFile) { "No previous prepared version" }
        val restore = previous.readText(); val json = JSONObject(restore)
        require(File(json.getString("bundles")).isDirectory) { "Previous prepared files are unavailable" }
        validateOutputs(json)
        val current = active.takeIf { it.isFile }?.readText()
        write(active, restore)
        if (current != null) write(previous, current)
    }

    private companion object { const val ROOMY = 8L shl 30 }
}
