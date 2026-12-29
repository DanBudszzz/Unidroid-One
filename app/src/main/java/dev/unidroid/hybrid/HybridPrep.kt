package dev.unidroid.hybrid

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.DocumentsContract
import dev.unidroid.AppLog
import dev.unidroid.assets.AssemblySet
import dev.unidroid.assets.Bin
import dev.unidroid.assets.BinOut
import dev.unidroid.assets.BundleWriter
import dev.unidroid.assets.DotNetMeta
import dev.unidroid.assets.EngineTrees
import dev.unidroid.assets.NativeReadiness
import dev.unidroid.assets.TreeNode
import dev.unidroid.assets.TypeTree
import dev.unidroid.assets.TypeTreeGen
import dev.unidroid.assets.SerializedFile
import dev.unidroid.assets.SerializedLayout
import dev.unidroid.assets.UnityBundle
import dev.unidroid.assets.Unwrap
import dev.unidroid.core.UnityVersion
import dev.unidroid.io.GameNode
import dev.unidroid.library.GameEntry
import dev.unidroid.library.GameLibrary
import dev.unidroid.player.LaunchConfig
import dev.unidroid.runtime.UniversalEngine
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.zip.ZipFile

/**
 * 64-bit native mode (HybridCLR runner):
 *  1. prepare() turns the PC game's scenes/resources into Android asset bundles the runner can
 *     load after it has loaded the game's DLLs, and writes runner.json;
 *  2. launch() runs the runner inside Unidroid (GameActivity), so it can read the game folder
 *     and the converted files directly.
 */
object HybridPrep {
    const val IL2CPP_MESSAGE = "This game's code is a Windows program for PC processors (an IL2CPP build). Unidroid can't run those yet."
    const val RUNNER_PACKAGE = "dev.unidroid.runner"
    private const val ANDROID = 13   // BuildTarget.Android

    /**
     * Converted files live in shared storage (Internal storage/Unidroid/native/<game>), because on
     * phones where Unidroid itself runs as a 32-bit app the separate 64-bit runner app reads them.
     */
    fun dir(context: Context, g: GameEntry) = File(Environment.getExternalStorageDirectory(), "Unidroid/native/${g.id}")

    /** Unidroid's own process can host the 64-bit engine only if it is itself 64-bit. */
    val inProcess: Boolean get() = android.os.Process.is64Bit()
    fun runnerJson(context: Context, g: GameEntry) = File(dir(context, g), "runner.json")

    /** Version runners: one per Unity release line, no game code inside (HybridCLR loads it from the game folder). */
    val VERSION_RUNNERS = listOf("2019.4", "2020.3", "2021.3", "2022.3", "6000.0").associateWith { "dev.unidroid.runner.u" + it.replace('.', '_') }

    private fun lineOf(v: String?): Pair<Int, Int>? =
        Regex("^(\\d+)\\.(\\d+)").find(v ?: "")?.let { it.groupValues[1].toInt() to it.groupValues[2].toInt() }

    /** Display hint only. A newer Unity line is not a compatibility guarantee. */
    fun runnerLineFor(unityVersion: String?): String? = lineOf(unityVersion)?.let { "${it.first}.${it.second}" }

    fun engines(context: Context) = dev.unidroid.runtime.EngineModuleStore(File(context.filesDir, "engines"))

    /** Unity version of an installed runner app. */
    fun runnerEngine(context: Context, pkg: String): String? = installedApk(context, pkg)?.let { runnerUnityVersion(it) }

    private fun installedApk(context: Context, pkg: String): File? = runCatching {
        if (pkg.startsWith(dev.unidroid.runtime.EngineModuleStore.PREFIX)) return engines(context).get(pkg)?.apk
        File(context.packageManager.getApplicationInfo(pkg, 0).sourceDir).takeIf { it.canRead() }
    }.getOrNull()

    /** Installed runners as (package, label): version runners first, then the per-game runner (with its Unity version). */
    fun runnerChoices(context: Context): List<Pair<String, String>> {
        choices?.takeIf { System.nanoTime() - it.first < 1_500_000_000 }?.let { return it.second }
        return lookForRunners(context).also { choices = System.nanoTime() to it }
    }
    /** The library asks for every game in it, one after the other. */
    @Volatile private var choices: Pair<Long, List<Pair<String, String>>>? = null
    private fun lookForRunners(context: Context): List<Pair<String, String>> {
        val out = engines(context).list().map { it.key to "Unity ${it.unity} · engine ${it.sha256.take(8)}" }.toMutableList()
        out += VERSION_RUNNERS.values.mapNotNull { pkg ->
            installedApk(context, pkg)?.let { apk -> pkg to "Unity ${runnerUnityVersion(apk) ?: "unknown"} · installed runner" }
        }
        if (installedApk(context, RUNNER_PACKAGE) != null) out += RUNNER_PACKAGE to "Per-game runner (Unity ${runnerEngine(context, RUNNER_PACKAGE) ?: "?"})"
        return out
    }

    /** Whether an engine runs this game as it is, through the engine bridge, or not at all. */
    fun fit(context: Context, pkg: String, g: GameEntry): UniversalEngine.Fit {
        if (pkg.startsWith(dev.unidroid.runtime.EngineModuleStore.PREFIX) && !inProcess) return UniversalEngine.Fit.NONE
        val apk = installedApk(context, pkg) ?: return UniversalEngine.Fit.NONE
        val about = runCatching { about(apk) }.getOrNull() ?: return UniversalEngine.Fit.NONE
        return UniversalEngine.fit(RunnerMetadata.normal(g.unityVersion), about.unity, about.version, about.capabilities)
    }
    fun runnerFits(context: Context, pkg: String, g: GameEntry): Boolean = fit(context, pkg, g) != UniversalEngine.Fit.NONE

    private class About(val unity: String?, val version: Boolean, val capabilities: JSONObject)
    private val known = java.util.concurrent.ConcurrentHashMap<String, About>()
    /** What an engine APK says about itself (the screens ask often, and it means opening the APK). */
    private fun about(apk: File): About = known.getOrPut("${apk.path} ${apk.length()} ${apk.lastModified()}") {
        About(runnerUnityVersion(apk), runnerKind(apk).version, CompatibilityManager.capabilities(apk))
    }

    /** Makes sure the engine that ships inside Unidroid is ready; quick once it is. */
    fun ensureEngine(context: Context, progress: (String) -> Unit = {}) {
        if (inProcess) UniversalEngine.ensureBuiltIn(context, engines(context), progress)
    }

    private fun patchesDir(context: Context, g: GameEntry) = File(dir(context, g), "patches")
    private fun installBridge(context: Context, g: GameEntry, engine: String) =
        UniversalEngine.installBridge(patchesDir(context, g), engine, UniversalEngine.bridge(context), "1")

    private fun choiceFile(context: Context, g: GameEntry) = File(dir(context, g), "runner-package.txt")

    /**
     * Preserve an explicit selection; otherwise prefer an exact imported engine,
     * then an exact installed runner, then the newest engine the bridge can fit the game to.
     */
    fun runnerPackage(context: Context, g: GameEntry?): String? {
        val all = runnerChoices(context).map { it.first }
        if (g == null) return all.firstOrNull()
        runCatching { choiceFile(context, g).readText().trim() }.getOrNull()?.takeIf { it in all }?.let { return it }
        return UniversalEngine.choose(RunnerMetadata.normal(g.unityVersion), all.sortedBy { it == RUNNER_PACKAGE }.map { it to runnerEngine(context, it) }) { fit(context, it, g) }
    }

    /** Raised whenever Prepare writes something else for the same game: what an older version wrote is then converted once more. */
    const val CONVERSION = 23

    /** What Unity's edition for China adds to a picture's layout. */
    private val CHINA_PICTURE = listOf(TreeNode("int", "m_OriginalWidth", 1, 4), TreeNode("int", "m_OriginalHeight", 1, 4), TreeNode("GUID", "m_OriginalAssetGuid", 1, 16)) +
        (0..3).map { TreeNode("unsigned int", "data[$it]", 2, 4) }

    private const val CUBEMAP = 89

    /** The game's data was converted by another version of Prepare. */
    fun outdated(context: Context, g: GameEntry): Boolean = runCatching { outdated(JSONObject(runnerJson(context, g).readText())) }.getOrDefault(false)

    internal fun outdated(prepared: JSONObject): Boolean {
        val had = prepared.optInt("conversion", 0)
        // 21 reads lists of enums that belong to a generic class, which only games before Unity 2020 were missing
        // 22 reads the names in cutscenes that are numbers there, also a matter of games before 2020, and the skies of Unity's edition for China
        // 23 draws the own shaders of games from Unity 5.5
        val unity = prepared.optString("sourceUnity")
        if (had == 22 && !unity.startsWith("5.5")) return false
        if (had in 20..21 && (UnityVersion.parse(unity)?.major ?: 0) >= 2020 && !Regex("f\\d+c\\d").containsMatchIn(unity)) return false
        return had != CONVERSION
    }

    /** Were the game's files replaced since it was made ready (an update, a translation)? Looks at each of them, so not for the main thread. */
    fun changed(context: Context, g: GameEntry): Boolean = runCatching {
        GameFiles.changed(JSONObject(runnerJson(context, g).readText()).optJSONObject("sources"))?.also { AppLog.i("Prepare", "${g.title}: $it is another file now") }
    }.getOrNull() != null

    /** The runner package runner.json was prepared for (null: not prepared, or by an older Unidroid). */
    fun preparedFor(context: Context, g: GameEntry): String? = runCatching {
        JSONObject(runnerJson(context, g).readText()).optString("runnerPackage").ifBlank { null }
    }.getOrNull()

    fun setRunnerPackage(context: Context, g: GameEntry, pkg: String) {
        require(runnerChoices(context).any { it.first == pkg }) { "Engine is no longer available" }
        choiceFile(context, g).apply { parentFile?.mkdirs() }.writeText(pkg)
    }

    /** The APK of the runner this game uses (it carries the 64-bit engine + boot scene). */
    fun runnerApk(context: Context, g: GameEntry? = null): File? = runnerPackage(context, g)?.let { installedApk(context, it) }

    /** What kind of runner an APK is: a version runner lists the assembly names it can bind scripts for. */
    class RunnerKind(val version: Boolean, val assemblies: Set<String>)

    fun runnerKind(apk: File): RunnerKind = runCatching {
        ZipFile(apk).use { z ->
            val e = z.getEntry("assets/unidroid/runner-kind.txt") ?: return RunnerKind(false, emptySet())
            val lines = z.getInputStream(e).bufferedReader().readLines()
            val names = lines.firstOrNull { it.startsWith("assemblies ") }?.removePrefix("assemblies ")?.split(';')?.filter { it.isNotBlank() }?.toSet().orEmpty()
            RunnerKind(lines.firstOrNull()?.trim() == "version", names)
        }
    }.getOrDefault(RunnerKind(false, emptySet()))

    fun hasFileAccess(): Boolean = Build.VERSION.SDK_INT < 30 || Environment.isExternalStorageManager()

    /** Real file-system path of a game folder picked with the system picker (primary storage or SD card). */
    fun realPath(source: String): String? {
        if (!source.startsWith("content://")) return source.takeIf { File(it).isDirectory }
        val id = runCatching { DocumentsContract.getTreeDocumentId(Uri.parse(source)) }.getOrNull() ?: return null
        val vol = id.substringBefore(':'); val rel = id.substringAfter(':', "")
        val base = if (vol.equals("primary", true)) "/storage/emulated/0" else "/storage/$vol"
        return File(base, rel).path
    }

