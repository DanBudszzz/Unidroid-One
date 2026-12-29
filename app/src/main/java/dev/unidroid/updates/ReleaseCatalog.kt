package dev.unidroid.updates

import org.json.JSONArray
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Locale
import java.util.TimeZone

/** Release metadata selects downloads; filenames alone never establish compatibility. */
object ReleaseCatalog {
    enum class Kind { APP, RUNNER, PACK }
    data class UnavailableRunner(val title: String, val engine: String, val note: String)
    data class Asset(val id: Long, val name: String, val size: Long, val updated: Long,
                     val release: String, val digest: String)
    data class Entry(val asset: Asset, val kind: Kind, val group: String, val title: String,
                     val note: String, val status: String, val version: Int,
                     val packageName: String, val engines: List<String>, val games: List<String>,
                     val packId: String) {
        val verified get() = status == "working"
        val compatibility get() = when {
            engines.isNotEmpty() -> "Unity " + engines.joinToString(" / ") +
                if (games.isNotEmpty()) " · " + games.joinToString() else " · supported managed games"
            games.isNotEmpty() -> games.joinToString()
            kind == Kind.PACK -> "Review the pack's targets before enabling"
            kind == Kind.RUNNER -> "Compatibility has not been verified for your game"
            else -> "Unidroid launcher"
        }
    }
    private val safeName = Regex("[A-Za-z0-9][A-Za-z0-9._-]{0,179}")
    private val hash = Regex("sha256:[a-fA-F0-9]{64}")
    private val states = setOf("working", "untested", "experimental", "broken", "withdrawn")

    fun unavailableRunners(catalog: JSONObject?): List<UnavailableRunner> {
        val rows = catalog?.optJSONArray("unavailableRunners") ?: return emptyList()
        require(rows.length() <= 32) { "Too many runner availability notes" }
        return (0 until rows.length()).map {
            val row = rows.getJSONObject(it)
            UnavailableRunner(bounded(row.getString("title")), bounded(row.getString("engine")),
                bounded(row.getString("note"), 1600))
        }
    }

    fun validDownload(asset: Asset): Boolean = asset.id > 0 && safeName.matches(asset.name) &&
        asset.size in 1..(2L shl 30) && hash.matches(asset.digest)

    fun assets(releases: JSONArray): List<Asset> {
        require(releases.length() <= 200) { "Too many releases in the response" }
        val out = ArrayList<Asset>()
        val ids = HashSet<Long>()
        for (i in 0 until releases.length()) {
            val release = releases.getJSONObject(i)
            if (release.optBoolean("draft")) continue
            val tag = release.getString("tag_name")
            if (!tag.matches(Regex("alpha-[0-9]+")) && tag !in setOf("runners", "compatibility-packs")) continue
            val files = release.getJSONArray("assets")
            require(files.length() <= 500) { "Too many files in a release" }
            for (j in 0 until files.length()) {
                val f = files.getJSONObject(j)
                val a = Asset(f.getLong("id"), f.getString("name"), f.getLong("size"),
                    date(f.optString("updated_at")), tag, f.optString("digest").lowercase(Locale.ROOT))
                require(ids.add(a.id)) { "Duplicate release asset" }
                out += a
            }
        }
        return out
    }

