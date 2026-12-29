package dev.unidroid.runtime

import dev.unidroid.hybrid.RunnerMetadata
import dev.unidroid.patches.CompatibilityPack
import org.json.JSONObject
import java.io.File
import java.util.UUID
import java.util.zip.ZipFile

/** Content-addressed engine backends. Importing a new backend never replaces an old one. */
class EngineModuleStore(private val root: File) {
    data class Module(val id: String, val dir: File, val unity: String, val abi: String, val sha256: String) {
        val key get() = PREFIX + id
        val apk get() = File(dir, "engine.apk")
        val runtime get() = dir
    }

    fun list(): List<Module> = root.listFiles().orEmpty().filter { it.isDirectory && !it.name.startsWith('.') }
        .mapNotNull { read(it) }.sortedWith(compareBy<Module> { it.unity }.thenBy { it.id })

    fun get(key: String): Module? {
        val id = key.removePrefix(PREFIX)
        if (!key.startsWith(PREFIX) || !ID.matches(id)) return null
        return read(File(root, id))
    }

    private fun read(dir: File): Module? = runCatching {
        require(ID.matches(dir.name) && dir.canonicalFile == File(root.canonicalFile, dir.name))
        val manifest = CompatibilityPack.file(dir, "engine.json"); require(manifest.length() in 1..(1024 * 1024))
        val m = JSONObject(manifest.readText())
        require(m.getInt("schemaVersion") == 1 && m.getString("id") == dir.name)
        val sha = m.getString("sha256"); require(HASH.matches(sha))
        val unity = m.getString("unity"); require(VERSION.matches(unity))
        require(dir.name == "$unity-${sha.take(16)}" && m.getString("abi") == "arm64-v8a")
        val apk = CompatibilityPack.file(dir, "engine.apk")
        require(apk.isFile && apk.length() == m.getLong("apkBytes"))
        Module(dir.name, dir, unity, "arm64-v8a", sha)
    }.getOrNull()

    /** Expensive integrity checks belong to background preparation/import, not UI rendering. */
    fun verify(module: Module) {
        require(get(module.key) == module) { "Engine module metadata changed; import the backend again" }
        val m = JSONObject(CompatibilityPack.file(module.dir, "engine.json").readText())
        require(CompatibilityPack.hash(module.apk) == module.sha256) { "Engine APK changed; import the backend again" }
        val files = m.getJSONObject("files")
        require(files.length() in 4..128) { "Invalid engine module payload list" }
        for (path in files.keys()) {
            require(path.matches(Regex("(?:lib/lib[A-Za-z0-9_.+-]+\\.so|dex/classes[0-9]*\\.dex)"))) { "Invalid engine module payload path" }
            val f = CompatibilityPack.file(module.dir, path)
            require(HASH.matches(files.getString(path))) { "Invalid engine payload checksum" }
            require(f.isFile && CompatibilityPack.hash(f) == files.getString(path)) { "Engine payload changed: $path" }
        }
        require(REQUIRED.all { files.has(it) }) { "Incomplete engine backend" }
        // Once an installed app has loaded the engine, Android keeps its optimised copy and its notes in dex/oat. They are its
        // own and come and go as it likes; counting them as foreign blocked every game after the first start of any.
        val actual = listOf("lib", "dex").flatMap { dir ->
            File(module.dir, dir).walkTopDown().filter { it.isFile }.map { it.relativeTo(module.dir).invariantSeparatorsPath }.toList()
        }.filterNot { it.startsWith("dex/oat/") }.toSet()
        require(actual == files.keys().asSequence().toSet()) { "Untracked engine payloads; import the backend again" }
    }

    /** Takes an engine out, for one that is damaged. */
    fun remove(module: Module) = synchronized(importLock) { require(ID.matches(module.dir.name) && module.dir.parentFile?.canonicalFile == root.canonicalFile); module.dir.deleteRecursively() }

    fun importApk(apk: File, progress: (String) -> Unit = {}): Module = synchronized(importLock) {
        importLocked(apk, progress)
    }