    /** The PC game's "_Data" folder on disk. */
    fun dataPath(rootPath: String): String? = File(rootPath).walkTopDown().maxDepth(3)
        .firstOrNull { it.isDirectory && File(it, "Managed").isDirectory && (File(it, "globalgamemanagers").isFile || File(it, dev.unidroid.io.PackedData.FILE).isFile) }?.path

    /** Unity 5.4 and older wrote its files in another form, up to 5.2 with the settings and the first scene together in "mainData". */
    fun isOldLayout(rootPath: String): Boolean = File(rootPath).walkTopDown().maxDepth(3).any {
        it.isFile && File(it.parentFile, "Managed").isDirectory && (it.name == "mainData" || it.name == "globalgamemanagers" && isOldFile(it))
    }
    private fun isOldFile(f: File): Boolean {
        val h = f.inputStream().use { UnityBundle.readUpTo(it, 12) }
        return h.size == 12 && java.nio.ByteBuffer.wrap(h).getInt(8) in 1..16
    }
    const val OLD_LAYOUT_MESSAGE = "This game was made with Unity 5.4 or older. Its scenes and shaders are stored in a form the built-in engine can't read yet, so it can't run. Nothing in the game folder was changed."

    class Result(val json: File, val summary: String)

    private val preparationLock = Any()

    /** The folders of a PC game's bundles for its platform; see [convertStreamingBundles]. */
    private val WINDOWS_BUNDLES = listOf("Windows", "StandaloneWindows64", "StandaloneWindows")

    /** The room a conversion takes at most. What stays where it is (loose files, pictures and films that lie unpacked in the game's bundles) doesn't count; packed files are packed less tightly afterwards. */
    fun spaceNeeded(dataPath: String): Long {
        val d = File(dataPath); val own = d.listFiles().orEmpty().filter { it.isFile }.sumOf { if (it.name == dev.unidroid.io.PackedData.FILE) it.length() * 2 else it.length() }
        val ab = File(d, "StreamingAssets/AssetBundles"); val win = WINDOWS_BUNDLES.map { File(ab, it) }.firstOrNull { it.isDirectory }
        val packed = gameBundles(d).sumOf { f -> runCatching { UnityBundle.open({ f.inputStream() }, f.length()).let { b -> b.nodes.sumOf { if (it.flags and 4 == 0 && b.place(it) != null) 0L else it.size } } }.getOrDefault(f.length()).coerceAtMost(f.length()) } + (win?.walkTopDown()?.filter { it.isFile }?.sumOf { it.length() } ?: 0L)
        return own + packed * 3 / 2 + (256L shl 20)
    }
    /** Deletes conversions this version of the app has no use for, when the phone is short of space. */
    fun makeRoom(context: Context, g: GameEntry) = synchronized(preparationLock) { dev.unidroid.patches.PreparedStore(dir(context, g)).clear(all = outdated(context, g)) }
    fun rollbackPrepared(context: Context, g: GameEntry) = synchronized(preparationLock) {
        dev.unidroid.patches.PreparedStore(dir(context, g)).rollback()
    }
    fun prepare(context: Context, g: GameEntry, data: GameNode, dataPath: String, progress: (String) -> Unit): Result = synchronized(preparationLock) {
        val store = dev.unidroid.patches.PreparedStore(dir(context, g)); val stage = store.stage()
        try {
            val result = prepareGeneration(context, g, data, dataPath, progress, stage)
            store.activate(stage)
            runCatching { File(dir(context, g), "preparation-error.json").delete() }
            Result(runnerJson(context, g), result.summary)
        } catch (e: Exception) {
            runCatching { File(dir(context, g), "preparation-error.json").writeText(JSONObject()
                .put("schemaVersion", 1).put("phase", "preparation").put("message", e.toString().take(4096)).toString(2)) }
            store.abandon(stage); throw e
        }
    }