    fun entries(assets: List<Asset>, legacyStatus: JSONObject?, catalog: JSONObject?): List<Entry> {
        if (catalog != null) require(catalog.getInt("schemaVersion") == 1) { "Update this app to read the download catalog" }
        val metadata = catalog?.optJSONObject("assets")
        require((metadata?.length() ?: 0) <= 2000) { "Download catalog is too large" }
        return assets.mapNotNull { a ->
            val kind = when {
                a.release.startsWith("alpha-") && a.name.endsWith(".apk") -> Kind.APP
                a.release == "runners" && a.name.endsWith(".apk") -> Kind.RUNNER
                a.release == "compatibility-packs" && a.name.endsWith(".zip") -> Kind.PACK
                else -> return@mapNotNull null
            }
            if (!validDownload(a)) return@mapNotNull null
            val m = metadata?.optJSONObject(a.release + "/" + a.name)
            val old = if (kind == Kind.RUNNER) legacyStatus?.optJSONObject("assets")?.optJSONObject(a.name) else null
            val state = m?.optString("status")?.takeIf { it.isNotBlank() }
                ?: old?.optString("status")?.takeIf { it.isNotBlank() } ?: "untested"
            // Unknown future states also fail closed instead of becoming a recommended download.
            if (state !in states || state in setOf("broken", "withdrawn") || m?.optBoolean("hidden") == true) return@mapNotNull null
            val fallbackGroup = when (kind) {
                Kind.APP -> "unidroid"
                Kind.RUNNER -> runnerKey(a.name)
                Kind.PACK -> a.name.removeSuffix(".zip").replace(Regex("-v[0-9]+(?:-.*)?$"), "")
            }
            val fallbackTitle = when (kind) {
                Kind.APP -> "Unidroid Alpha " + a.release.removePrefix("alpha-")
                Kind.RUNNER -> runnerTitle(a.name)
                Kind.PACK -> fallbackGroup.replace('-', ' ')
            }
            val version = m?.optInt("version", -1)?.takeIf { it >= 0 } ?: when (kind) {
                Kind.APP -> a.release.removePrefix("alpha-").toIntOrNull() ?: 0
                Kind.PACK -> Regex("-v([0-9]+)(?:-.*)?\\.zip$").find(a.name)?.groupValues?.get(1)?.toIntOrNull() ?: 0
                Kind.RUNNER -> 0
            }
            val pkg = m?.optString("packageName")?.takeIf { it.isNotBlank() } ?: when (kind) {
                Kind.APP -> "dev.unidroid"
                Kind.RUNNER -> runnerPackage(a.name)
                Kind.PACK -> ""
            }
            require(kind == Kind.PACK || pkg == "dev.unidroid" || pkg.matches(Regex("dev\\.unidroid\\.runner(?:\\.[A-Za-z0-9_]+)*"))) { "Invalid catalog package" }
            Entry(a, kind, bounded(m?.optString("group")?.takeIf { it.isNotBlank() } ?: fallbackGroup),
                bounded(m?.optString("title")?.takeIf { it.isNotBlank() } ?: fallbackTitle),
                bounded(m?.optString("note")?.takeIf { it.isNotBlank() } ?: old?.optString("note") ?: "", 1600),
                state, version, pkg, strings(m?.optJSONArray("engines")), strings(m?.optJSONArray("games")),
                bounded(m?.optString("packId") ?: ""))
        }
    }

    fun newestApps(entries: List<Entry>, flavor: String): List<Entry> = entries.filter { it.kind == Kind.APP }
        .groupBy { it.version }.toSortedMap(compareByDescending { it }).values.mapNotNull { variants ->
            variants.firstOrNull { it.asset.name.endsWith("-$flavor.apk") }
                ?: variants.firstOrNull { it.asset.name.endsWith("-lite.apk") }
                ?: variants.firstOrNull { it.asset.name.endsWith("-full.apk") }
        }

    fun groups(entries: List<Entry>, kind: Kind): List<List<Entry>> = entries.filter { it.kind == kind }
        .groupBy { it.group }.values.map { group ->
            group.sortedWith(compareByDescending<Entry> { it.verified }.thenByDescending { it.version }
                .thenByDescending { it.asset.updated }.thenByDescending { it.asset.id })
        }.sortedBy { it.first().title.lowercase(Locale.ROOT) }

    fun runnerKey(name: String) = name.removePrefix("unidroid-runner-").removeSuffix(".apk")
        .replace(Regex("-\\d{8}-\\d{4}$"), "")
    fun runnerPackage(name: String): String = Regex("unity-(\\d+)\\.(\\d+)").find(name)?.let {
        "dev.unidroid.runner.u${it.groupValues[1]}_${it.groupValues[2]}"
    } ?: "dev.unidroid.runner"
    fun runnerTitle(name: String): String {
        val key = runnerKey(name)
        return when (key) {
            "samuraivandalism" -> "Samurai Vandalism runner"
            "ddlcplus" -> "DDLC Plus runner"
            else -> Regex("^unity-(\\d+\\.\\d+)").find(key)?.let { "Unity ${it.groupValues[1]} runner" }
                ?: key.replace('-', ' ')
        }
    }
    private fun strings(a: JSONArray?): List<String> {
        require((a?.length() ?: 0) <= 32) { "Too many compatibility targets" }
        return if (a == null) emptyList() else (0 until a.length()).map { bounded(a.getString(it)) }
    }
    private fun bounded(s: String, max: Int = 200): String {
        require(s.length <= max && s.none { it == '\u0000' }) { "Invalid catalog text" }; return s
    }
    private fun date(s: String): Long = runCatching {
        SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss'Z'", Locale.US).apply { timeZone = TimeZone.getTimeZone("UTC"); isLenient = false }.parse(s)!!.time
    }.getOrDefault(0)
}
