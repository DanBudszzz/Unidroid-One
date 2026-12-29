package dev.unidroid.patches

import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.security.MessageDigest

/** Public, file-based compatibility contract shared with the runner's API 2. */
object CompatibilityPack {
    val features = setOf("patch.api/2", "preload.rules/1", "modules.managed/1", "layout.ush1/1", "encoding.cp932", "diagnostics.jsonl/1")
    private val idPattern = Regex("[A-Za-z0-9][A-Za-z0-9._-]{0,95}")
    private val hashPattern = Regex("[a-f0-9]{64}")
    private val unityPattern = Regex("[0-9]+\\.[0-9]+\\.[0-9]+[abfp][0-9]+")
    data class Pack(val dir: File, val meta: JSONObject, val id: String, val version: String, val unity: String,
                    val gameHash: String?, val requires: List<String>, val digest: String)

    fun strings(array: JSONArray?): List<String> = (0 until (array?.length() ?: 0)).map { array!!.getString(it) }
    fun objects(array: JSONArray?): List<JSONObject> = (0 until (array?.length() ?: 0)).map { array!!.getJSONObject(it) }
    fun hash(file: File): String = file.inputStream().use { input ->
        val md = MessageDigest.getInstance("SHA-256"); val buffer = ByteArray(128 * 1024)
        while (true) { val n = input.read(buffer); if (n < 0) break; md.update(buffer, 0, n) }
        md.digest().joinToString("") { "%02x".format(it) }
    }
    fun hashText(value: String): String = MessageDigest.getInstance("SHA-256").digest(value.toByteArray(Charsets.UTF_8))
        .joinToString("") { "%02x".format(it) }

    fun file(dir: File, path: String): File {
        require(path.isNotBlank() && !path.startsWith('/') && !path.contains('\\') &&
            path.split('/').none { it.isEmpty() || it == "." || it == ".." }) { "Invalid pack path: $path" }
        val f = File(dir, path)
        require(f.canonicalFile == File(dir.canonicalFile, path) && f.canonicalPath.startsWith(dir.canonicalPath + File.separator)) {
            "Pack links or paths outside the pack are not supported"
        }
        return f
    }