    private fun prepareGeneration(context: Context, g: GameEntry, source: GameNode, dataPath: String, progress: (String) -> Unit, out: File): Result {
        val data = dev.unidroid.io.PackedData.open(source)
        val bundles = File(out, "bundles"); bundles.mkdirs()
        val pathOverrides = ArrayList<JSONObject>()
        val notes = ArrayList<String>()
        fun note(s: String) { notes += s; AppLog.i("Native", s); progress(s) }

        // the engine identifies the game by this file; a compressed build has it inside data.unity3d only
        val identity = File(dataPath, "globalgamemanagers")
        if (!identity.isFile) {
            val part = File(dataPath, "globalgamemanagers.part")
            (data.child("globalgamemanagers") ?: error("globalgamemanagers missing")).open().use { i -> part.outputStream().use { i.copyTo(it, 1 shl 16) } }
            require(part.renameTo(identity)) { "Cannot write to the game folder" }
            note("Compressed build: reading the game's files out of ${dev.unidroid.io.PackedData.FILE}")
        }
        ensureEngine(context, progress)
        // without it every picture effect and moving character is missing: better no game than a broken one nobody can explain
        require(dev.unidroid.runtime.ShaderNative.available) { "A part of Unidroid doesn't work on this phone (${dev.unidroid.runtime.ShaderNative.problem}). Pictures would be wrong, so the game was not prepared. Please install the newest Unidroid." }
        progress("Reading the game's code")
        val readiness = NativeReadiness.analyze(data) { progress(it) }
        require(readiness.manifest.getJSONArray("scanFailures").length() == 0) { "Game scan is incomplete: ${readiness.manifest.getJSONArray("scanFailures")}" }

        require(g.backend == dev.unidroid.core.Backend.MONO) { IL2CPP_MESSAGE }
        val runner = runnerPackage(context, g) ?: error("Import an engine or install a runner matching Unity ${g.unityVersion}")
        val apk = installedApk(context, runner) ?: error("Selected engine is no longer available")
        if (runner.startsWith(dev.unidroid.runtime.EngineModuleStore.PREFIX)) {
            require(inProcess) { "Imported ARM64 engines need the 64-bit launcher; use an installed runner on this device" }
            UniversalEngine.checked(context, engines(context), runner)
        }
        val engine = runnerUnityVersion(apk)
            ?: error("Cannot read the selected runner's Unity version. Install a corrected runner before preparing this game.")
        val capabilities = CompatibilityManager.capabilities(apk)
        val fingerprint = dev.unidroid.patches.CompatibilityPack.hash(File(dataPath, "globalgamemanagers"))
        val header = File(dataPath, "globalgamemanagers").inputStream().use { UnityBundle.readUpTo(it, 256) }
        val sourceUnity = RunnerMetadata.versionFromHeader(header) ?: error("Cannot identify the game's serialized data version")
        // the game was updated in its folder to one made with another Unity
        if (RunnerMetadata.normal(g.unityVersion) != sourceUnity) { AppLog.i("Native", "${g.title}: made with Unity $sourceUnity now, it was ${g.unityVersion}"); g.unityVersion = sourceUnity; runCatching { dev.unidroid.library.GameLibrary.get(context).put(g) } }
        val fit = UniversalEngine.fit(sourceUnity, engine, runnerKind(apk).version, capabilities)
        require(fit != UniversalEngine.Fit.NONE) { "Game uses Unity $sourceUnity; the selected engine ($engine) can only run games of its own version. Choose the built-in engine." }
        UniversalEngine.removeBridge(patchesDir(context, g))
        var packs = CompatibilityManager.packs(context, g, engine, fingerprint, capabilities)
        val profile = dev.unidroid.patches.FoundationProfiles.find(packs, sourceUnity, engine)
        val bridged = profile == null && UniversalEngine.wantsBridge(fit, runnerKind(apk).version, capabilities, packs)
        if (fit == UniversalEngine.Fit.BRIDGED && profile != null) {
            dev.unidroid.patches.FoundationProfiles.verify(profile, apk, File(dataPath), sourceUnity, engine, Bin(header, 8, true).i32())
            note("Checked foundation profile: ${profile.pack.id} ${profile.pack.version}")
        }
        if (bridged) {
            installBridge(context, g, engine)
            packs = CompatibilityManager.packs(context, g, engine, fingerprint, capabilities)
            if (fit == UniversalEngine.Fit.EXACT) note("Made with the engine's own Unity version") else note("Made with Unity $sourceUnity, runs on Unity $engine through the engine bridge" +
                if (UniversalEngine.compare(sourceUnity, engine) > 0) " (the game is newer than the engine: features Unity added since are skipped)" else "")
        }
        val features = dev.unidroid.patches.CompatibilityPack.strings(capabilities.optJSONArray("features")).toSet()
        if (readiness.manifest.getJSONArray("encodingHints").length() > 0 && "encoding.cp932" !in features)
            error("This game's Shift-JIS reader needs CP932 support. Install a runner advertising encoding.cp932 before preparing.")
        val externalLayout = CompatibilityManager.layout(packs, engine)
        val holder = externalLayout?.let { parseSceneHolder(it.readBytes()) } ?: runnerSceneHolder(apk)
        note(if (externalLayout != null) "Using verified external layout: ${externalLayout.name}" else "Using embedded runner layout when required")
        note("Compatibility packs: " + packs.joinToString { "${it.id} ${it.version}" }.ifEmpty { "none" })
        val kind = apk?.let { runnerKind(it) } ?: RunnerKind(false, emptySet())
        note("Runner engine: Unity $engine" + if (kind.version) " (version runner: the game's code is loaded from its folder)" else "")
        // A bundle from the game itself gives the exact AssetBundle layout, type hash and archive format.
        // Most games have none: then the runner's own AssetBundle layout (recorded by its builder) is used.
        progress("Reading a bundle of the game as a template")
        val tpl = Template.from(data)
            ?: holder?.let { Template.fromRunner(it, engine) }
            ?: error("No bundle layout is available. Import and enable a layout pack for Unity $engine, then prepare again.")
        // the script id + type hash the runner expects for each game script, by "assembly class" (its builder records them)
        val runnerScripts = if (kind.version) emptyMap() else apk?.let { runnerScriptHashes(it) }.orEmpty()
        if (!kind.version) note(if (runnerScripts.isEmpty()) "Runner has no script hash list (older runner): bundles with scripts may be rejected"
             else "Runner script hashes: ${runnerScripts.size}")
        // The runner renames the game's Assembly-CSharp (Unity won't make script assets for a precompiled
        // assembly of that name), so the game's MonoScripts must name the renamed assembly too.
        val renameAssemblies = runnerScripts.keys.any { it.startsWith("Assembly-GameCS") }
        fun runnerAsm(a: String) = if (renameAssemblies) a.replace("Assembly-CSharp", "Assembly-GameCS") else a
        var hashesSwapped = 0
        // the runner's own scene-bundle layout (PreloadData + AssetBundle type entries), recorded by its builder
        val sceneHolder = holder
        note(if (sceneHolder == null) "Runner has no scene-bundle layout (older runner): scenes are cloned into a host scene"
             else "Scenes become real scene bundles (runner layout, format ${sceneHolder.format})")
        var streamPaths = 0
        note("Template: ${tpl.source} (UnityFS v${tpl.archiveFormat}, ${tpl.engine}, serialized v${tpl.format})")

        // Scene list and Resources paths (globalgamemanagers).
        val ggmNode = data.child("globalgamemanagers") ?: error("globalgamemanagers missing")
        val ggm = ggmNode.head(ggmNode.size.toInt()); val ggmSf = SerializedFile.parse(ggm)
        val scenes = ggmSf.objects.firstOrNull { it.classId == 141 }?.let { o ->
            val b = Bin(ggm, o.offset.toInt(), ggmSf.bigEndianData); List(b.i32().coerceIn(0, 1000)) { b.str() }
        }.orEmpty()
        val resources = ArrayList<Triple<String, String, Long>>()   // path, external file, pathId
        ggmSf.objects.firstOrNull { it.classId == 147 }?.let { o ->
            runCatching {
                val b = Bin(ggm, o.offset.toInt(), ggmSf.bigEndianData)
                repeat(b.i32()) {
                    val p = b.str(); val fid = b.i32(); val pid = b.i64()
                    val file = if (fid == 0) "globalgamemanagers" else ggmSf.externals.getOrNull(fid - 1)?.substringAfterLast('/') ?: ""
                    resources += Triple(p, file.lowercase(), pid)
                }
            }
        }
        note("${scenes.size} scenes, ${resources.size} Resources entries (" + resources.groupingBy { it.second }.eachCount().entries.joinToString { "${it.value} in ${it.key}" } + ")")

        // A version runner wasn't built with the game's scripts, so it reads the game's data only through
        // type trees: Unity's own classes from the layouts of the game's Unity version, the game's scripts
        // generated from its DLLs (the same trees Unity's editor writes).
        val gameVersion = runCatching { SerializedLayout.parse(ggm, ggm.size.toLong()).version }.getOrNull() ?: g.unityVersion ?: engine
        // the engine's own layouts: some classes' data has to be rewritten in them
        val ownTrees = if (kind.version) engineLayouts(context, engine, progress) else null
        val engineTrees = if (kind.version) EngineTrees.load(File(context.filesDir, "unity-layouts"), RunnerMetadata.normal(gameVersion) ?: gameVersion, progress).let { t -> ownTrees?.let(t::namedFor) ?: t } else null
        var styleProperties: () -> Map<Int, String> = { emptyMap() }
        val treeGen = if (kind.version) {
            progress("Reading the game's scripts")
            val metas = data.child("Managed")?.children().orEmpty().filter { it.name.endsWith(".dll", true) }
                .mapNotNull { n -> runCatching { DotNetMeta(n.head(n.size.toInt())) }.getOrNull() }
            val classes = AssemblySet(metas); styleProperties = { classes.find("UnityEngine.UIElements.StyleSheets.StylePropertyId")?.let { (m, t) -> m.enumValues(t) }.orEmpty() }
            TypeTreeGen(classes, gameVersion.substringBefore('.').toIntOrNull() ?: 2019) { type -> engineTrees?.part(type) }
        } else null
        if (engineTrees != null) note("Unity class layouts: ${engineTrees.version}" + if (engineTrees.version != gameVersion) " (nearest to $gameVersion)" else "")

        val shaders = if (engineTrees == null || ownTrees == null || !dev.unidroid.runtime.ShaderNative.available) null else
            engineTrees.forClass(48)?.let { theirs -> ownTrees.forClass(48)?.let { ShaderTranslator(engineTrees.version, theirs, it) } }
        // where the translated shaders are: the game may ask for one by name before anything it loaded uses it
        val shaderHomes = LinkedHashMap<String, Pair<String, Long>>(); var reading = ""
        val upgrades: Map<Int, (Long, ByteArray) -> ByteArray> = if (engineTrees == null || ownTrees == null) emptyMap() else
            (shaders?.let { t -> mapOf(48 to { id: Long, data: ByteArray -> t.apply(data, reading == BUILT_IN).also { t.last?.let { n -> shaderHomes.putIfAbsent(n, reading to id) } } }) }.orEmpty()) +
                (if (sourceUnity == engine) emptyList() else listOf(240, 241, DataUpgrade.ANIMATION, DataUpgrade.TEXTURE, DataUpgrade.SOUND, DataUpgrade.DIRECTOR)).filter { DataUpgrade.needed(it, engineTrees.forClass(it), ownTrees.forClass(it)) }
                .associateWith { cid -> { _: Long, data: ByteArray -> DataUpgrade.apply(cid, data, engineTrees.forClass(cid)!!, ownTrees.forClass(cid)!!) } }

        // One bundle per data file, laid out like Unity's own scene bundles (checked against bundles
        // Unity built on the build PC): first "X.sharedAssets" holding the AssetBundle object, then the
        // data file itself named X, so it is archive:/X/X. X = CAB-unidroid-<file> never matches a file
        // of the runner's own player data (level0, globalgamemanagers.assets, ...). The .resS/.resource
        // companions keep their names in the same folder, so the relative stream paths still work.
        val files = data.children().filter { !it.isDirectory }.associateBy { it.name.lowercase() }.toMutableMap().also { m -> if (shaders != null) dev.unidroid.io.PackedData.builtIn(data)?.let { m[BUILT_IN] = it } else m.remove(BUILT_IN) }
        val levelNames = scenes.indices.map { "level$it" }.filter { it in files }
        fun cab(file: String) = "CAB-unidroid-" + file.substringBefore('.').lowercase()
        fun isData(file: String) = file == BUILT_IN && file in files || file == "globalgamemanagers.assets" || file == "resources.assets" ||
            Regex("level(\\d+)").matches(file) || Regex("sharedassets(\\d+)\\.assets").matches(file)
        fun mapped(path: String): String {
            val name = path.substringAfterLast('/')
            if (!isData(name.lowercase())) return path
            val real = files[name.lowercase()]?.name ?: name
            return "archive:/${cab(real)}/${cab(real)}"
        }

        fun layoutOf(n: GameNode): SerializedLayout {
            val head = n.head(64 shl 10)
            val metaLen = SerializedFile.metadataLength(head) ?: error("${n.name}: not a serialized file")
            return SerializedLayout.parse(if (metaLen <= head.size) head else n.head(metaLen), n.size)
        }

        // The game's MonoScripts: "file:path id" -> "assembly namespace.class". Most are in globalgamemanagers.assets,
        // but Unity also puts them beside the first asset that uses them (resources.assets, sharedassets).
        val gameScripts = LinkedHashMap<String, String>()
        fun scriptKey(file: String, pathId: Long) = file.substringAfterLast('/').lowercase() + ":" + pathId
        val scriptFiles = HashSet<String>()
        fun readScripts(name: String, n: GameNode): Boolean {
            val l = runCatching { layoutOf(n) }.getOrNull() ?: return false
            val scripts = l.objects.filter { l.classOf(it) == 115 }.sortedBy { it.start }
            if (scripts.isEmpty()) return false
            n.open().buffered(1 shl 16).use { input ->
                var at = 0L
                for (o in scripts) {
                    val begin = l.dataOffset + o.start
                    if (begin < at) continue
                    UnityBundle.skipFully(input, begin - at)
                    val d = UnityBundle.readFully(input, o.size.toInt()); at = begin + o.size
                    runCatching {
                        val b = Bin(d, 0, false)
                        b.str(); b.i32(); b.skip(16)
                        val cls = b.str(); val ns = b.str(); val asm = b.str()
                        gameScripts[scriptKey(name, o.pathId)] = runnerAsm(asm) + " " + (if (ns.isEmpty()) cls else "$ns.$cls")
                    }
                }
            }
            return true
        }
        for ((name, n) in files) if (isData(name) && readScripts(name, n)) scriptFiles += name
        // Games with their own bundles (Addressables) keep scripts in those; the DLLs they name need a place in the engine too.
        val ownBundles = gameBundles(File(dataPath)); if (ownBundles.isNotEmpty()) progress("Reading the game's own bundles")
        for (f in ownBundles) runCatching {
            val ub = UnityBundle.open({ f.inputStream() }, f.length())
            for (nd in ub.nodes) if (nd.flags and 4 != 0) readScripts(nd.path, dev.unidroid.io.PackedData.node(ub, nd))
        }
        // The engine's own scripts (tilemap Tile, GUISkin, UI Toolkit's UIDocument and style sheets) are listed in
        // Unity's built-in file. Only their names are needed, to lay out the game's data: the engine has the same
        // scripts under the same ids, so they are neither renamed nor put in a bundle.
        val builtIn = "unity default resources"
        (data.child("Resources")?.child(builtIn) ?: data.child(builtIn))?.let { readScripts(builtIn, it) }
        note("Game scripts: ${gameScripts.size}")

        // Version runner: Unity binds a script only to an assembly name the runner was built with. Names it
        // reserved are kept; any other assembly with scripts goes onto a spare name (the runner renames the DLL to
        // match, runner.json), one of the same length while there are any: those names can be swapped in place.
        val renames = LinkedHashMap<String, String>(); val nowCalled = LinkedHashMap<String, String>()
        // Before Alpha 28 Unidroid wrote the bundles in the game's folder anew, for an engine that called the game's own code differently.
        val dlls = data.child("Managed")?.children().orEmpty().map { it.name.lowercase() }.toSet()
        val olden = listOf("Assembly-GameCS" to "Assembly-CSharp", "Assembly-GameCS-firstpass" to "Assembly-CSharp-firstpass").filter { (old, now) -> "${old.lowercase()}.dll" !in dlls && "${now.lowercase()}.dll" in dlls }.toMap()
        if (kind.version) {
            val spares = kind.assemblies.filter { Regex("U\\d_+").matches(it) && it != "U1__" }.toMutableList()   // U1__ is the engine bridge's (Bridge.GeneratedName)
            val moving = gameScripts.values.map { it.substringBefore(' ').removeSuffix(".dll").let { a -> olden[a] ?: a } }.toSortedSet()
                .filter { it !in kind.assemblies && !it.startsWith("UnityEngine") && it != "mscorlib" }
            for (a in moving) spares.firstOrNull { it.length == a.length }?.let { spares -= it; renames[a] = it }
            for (a in moving) if (a !in renames) {
                val spare = spares.maxByOrNull { it.length }
                if (spare == null) { note("No spare assembly name left for $a: its scripts won't load"); continue }
                spares -= spare; renames[a] = spare
            }
            for ((old, now) in olden) renames[now].let { nowCalled[old] = it ?: now }
            if (renames.isNotEmpty()) note("Assemblies renamed for the runner: " + renames.entries.joinToString { "${it.key} -> ${it.value}" })
        }

        /** MonoScript.m_AssemblyName swaps ("X" -> "Y"): Assembly-GameCS for a per-game runner, spares for a version runner. */
        val nameMap: Map<String, String> =
            if (renameAssemblies) listOf("Assembly-CSharp", "Assembly-CSharp-firstpass").associateWith { it.replace("Assembly-CSharp", "Assembly-GameCS") }
            else renames + nowCalled

        // type tree of each type entry (version runner), per file; scripts that fail the check below get the
        // MonoBehaviour fields only (Unity then skips the rest instead of misreading it)
        val scriptTrees = HashMap<String, List<TreeNode>>()
        val missingScripts = LinkedHashSet<String>(); val unsupportedScripts = LinkedHashSet<String>()
        val badScripts = HashSet<String>()
        fun scriptOf(layout: SerializedLayout, self: String, i: Int): String? {
            val si = layout.typeScriptIndex.getOrElse(i) { -1 }
            val (fi, pid) = layout.scriptTypes.getOrNull(si) ?: return null
            val src = if (fi == 0) self else layout.externals.getOrNull(fi - 1)?.path ?: return null
            return gameScripts[scriptKey(src, pid)]?.substringAfter(' ')
        }
        var chinaPictures = false
        fun treeFor(layout: SerializedLayout, self: String, i: Int): List<TreeNode> {
            val gen = treeGen!!
            val cid = layout.classIds[i]
            if (cid in upgrades && !DataUpgrade.inPlace(cid)) return ownTrees!!.forClass(cid)!!
            if (cid == DataUpgrade.TEXTURE && chinaPictures) return engineTrees!!.forClass(cid)!! + CHINA_PICTURE
            // a sky is six pictures, with the same addition in the middle: the pictures it was made of stand behind it
            if (cid == CUBEMAP && chinaPictures) return engineTrees!!.forClass(cid)!!.let { t -> t.indexOfFirst { it.level == 1 && it.name == "m_SourceTextures" }.let { k -> if (k < 0) t + CHINA_PICTURE else t.take(k) + CHINA_PICTURE + t.drop(k) } }
            if (cid != 114) return engineTrees!!.forClass(cid) ?: error("No Unity ${engineTrees.version} layout for class $cid (in $self)")
            val cls = scriptOf(layout, self, i) ?: return gen.baseOnly()
            if (cls in badScripts) return gen.baseOnly()
            return scriptTrees.getOrPut(cls) {
                try { gen.forScript(cls) ?: gen.baseOnly().also { missingScripts += cls } }
                catch (e: TypeTreeGen.Unsupported) { unsupportedScripts += "$cls (${e.message})"; gen.baseOnly() }
            }
        }
        fun nodesOf(t: List<TreeNode>) = t.map { TypeTree.Node(it.type, it.name, it.byteSize, it.level, it.meta) }
        fun hasReferences(t: List<TreeNode>) = t.any { it.type == "ManagedReferencesRegistry" }

        /** The classes behind [SerializeReference] fields, by name ("assembly namespace class"). */
        val referenced = HashMap<String, List<TreeNode>?>()
        val oldReferences = UnityVersion.parse(sourceUnity)?.let { it.major < 2021 || it.major == 2021 && it.minor < 2 } ?: false
        val leadingReferences = UnityVersion.parse(sourceUnity)?.let { it.major > 6000 || it.major == 6000 && it.minor >= 6 } ?: false
        fun referencedFields(cls: String, ns: String): List<TreeNode>? = referenced.getOrPut("$ns $cls") { runCatching { treeGen!!.forReference(cls, ns) }.getOrNull() }
        open class Known : TypeTree.References {
            override val old = oldReferences
            override val leads = leadingReferences
            override fun fields(cls: String, namespace: String, assembly: String) = referencedFields(cls, namespace)?.let { TypeTree(nodesOf(it), this) }
        }

        /** Unity's edition for China (2020.3.48f1c1) notes a picture's original size and number behind everything else; its earlier versions don't. */
        fun checkPictures(n: GameNode, layout: SerializedLayout) {
            if (chinaPictures || engineTrees == null || !Regex("[abfp]\\d+c\\d+").containsMatchIn(gameVersion)) return
            val o = layout.objects.firstOrNull { layout.classOf(it) == DataUpgrade.TEXTURE && it.size < 1 shl 20 } ?: return
            val bytes = ByteArray(o.size.toInt())
            n.open().buffered(1 shl 16).use { input -> UnityBundle.skipFully(input, layout.dataOffset + o.start); var r = 0; while (r < bytes.size) { val k = input.read(bytes, r, bytes.size - r); if (k < 0) break; r += k } }
            val b = Bin(bytes, 0, false)
            chinaPictures = runCatching { TypeTree(nodesOf(engineTrees.forClass(DataUpgrade.TEXTURE)!!)).read(b); bytes.size - b.pos == 24 }.getOrDefault(false)
        }
        /** Reads a few objects of each script type back through its tree: it must use exactly the object's bytes. Those with [SerializeReference] fields are all different. */
        fun checkScripts(n: GameNode, layout: SerializedLayout, self: String) {
            val sample = layout.objects.filter { layout.classOf(it) == 114 }.groupBy { it.typeIndex }
                .flatMap { (i, objs) -> if (hasReferences(treeFor(layout, self, i))) objs else objs.take(3) }.sortedBy { it.start }
            if (sample.isEmpty()) return
            n.open().buffered(1 shl 16).use { input ->
                var at = 0L
                for (o in sample) {
                    val cls = scriptOf(layout, self, o.typeIndex) ?: continue
                    if (cls in badScripts) continue
                    val begin = layout.dataOffset + o.start
                    if (begin < at) continue
                    UnityBundle.skipFully(input, begin - at)
                    val bytes = ByteArray(o.size.toInt()); var r = 0
                    while (r < bytes.size) { val k = input.read(bytes, r, bytes.size - r); if (k < 0) break; r += k }
                    at = begin + r
                    val tree = TypeTree(nodesOf(treeFor(layout, self, o.typeIndex)), Known())
                    val b = Bin(bytes, 0, false)
                    val ok = runCatching { tree.read(b); b.pos == bytes.size }.getOrDefault(false)
                    if (!ok) { badScripts += cls; scriptTrees.remove(cls) }
                }
            }
        }
        /** Rewrites objects with [SerializeReference] fields: the table in them names the game's DLLs, which have other names here. [used] collects what the table of the file needs. */
        fun rewriteReferences(typeIndex: Int, tree: List<TreeNode>, bytes: ByteArray, used: MutableMap<String, SerializedLayout.Referenced>): ByteArray {
            val names = ArrayList<Pair<Int, String>>()
            val known = object : Known() {
                override fun met(cls: String, namespace: String, assembly: String, at: Int) {
                    val name = nameMap[assembly] ?: assembly
                    used.getOrPut("$name $namespace $cls") { SerializedLayout.Referenced(cls, namespace, name, referencedFields(cls, namespace)!!) }.users += typeIndex
                    if (name != assembly) names += at to name
                }
            }
            val t = TypeTree(nodesOf(tree), known); val b = Bin(bytes, 0, false); val read = t.read(b)
            if (known.old || known.leads) return BinOut().also { t.write(read, it) }.toByteArray().let { d -> replaceStrings(d, nameMap.filterKeys { k -> names.any { nameMap[k] == it.second } }) ?: d }
            for ((at, name) in names) name.toByteArray().copyInto(bytes.also { check(Bin(it, at).i32() == name.length) { "[SerializeReference]: name of another length" } }, at + 4)
            return bytes
        }

        /** For a MonoBehaviour type entry: the runner's (script id, hash) for the same class. */
        fun identity(layout: SerializedLayout, self: String, i: Int): Pair<ByteArray, ByteArray>? {
            val si = layout.typeScriptIndex.getOrElse(i) { -1 }
            val (fi, pid) = layout.scriptTypes.getOrNull(si) ?: return null
            val src = if (fi == 0) self else layout.externals.getOrNull(fi - 1)?.path ?: return null
            return runnerScripts[gameScripts[scriptKey(src, pid)] ?: return null]
        }

        class Member(val name: String, val node: GameNode)
        fun companions(base: String) = files.keys.filter {
            (it.startsWith("$base.") || it.startsWith(base.removeSuffix(".assets") + ".")) && (it.endsWith(".ress") || it.endsWith(".resource"))
        }.map { Member(files[it]!!.name, files[it]!!) }

        // Every MonoScript the game's data uses, by file. Unity reads a
        // MonoBehaviour only once its script is loaded, and loads what an asset needs from its bundle's
        // preload table first ("script unknown or not yet loaded" otherwise), so each bundle that is loaded
        // from lists these, as Unity's own bundles do.
        val usedScripts = LinkedHashSet<Pair<String, Long>>()
        for ((name, n) in files) {
            if (!isData(name)) continue
            val l = try { layoutOf(n) } catch (e: Exception) { continue }
            for ((fi, pid) in l.scriptTypes) {
                val src = if (fi == 0) name else l.externals.getOrNull(fi - 1)?.path ?: continue
                val home = src.substringAfterLast('/').lowercase()
                if (home in scriptFiles && !home.startsWith("level")) usedScripts += home to pid
            }
        }
        note("Scripts used by the game's data: ${usedScripts.size}")

        // Games on Unity's newer renderers (URP) name the asset that switches them on in their settings: the engine
        // bridge loads it by these names ("unidroid/pipeline", per quality level "unidroid/pipeline/2") and sets it.
        val named = if (engineTrees == null) emptyList() else GameSettings.named(ggm, engineTrees)
        named.partition { it.name.startsWith(GameSettings.PRELOAD) }.let { (first, pipelines) ->
            if (pipelines.isNotEmpty()) note("Render pipeline: " + pipelines.joinToString { "${it.name} in ${it.file}" })
            if (first.isNotEmpty()) note("Loaded before the game starts: ${first.size} objects")
        }
        val bundleShaders = LinkedHashMap<String, ShaderTranslator>()
        /** What has to happen to a script's objects before their numbers are looked at: [references], then the DLL names in what buttons call. */
        fun renamed(t: List<TreeNode>, references: ((ByteArray) -> ByteArray)?): ((ByteArray) -> ByteArray)? =
            if (nameMap.isEmpty() || !DataUpgrade.namesTypes(t)) references else { b -> DataUpgrade.typeNames(references?.invoke(b) ?: b, nameMap, t) }

        val menus = MenuUpgrade({ Known() }) { styleProperties() }
        /** A script's layout as the engine reads it, and what turns its objects into that; null if they're right already. */
        fun engineScript(t: List<TreeNode>) = menus.layout(t) ?: DataUpgrade.script(t)
        fun scriptWork(t: List<TreeNode>, references: ((ByteArray) -> ByteArray)?): ((Long, ByteArray) -> ByteArray)? {
            menus.rewrite(t)?.let { return it }
            val work = DataUpgrade.script(t, renamed(t, references)); if (!menus.isOldMenu(t)) return work
            return { id, b -> menus.look(t, b); work?.invoke(id, b) ?: b }
        }

        /** One data file inside a bundle of the game's own, for the engine: phone shaders, the engine's names and layouts like the game's other data. */
        fun converted(node: GameNode, inPlace: InPlace? = null): BundleWriter.Node {
            val layout = layoutOf(node); val names = if (layout.classIds.contains(115)) nameMap else emptyMap()
            val externals = layout.externals.map { if (it.path.substringAfterLast('/') == BUILT_IN) SerializedLayout.External(it.tempEmpty, it.guid, it.type, mapped(it.path)) else it }
            fun made(head: ByteArray, stream: Restream?): BundleWriter.Node {
                val dataLen = stream?.dataLen ?: (node.size - layout.dataOffset)
                return BundleWriter.Node(node.name, head.size + dataLen, true) { os -> os.write(head); if (stream != null) stream.write(os) else node.open().use { BundleWriter.copy(it, layout.dataOffset, dataLen, os) } }
            }
            if (!kind.version || !layout.enableTypeTree) inPlace?.all = true
            if (!kind.version) {
                val stream = restreamObjects(node, layout, emptyMap(), names)
                return made(layout.rewrite(externals, ANDROID, layout.version, newObjects = stream?.objects, newDataLen = stream?.dataLen ?: (node.size - layout.dataOffset)).first, stream)
            }
            val changes = HashMap<Int, (Long, ByteArray) -> ByteArray>()
            if (!layout.enableTypeTree) {
                val references = LinkedHashMap<String, SerializedLayout.Referenced>()
                checkPictures(node, layout); checkScripts(node, layout, node.name)
                for (i in layout.classIds.indices) if (layout.classIds[i] == 114) treeFor(layout, node.name, i).let { t -> scriptWork(t, if (hasReferences(t)) { b -> rewriteReferences(i, t, b, references) } else null)?.let { changes[i] = it } }
                val stream = restreamObjects(node, layout, emptyMap(), names, upgrades, changes)
                return made(layout.rewriteWithTrees({ i -> engineScript(treeFor(layout, node.name, i)) }, externals, ANDROID, stream?.objects, stream?.dataLen ?: (node.size - layout.dataOffset), references.values.toList()).first, stream)
            }
            val entries = layout.classIds.mapIndexed { i, cid ->
                val e = layout.entry(i); val mine = ownTrees!!.forClass(cid)
                val nodes = when {
                    mine == null -> e.nodes
                    cid == 48 && shaders != null -> {
                        val version = layout.version.takeIf { UnityVersion.parse(it)?.let { v -> v.major > 0 } == true } ?: gameVersion
                        val t = bundleShaders.getOrPut(version + e.nodes.joinToString { it.type + it.name + it.level }.hashCode()) { ShaderTranslator(version, e.nodes, mine) }
                        changes[i] = { _, b -> t.apply(b) }; mine
                    }
                    DataUpgrade.needed(cid, e.nodes, mine) -> { changes[i] = { _, b -> DataUpgrade.apply(cid, b, e.nodes, mine) }; if (DataUpgrade.inPlace(cid)) e.nodes else mine }
                    else -> e.nodes
                }
                if (inPlace != null && !inPlace.all && InPlace.concerns(nodes)) changes[i].let { before ->
                    changes[i] = { id, b -> val c = before?.invoke(id, b) ?: b; inPlace.rewrite(nodes, c) ?: if (c === b) UNCHANGED else c }
                }
                if (cid == 114) scriptWork(nodes, if (nameMap.isNotEmpty() && hasReferences(nodes)) { b -> replaceStrings(b, nameMap) ?: b } else null)?.let { changes[i] = it }
                val named = ownTrees.named(cid, if (cid == 114) engineScript(nodes) else nodes)
                if (named === e.nodes) layout.typeEntries[i] else e.head + dev.unidroid.assets.TreeBlob.encode(named, layout.format, e.uses)
            }
            val stream = restreamObjects(node, layout, emptyMap(), names, emptyMap(), changes, inPlace != null)
            return made(layout.rebuilt(entries, layout.tail(nameMap), ANDROID, stream?.objects, stream?.dataLen ?: (node.size - layout.dataOffset), externals), stream)
        }
        var stayed = 0L
        /** A whole bundle of the game's own, which is [file] if that can be read as it is; false if it was made for Android already. */
        fun convertBundle(open: () -> java.io.InputStream, size: Long, out: File, key: Int, file: File?): Boolean {
            val format = Bin(open().use { UnityBundle.readUpTo(it, 512) }, 0, true).let { it.cstr(); it.i32() }
            val ub = UnityBundle.open(open, size)
            fun inner(nd: UnityBundle.Node) = dev.unidroid.io.PackedData.node(ub, nd)
            if (!ub.ours && ub.nodes.none { it.flags and 4 != 0 && layoutOf(inner(it)).platform != ANDROID }) return false
            // what lies unpacked in the game's file is used from there
            val places = if (file == null) emptyMap() else ub.nodes.filter { it.flags and 4 == 0 }.mapNotNull { nd -> ub.place(nd)?.let { nd.path to it } }.toMap()
            val inPlace = if (places.isEmpty()) null else InPlace(file!!.canonicalPath, places)
            val data = ub.nodes.filter { it.flags and 4 != 0 }.associateWith { converted(inner(it), inPlace) }
            val nodes = ub.nodes.filter { it in data || inPlace?.leavesOut(it.path) != true }.map { nd -> data[nd] ?: BundleWriter.Node(nd.path, nd.size, false) { os -> ub.copy(nd, 0, nd.size, os) } }
            stayed += ub.nodes.sumOf { it.size } - nodes.sumOf { it.size }.coerceAtMost(ub.nodes.sumOf { it.size })
            out.parentFile?.mkdirs(); val tmp = File(out.path + ".part")
            BundleWriter.write(tmp, minOf(format, tpl.archiveFormat), engine, nodes, key)
            check(tmp.renameTo(out)) { "Could not finish converted bundle" }
            return true
        }
        val preload = ArrayList<String>()   // bundles the runner loads up front (everything but scenes)
        /** [scene]: (scene name, scene path) to write a real scene bundle: BuildPlayer-X.sharedAssets + BuildPlayer-X. */
        fun writeBundle(bundleName: String, members: List<Member>, entries: List<Pair<String, Pair<Int, Long>>>, scene: Pair<String, String>? = null) {
            val serialized = members.filter { isData(it.name.lowercase()) }
            fun dataName(file: String) = if (scene != null) "BuildPlayer-${scene.first}" else cab(file)
            // Texture/audio/video/mesh data lives in the .resS/.resource companions, named relative to the file
            // ("sharedassets1.assets.resS"). Unity resolves such names inside the player's own Data folder, so
            // point them into this bundle instead, as Unity's own bundles do (archive:/folder/name).
            val companionsHere = (members - serialized.toSet()).map { it.name }
            val references = HashMap<String, MutableMap<String, SerializedLayout.Referenced>>()   // file -> classes behind its [SerializeReference] fields
            val streams = serialized.map { m ->
                val patchNames = nameMap.isNotEmpty() && m.name.lowercase() in scriptFiles
                reading = m.name
                val layout = layoutOf(m.node); val scripts = HashMap<Int, (Long, ByteArray) -> ByteArray>()
                if (kind.version && !layout.enableTypeTree) {
                    checkPictures(m.node, layout); checkScripts(m.node, layout, m.name)
                    for (i in layout.classIds.indices) if (layout.classIds[i] == 114) {
                        val tree = treeFor(layout, m.name, i)
                        scriptWork(tree, if (hasReferences(tree)) { b -> rewriteReferences(i, tree, b, references.getOrPut(m.name) { LinkedHashMap() }) } else null)?.let { scripts[i] = it }
                    }
                }
                restreamObjects(m.node, layout, companionsHere.associateWith { "archive:/${dataName(m.name)}/$it" }, if (patchNames) nameMap else emptyMap(), upgrades, scripts)
            }
            val container = entries + named.filter { it.file == members.first().name.lowercase() }.map { it.name to (1 to it.pathId) } +
                shaderHomes.mapNotNull { (n, at) -> serialized.indexOfFirst { it.name == at.first }.takeIf { it >= 0 }?.let { ShaderTranslator.ENTRY + n.lowercase() to (it + 1 to at.second) } }
            val holderExternals = serialized.map { SerializedLayout.external(mapped(it.name)) }.toMutableList()
            val preloadTable = ArrayList<Pair<Int, Long>>()
            if (container.isNotEmpty() && usedScripts.isNotEmpty()) {
                for ((file, pids) in usedScripts.groupBy({ it.first }, { it.second })) {
                    val home = mapped(file)
                    var fid = holderExternals.indexOfFirst { it.path == home } + 1
                    if (fid == 0) { holderExternals += SerializedLayout.external(home); fid = holderExternals.size }
                    for (pid in pids) preloadTable += fid to pid
                }
            }
            // the AssetBundle object's file goes first (as in Unity's bundles); the folder is its name minus ".sharedAssets"
            val mount = cab(members.first().name) + ".sharedAssets"
            val holder: ByteArray
            val holderName: String
            if (scene != null && sceneHolder != null) {
                // as Unity writes a scene bundle: PreloadData (path id 1) and AssetBundle (2) in "BuildPlayer-X.sharedAssets"
                val homes = (listOf("globalgamemanagers.assets") + usedScripts.map { it.first }).distinct()
                val ext = homes.map { SerializedLayout.external(mapped(it)) }
                fun ptr(fid: Int, pid: Long) = mapOf("m_FileID" to fid, "m_PathID" to pid)
                val info0 = mapOf("preloadIndex" to 0, "preloadSize" to 0, "asset" to ptr(0, 0L))
                val pre = BinOut(); sceneHolder.preloadData.write(mapOf(
                    "m_Name" to "", "m_Assets" to usedScripts.map { (file, pid) -> ptr(homes.indexOf(file) + 1, pid) }, "m_Dependencies" to emptyList<Any?>(),
                    "m_ExplicitDataLayout" to false), pre)
                val abo = BinOut(); sceneHolder.assetBundle.write(mapOf(
                    "m_Name" to bundleName, "m_PreloadTable" to emptyList<Any?>(), "m_Container" to listOf(scene.second to info0),
                    "m_MainAsset" to info0, "m_RuntimeCompatibility" to 1, "m_AssetBundleName" to "", "m_Dependencies" to emptyList<Any?>(),
                    "m_IsStreamedSceneAssetBundle" to true, "m_ExplicitDataLayout" to 0, "m_PathFlags" to 7, "m_SceneHashes" to emptyList<Any?>()), abo)
                holder = SerializedLayout.buildMulti(sceneHolder.format, engine, ANDROID, listOf(sceneHolder.preloadEntry, sceneHolder.bundleEntry), true,
                    listOf(Triple(1L, 0, pre.toByteArray()), Triple(2L, 1, abo.toByteArray())), ext)
                holderName = "BuildPlayer-${scene.first}.sharedAssets"
            } else {
                val ab = tpl.assetBundle(bundleName, container, preloadTable)
                holder = SerializedLayout.build(tpl.format, engine, ANDROID, tpl.typeEntry, true, ab, holderExternals)
                holderName = mount
            }
            val nodes = ArrayList<BundleWriter.Node>()
            nodes += BundleWriter.Node(holderName, holder.size.toLong(), true) { it.write(holder) }
            for ((m, stream) in serialized.zip(streams)) {
                val layout = layoutOf(m.node)
                val newExternals = layout.externals.map { SerializedLayout.External(it.tempEmpty, it.guid, it.type, mapped(it.path)) }
                val (newHead, _) = if (kind.version && !layout.enableTypeTree) {
                    // with type trees the file keeps its own Unity version: the runner converts older data itself
                    layout.rewriteWithTrees({ i -> engineScript(treeFor(layout, m.name, i)) }, newExternals, ANDROID,
                        stream?.objects, stream?.dataLen ?: (m.node.size - layout.dataOffset), references[m.name]?.values?.toList().orEmpty())
                } else layout.rewrite(newExternals, ANDROID,
                    if (engine.length == layout.version.length) engine else layout.version, { i -> identity(layout, m.name, i) },
                    stream?.objects, stream?.dataLen ?: (m.node.size - layout.dataOffset))
                hashesSwapped += layout.classIds.indices.count { identity(layout, m.name, it) != null }
                val dataLen = stream?.dataLen ?: (m.node.size - layout.dataOffset)
                if (stream != null) streamPaths += stream.patched
                nodes += BundleWriter.Node(dataName(m.name), newHead.size + dataLen, true) { os ->
                    os.write(newHead)
                    if (stream != null) stream.write(os)
                    else m.node.open().use { BundleWriter.copy(it, layout.dataOffset, dataLen, os) }
                }
            }
            for (m in members - serialized.toSet()) nodes += BundleWriter.Node(m.name, m.node.size, false) { os -> m.node.open().use { it.copyTo(os, 1 shl 16) } }
            val f = File(bundles, "$bundleName.bundle")
            BundleWriter.write(f, tpl.archiveFormat, engine, nodes)
            note("$bundleName.bundle: ${members.size} files, ${container.size} entries, ${f.length() / 1024} KB")
        }

        // Resources.Load(...) paths: most objects are in resources.assets, those a scene uses too are beside that scene
        fun loadable(file: String) = resources.filter { it.second == file }.map { it.first.lowercase() to (1 to it.third) }
        // Shared: MonoScripts and anything every scene uses.
        progress("Converting shared data")
        files["globalgamemanagers.assets"]?.let { n ->
            writeBundle("shared", listOf(Member(n.name, n)) + companions("globalgamemanagers.assets"), loadable("globalgamemanagers.assets")); preload += "shared"
        }
        // Unity's own shaders the game uses: translated from its copies, they are made for its colours and features
        files[BUILT_IN]?.let { n -> writeBundle("builtin", listOf(Member(n.name, n)), emptyList()); preload += "builtin" }
        files["resources.assets"]?.let { n ->
            writeBundle("resources", listOf(Member(n.name, n)) + companions("resources.assets"), loadable("resources.assets")); preload += "resources"
        }
        // Each scene's shared assets: own bundle, loaded up front (later scenes reference earlier ones).
        for ((i, lv) in levelNames.withIndex()) {
            val idx = lv.removePrefix("level")
            files["sharedassets$idx.assets"]?.let { n ->
                progress("Converting pictures and sounds, part ${i + 1} of ${levelNames.size}")
                writeBundle("sharedassets$idx", listOf(Member(n.name, n)) + companions("sharedassets$idx.assets"), loadable("sharedassets$idx.assets"))
                preload += "sharedassets$idx"
            }
        }
        // One bundle per scene file; container = the scene's root objects.
        for ((i, lv) in levelNames.withIndex()) {
            progress("Converting scene ${i + 1} of ${levelNames.size}")
            val roots = rootObjects(files[lv]!!)
            val path = scenes.getOrNull(lv.removePrefix("level").toInt())
            val scene = if (sceneHolder != null && path != null) path.substringAfterLast('/').removeSuffix(".unity") to path else null
            writeBundle(lv, listOf(Member(files[lv]!!.name, files[lv]!!)) + companions(lv), roots.mapIndexed { i, pid -> "r$i" to (1 to pid) }, scene)
        }

        convertStreamingBundles(data, dataPath, File(out, "streaming"), pathOverrides, ::convertBundle, progress, ::note)
        convertGameBundles(ownBundles, File(dataPath).parentFile, File(out, "pc-bundles"), File(dir(context, g), "pc-bundles"), pathOverrides, ::convertBundle, progress, ::note)
        if (kind.version) {
            note("Type trees: ${scriptTrees.size} game scripts" +
                (if (badScripts.isNotEmpty()) "; ${badScripts.size} didn't match their data and load without their fields: ${badScripts.take(8).joinToString()}" else "") +
                (if (missingScripts.isNotEmpty()) "; not in the DLLs: ${missingScripts.take(8).joinToString()}" else "") +
                (if (unsupportedScripts.isNotEmpty()) "; unsupported: ${unsupportedScripts.take(8).joinToString()}" else ""))
        } else note("Script hashes matched to the runner: $hashesSwapped")
        if (stayed > 0) note("Pictures, sounds and films used from the game's own files: ${stayed shr 20} MB not copied")
        note("Texture/audio data paths pointed into the bundles: $streamPaths")
        val makers = listOfNotNull(shaders) + bundleShaders.values
        val translated = makers.flatMap { t -> t.translated.map { it to t.pipelines[it] } }.distinctBy { it.first }
        File(bundles, ShaderTranslator.LIST).let { f -> if (translated.isEmpty()) f.delete() else f.writeText((translated.map { (n, p) -> n + (p?.let { "\t" + it } ?: "") } + makers.flatMap { it.hiddenOnes }.distinct().map { "Unidroid/$it\t=" }).joinToString("\n")) }
        if (makers.isNotEmpty()) note("Shaders translated for the phone: ${translated.size} (${makers.sumOf { it.programs }} programs)")
        for (t in makers) for ((name, why) in t.problems) note("Shader '$name': " + why.entries.joinToString { it.key + if (it.value > 1) " (${it.value}x)" else "" })
        File(bundles, "elements.txt").let { f -> if (menus.elements.isEmpty()) f.delete() else { f.writeText(menus.elements.joinToString("\n")); note("Kinds of menu element: ${menus.elements.size}") } }
        // the engine starts with the game's own project settings (tags, layers, input axes, physics, ...)
        val player = File(out, "player.apk"); var screen = GameSettings.MONITOR
        File(dir(context, g), "buttons.txt").delete()   // written anew at the next start
        if (kind.version) try {
            progress("Setting up the engine for this game")
            fun engine(name: String) = ZipFile(apk).use { z -> z.getInputStream(z.getEntry(name) ?: error("engine has no ${name.substringAfterLast('/')}")).use { it.readBytes() } }
            val own = engine(GameSettings.MANAGERS)
            val merged = GameSettings.merge(own, ggm, ownTrees!!, engineTrees!!)
            val contents = linkedMapOf(GameSettings.MANAGERS to merged.data)
            if (merged.linear) try { GameSettings.linearFilms(engine(GameSettings.SHADERS), ownTrees!!.forClass(48)!!)?.let { contents[GameSettings.SHADERS] = it } }
                catch (e: Exception) { note("Films will look pale (${e.message})") }
            GameSettings.writePackage(apk, player, contents)
            merged.version?.let { File(bundles, "game.txt").writeText(it) }
            screen = merged.screen
            note("Project settings taken from the game: ${merged.taken.joinToString()}" + if (merged.failed.isEmpty()) "" else "; kept the engine's: ${merged.failed.joinToString()}")
        } catch (e: Exception) { player.delete(); note("The game's project settings could not be used (${e.message}); it starts with the engine's") }
        val json = JSONObject()
            .put("format", 1)
            .put("conversion", CONVERSION)
            .put("gameData", dataPath)
            .put("bundles", bundles.path)
            .put("loadOrder", readiness.manifest.optJSONArray("loadOrder") ?: JSONArray())
            .put("stubNative", readiness.manifest.optJSONArray("stubNative") ?: JSONArray())
            .put("scenes", JSONArray(scenes))
            .put("levels", JSONArray(levelNames))
            .put("preload", JSONArray(preload))
            .put("sceneBundles", sceneHolder != null)
            .put("assemblyRenames", JSONArray(renames.map { "${it.key}=${it.value}" }))
            .put("runnerPackage", runner)
            .put("runnerEngine", engine)
            .put("runnerSha256", dev.unidroid.patches.CompatibilityPack.hash(apk))
            .put("sourceUnity", sourceUnity)
            .put("foundationProfile", if (sourceUnity != engine) profile?.pack?.id ?: "" else "")
            .put("engineBridge", bridged)
            .put("playerPackage", if (player.isFile) player.path else "")
            .put("gameSha256", fingerprint)
            .put("screen", "${screen.first}x${screen.second}")
            .put("pathOverrides", JSONArray(pathOverrides))
            .put("sources", GameFiles.of(File(dataPath), pathOverrides.map { File(it.getString("source")) }))
            .put("compatibilityPacks", JSONArray(packs.map { JSONObject().put("id", it.id).put("version", it.version).put("sha256", it.digest) }))
            .put("layoutSha256", externalLayout?.let { dev.unidroid.patches.CompatibilityPack.hash(it) } ?: "embedded")
        File(out, "preflight.json").writeText(JSONObject().put("runner", capabilities).put("packs", json.getJSONArray("compatibilityPacks")).put("scan", readiness.manifest).toString(2))
        val jf = File(out, "runner.json"); jf.parentFile?.mkdirs(); jf.writeText(json.toString(2))
        return Result(jf, notes.joinToString("\n"))
    }

