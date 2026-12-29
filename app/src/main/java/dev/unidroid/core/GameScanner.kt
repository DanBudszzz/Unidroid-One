package dev.unidroid.core

import dev.unidroid.io.GameNode

enum class Backend { MONO, IL2CPP, UNKNOWN }

enum class Severity { INFO, WARN, BLOCKER }

data class Finding(val severity: Severity, val text: String)

class GameInfo(
    val title: String,
    val company: String?,
    /** The `<Game>_Data` folder (or `Contents/Resources/Data` on macOS). */
    val dataDir: GameNode,
    val unityVersion: UnityVersion?,
    val rawVersion: String?,
    val backend: Backend,
    val targetPlatform: Int,
    val frameworks: List<String>,
    val nativePlugins: List<String>,
    val findings: List<Finding>,
    val totalBytes: Long,
    val fileCount: Int,
    /** PC Mono config (`MonoBleedingEdge/etc`), used when a runtime has none of its own. */
    val monoEtc: GameNode? = null,
) {
    val blocked get() = findings.any { it.severity == Severity.BLOCKER }
}

/** Figures out what kind of Unity game a folder contains. */
object GameScanner {

    private val MAIN_FILES = listOf("globalgamemanagers", "mainData", "data.unity3d")

    /** Known VN / narrative frameworks, matched against Managed DLL names. */
    private val FRAMEWORKS = listOf(
        "Naninovel" to "Naninovel",
        "Elringus" to "Naninovel",
        "Fungus" to "Fungus",
        "Utage" to "Utage",
        "YarnSpinner" to "Yarn Spinner",
        "Yarn." to "Yarn Spinner",
        "Ink-Libraries" to "ink",
        "ink-engine-runtime" to "ink",
        "Ink.Runtime" to "ink",
        "PixelCrushers.DialogueSystem" to "Dialogue System",
        "DialogueSystem" to "Dialogue System",
        "AdvEngine" to "ADV engine",
        "Live2D.Cubism" to "Live2D Cubism",
        "Unity.TextMeshPro" to "TextMeshPro",
        "Unity.Addressables" to "Addressables",
        "Unity.RenderPipelines.Universal" to "URP",
        "Unity.RenderPipelines.HighDefinition" to "HDRP",
        "Spine" to "Spine",
        "DOTween" to "DOTween",
        "Steamworks" to "Steamworks",
        "com.rlabrecque.steamworks" to "Steamworks",
        "Facepunch.Steamworks" to "Steamworks",
        "CriMw" to "CRIWARE",
        "CriWare" to "CRIWARE",
        "FMODUnity" to "FMOD",
        "Wwise" to "Wwise",
        "AVProVideo" to "AVPro Video",
        "RenderHeads" to "AVPro Video",
    )

    fun findDataDir(root: GameNode, depth: Int = 3): GameNode? {
        if (isDataDir(root)) return root
        if (depth == 0) return null
        val dirs = root.children().filter { it.isDirectory }
        // Prefer <Name>_Data next to an exe, then macOS bundles, then anything.
        dirs.firstOrNull { it.name.endsWith("_Data", true) && isDataDir(it) }?.let { return it }
        root.resolve("Contents/Resources/Data")?.takeIf { isDataDir(it) }?.let { return it }
        for (d in dirs) {
            if (d.name.startsWith(".") || d.name.equals("MonoBleedingEdge", true)) continue
            findDataDir(d, depth - 1)?.let { return it }
        }
        return null
    }

    private fun isDataDir(n: GameNode) =
        n.isDirectory && n.children().any { c -> !c.isDirectory && MAIN_FILES.any { it.equals(c.name, true) } }

