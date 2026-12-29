package dev.unidroid.patches

import org.json.JSONObject
import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.security.MessageDigest
import java.text.Normalizer
import java.util.Locale
import java.util.UUID
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

/** File operations shared by the phone UI and plain JVM tests. History never enters the runner's patches directory. */
class PatchStore(val root: File, private val limits: Limits = Limits(), private val compatibilityOnly: Boolean = false) {
    data class Limits(
        val entries: Int = 10_000,
        val expandedBytes: Long = 1024L * 1024 * 1024,
        val fileBytes: Long = 256L * 1024 * 1024,
        val scriptBytes: Long = 4L * 1024 * 1024,
    )

    data class Patch(
        val dir: File, val id: String, val name: String, val description: String,
        val version: String, val enabled: Boolean, val problem: String?,
    )

    private val workspace = File(root.parentFile, root.name + "-workspace")
    private val staging = File(workspace, "staging")
    private val history = File(workspace, "history")
    private val drafts = File(workspace, "drafts")
    private val journal = File(workspace, "transaction.json")

    init {
        require(root.absoluteFile != workspace.absoluteFile)
        synchronized(LOCK) { recover() }
    }

    fun list(): List<Patch> = synchronized(LOCK) {
        recover()
        root.listFiles().orEmpty().filter { it.isDirectory && !it.name.startsWith(".") }
            .sortedBy { it.name.lowercase(Locale.ROOT) }.map { read(it, inspectFiles = false) }
    }

    fun read(dir: File): Patch = synchronized(LOCK) { read(dir, inspectFiles = true) }

    private fun read(dir: File, inspectFiles: Boolean): Patch {
        val fallback = "legacy-" + UUID.nameUUIDFromBytes((root.canonicalPath + "\u0000" + dir.name).toByteArray(Charsets.UTF_8))
        var identity = fallback
        return try {
            require(dir.parentFile?.canonicalFile == root.canonicalFile) { "Patch is outside this game" }
            require(dir.canonicalFile == File(root.canonicalFile, dir.name)) { "Patch folders cannot be symbolic links" }
            val meta = metadata(dir)
            val id = meta.optString("id").ifBlank { fallback }
            require(ID.matches(id)) { "Invalid patch ID" }
            identity = id
            validatePayload(dir, meta, inspectFiles)
            Patch(dir, id, meta.optString("name").ifBlank { dir.name }, meta.optString("description"),
                meta.optString("version").ifBlank { "1.0.0" }, meta.optBoolean("enabled", true), null)
        } catch (e: Exception) {
            Patch(dir, identity, dir.name, "", "", false, e.message ?: "Invalid patch")
        }
    }

    /** Imports are staged, checked, and installed disabled. A matching ID updates the existing patch. */
    fun import(name: String, input: InputStream): Patch = import(name, input, null)

    fun import(name: String, input: InputStream, expectedId: String?): Patch {
        val stage = newStage()
        try {
            val content = when {
                name.endsWith(".lua", true) -> {
                    File(stage, "patch.lua").outputStream().use { copyLimited(input, it, limits.scriptBytes) }
                    stage
                }
                name.endsWith(".zip", true) -> {
                    extract(input, stage)
                    val top = stage.listFiles().orEmpty()
                    if (top.size == 1 && top[0].isDirectory) top[0] else stage
                }
                else -> error("Choose a .lua file or a patch .zip")
            }
            val meta = metadata(content)
            validatePayload(content, meta)
            val id = meta.optString("id").ifBlank { newId() }
            require(ID.matches(id)) { "Invalid patch ID" }
            require(expectedId == null || id == expectedId) { "Downloaded pack ID does not match its catalog entry" }
            meta.put("id", id).put("enabled", false)
            if (meta.optString("name").isBlank()) meta.put("name", name.substringBeforeLast('.').take(120))
            if (meta.optString("version").isBlank()) meta.put("version", "1.0.0")
            atomicWrite(File(content, "patch.json"), meta.toString(2))
            validatePayload(content, meta)
            synchronized(LOCK) {
                recover()
                val matches = list().filter { it.id == id }
                require(matches.size <= 1) { "More than one installed patch has this ID" }
                val current = matches.singleOrNull()
                val target = current?.dir ?: File(root, id)
                require(current != null || !target.exists()) { "Patch destination belongs to another file or patch folder" }
                // Nested ZIP folders are lifted into their own transaction directory before commit.
                val ready = if (content == stage) stage else newStage().also { d ->
                    check(d.delete() && content.renameTo(d)) { "Couldn't stage the patch folder" }
                }
                return try { commit(ready, target, id); read(target) }
                finally { deleteTree(ready) }
            }
        } finally {
            deleteTree(stage)
        }
    }

