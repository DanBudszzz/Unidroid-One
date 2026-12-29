package dev.unidroid.assets

import dev.unidroid.io.GameNode
import org.json.JSONArray
import org.json.JSONObject

/**
 * What a HybridCLR-based 64-bit runner needs to know about a Mono game, read
 * from the game's own files on the phone:
 *  - which assemblies are engine (provided by the runner, AOT) and which are the
 *    game's (interpreted), and the order to Assembly.Load them in;
 *  - native libraries called through DllImport (must be stubbed on Android);
 *  - where the code touches paths, bundles, scenes and Resources (to redirect);
 *  - [RuntimeInitializeOnLoadMethod] methods (Unity won't call them for
 *    runtime-loaded assemblies; the runner must);
 *  - the scene list and the scripts in the first scene (the real "entry point").
 */
object NativeReadiness {
    /** Unity packages: the runner ships them (AOT, same version), so they're not loaded from the game. */
    private val PACKAGES = Regex("""^(Unity\..*|UnityEngine\.UI|UnityEngine\.TestRunner|UnityEngine\.Timeline|UnityEngine\.SpatialTracking|UnityEngine\.XR\..*)$""", RegexOption.IGNORE_CASE)
    private val ENGINE = Regex("""^(mscorlib|netstandard|System(\..*)?|Mono\..*|Microsoft\..*|UnityEngine|UnityEngine\..*Module|nunit\.framework)$""", RegexOption.IGNORE_CASE)
    fun isEngineLibrary(name: String): Boolean = when (name.lowercase()) {
        "microsoft.dynamic", "microsoft.scripting", "microsoft.scripting.metadata", "mono.posix", "system.runtime.compilerservices.unsafe" -> false
        "i18n", "i18n.cjk" -> true
        else -> ENGINE.matches(name)
    }

    private val WATCH = listOf(
        "UnityEngine.Application::get_streamingAssetsPath", "UnityEngine.Application::get_dataPath",
        "UnityEngine.Application::get_persistentDataPath",
        "UnityEngine.AssetBundle::LoadFromFile", "UnityEngine.AssetBundle::LoadFromFileAsync",
        "UnityEngine.AssetBundle::LoadFromStream", "UnityEngine.AssetBundle::LoadFromStreamAsync",
        "UnityEngine.AssetBundle::LoadFromMemory", "UnityEngine.AssetBundle::LoadFromMemoryAsync",
        "UnityEngine.SceneManagement.SceneManager::LoadScene", "UnityEngine.SceneManagement.SceneManager::LoadSceneAsync",
        "UnityEngine.Resources::Load", "UnityEngine.Resources::LoadAsync", "UnityEngine.Resources::LoadAll",
        "UnityEngine.Networking.UnityWebRequest::Get",
    )

    class Asm(val name: String, val file: String, val meta: DotNetMeta)

    class Result(val text: String, val manifest: JSONObject)

