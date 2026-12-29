package dev.unidroid.library

import android.content.Context
import dev.unidroid.core.Backend
import dev.unidroid.core.Finding
import dev.unidroid.core.Severity
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.UUID

class GameSettings(
    /** Keys and buttons over the picture. A novel is read with taps, so they are off until someone wants them. */
    var keyOverlay: Boolean = false,
    /** Use the whole phone screen instead of the shape the game has on a PC. */
    var fillScreen: Boolean = false,
    /** A tap also presses the key a PC game waits for ("press Space to continue"). */
    var tapKeys: Boolean = true,
    /** A finger is a mouse for the game: over a button first, then pressing. */
    var fingerMouse: Boolean = false,
    /** Low-end mode for this game: "" as in the settings, "on" or "off" (player/LowEnd.kt). */
    var lowEnd: String = "",
    /** The story's text as large as the game's box for it allows (PcRead.cs). */
    var largerText: Boolean = false,
) {
    fun toJson(): JSONObject = JSONObject().put("overlay", keyOverlay).put("fill", fillScreen).put("tapKeys", tapKeys).put("fingerMouse", fingerMouse).put("lowEnd", lowEnd).put("largerText", largerText)

    companion object {
        fun fromJson(o: JSONObject?) = GameSettings().apply {
            if (o == null) return@apply
            // earlier versions put the buttons over every game without asking ("api" is theirs); a layout someone made themselves says so in its own file
            keyOverlay = o.optBoolean("overlay", false) && !o.has("api")
            fillScreen = o.optBoolean("fill", false)
            tapKeys = o.optBoolean("tapKeys", true)
            fingerMouse = o.optBoolean("fingerMouse", false)
            lowEnd = o.optString("lowEnd", "")
            largerText = o.optBoolean("largerText", false)
        }
    }
}

class GameEntry(
    val id: String,
    var title: String,
    var company: String?,
    var unityVersion: String?,
    var backend: Backend,
    var targetPlatform: Int,
    var findings: List<Finding>,
    var source: String,
    var sizeBytes: Long,
    var addedAt: Long,
    var lastPlayed: Long,
    val settings: GameSettings,
    /** What the game is made with, by name (Live2D, Utage and so on). */
    var parts: List<String> = emptyList(),
    /** The version of Unidroid that looked at it: what can run changes with the app (ui/Games.kt, lookAgain). */
    var scanned: String = "",
    /** What its maker called it; [title] can be changed. */
    var product: String = "",
) {
    fun dir(lib: GameLibrary) = File(lib.gamesRoot, id)
    fun logFile(lib: GameLibrary) = File(dir(lib), "last-run.log")

    /** Why it can't run here, null if nothing speaks against it. */
    val blocker: String? get() = findings.firstOrNull { it.severity == Severity.BLOCKER }?.text ?: if (backend == Backend.IL2CPP) dev.unidroid.hybrid.HybridPrep.IL2CPP_MESSAGE else null

    fun toJson(): JSONObject = JSONObject()
        .put("id", id).put("title", title).put("company", company ?: JSONObject.NULL)
        .put("unityVersion", unityVersion ?: JSONObject.NULL)
        .put("backend", backend.name).put("platform", targetPlatform)
        .put("findings", JSONArray(findings.map { JSONObject().put("s", it.severity.name).put("t", it.text) }))
        .put("source", source).put("size", sizeBytes)
        .put("addedAt", addedAt).put("lastPlayed", lastPlayed)
        .put("settings", settings.toJson()).put("parts", JSONArray(parts)).put("scanned", scanned).put("product", product)

    companion object {
        fun newId(): String = UUID.randomUUID().toString().substring(0, 8)

        fun fromJson(o: JSONObject): GameEntry {
            val fd = o.optJSONArray("findings") ?: JSONArray()
            return GameEntry(
                id = o.getString("id"),
                title = o.optString("title"),
                company = if (o.isNull("company")) null else o.optString("company"),
                unityVersion = if (o.isNull("unityVersion")) null else o.optString("unityVersion"),
                backend = runCatching { Backend.valueOf(o.optString("backend")) }.getOrDefault(Backend.UNKNOWN),
                targetPlatform = o.optInt("platform", -1),
                findings = (0 until fd.length()).map {
                    val f = fd.getJSONObject(it)
                    Finding(runCatching { Severity.valueOf(f.getString("s")) }.getOrDefault(Severity.INFO), f.getString("t"))
                },
                source = o.optString("source"),
                sizeBytes = o.optLong("size"),
                addedAt = o.optLong("addedAt"),
                lastPlayed = o.optLong("lastPlayed"),
                settings = GameSettings.fromJson(o.optJSONObject("settings")),
                parts = o.optJSONArray("parts").let { p -> (0 until (p?.length() ?: 0)).map { p!!.getString(it) } },
                scanned = o.optString("scanned"),
                product = o.optString("product"),
            )
        }
    }
}

class GameLibrary private constructor(context: Context) {
    private val file = File(context.filesDir, "library.json")
    /** Games taken out of the library whose saves were kept: where they were -> their id. Added again, they find their saves. */
    private val leftFile = File(context.filesDir, "left.json")

    /** Big data lives in app-specific external storage (no permission needed). */
    val gamesRoot: File = File(context.getExternalFilesDir(null) ?: context.filesDir, "games").apply { mkdirs() }

    private val games = LinkedHashMap<String, GameEntry>()

    init {
        if (file.isFile) runCatching {
            val arr = JSONArray(file.readText())
            for (i in 0 until arr.length()) GameEntry.fromJson(arr.getJSONObject(i)).let { games[it.id] = it }
        }
    }

    @Synchronized fun all(): List<GameEntry> = games.values.sortedByDescending { maxOf(it.lastPlayed, it.addedAt) }
    @Synchronized fun get(id: String): GameEntry? = games[id]
    @Synchronized fun from(source: String): GameEntry? = games.values.firstOrNull { it.source == source }

    @Synchronized fun put(g: GameEntry) { games[g.id] = g; save() }

    /** The id a game from this place gets: its old one if its saves are still here. */
    @Synchronized fun idFor(source: String): String = left().optString(source).takeIf { it.matches(Regex("[a-zA-Z0-9_-]{1,80}")) && it !in games } ?: GameEntry.newId()

    @Synchronized fun remove(g: GameEntry, keepSaves: Boolean) {
        games.remove(g.id); save(); g.dir(this).deleteRecursively()
        val l = left(); if (keepSaves) l.put(g.source, g.id) else l.remove(g.source); leftFile.writeText(l.toString())
    }

    private fun left(): JSONObject = runCatching { JSONObject(leftFile.readText()) }.getOrDefault(JSONObject())

    @Synchronized fun save() {
        val arr = JSONArray()
        games.values.forEach { arr.put(it.toJson()) }
        val tmp = File(file.path + ".tmp")
        tmp.writeText(arr.toString(1))
        tmp.renameTo(file)
    }

    companion object {
        @Volatile private var instance: GameLibrary? = null
        fun get(context: Context): GameLibrary =
            instance ?: synchronized(this) { instance ?: GameLibrary(context.applicationContext).also { instance = it } }
    }
}