    fun create(name: String, script: String): Patch =
        script.byteInputStream().use { import(name.ifBlank { "My patch" } + ".lua", it) }

    fun setEnabled(patch: Patch, enabled: Boolean): Patch = synchronized(LOCK) {
        recover()
        val current = requireCurrent(patch)
        check(current.problem == null) { current.problem ?: "Invalid patch" }
        val meta = metadata(current.dir).put("id", current.id).put("enabled", enabled)
        atomicWrite(File(current.dir, "patch.json"), meta.toString(2))
        read(current.dir)
    }

    fun rename(patch: Patch, name: String, description: String): Patch = synchronized(LOCK) {
        val current = requireCurrent(patch)
        check(current.problem == null) { current.problem ?: "Invalid patch" }
        val meta = metadata(current.dir).put("id", current.id)
            .put("name", name.trim().ifBlank { current.name }).put("description", description.trim())
        atomicWrite(File(current.dir, "patch.json"), meta.toString(2))
        read(current.dir)
    }

    fun script(patch: Patch): String = synchronized(LOCK) {
        val current = requireCurrent(patch)
        val file = File(current.dir, "patch.lua")
        checkedFile(current.dir, file)
        require(file.length() <= limits.scriptBytes) { "Patch script is too large to edit" }
        file.readText()
    }

    fun hasDraft(patch: Patch): Boolean = synchronized(LOCK) { draftFile(patch).isFile }
    fun draft(patch: Patch): String? = synchronized(LOCK) {
        draftFile(patch).takeIf { it.isFile }?.let { draftData(it).getString("script") }
    }

    fun saveDraft(patch: Patch, text: String) = synchronized(LOCK) {
        val current = requireCurrent(patch)
        require(text.toByteArray(Charsets.UTF_8).size <= limits.scriptBytes) { "Draft is too large" }
        atomicWrite(draftFile(current), JSONObject().put("script", text)
            .put("baseSha256", scriptHash(current)).toString())
    }

    /** Package checks are not Lua compilation. The changed patch stays disabled until the user enables it. */
    fun applyDraft(patch: Patch): Patch = synchronized(LOCK) {
        val current = requireCurrent(patch)
        check(draftFile(current).isFile) { "No saved draft" }
        val draft = draftData(draftFile(current))
        check(draft.getString("baseSha256") == scriptHash(current)) {
            "The applied patch changed after this draft was saved. Review the draft and save it again before applying."
        }
        val text = draft.getString("script")
        val stage = newStage()
        try {
            copyFolder(current.dir, stage)
            atomicWrite(File(stage, "patch.lua"), text)
            val meta = metadata(stage).put("id", current.id).put("enabled", false)
            if (meta.optInt("patchApi", 1) == 2) {
                val files = meta.getJSONArray("files")
                for (i in 0 until files.length()) if (files.getJSONObject(i).getString("path") == "patch.lua")
                    files.getJSONObject(i).put("sha256", CompatibilityPack.hash(File(stage, "patch.lua")))
            }
            atomicWrite(File(stage, "patch.json"), meta.toString(2))
            validatePayload(stage, meta)
            commit(stage, current.dir, current.id)
            check(draftFile(current).delete()) { "Patch applied, but its draft couldn't be removed" }
            read(current.dir)
        } finally { deleteTree(stage) }
    }

    fun hasPrevious(patch: Patch): Boolean = synchronized(LOCK) { previous(patch) != null }

    fun restorePrevious(patch: Patch): Patch = synchronized(LOCK) {
        val current = requireCurrent(patch)
        val previous = previous(current) ?: error("No previous version")
        val stage = newStage()
        try {
            copyFolder(previous, stage)
            val meta = metadata(stage).put("id", current.id).put("enabled", false)
            atomicWrite(File(stage, "patch.json"), meta.toString(2))
            validatePayload(stage, meta)
            commit(stage, current.dir, current.id)
            read(current.dir)
        } finally { deleteTree(stage) }
    }

    fun delete(patch: Patch) = synchronized(LOCK) {
        val current = requireCurrent(patch)
        check(deleteTree(current.dir)) { "Couldn't delete the patch" }
        deleteTree(File(history, current.id))
        draftFile(current).delete()
    }