    /**
     * Recognises popular non-Unity VN engines so we can tell the user what to use instead.
     * Returns a human-readable explanation, or null if this doesn't look like another engine.
     */
    fun detectOtherEngine(root: GameNode): String? {
        val kids = root.children()
        fun has(name: String) = kids.any { it.name.equals(name, true) }
        fun hasExt(vararg ext: String) = kids.any { k -> ext.any { k.name.endsWith(it, true) } }
        val game = root.child("game")
        return when {
            has("renpy") || (game != null && game.children().any { c ->
                listOf(".rpa", ".rpyc", ".rpy").any { c.name.endsWith(it, true) }
            }) -> "This is a Ren'Py game, not a Unity game (Doki Doki Literature Club and many other VNs use Ren'Py). " +
                "Ren'Py games run on Android through Ren'Py's own Android builds, an official mobile release, or a Ren'Py player app such as JoiPlay."
            hasExt(".xp3") -> "This is a KiriKiri (吉里吉里) game. Use Kirikiroid2 for it."
            has("www") && (root.resolve("www/data/System.json") != null) ->
                "This is an RPG Maker MV/MZ game. Use JoiPlay (with its RPG Maker plugin) or a web-based player."
            hasExt(".rgss3a", ".rgss2a", ".rgssad") -> "This is an RPG Maker VX/XP game. Use JoiPlay (with its RPG Maker plugin)."
            root.resolve("data/scenario") != null || root.resolve("resources/app/data/scenario") != null ->
                "This looks like a TyranoScript game. Those are HTML games; they usually need a TyranoScript player or a browser-based port."
            hasExt(".nsa", ".sar") || has("0.txt") || has("00.txt") -> "This is an NScripter/ONScripter game. Use ONScripter for Android."
            else -> null
        }
    }