    /** The engine's own class layouts; those of the built-in engine come with the app. */
    private fun engineLayouts(context: Context, engine: String, progress: (String) -> Unit): EngineTrees {
        val dir = File(context.filesDir, "unity-layouts"); val f = File(dir, "$engine.utt")
        if (!f.isFile) runCatching {
            val b = context.assets.open("layouts/$engine.utt").use { it.readBytes() }
            dir.mkdirs(); File(dir, "$engine.new").let { it.writeBytes(b); it.renameTo(f) }
        }
        return EngineTrees.load(dir, engine, progress)
    }

    /**
     * The runner's script table (assets/unidroid/script-hashes.txt, written by its builder):
     * "scriptId typeHash assembly class" per line -> "assembly class" to (script id, type hash).
     */
    private fun runnerScriptHashes(apk: File): Map<String, Pair<ByteArray, ByteArray>> = runCatching {
        fun hex(h: String) = ByteArray(16) { i -> h.substring(2 * i, 2 * i + 2).toInt(16).toByte() }
        ZipFile(apk).use { z ->
            val e = z.getEntry("assets/unidroid/script-hashes.txt") ?: return emptyMap()
            z.getInputStream(e).bufferedReader().readLines().mapNotNull { line ->
                val p = line.trim().split(' ')
                if (p.size >= 4 && p[0].length == 32 && p[1].length == 32) "${p[2]} ${p[3]}" to (hex(p[0]) to hex(p[1])) else null
            }.toMap()
        }
    }.getOrDefault(emptyMap())

