package dev.unidroid.patches

import org.json.JSONObject
import java.io.File

/** Explicit preparation adapters; the runner still uses its real engine and API-2 pack contract. */
object FoundationProfiles {
    private val version = Regex("[0-9]+\\.[0-9]+\\.[0-9]+[abfp][0-9]+")
    private val hash = Regex("[a-f0-9]{64}")
    data class Profile(val pack: CompatibilityPack.Pack, val source: String, val runnerHash: String,
                       val format: Int, val files: Map<String, String>)

    fun validate(meta: JSONObject) {
        require(!meta.has("foundationProfiles") || meta.get("foundationProfiles") is org.json.JSONArray) { "Invalid foundation profiles" }
        val rows = CompatibilityPack.objects(meta.optJSONArray("foundationProfiles"))
        require(rows.size <= 32) { "Too many foundation profiles" }
        val seen = HashSet<String>()
        for (row in rows) {
            require(row.get("schemaVersion") is Number && row.getDouble("schemaVersion") == 1.0 && version.matches(row.getString("sourceUnity"))) { "Invalid source engine profile" }
            require(seen.add(row.getString("sourceUnity"))) { "Duplicate source engine profile" }
            require(hash.matches(row.getString("runnerSha256"))) { "Foundation profile must pin a reviewed runner APK" }
            require(row.getString("backend") == "Mono" && row.get("serializedFormat") is Number &&
                row.getDouble("serializedFormat") in (17..22).map { it.toDouble() }) { "Unsupported foundation profile data contract" }
            // Initial bridges are deliberately scoped to reviewed game builds. Wider
            // SDK contracts can be added without treating every same-line game as checked.
            require(hash.matches(meta.getJSONObject("target").getString("gameSha256"))) { "Foundation profile must identify its reviewed game build" }
            val files = CompatibilityPack.objects(row.getJSONArray("sourceFiles"))
            require(files.isNotEmpty() && files.size <= 1000) { "Foundation profile needs source fingerprints" }
            val paths = HashSet<String>()
            for (file in files) {
                val path = file.getString("path")
                require(path == "globalgamemanagers" || path.matches(Regex("Managed/[A-Za-z0-9_.+-]+\\.dll"))) { "Invalid profile source path" }
                require(paths.add(path) && hash.matches(file.getString("sha256"))) { "Duplicate or invalid source fingerprint" }
            }
            require(files.firstOrNull { it.getString("path") == "globalgamemanagers" }?.getString("sha256") == meta.getJSONObject("target").getString("gameSha256")) { "Profile game fingerprint disagrees with its target" }
            require(paths.contains("globalgamemanagers") && paths.any { it.startsWith("Managed/") }) { "Profile must fingerprint game data and managed inputs" }
        }
    }

    fun find(packs: List<CompatibilityPack.Pack>, source: String, engine: String): Profile? {
        val candidates = packs.filter { it.unity == engine }.flatMap { pack ->
            CompatibilityPack.objects(pack.meta.optJSONArray("foundationProfiles"))
                .filter { it.getString("sourceUnity") == source }.map { row ->
                    validate(pack.meta)
                    Profile(pack, source, row.getString("runnerSha256"), row.getInt("serializedFormat"),
                        CompatibilityPack.objects(row.getJSONArray("sourceFiles")).associate { it.getString("path") to it.getString("sha256") })
                }
        }
        require(candidates.size <= 1) { "Several foundation profiles claim this game/engine pair; enable one" }
        return candidates.singleOrNull()
    }

    fun verify(profile: Profile, apk: File, data: File, source: String, engine: String, format: Int) {
        require(profile.source == source && profile.pack.unity == engine && profile.format == format) { "Foundation profile does not match the selected data/engine" }
        require(CompatibilityPack.hash(apk) == profile.runnerHash) { "Foundation profile requires a different runner build" }
        require(profile.files.getValue("globalgamemanagers") == profile.pack.gameHash) { "Profile game identity disagrees with its source fingerprint" }
        val actualDlls = File(data, "Managed").listFiles().orEmpty().filter { it.isFile && it.extension.equals("dll", true) }
            .map { "Managed/${it.name}" }.toSet()
        require(actualDlls == profile.files.keys.filter { it.startsWith("Managed/") }.toSet()) { "Managed assembly set changed; this foundation profile needs review" }
        for ((path, digest) in profile.files) {
            val file = CompatibilityPack.file(data, path)
            require(file.isFile && CompatibilityPack.hash(file) == digest) { "Foundation profile source changed: $path" }
        }
    }
}