    fun scan(root: GameNode): GameInfo? {
        val data = findDataDir(root) ?: return null
        val findings = ArrayList<Finding>()

        // --- Version + platform -------------------------------------------------
        var raw: String? = null
        var platform = -1
        for (name in listOf("globalgamemanagers", "mainData")) {
            val f = data.child(name) ?: continue
            val head = f.head(SerializedFileHeader.PROBE_SIZE)
            val h = SerializedFileHeader.parse(head, head.size, f.size) ?: SerializedFileHeader.parse(head, head.size)
            if (h != null) {
                raw = h.unityVersion
                platform = h.targetPlatform
                break
            }
        }
        val bundled = data.child("data.unity3d")
        if (raw == null && bundled != null) {
            val head = bundled.head(SerializedFileHeader.PROBE_SIZE)
            raw = BundleHeader.engineVersion(head, head.size)
            findings += Finding(Severity.INFO, "Game data is packed in data.unity3d (compressed build).")
        }
        val version = UnityVersion.parse(raw)
        if (version == null) {
            findings += Finding(Severity.WARN, "The Unity version can't be read, so the game may not start.")
        } else if (version.major < 2017 && version.major != 5) {
            findings += Finding(Severity.BLOCKER, "Made with Unity $version: that is older than anything Unidroid can run.")
        } else if (version.major == 5 && version.minor < 5 || data.child("mainData") != null && data.child("globalgamemanagers") == null) {
            findings += Finding(Severity.BLOCKER, "Made with Unity $version: before 5.5, scenes and shaders were stored in an old form that the built-in engine can't read yet.")
        }

        // --- Scripting backend --------------------------------------------------
        val managed = data.child("Managed")
        val managedNames = managed?.children()?.map { it.name } ?: emptyList()
        val hasIl2cpp = data.child("il2cpp_data") != null ||
            root.children().any { it.name.equals("GameAssembly.dll", true) || it.name.equals("GameAssembly.so", true) }
        val backend = when {
            managedNames.any { it.equals("Assembly-CSharp.dll", true) } -> Backend.MONO
            hasIl2cpp -> Backend.IL2CPP
            managedNames.isNotEmpty() -> Backend.MONO
            else -> Backend.UNKNOWN
        }
        if (backend == Backend.IL2CPP) {
            findings += Finding(
                Severity.BLOCKER,
                "IL2CPP build: the game's code was compiled into a program for PC processors, so there is no game code for Unidroid's engine to load yet. A build of the same game with a Managed folder works.",
            )
        }

        when {
            BuildTarget.isLinux(platform) -> findings += Finding(
                Severity.WARN, "Linux build: Unidroid can only convert the shaders of Windows builds, so parts of the picture may be missing. If the game has a Windows version, use that instead.",
            )
            BuildTarget.isMac(platform) -> findings += Finding(
                Severity.WARN, "macOS build: Unidroid can only convert the shaders of Windows builds, so parts of the picture may be missing. If the game has a Windows version, use that instead.",
            )
        }

        // --- Frameworks + plugins -----------------------------------------------
        val frameworks = LinkedHashSet<String>()
        for (n in managedNames) for ((key, label) in FRAMEWORKS) if (n.contains(key, true)) frameworks += label

        val plugins = data.child("Plugins")?.walkFiles()
            ?.map { it.first }
            ?.filter { p -> listOf(".dll", ".so", ".bundle", ".dylib").any { p.endsWith(it, true) } }
            ?.toList() ?: emptyList()
        // Burst's library only repeats what the game's own code does; Live2D's, E-mote's and WebP's have replacements inside Unidroid
        val pcOnly = plugins.map { it.substringAfterLast('/') }.filterNot { p -> listOf("lib_burst_generated", "Live2DCubismCore", "libwebp", "webp", "emoteplayer").any { p.startsWith(it, true) } }.distinct()
        if (pcOnly.isNotEmpty()) {
            findings += Finding(
                Severity.INFO,
                "Has parts made for PCs only: ${pcOnly.take(6).joinToString()}${if (pcOnly.size > 6) "…" else ""}. The game runs without them; what they do is missing.",
            )
        }
        if (plugins.any { it.substringAfterLast('/').startsWith("emoteplayer", true) }) frameworks += "E-mote"
        if (plugins.any { it.substringAfterLast('/').startsWith("Live2DCubismCore", true) }) frameworks += "Live2D Cubism"
        if ("CRIWARE" in frameworks) findings += Finding(Severity.WARN, "Its sound and films are made with CRIWARE, which only exists for PCs. What it plays through it stays silent.")
        for (s in listOf("FMOD", "Wwise")) if (s in frameworks) findings += Finding(Severity.WARN, "Its sound is made with $s, which only exists for PCs. The game runs, but what it plays through it stays silent.")
        if ("AVPro Video" in frameworks) findings += Finding(Severity.WARN, "Films it plays with AVPro Video are skipped.")
        if ("HDRP" in frameworks) findings += Finding(Severity.WARN, "Contains Unity's HDRP, which is made for strong PCs. If the game really draws with it, the picture can stay dark or incomplete.")

        // --- Title / size ---------------------------------------------------------
        val appInfo = data.child("app.info")?.let { runCatching { String(it.head(4096)).lines() }.getOrNull() }
        val company = appInfo?.getOrNull(0)?.trim()?.takeIf { it.isNotEmpty() }
        val title = appInfo?.getOrNull(1)?.trim()?.takeIf { it.isNotEmpty() }
            ?: data.name.removeSuffix("_Data").takeIf { it.isNotEmpty() && it != "Data" }
            ?: root.name

        var bytes = 0L
        var count = 0
        for ((_, f) in data.walkFiles()) {
            bytes += f.size
            count++
        }

        return GameInfo(
            title = title,
            company = company,
            dataDir = data,
            unityVersion = version,
            rawVersion = raw,
            backend = backend,
            targetPlatform = platform,
            frameworks = frameworks.toList(),
            nativePlugins = plugins,
            findings = findings,
            totalBytes = bytes,
            fileCount = count,
            monoEtc = root.resolve("MonoBleedingEdge/etc")?.takeIf { it.isDirectory },
        )
    }
}