    /**
     * Games often pick their StreamingAssets bundles by platform (AssetBundles/<platform>/...). They ask for
     * Windows (PcMachine in the bridge); code nobody could change may ask for Android. Write Android copies in the generation:
     * same content and the same XOR wrapping, with every file inside marked as an Android file (Unity
     * refuses files of another platform). Their files carry type trees, so no script hashes are needed.
     * The game's own files are left untouched; copies that are already up to date are skipped.
     */
    private fun convertStreamingBundles(data: GameNode, dataPath: String, output: File, mappings: MutableList<JSONObject>,
                                       convert: (() -> java.io.InputStream, Long, File, Int, File?) -> Boolean, progress: (String) -> Unit, note: (String) -> Unit) {
        val ab = data.child("StreamingAssets")?.child("AssetBundles") ?: return
        val win = WINDOWS_BUNDLES.firstNotNullOfOrNull { ab.child(it) } ?: return
        val outRoot = File(output, "AssetBundles/Android")
        var done = 0
        for ((rel, n) in win.walkFiles()) {
            val out = File(outRoot, rel)
            for (platform in listOf("Android", win.name)) File(dataPath, "StreamingAssets/AssetBundles/$platform/$rel").let { f ->
                for (p in setOf(f.canonicalPath, f.absolutePath)) mappings += JSONObject().put("source", p).put("destination", out.path)   // as in convertGameBundles
            }
            try {
                val head = n.head(64); val key = Unwrap.xorKey(head) ?: 0
                progress("Converting StreamingAssets/$rel")
                if (key == 0 && !UnityBundle.isBundle(head) || !convert({ if (key != 0) Unwrap.XorStream(n.open(), key) else n.open() }, n.size, out, key, if (key == 0) File(dataPath, "StreamingAssets/AssetBundles/${win.name}/$rel").takeIf { it.isFile } else null)) {   // nothing to convert: plain copy
                    out.parentFile?.mkdirs(); n.open().use { i -> out.outputStream().use { i.copyTo(it, 1 shl 16) } }
                }
                done++
            } catch (e: Exception) { throw IllegalStateException("Could not prepare StreamingAssets/$rel", e) }
        }
        note("StreamingAssets bundles for Android: $done written (from ${win.name}/)")
    }