    /** Only this patch's files are exported; runtime state, drafts, saves and executable game code are excluded. */
    fun export(patch: Patch, output: OutputStream) = synchronized(LOCK) {
        val current = requireCurrent(patch)
        check(current.problem == null) { current.problem ?: "Invalid patch" }
        val files = payloadFiles(current.dir).filter { exportable(it.relativeTo(current.dir).invariantSeparatorsPath) }
        ZipOutputStream(output).use { zip ->
            val meta = JSONObject().put("id", current.id).put("name", current.name)
                .put("description", current.description).put("version", current.version)
            zip.putNextEntry(ZipEntry("patch.json"))
            zip.write(meta.toString(2).toByteArray(Charsets.UTF_8))
            zip.closeEntry()
            for (file in files.filter { it.name != "patch.json" || it.parentFile != current.dir }) {
                zip.putNextEntry(ZipEntry(file.relativeTo(current.dir).invariantSeparatorsPath))
                file.inputStream().use { copyLimited(it, zip, limits.fileBytes) }
                zip.closeEntry()
            }
        }
    }

    private fun draftFile(patch: Patch): File {
        require(ID.matches(patch.id)) { "Invalid patch ID" }
        return File(drafts, patch.id + ".json")
    }

    private fun draftData(file: File): JSONObject {
        require(file.length() <= limits.scriptBytes * 6 + 1024) { "Draft is too large" }
        return JSONObject(file.readText()).also {
            require(it.getString("script").toByteArray(Charsets.UTF_8).size <= limits.scriptBytes) { "Draft is too large" }
        }
    }

    private fun scriptHash(patch: Patch): String {
        val file = File(patch.dir, "patch.lua")
        checkedFile(patch.dir, file)
        require(file.length() <= limits.scriptBytes)
        return MessageDigest.getInstance("SHA-256").digest(file.readBytes())
            .joinToString("") { "%02x".format(it.toInt() and 255) }
    }

    private fun previous(patch: Patch): File? {
        require(ID.matches(patch.id))
        return File(history, patch.id).listFiles().orEmpty().filter { it.isDirectory }.maxByOrNull { it.name }
    }

    private fun requireCurrent(patch: Patch): Patch {
        recover()
        require(patch.dir.parentFile?.canonicalFile == root.canonicalFile &&
            patch.dir.canonicalFile == File(root.canonicalFile, patch.dir.name)) { "Patch is outside this game" }
        require(patch.dir.isDirectory) { "Patch was removed" }
        val current = read(patch.dir)
        require(current.id == patch.id) { "Patch changed; reopen it" }
        return current
    }

    private fun metadata(dir: File): JSONObject {
        val file = File(dir, "patch.json")
        if (!file.exists()) return JSONObject()
        checkedFile(dir, file)
        require(file.length() <= 1024 * 1024) { "patch.json is too large" }
        return JSONObject(file.readText())
    }

    private fun validatePayload(dir: File, meta: JSONObject, inspectFiles: Boolean = true) {
        val compatibility = meta.optInt("patchApi", 1) == 2
        require(!compatibilityOnly || compatibility) { "The shared library accepts API 2 compatibility packs; import Lua patches on a game's Patches screen" }
        if (compatibility) CompatibilityPack.parse(dir, meta, inspectFiles)
        else {
        for (key in listOf("schemaVersion", "patchApi")) {
            if (meta.has(key)) require(meta.get(key) is Number && (meta.get(key) as Number).toDouble() == 1.0) {
                "This patch needs a newer or unsupported patch API"
            }
        }
        for (key in listOf("id", "name", "description", "version")) {
            if (meta.has(key)) require(meta.get(key) is String) { "$key must be text" }
        }
        if (meta.has("enabled")) require(meta.get("enabled") is Boolean) { "enabled must be true or false" }
        require(!meta.has("target") && !meta.has("targets")) {
            "Game build targeting needs a newer runner"
        }
        require(!meta.has("requires") || meta.getJSONArray("requires").length() == 0) {
            "Patch dependencies need a newer runner"
        }
        require(!File(dir, "prepare.json").exists() && !File(dir, "resources.json").exists()) {
            "Preparation and resource rules need a newer runner"
        }
        val script = File(dir, "patch.lua")
        checkedFile(dir, script)
        require(script.isFile && script.length() > 0) { "The patch needs a non-empty patch.lua" }
        require(script.length() <= limits.scriptBytes) { "patch.lua exceeds the script size limit" }
        }
        if (!inspectFiles) return
        val files = payloadFiles(dir)
        require(files.size <= limits.entries) { "Too many files in patch" }
        var total = 0L
        for (file in files) {
            require(file.length() <= limits.fileBytes) { "A patch file exceeds the size limit" }
            total += file.length()
            require(total <= limits.expandedBytes) { "Patch exceeds the expanded size limit" }
        }
    }