    private fun importLocked(apk: File, progress: (String) -> Unit): Module {
        require(apk.length() in 1..MAX_APK) { "Engine APK must be smaller than 2 GiB" }
        root.mkdirs(); require(root.isDirectory) { "Engine storage is unavailable" }
        val stage = File(root, ".import-${UUID.randomUUID()}"); require(stage.mkdir())
        try {
            progress("Copying engine backend")
            val copy = File(stage, "engine.apk"); apk.inputStream().use { copyBounded(it, copy) }
            require(copy.length() == apk.length()) { "Incomplete engine APK copy" }
            val digest = CompatibilityPack.hash(copy)
            val unity = RunnerMetadata.unityVersion(copy) ?: error("Engine APK has no supported Unity version header")
            require(VERSION.matches(unity))
            val id = "$unity-${digest.take(16)}"
            get(PREFIX + id)?.let { existing ->
                require(existing.sha256 == digest) { "Engine identifier collision; the existing engine was preserved" }
                verify(existing); return existing
            }
            val payloads = JSONObject()
            ZipFile(copy).use { zip ->
                val entries = zip.entries().asSequence().take(10001).toList()
                require(entries.size <= 10000 && entries.map { it.name }.distinct().size == entries.size) { "Duplicate or excessive APK entries" }
                val cap = zip.getEntry("assets/unidroid/capabilities.json") ?: error("This is not a patchable Unidroid engine backend")
                require(cap.size in 1..(1024 * 1024))
                val capabilities = JSONObject(readMetadata(zip, cap))
                require(listOf("schemaVersion" to 1, "recipeApi" to 1, "patchApi" to 2, "moduleApi" to 1).all { (key, value) ->
                    capabilities.get(key) is Number && capabilities.getDouble(key) == value.toDouble()
                } &&
                    capabilities.getString("unity") == unity && capabilities.getString("platform") == "Android" &&
                    capabilities.getString("architecture") == "arm64-v8a" && capabilities.opt("interpretedPackages") == true &&
                    setOf("patch.api/2", "modules.managed/1").all { it in CompatibilityPack.strings(capabilities.optJSONArray("features")) }) { "Unsupported engine backend contract" }
                val kind = zip.getEntry("assets/unidroid/runner-kind.txt") ?: error("Engine backend has no runner identity")
                require(kind.size in 1..(1024 * 1024))
                require(readMetadata(zip, kind).lineSequence().firstOrNull()?.trim() == "version") {
                    "A per-game runner cannot be imported as a reusable engine backend"
                }
                var expanded = 0L
                for (entry in entries) {
                    val relative = when {
                        entry.name.matches(Regex("classes[0-9]*\\.dex")) -> "dex/${entry.name}"
                        entry.name.matches(Regex("lib/arm64-v8a/lib[A-Za-z0-9_.+-]+\\.so")) -> "lib/${entry.name.substringAfterLast('/')}"
                        else -> continue
                    }
                    require(!entry.isDirectory && entry.size in 1..MAX_APK) { "Invalid engine payload size" }
                    expanded += entry.size; require(expanded <= MAX_APK && payloads.length() < 128) { "Engine payloads are too large" }
                    val dest = CompatibilityPack.file(stage, relative); dest.parentFile.mkdirs()
                    var written = 0L
                    zip.getInputStream(entry).use { input -> dest.outputStream().use { output ->
                        require(dest.setReadOnly()) { "Cannot protect engine payload" }
                        val buffer = ByteArray(128 * 1024)
                        while (true) {
                            val count = input.read(buffer); if (count < 0) break
                            written += count; require(written <= entry.size) { "Engine payload exceeds declared size" }
                            output.write(buffer, 0, count)
                        }
                        output.fd.sync()
                    } }
                    require(written == entry.size && dest.setReadOnly()) { "Engine payload extraction failed" }
                    checkPayloadHeader(dest, relative)
                    payloads.put(relative, CompatibilityPack.hash(dest))
                }
                require(REQUIRED.all { payloads.has(it) }) {
                    "Engine backend needs ARM64 Unity, IL2CPP, main and Java bootstrap payloads"
                }
            }
            require(copy.setReadOnly())
            val manifest = JSONObject().put("schemaVersion", 1).put("id", id).put("unity", unity).put("abi", "arm64-v8a")
                .put("sha256", digest).put("apkBytes", copy.length()).put("files", payloads)
            File(stage, "engine.json").writeText(manifest.toString(2))
            val target = File(root, id)
            require(!target.exists() && stage.renameTo(target)) { "An engine backend already exists; its files were preserved" }
            return get(PREFIX + id) ?: error("Imported engine metadata is invalid")
        } finally { stage.deleteRecursively() }
    }

    companion object {
        const val PREFIX = "engine:"
        private val importLock = Any()
        private val REQUIRED = listOf("lib/libunity.so", "lib/libmain.so", "lib/libil2cpp.so", "dex/classes.dex")

        private fun readMetadata(zip: ZipFile, entry: java.util.zip.ZipEntry): String {
            require(entry.size in 1..(1024 * 1024)) { "Engine metadata is too large" }
            val bytes = zip.getInputStream(entry).use { dev.unidroid.assets.UnityBundle.readUpTo(it, entry.size.toInt() + 1) }
            require(bytes.size.toLong() == entry.size) { "Engine metadata exceeds its declared size" }
            return bytes.toString(Charsets.UTF_8)
        }

        private fun checkPayloadHeader(file: File, relative: String) {
            val head = file.inputStream().use { dev.unidroid.assets.UnityBundle.readUpTo(it, 64) }
            if (relative.startsWith("lib/")) {
                require(head.size >= 64 && head.copyOfRange(0, 4).contentEquals(byteArrayOf(127, 69, 76, 70)) &&
                    head[4] == 2.toByte() && head[5] == 1.toByte() && head[6] == 1.toByte() &&
                    head[16] == 3.toByte() && head[17] == 0.toByte() &&
                    head[18] == 183.toByte() && head[19] == 0.toByte()) { "Engine library is not ARM64 ELF: $relative" }
            } else {
                require(head.size >= 8 && head.copyOfRange(0, 4).contentEquals(byteArrayOf(100, 101, 120, 10)) &&
                    (4..6).all { head[it] in 48.toByte()..57.toByte() } && head[7] == 0.toByte()) { "Invalid engine DEX: $relative" }
            }
        }

        fun isBackend(apk: File): Boolean = ZipFile(apk).use { it.getEntry("assets/unidroid/capabilities.json") != null }

        /** Also bound content-provider copies before inspecting the archive. */
        fun copyBounded(input: java.io.InputStream, destination: File) {
            destination.outputStream().use { output ->
                val buffer = ByteArray(128 * 1024)
                var total = 0L
                while (true) {
                    val count = input.read(buffer); if (count < 0) break
                    total += count; require(total <= MAX_APK) { "Engine APK exceeds 2 GiB" }
                    output.write(buffer, 0, count)
                }
                output.fd.sync()
            }
        }
        private const val MAX_APK = 2L * 1024 * 1024 * 1024
        private val HASH = Regex("[a-f0-9]{64}")
        private val VERSION = Regex("[0-9]+\\.[0-9]+\\.[0-9]+[abfp][0-9]+")
        private val ID = Regex("[0-9]+\\.[0-9]+\\.[0-9]+[abfp][0-9]+-[a-f0-9]{16}")
    }
}