    /** The game's own AssetBundles anywhere in its folder; most games keep them outside StreamingAssets/AssetBundles, which is treated apart. */
    private fun gameBundles(dataDir: File): List<File> {
        val root = dataDir.parentFile?.takeIf { it.isDirectory } ?: return emptyList()
        val skip = setOf(File(dataDir, "Managed").canonicalPath, File(dataDir, "StreamingAssets/AssetBundles").canonicalPath)
        return root.walkTopDown().onEnter { d -> d.canonicalPath !in skip && !d.name.startsWith(".") }.filter { f ->
            f.isFile && f.length() > 64 && f != File(dataDir, dev.unidroid.io.PackedData.FILE) && runCatching { UnityBundle.isBundle(f.inputStream().use { UnityBundle.readUpTo(it, 16) }) }.getOrDefault(false)
        }.toList()
    }

    /**
     * Built for Windows/Mac/Linux, Unity refuses them on Android ("created for another build target") and their shaders
     * are for a PC. Each is converted into the generation's overlay; originals and backups of older versions stay as they are.
     */
    private fun convertGameBundles(found: List<File>, root: File, output: File, legacyBackup: File, mappings: MutableList<JSONObject>,
                                   convert: (() -> java.io.InputStream, Long, File, Int, File?) -> Boolean, progress: (String) -> Unit, note: (String) -> Unit) {
        var done = 0; val failed = ArrayList<String>()
        for (f in found) {
            val rel = f.relativeTo(root).path; val saved = File(output, rel)
            // Alpha 27 may already have converted the game file in place: then its saved original is the source.
            val legacy = File(legacyBackup, rel); val src = if (legacy.isFile) legacy else f
            progress("Converting bundle $rel")
            try {
                if (!convert({ src.inputStream() }, src.length(), saved, 0, src)) { if (src == f) continue; saved.parentFile?.mkdirs(); src.copyTo(saved, overwrite = true) }
                for (p in setOf(f.canonicalPath, f.absolutePath)) mappings += JSONObject().put("source", p).put("destination", saved.path)   // a game asks with the path it was started from, links and all
                done++
            } catch (e: Exception) { File(saved.path + ".part").delete(); failed += "$rel (${e.message ?: e.javaClass.simpleName})" }
        }
        if (found.isNotEmpty()) note("Game bundles for Android: $done of ${found.size} converted" + if (failed.isEmpty()) "" else "; failed: ${failed.take(8).joinToString()}")
    }