    private fun checkedFile(dir: File, file: File) {
        val relative = file.relativeTo(dir).invariantSeparatorsPath
        require(file.canonicalFile == File(dir.canonicalFile, relative)) { "Symbolic links are not supported in patches" }
        require(file.canonicalPath.startsWith(dir.canonicalPath + File.separator)) { "File is outside its patch" }
    }

    private fun payloadFiles(dir: File): List<File> {
        val result = ArrayList<File>()
        var entries = 0
        fun visit(folder: File, depth: Int) {
            require(depth <= 64) { "Patch folders are too deeply nested" }
            for (file in folder.listFiles().orEmpty().sortedBy { it.name }) {
                require(++entries <= limits.entries) { "Too many files and folders in patch" }
                checkedFile(dir, file)
                if (file.isDirectory) visit(file, depth + 1) else {
                    require(file.isFile) { "Unsupported patch file" }
                    result += file
                    require(result.size <= limits.entries) { "Too many files in patch" }
                }
            }
        }
        visit(dir, 0)
        return result
    }

    private fun extract(input: InputStream, dir: File) {
        val seen = HashSet<String>()
        val spellings = HashMap<String, String>()
        val directories = HashMap<String, Boolean>()
        var count = 0
        var total = 0L
        ZipInputStream(input).use { zip ->
            while (true) {
                val entry = zip.nextEntry ?: break
                require(++count <= limits.entries) { "Too many archive entries" }
                val path = entry.name.replace('\\', '/').removeSuffix("/")
                val parts = path.split('/')
                require(path.isNotBlank() && !path.startsWith("/") && parts.size <= 64 &&
                    path.toByteArray(Charsets.UTF_8).size <= 1024 &&
                    parts.none { it.isBlank() || it == "." || it == ".." || ':' in it || '\u0000' in it }) {
                    "Invalid path in patch archive: " + entry.name
                }
                fun key(value: String) = Normalizer.normalize(value, Normalizer.Form.NFC).lowercase(Locale.ROOT)
                require(seen.add(key(path))) { "Duplicate archive path: $path" }
                for (index in parts.indices) {
                    val prefix = parts.take(index + 1).joinToString("/")
                    val normalized = key(prefix)
                    val isDirectory = index < parts.lastIndex || entry.isDirectory
                    val spelling = spellings[normalized]
                    require(spelling == null || spelling == prefix) { "Duplicate archive path spelling: $prefix" }
                    require(directories[normalized] == null || directories[normalized] == isDirectory) { "Archive file conflicts with a folder: $prefix" }
                    spellings[normalized] = prefix
                    directories[normalized] = isDirectory
                    require(spellings.size <= limits.entries) { "Too many archive entries" }
                }
                val out = File(dir, path)
                checkedFile(dir, out)
                if (entry.isDirectory) {
                    require(zip.read() == -1) { "Archive folder entries cannot contain file data" }
                    check(out.mkdirs() || out.isDirectory) { "Couldn't create patch folder" }
                } else {
                    check(out.parentFile!!.mkdirs() || out.parentFile!!.isDirectory)
                    require(!out.exists()) { "Archive file conflicts with a folder" }
                    out.outputStream().use {
                        total += copyLimited(zip, it, minOf(limits.fileBytes, limits.expandedBytes - total))
                    }
                }
                zip.closeEntry()
            }
        }
    }

    private fun copyFolder(source: File, destination: File) {
        for (file in payloadFiles(source)) {
            val out = File(destination, file.relativeTo(source).path)
            check(out.parentFile!!.mkdirs() || out.parentFile!!.isDirectory)
            file.inputStream().use { input -> out.outputStream().use { copyLimited(input, it, limits.fileBytes) } }
        }
    }

    private fun newStage(): File = File(staging, UUID.randomUUID().toString()).also {
        check(it.mkdirs()) { "Couldn't create patch workspace" }
    }