    fun parse(dir: File, meta: JSONObject = JSONObject(File(dir, "patch.json").readText()), verifyFiles: Boolean = true): Pack {
        require(meta.get("schemaVersion") is Number && meta.getDouble("schemaVersion") == 2.0 &&
            meta.get("patchApi") is Number && meta.getDouble("patchApi") == 2.0) { "Compatibility pack requires patch API 2" }
        val id = meta.getString("id"); require(idPattern.matches(id)) { "Invalid compatibility pack id" }
        val version = meta.getString("version"); require(version.isNotBlank() && version.length <= 80) { "Missing pack version" }
        val target = meta.getJSONObject("target"); val unity = target.getString("unity")
        require(unityPattern.matches(unity)) { "A pack must target an exact Unity version" }
        val gameHash = target.optString("gameSha256").takeIf { it.isNotEmpty() }
        require(gameHash == null || hashPattern.matches(gameHash)) { "Invalid game fingerprint" }
        FoundationProfiles.validate(meta)
        val requires = strings(meta.optJSONArray("requires"))
        require(requires.distinct().size == requires.size) { "Duplicate capability requirement" }
        for (dependency in objects(meta.optJSONArray("dependencies"))) {
            require(idPattern.matches(dependency.getString("id")) && dependency.getString("version").isNotBlank()) { "Invalid pack dependency" }
        }
        require(strings(meta.optJSONArray("conflicts")).all { idPattern.matches(it) }) { "Invalid conflict id" }
        val files = objects(meta.optJSONArray("files")); require(files.size <= 1000) { "Too many pack payloads" }
        val declared = files.associate { it.getString("path") to it.getString("sha256") }
        require(declared.size == files.size && !declared.containsKey("patch.json")) { "Duplicate or recursive payload declaration" }
        for ((path, checksum) in declared) {
            val f = file(dir, path); require(hashPattern.matches(checksum)) { "Invalid payload checksum" }
            if (verifyFiles) require(f.isFile && hash(f) == checksum) { "Missing or changed pack payload: $path" }
        }
        for (layout in objects(meta.optJSONArray("layouts"))) {
            require(layout.getString("unity") == unity && layout.getString("platform") == "Android" &&
                layout.getString("architecture") == "arm64-v8a" && layout.getInt("format") in 17..22) { "Unsupported layout target" }
            require(declared.containsKey(layout.getString("file"))) { "Layout must have a payload checksum" }
        }
        for (module in objects(meta.optJSONArray("modules"))) {
            require(declared.containsKey(module.getString("file")) && module.getString("file").endsWith(".dll")) { "Managed module must have a DLL checksum" }
            require(Regex("""Unidroid\.Compat\.[A-Za-z_][A-Za-z0-9_]*(\.[A-Za-z_][A-Za-z0-9_]*)*""").matches(module.getString("assembly")) &&
                Regex("""[A-Za-z_][A-Za-z0-9_]*(\.[A-Za-z_][A-Za-z0-9_]*)*""").matches(module.getString("type"))) { "Module assembly must use Unidroid.Compat.*" }
        }
        if (File(dir, "prepare.json").exists()) {
            require(declared.containsKey("prepare.json")) { "Preparation rules must have a checksum" }
            val recipe = JSONObject(File(dir, "prepare.json").readText()); require(recipe.getInt("schemaVersion") == 1) { "Unsupported preparation recipe" }
            val rules = objects(recipe.optJSONArray("rules")); require(rules.size <= 1000) { "Too many preparation rules" }
            for (rule in rules) {
                require(rule.getString("assembly").isNotBlank() && hashPattern.matches(rule.getString("sha256"))) { "Assembly rules require an original-file fingerprint" }
                require(rule.getString("op") in setOf("retargetType", "replaceCall", "stubNativeLibrary", "returnConstant")) { "Unsupported assembly operation" }
                require(rule.getInt("expectedMatches") in 1..100000) { "Assembly rules must declare the expected match count" }
            }
        }
        if (File(dir, "patch.lua").exists()) require(declared.containsKey("patch.lua")) { "Lua payload must have a checksum" }
        if (verifyFiles) for (f in dir.walkTopDown().maxDepth(64).onEnter { folder ->
            if (folder != dir) file(dir, folder.relativeTo(dir).invariantSeparatorsPath)
            true
        }.filter { it.isFile }) {
            val path = f.relativeTo(dir).invariantSeparatorsPath
            require(path == "patch.json" || declared.containsKey(path)) { "Undeclared compatibility payload: $path" }
        }
        return Pack(dir, meta, id, version, unity, gameHash, requires,
            hashText(File(dir, "patch.json").readText() + "\n" + declared.toSortedMap().entries.joinToString("\n") { "${it.key}:${it.value}" }))
    }

    /** Dependencies are exact versions; missing/incompatible updates never silently win. */
    fun resolve(dirs: List<File>, unity: String, gameHash: String, available: Set<String>, enableId: String? = null): List<Pack> {
        val packs = dirs.filter { File(it, "patch.json").isFile }.mapNotNull { dir ->
            val meta = JSONObject(File(dir, "patch.json").readText())
            if ((!meta.optBoolean("enabled", true) && meta.optString("id") != enableId) || meta.optInt("patchApi", 1) != 2) null else parse(dir, meta)
        }.filter { it.unity == unity && (it.gameHash == null || it.gameHash == gameHash) }
        val byId = packs.associateBy { it.id }; require(byId.size == packs.size) { "Duplicate active compatibility pack ids" }
        for (p in packs) {
            require("patch.api/2" in available) { "${p.id} needs a runner with compatibility pack API 2" }
            val missing = p.requires.filterNot { it in available }; require(missing.isEmpty()) { "${p.id} needs runner capabilities: ${missing.joinToString()}" }
            val conflicts = strings(p.meta.optJSONArray("conflicts")).filter { it in byId }
            require(conflicts.isEmpty()) { "${p.id} conflicts with ${conflicts.joinToString()}" }
        }
        val state = HashMap<String, Int>(); val ordered = ArrayList<Pack>()
        fun visit(p: Pack) {
            require(state[p.id] != 1) { "Compatibility dependency cycle at ${p.id}" }
            if (state[p.id] == 2) return
            state[p.id] = 1
            for (d in objects(p.meta.optJSONArray("dependencies"))) {
                val dependency = byId[d.getString("id")] ?: error("${p.id} needs pack ${d.getString("id")}")
                require(dependency.version == d.getString("version")) { "${p.id} needs ${dependency.id} version ${d.getString("version")}" }
                visit(dependency)
            }
            state[p.id] = 2; ordered += p
        }
        packs.sortedBy { it.id }.forEach(::visit)
        return ordered
    }
}