    /** The runner's scene-bundle object layouts (assets/unidroid/scene-holder.bin, written by its builder). */
    private class SceneHolder(val format: Int, val preloadEntry: ByteArray, val bundleEntry: ByteArray,
                              val preloadData: dev.unidroid.assets.TypeTree, val assetBundle: dev.unidroid.assets.TypeTree)

    private fun runnerSceneHolder(apk: File): SceneHolder? = ZipFile(apk).use { z ->
        val entry = z.getEntry("assets/unidroid/scene-holder.bin") ?: return null
        require(entry.size in 1..(16 * 1024 * 1024)) { "Invalid embedded scene layout size" }
        parseSceneHolder(z.getInputStream(entry).use { it.readBytes() })
    }

    private fun parseSceneHolder(data: ByteArray): SceneHolder {
        val entries = SceneLayout.parse(data)
        fun tree(entry: ByteArray): dev.unidroid.assets.TypeTree {
            val t = Bin(entry, 23, false)
            return dev.unidroid.assets.TypeTree.parse(t, t.i32(), t.i32(), entries.format >= 19)
        }
        return SceneHolder(entries.format, entries.preload, entries.bundle, tree(entries.preload), tree(entries.bundle))
    }

    /** Objects whose data references the companion files: Texture2D, Cubemap, Texture3D, Texture2DArray, AudioClip, Mesh, VideoClip. */
    private val STREAMING_CLASSES = setOf(28, 89, 117, 187, 83, 43, 329)

    /** Stands for "as it was", so that nothing has to be kept in memory. */
    private val UNCHANGED = ByteArray(0)

    private const val BUILT_IN = "unity_builtin_extra"

    private class Restream(val objects: List<Pair<Long, Long>>, val dataLen: Long, val patched: Int, val write: (java.io.OutputStream) -> Unit)

    /**
     * Rewrites length-prefixed strings in the objects that can hold them: stream paths (old name -> new path) in
     * textures, sounds and the like, assembly names in MonoScripts; objects of a class in [upgrades] or a type entry in [byType] are rewritten whole. The data changes length, so objects after them move: returns every object's new (start, size), the new data
     * length, and a writer that streams the data section (unchanged objects are copied as they are).
     */
    private fun restreamObjects(node: GameNode, layout: SerializedLayout, paths: Map<String, String>, assemblies: Map<String, String>,
                                upgrades: Map<Int, (Long, ByteArray) -> ByteArray> = emptyMap(), byType: Map<Int, (Long, ByteArray) -> ByteArray> = emptyMap(), pictures: Boolean = false): Restream? {
        if (paths.isEmpty() && assemblies.isEmpty() && upgrades.isEmpty() && byType.isEmpty()) return null
        val objs = layout.objects
        val patchedBytes = HashMap<Int, ByteArray>()
        val order = objs.indices.sortedBy { objs[it].start }
        // pass 1: only the (small) objects that can reference companions are read
        node.open().use { input ->
            var pos = 0L
            UnityBundle.skipFully(input, layout.dataOffset)
            for (i in order) {
                val o = objs[i]
                val names = when (layout.classOf(o)) { in STREAMING_CLASSES -> paths; 115 -> assemblies; else -> emptyMap() }
                val upgrade = (upgrades[layout.classOf(o)] ?: byType[o.typeIndex]).takeIf { pictures || layout.classOf(o) != DataUpgrade.TEXTURE || o.size <= DataUpgrade.PLACEHOLDER }
                if (names.isEmpty() && upgrade == null) continue
                UnityBundle.skipFully(input, o.start - pos)
                val bytes = UnityBundle.readFully(input, o.size.toInt()); pos = o.start + o.size
                if (upgrade != null) { val b = upgrade(o.pathId, bytes); if (b === UNCHANGED) continue; patchedBytes[i] = (if (names.isEmpty()) null else replaceStrings(b, names)) ?: b; continue }
                (if (layout.classOf(o) == 115) renameAssembly(bytes, names) else replaceStrings(bytes, names))?.let { patchedBytes[i] = it }
            }
        }
        if (patchedBytes.isEmpty()) return null
        val newObjs = Array(objs.size) { 0L to 0L }
        var cursor = 0L
        for (i in order) {
            cursor = (cursor + 7) / 8 * 8
            val size = patchedBytes[i]?.size?.toLong() ?: objs[i].size
            newObjs[i] = cursor to size; cursor += size
        }
        val dataLen = cursor
        return Restream(newObjs.toList(), dataLen, patchedBytes.size) { os ->
            node.open().use { input ->
                UnityBundle.skipFully(input, layout.dataOffset)
                var inPos = 0L; var outPos = 0L
                val buf = ByteArray(1 shl 16)
                for (i in order) {
                    val o = objs[i]; val (st, sz) = newObjs[i]
                    while (outPos < st) { os.write(0); outPos++ }
                    UnityBundle.skipFully(input, o.start - inPos); inPos = o.start
                    val p = patchedBytes[i]
                    if (p != null) { UnityBundle.skipFully(input, o.size); inPos += o.size; os.write(p) }
                    else {
                        var left = o.size
                        while (left > 0) { val r = input.read(buf, 0, minOf(left, buf.size.toLong()).toInt()); if (r < 0) error("short read"); os.write(buf, 0, r); left -= r }
                        inPos += o.size
                    }
                    outPos += sz
                }
                while (outPos < dataLen) { os.write(0); outPos++ }
            }
        }
    }

    /** A MonoScript with its assembly renamed, null if that isn't one of [map]. Unity wrote "X.dll" up to 2022.1 and "X" since; the engine is older. */
    fun renameAssembly(d: ByteArray, map: Map<String, String>): ByteArray? {
        val b = Bin(d, 0, false); b.str(); b.i32(); b.skip(16); b.str(); b.str()      // name, order, hash, class, namespace
        val at = b.pos; val to = map[b.str().removeSuffix(".dll")] ?: return null
        val name = "$to.dll".toByteArray(); val o = BinOut(); o.bytes(d.copyOfRange(0, at)); o.i32(name.size); o.bytes(name); o.align(4); o.bytes(d.copyOfRange(b.pos, d.size))
        return o.toByteArray()
    }

    /** Replaces each length-prefixed (int32 + UTF-8 + align 4) occurrence of a key with its value; null if none. */
    private fun replaceStrings(d: ByteArray, map: Map<String, String>): ByteArray? {
        var out: ByteArray? = null
        for ((from, to) in map) {
            val f = from.toByteArray(); val t = to.toByteArray()
            var cur = out ?: d
            var i = 0
            while (i + 4 + f.size <= cur.size) {
                val len = (cur[i].toInt() and 0xFF) or ((cur[i + 1].toInt() and 0xFF) shl 8) or ((cur[i + 2].toInt() and 0xFF) shl 16) or ((cur[i + 3].toInt() and 0xFF) shl 24)
                if (len == f.size && f.indices.all { cur[i + 4 + it] == f[it] }) {
                    val oldEnd = i + 4 + (f.size + 3) / 4 * 4
                    val repl = BinOut(); repl.i32(t.size); repl.bytes(t); repl.align(4)
                    cur = cur.copyOfRange(0, i) + repl.toByteArray() + cur.copyOfRange(minOf(oldEnd, cur.size), cur.size)
                    out = cur
                    i += repl.toByteArray().size
                } else i++
            }
        }
        return out
    }

    /** Unity version of the runner's engine, read from a data file inside its APK. */
    private fun runnerUnityVersion(apk: File): String? = RunnerMetadata.unityVersion(apk)

    /** Root GameObjects of a scene file: Transforms (4) / RectTransforms (224) without a parent. */
    private fun rootObjects(level: GameNode): List<Long> {
        val bytes = level.head(level.size.toInt())
        val sf = SerializedFile.parse(bytes)
        val out = ArrayList<Long>()
        for (o in sf.objects) {
            if (o.classId != 4 && o.classId != 224) continue
            val b = Bin(bytes, o.offset.toInt(), sf.bigEndianData)
            b.i32(); val go = b.i64()                 // m_GameObject
            b.skip(16 + 12 + 12)                      // rotation, position, scale
            b.skip(12 * b.i32())                      // m_Children
            val fatherFile = b.i32(); val father = b.i64()
            if (father == 0L && fatherFile == 0) out += go
        }
        return out
    }