    fun analyze(data: GameNode, progress: (String) -> Unit = {}): Result {
        val managed = data.child("Managed") ?: error("No Managed folder: this isn't a Mono build (IL2CPP games need a different route)")
        val scanFailures = ArrayList<String>()
        val asms = managed.children().filter { it.name.endsWith(".dll", true) }.mapNotNull { n ->
            progress("Reading ${n.name}")
            runCatching {
                require(n.size in 1..(256L * 1024 * 1024)) { "Assembly size is unsupported" }
                Asm(n.name.removeSuffix(".dll").removeSuffix(".DLL"), n.name, DotNetMeta(n.head(n.size.toInt())))
            }.onFailure { scanFailures += "${n.name}: ${it.message}" }.getOrNull()
        }
        val byName = asms.associateBy { it.meta.assemblyName.ifEmpty { it.name } }
        val engine = asms.filter { isEngineLibrary(it.meta.assemblyName.ifEmpty { it.name }) }
        val packages = asms.filter { PACKAGES.matches(it.meta.assemblyName.ifEmpty { it.name }) }
        val game = asms - engine.toSet() - packages.toSet()

        // Load order: every assembly after the game assemblies it references (Kahn's algorithm).
        val names = game.map { it.meta.assemblyName.ifEmpty { it.name } }.toSet()
        val deps = game.associate { a -> (a.meta.assemblyName.ifEmpty { a.name }) to a.meta.assemblyRefs.filter { it in names }.toSet() }
        val order = ArrayList<String>(); val done = HashSet<String>()
        val remaining = deps.keys.toSortedSet()
        while (remaining.isNotEmpty()) {
            val ready = remaining.filter { deps[it]!!.all { d -> d in done } }
            if (ready.isEmpty()) { order += remaining.map { "$it (cycle)" }; break }
            for (r in ready) { order += r; done += r; remaining -= r }
        }

        // Scenes (BuildSettings.m_Scenes) and the scripts placed in the first scene.
        progress("Reading scenes")
        val scenes = runCatching {
            val gm = data.child("globalgamemanagers") ?: return@runCatching emptyList<String>()
            val bytes = gm.head(gm.size.toInt()); val sf = SerializedFile.parse(bytes)
            val o = sf.objects.first { it.classId == 141 }
            val b = Bin(bytes, o.offset.toInt(), sf.bigEndianData)
            List(b.i32().coerceIn(0, 1000)) { b.str() }
        }.onFailure { scanFailures += "Scene list: ${it.message}" }.getOrDefault(emptyList())
        val bootScripts = LinkedHashMap<String, Int>()
        runCatching {
            val lv = data.child("level0") ?: return@runCatching
            val bytes = lv.head(minOf(lv.size, 64L shl 20).toInt()); val sf = SerializedFile.parse(bytes)
            val fileCache = HashMap<String, Pair<SerializedFile, ByteArray>?>()
            for (o in sf.objects.filter { it.classId == 114 && it.scriptIndex >= 0 }) {
                val (fi, pid) = sf.scriptTypes.getOrNull(o.scriptIndex) ?: continue
                val (osf, ob) = if (fi == 0) sf to bytes else {
                    val ext = sf.externals.getOrNull(fi - 1)?.substringAfterLast('/') ?: continue
                    fileCache.getOrPut(ext) { data.child(ext)?.let { n -> val bb = n.head(minOf(n.size, 64L shl 20).toInt()); SerializedFile.parse(bb) to bb } } ?: continue
                }
                val ms = osf.objects.firstOrNull { it.pathId == pid } ?: continue
                val (cls, ns, asm) = parseMonoScript(ob.copyOfRange(ms.offset.toInt(), (ms.offset + ms.size).toInt()), osf.bigEndianData) ?: continue
                val k = "${asm.removeSuffix(".dll")}: ${if (ns.isEmpty()) cls else "$ns.$cls"}"
                bootScripts[k] = (bootScripts[k] ?: 0) + 1
            }
        }

        val manifest = JSONObject()
            .put("format", 1)
            .put("scanFailures", JSONArray(scanFailures))
            .put("encodingHints", JSONArray(if (asms.any { a -> a.meta.declaredMethods.any { it.endsWith("::ToStringShiftJIS") } }) listOf(932) else emptyList<Int>()))
            .put("loadOrder", JSONArray(order.filterNot { it.endsWith("(cycle)") }.map { n -> byName[n]?.file ?: "$n.dll" }))
            .put("engine", JSONArray(engine.map { it.file }))
            .put("packages", JSONArray(packages.map { it.file }))
            .put("scenes", JSONArray(scenes))
            .put("stubNative", JSONArray(game.flatMap { it.meta.pinvokeModules.keys }.distinct()))
            .put("runtimeInit", JSONArray(game.flatMap { a -> a.meta.runtimeInitMethods.map { "${a.file}|$it" } }))

        val text = buildString {
            append("64-bit native mode (HybridCLR) — what this game needs\n\n")
            if (scanFailures.isNotEmpty()) append("Incomplete scan — ${scanFailures.joinToString("; ")}\n\n")
            append("Engine assemblies (provided by the runner, not loaded from the game): ${engine.size}\n")
            append("  ").append(engine.joinToString { it.name }).append("\n\n")
            append("Unity packages (AOT or interpreted support must be checked against runner capabilities): ${packages.size}\n")
            append("  ").append(packages.joinToString { it.name }).append("\n\n")
            append("Game assemblies, in Assembly.Load order (${order.size}):\n")
            order.forEachIndexed { i, n ->
                val a = byName[n.removeSuffix(" (cycle)")]
                append("  ${i + 1}. $n")
                a?.meta?.assemblyRefs?.filter { it in names }?.takeIf { it.isNotEmpty() }?.let { append("  ← needs ${it.joinToString()}") }
                append('\n')
            }
            append("\nNative libraries called (must be stubbed on Android):\n")
            val pin = game.filter { it.meta.pinvokeModules.isNotEmpty() }
            if (pin.isEmpty()) append("  none\n") else pin.forEach { a -> append("  ${a.name}: ${a.meta.pinvokeModules.entries.joinToString { "${it.key} ×${it.value}" }}\n") }
            append("\nEngine calls to redirect (per assembly):\n")
            for (a in game) {
                val hits = WATCH.filter { w -> a.meta.memberRefs.any { it == w || it.startsWith("$w") } }
                if (hits.isNotEmpty()) append("  ${a.name}: ${hits.joinToString { it.substringAfterLast('.') }}\n")
            }
            append("\n[RuntimeInitializeOnLoadMethod] methods (the runner must call these):\n")
            val ri = game.flatMap { a -> a.meta.runtimeInitMethods.map { "${a.name}: $it" } }
            if (ri.isEmpty()) append("  none\n") else ri.forEach { append("  $it\n") }
            append("\nScenes in build order (${scenes.size}):\n")
            scenes.forEachIndexed { i, s -> append("  level$i = $s\n") }
            append("\nScripts in the first scene (level0) — the game's real starting point:\n")
            if (bootScripts.isEmpty()) append("  (couldn't read level0)\n")
            bootScripts.entries.sortedByDescending { it.value }.forEach { append("  ${it.key}  ×${it.value}\n") }
        }
        return Result(text, manifest)
    }

    /** MonoScript: name, execution order, properties hash, class, namespace, assembly. */
    fun parseMonoScript(bytes: ByteArray, bigEndian: Boolean): Triple<String, String, String>? = runCatching {
        val b = Bin(bytes, 0, bigEndian)
        b.str()                 // m_Name
        b.i32()                 // m_ExecutionOrder
        b.skip(16)              // m_PropertiesHash (Hash128, Unity 5+)
        val cls = b.str()
        val ns = b.str()
        val asm = b.str()
        if (cls.isEmpty() || asm.isEmpty() || asm.length > 200) null else Triple(cls, ns, asm)
    }.getOrNull()
}