    private fun commit(stage: File, target: File, id: String) {
        require(ID.matches(id) && target.parentFile?.canonicalFile == root.canonicalFile)
        require(!target.exists() || (target.isDirectory && target.canonicalFile == File(root.canonicalFile, target.name))) {
            "Patch destination is not a regular patch folder"
        }
        check(root.mkdirs() || root.isDirectory)
        val backup = File(File(history, id), System.currentTimeMillis().toString().padStart(19, '0') + "-" + UUID.randomUUID())
        check(backup.parentFile!!.mkdirs() || backup.parentFile!!.isDirectory)
        val state = JSONObject().put("target", target.name).put("stage", stage.name)
            .put("id", id).put("backup", backup.name)
        atomicWrite(journal, state.toString())
        try {
            if (target.exists()) check(target.renameTo(backup)) { "Couldn't preserve the previous patch" }
            check(stage.renameTo(target)) { "Couldn't install patch; previous version is recoverable" }
            pruneHistory(id, backup.takeIf { it.isDirectory })
            check(journal.delete()) { "Patch installed; transaction cleanup needs recovery" }
        } catch (e: Exception) {
            recover()
            throw e
        }
    }

    /** A process interrupted between directory renames restores the previous active version. */
    private fun recover() {
        if (!journal.isFile) return
        val state = JSONObject(journal.readText())
        fun part(key: String): String = state.getString(key).also {
            require(it.isNotBlank() && it != "." && it != ".." && '/' !in it && '\\' !in it) { "Invalid patch transaction" }
        }
        val id = part("id")
        require(ID.matches(id))
        val target = File(root, part("target"))
        val stage = File(staging, part("stage"))
        val backup = File(File(history, id), part("backup"))
        if (!target.exists() && backup.exists()) check(backup.renameTo(target)) { "Couldn't restore previous patch" }
        // If the new target exists, activation completed; otherwise discard the uncommitted import.
        deleteTree(stage)
        pruneHistory(id, backup.takeIf { it.isDirectory })
        check(journal.delete()) { "Couldn't finish patch recovery" }
    }

    private fun pruneHistory(id: String, keep: File?) {
        val versions = File(history, id).listFiles().orEmpty().filter { it.isDirectory }
        val retained = keep ?: versions.maxByOrNull { it.name }
        versions.filter { it != retained }.forEach {
            check(deleteTree(it)) { "Couldn't remove an older patch version" }
        }
    }

    companion object {
        private val LOCK = Any()
        private val ID = Regex("[a-z0-9][a-z0-9._-]{0,127}")
        private fun newId() = "patch-" + UUID.randomUUID()

        private fun deleteTree(file: File): Boolean {
            val linked = file.canonicalFile != File(file.parentFile!!.canonicalFile, file.name)
            if (!linked && file.isDirectory) {
                var removed = true
                for (child in file.listFiles() ?: return false) removed = deleteTree(child) && removed
                if (!removed) return false
            }
            return file.delete() || (!file.exists() && file.parentFile!!.list()?.contains(file.name) != true)
        }

        private fun copyLimited(input: InputStream, output: OutputStream, limit: Long): Long {
            var copied = 0L
            val buffer = ByteArray(64 * 1024)
            while (true) {
                val n = input.read(buffer)
                if (n < 0) return copied
                copied += n
                require(copied <= limit) { "Patch file exceeds the allowed size" }
                output.write(buffer, 0, n)
            }
        }

        private fun atomicWrite(file: File, text: String) {
            check(file.parentFile!!.mkdirs() || file.parentFile!!.isDirectory)
            val tmp = File(file.parentFile, "." + file.name + "-" + UUID.randomUUID() + ".tmp")
            try {
                tmp.outputStream().use { it.write(text.toByteArray(Charsets.UTF_8)); it.fd.sync() }
                check(tmp.renameTo(file)) { "Couldn't save " + file.name }
            } finally { tmp.delete() }
        }

        private fun exportable(path: String): Boolean {
            val parts = path.lowercase(Locale.ROOT).split('/')
            if (parts.any { it.startsWith(".") || it in setOf("saves", "logs", "managed") }) return false
            return parts.last().substringAfterLast('.', "") !in setOf(
                "dll", "exe", "apk", "so", "dylib", "jar", "dex", "class", "a", "pdb",
                "keystore", "jks", "pem", "key", "log",
            )
        }
    }
}