    /** The game's own AssetBundle type (with its type tree) and bundle format, from one of its .cy/bundle files. */
    private class Template(
        val source: String, val archiveFormat: Int, val engine: String, val format: Int, val version: String,
        val typeEntry: ByteArray, private val tree: dev.unidroid.assets.TypeTree, private val sample: Map<String, Any?>,
    ) {
        /** [preload]: objects (file id, path id) loaded before any container asset; every entry uses all of them. */
        fun assetBundle(name: String, container: List<Pair<String, Pair<Int, Long>>>, preload: List<Pair<Int, Long>> = emptyList()): ByteArray {
            fun ptr(fid: Int, pid: Long) = mapOf("m_FileID" to fid, "m_PathID" to pid)
            fun info(fid: Int, pid: Long) = mapOf("preloadIndex" to 0, "preloadSize" to preload.size, "asset" to ptr(fid, pid))
            val m = LinkedHashMap(sample)
            m["m_Name"] = name
            m["m_PreloadTable"] = preload.map { (f, p) -> ptr(f, p) }
            m["m_Container"] = container.map { (k, v) -> k to info(v.first, v.second) }
            m["m_MainAsset"] = mapOf("preloadIndex" to 0, "preloadSize" to 0, "asset" to ptr(0, 0L))
            m["m_AssetBundleName"] = name
            m["m_Dependencies"] = emptyList<Any?>()
            m["m_IsStreamedSceneAssetBundle"] = false
            m["m_SceneHashes"] = emptyList<Any?>()
            val o = BinOut(); tree.write(m, o); return o.toByteArray()
        }

        companion object {
            /** The runner's AssetBundle type (from scene-holder.bin), for games that ship no bundles. UnityFS 6 loads in every version. */
            fun fromRunner(sh: SceneHolder, engine: String): Template = Template(
                "runner bundle layout", 6, engine, sh.format, engine, sh.bundleEntry, sh.assetBundle,
                mapOf("m_RuntimeCompatibility" to 1, "m_ExplicitDataLayout" to 0, "m_PathFlags" to 7))

            fun from(data: GameNode): Template? {
                val sa = data.child("StreamingAssets") ?: return null
                val candidates = sa.walkFiles().map { it.second }.filter { it.size in 1024..(64L shl 20) }.sortedBy { it.size }.take(40)
                for (n in candidates) {
                    val head = n.head(64)
                    val key = Unwrap.xorKey(head)
                    if (key == null && !UnityBundle.isBundle(head)) continue
                    val open = { if (key != null) Unwrap.XorStream(n.open(), key) else n.open() }
                    val r = runCatching {
                        val hb = open().use { UnityBundle.readUpTo(it, 512) }
                        val hbin = Bin(hb, 0, true); hbin.cstr(); val afmt = hbin.i32(); hbin.cstr(); val engine = hbin.cstr()
                        val ub = UnityBundle.open(open, n.size)
                        val cab = ub.nodes.firstOrNull { it.flags and 4 != 0 } ?: return@runCatching null
                        val bytes = ub.readAll(cab)
                        val layout = SerializedLayout.parse(bytes, bytes.size.toLong())
                        val sf = SerializedFile.parse(bytes)
                        val obj = sf.objects.firstOrNull { it.classId == 142 } ?: return@runCatching null
                        val tree = sf.tree(obj) ?: return@runCatching null
                        val sample = sf.read(bytes, obj) ?: return@runCatching null
                        Template(n.name, afmt, engine, layout.format, layout.version, layout.typeEntries[obj.typeIndex], tree, sample)
                    }.getOrNull()
                    if (r != null) return r
                }
                return null
            }
        }
    }

    /** Extracts the runner's Java code and native libraries into a runtime folder GameActivity can load. */
    fun ensureRuntime(context: Context, g: GameEntry, apk: File): File {
        val rt = File(dir(context, g), "runtime")
        val stamp = File(rt, "stamp"); val want = "${apk.length()}:${apk.lastModified()}"
        if (stamp.isFile && stamp.readText() == want) return rt
        rt.deleteRecursively(); File(rt, "dex").mkdirs(); File(rt, "lib").mkdirs()
        ZipFile(apk).use { z ->
            for (e in z.entries()) {
                val target = when {
                    Regex("classes\\d*\\.dex").matches(e.name) -> File(rt, "dex/${e.name}")
                    e.name.startsWith("lib/arm64-v8a/") && e.name.endsWith(".so") -> File(rt, "lib/" + e.name.substringAfterLast('/'))
                    else -> null
                } ?: continue
                z.getInputStream(e).use { i -> target.outputStream().use { i.copyTo(it) } }
            }
        }
        require(File(rt, "lib/libil2cpp.so").isFile) { "The runner app has no 64-bit (arm64-v8a) engine" }
        stamp.writeText(want)
        return rt
    }

    /** The picture size the game has on a PC; games prepared by an older version don't say. */
    private fun screen(prepared: JSONObject): Pair<Int, Int> = prepared.optString("screen").split('x').mapNotNull { it.toIntOrNull() }
        .let { if (it.size == 2 && it.all { n -> n > 0 }) it[0] to it[1] else GameSettings.MONITOR }

    /** Verify large payloads on a worker before returning an intent to the UI. */
    fun appVersion(context: Context): String = runCatching { context.packageManager.getPackageInfo(context.packageName, 0).versionName }.getOrNull() ?: ""

    fun launchIntent(context: Context, g: GameEntry): Intent {
        val lib = GameLibrary.get(context)
        val pkg = runnerPackage(context, g) ?: error("Import a matching engine or install a runner")
        val apk = installedApk(context, pkg) ?: error("Selected engine is unavailable")
        val json = runnerJson(context, g).takeIf { it.isFile } ?: error("Prepare the game first")
        val prepared = JSONObject(json.readText())
        require(prepared.optString("runnerPackage").let { it.isBlank() || it == pkg }) { "Prepared for another engine; Prepare again or select the previous engine" }
        val module = if (pkg.startsWith(dev.unidroid.runtime.EngineModuleStore.PREFIX)) {
            require(inProcess) { "Imported ARM64 engines need the 64-bit launcher" }
            UniversalEngine.checked(context, engines(context), pkg)
        } else null
        val engine = runnerUnityVersion(apk) ?: error("Cannot identify selected engine")
        val digest = module?.sha256 ?: dev.unidroid.patches.CompatibilityPack.hash(apk)
        require(prepared.optString("runnerSha256").let { it.isBlank() || it == digest }) { "Runner build changed; Prepare again or restore the previous engine" }
        require(prepared.optString("runnerEngine").let { it.isBlank() || it == engine }) { "Prepared engine version changed; Prepare again" }
        val data = File(prepared.getString("gameData"))
        val header = File(data, "globalgamemanagers").inputStream().use { UnityBundle.readUpTo(it, 256) }
        val source = RunnerMetadata.versionFromHeader(header) ?: error("Cannot identify the game data")
        require(source == RunnerMetadata.normal(g.unityVersion)) { "Game version changed; scan and prepare again" }
        if (prepared.optBoolean("engineBridge")) {
            val exact = dev.unidroid.runtime.EngineSupport.exact(source, engine)
            val packs = if (!exact) emptyList() else CompatibilityManager.packs(context, g, engine, dev.unidroid.patches.CompatibilityPack.hash(File(data, "globalgamemanagers")), CompatibilityManager.capabilities(apk))
            if (exact && packs.any { it.gameHash != null }) UniversalEngine.removeBridge(patchesDir(context, g))   // a pack made for this game was switched on since
            else installBridge(context, g, engine)   // an app update may bring a newer bridge
        }
        else if (!dev.unidroid.runtime.EngineSupport.exact(source, engine)) {
            require(prepared.optString("foundationProfile").isNotBlank()) { "This game needs an exact engine or a checked foundation profile; Prepare again" }
            val fingerprint = dev.unidroid.patches.CompatibilityPack.hash(File(data, "globalgamemanagers"))
            val packs = CompatibilityManager.packs(context, g, engine, fingerprint, CompatibilityManager.capabilities(apk))
            val profile = dev.unidroid.patches.FoundationProfiles.find(packs, source, engine)
                ?: error("The required foundation profile is disabled or missing")
            require(profile.pack.id == prepared.getString("foundationProfile") &&
                dev.unidroid.patches.CompatibilityPack.objects(prepared.optJSONArray("compatibilityPacks")).any {
                    it.getString("id") == profile.pack.id && it.getString("sha256") == profile.pack.digest
                }) { "Foundation profile changed; Prepare again" }
            dev.unidroid.patches.FoundationProfiles.verify(profile, apk, data, source, engine, Bin(header, 8, true).i32())
        }
        dev.unidroid.player.Ways.afterUpdate(json.parentFile!!, dev.unidroid.updates.Fixes.version(context, appVersion(context)))
        // the game's own names for its keys: also for games prepared by an older version, out of the settings they start with
        File(json.parentFile, "buttons.txt").let { f -> if (!f.isFile) runCatching {
            val player = File(prepared.getString("playerPackage")); val managers = ZipFile(player).use { z -> z.getInputStream(z.getEntry(GameSettings.MANAGERS)).use { it.readBytes() } }
            f.writeText(GameSettings.buttons(managers, engineLayouts(context, engine) {}).joinToString("\n"))
        }.onFailure { AppLog.w("Native", "the names of ${g.title}'s keys can't be read: $it") } }
        // what the player chose for this game, for the engine bridge
        dev.unidroid.player.Noticed.begin(json.parentFile!!, dev.unidroid.updates.Fixes.version(context, appVersion(context)))
        // low-end mode's hands are in Unidroid's own process
        val low = if (inProcess) dev.unidroid.player.LowEnd.plan(context, g.settings.lowEnd, json.parentFile!!) else dev.unidroid.player.LowEnd.Plan(0, 0, null)
        val run = runCatching { dev.unidroid.player.RunLog.begin(json.parentFile!!, dev.unidroid.player.RunWatch.head(context, g, dev.unidroid.updates.Fixes.version(context, appVersion(context)), engine, low, json.parentFile!!)) }.onFailure { AppLog.w("Native", "no log for this run: $it") }.getOrNull()
        File(json.parentFile, "play.txt").writeText("fill=${if (g.settings.fillScreen) 1 else 0}\ntapkeys=${if (g.settings.tapKeys) 1 else 0}\n" +
            "larger=${if (g.settings.largerText) 1 else 0}\nlow=${low.level}\nheight=${low.height}\nfull=${screen(prepared).second}\nrest=${if (inProcess && dev.unidroid.player.LowEnd.rests(context)) 1 else 0}\n" +
            (run?.let { "run=${File(it, dev.unidroid.player.RunLog.FILE).path}\nbegan=${dev.unidroid.player.RunLog.read(it).began}\n" } ?: ""))
        if (!inProcess) {
            // Unidroid runs as a 32-bit app here (32-bit translation layer): start the 64-bit runner app itself.
            AppLog.i("Native", "launching ${g.title} in the runner app (Unidroid is 32-bit here)")
            val i = context.packageManager.getLaunchIntentForPackage(pkg) ?: error("The runner app can't be started")
            return i.putExtra("unidroid.runner", json.path)
                .putExtra(dev.unidroid.controls.ControlStore.EXTRA_GAME, g.id)
                .putExtra(dev.unidroid.controls.ControlStore.EXTRA_VISIBLE, g.settings.keyOverlay)
                .addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK or android.content.Intent.FLAG_ACTIVITY_CLEAR_TASK)
        }
        val rt = module?.runtime ?: ensureRuntime(context, g, apk)
        val cfg = LaunchConfig(
            gameId = g.id, title = g.title, packagePath = prepared.optString("playerPackage").takeIf { it.isNotEmpty() && File(it).isFile } ?: apk.path,
            runtimeDir = rt.path, saveDir = File(dir(context, g), "saves").apply { mkdirs() }.path,
            logPath = run?.let { File(it, dev.unidroid.player.RunLog.ANDROID).path } ?: "", keyOverlay = g.settings.keyOverlay,
            picture = screen(prepared).let { (w, h) -> dev.unidroid.player.LowEnd.fit(if (g.settings.fillScreen) 0 else w, h, low.height) }.let { (w, h) -> dev.unidroid.player.Picture(w, h) },
            fingerMouse = g.settings.fingerMouse, low = low.level,
        )
        AppLog.i("Native", "launching ${g.title} with the 64-bit runner (${apk.path})")
        File(g.dir(lib), "last-run.log").delete()   // where it was before Alpha 46
        return cfg.toIntent(context).putExtra("unidroid.runner", json.path).putExtra(dev.unidroid.player.GameActivity.RUN, run?.path)
    }
}
