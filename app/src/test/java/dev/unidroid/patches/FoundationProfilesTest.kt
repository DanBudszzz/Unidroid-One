package dev.unidroid.patches

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.io.File
import java.nio.file.Files

class FoundationProfilesTest {
    private val source = "2021.3.11f1"
    private val engine = "2021.3.29f1"
    private fun check(block: (File, File, File, JSONObject) -> Unit) {
        val root = Files.createTempDirectory("foundation-profile").toFile()
        try {
            val data = File(root, "Data").apply { mkdirs() }
            val managed = File(data, "Managed").apply { mkdirs() }
            val inputs = listOf(File(data, "globalgamemanagers").apply { writeText("serialized game") },
                File(managed, "Game.dll").apply { writeText("game code") },
                File(managed, "UnityEngine.CoreModule.dll").apply { writeText("source engine API") })
            val apk = File(root, "engine.apk").apply { writeText("reviewed runner build") }
            val row = JSONObject().put("schemaVersion", 1).put("sourceUnity", source).put("backend", "Mono")
                .put("serializedFormat", 22).put("runnerSha256", CompatibilityPack.hash(apk))
                .put("sourceFiles", JSONArray(inputs.map { JSONObject().put("path", it.relativeTo(data).invariantSeparatorsPath)
                    .put("sha256", CompatibilityPack.hash(it)) }))
            val meta = JSONObject().put("schemaVersion", 2).put("patchApi", 2).put("id", "reviewed.profile").put("version", "1")
                .put("target", JSONObject().put("unity", engine).put("gameSha256", CompatibilityPack.hash(inputs[0])))
                .put("foundationProfiles", JSONArray().put(row)).put("files", JSONArray())
            block(root, data, apk, meta)
        } finally { root.deleteRecursively() }
    }
    private fun parse(root: File, meta: JSONObject): CompatibilityPack.Pack {
        val dir = File(root, meta.getString("id")).apply { mkdirs() }
        File(dir, "patch.json").writeText(meta.toString())
        return CompatibilityPack.parse(dir)
    }
    private fun profile(root: File, meta: JSONObject): FoundationProfiles.Profile {
        val pack = parse(root, meta)
        return FoundationProfiles.find(listOf(pack), source, engine)!!
    }
    private fun verify(profile: FoundationProfiles.Profile, apk: File, data: File) =
        FoundationProfiles.verify(profile, apk, data, source, engine, 22)

    @Test fun reviewedInputsAndExactBuildAreRequired() = check { root, data, apk, meta ->
        val p = profile(root, meta); verify(p, apk, data)
        assertNull(FoundationProfiles.find(listOf(p.pack), "2021.3.10f1", engine))
        assertNull(FoundationProfiles.find(listOf(p.pack), source, "2021.3.30f1"))
        assertThrows(IllegalArgumentException::class.java) { FoundationProfiles.verify(p, apk, data, source, engine, 21) }
        apk.writeText("different runner build")
        assertThrows(IllegalArgumentException::class.java) { verify(p, apk, data) }
    }
    @Test fun anyChangedMissingOrAdditionalAssemblyRequiresReview() = check { root, data, apk, meta ->
        val p = profile(root, meta)
        val dll = File(data, "Managed/Game.dll"); val original = dll.readText()
        dll.writeText("changed game code")
        assertThrows(IllegalArgumentException::class.java) { verify(p, apk, data) }
        dll.delete()
        assertThrows(IllegalArgumentException::class.java) { verify(p, apk, data) }
        dll.writeText(original); verify(p, apk, data)
        val extra = File(data, "Managed/New.dll").apply { writeText("new dependency") }
        assertThrows(IllegalArgumentException::class.java) { verify(p, apk, data) }
        extra.delete(); verify(p, apk, data)
        File(data, "globalgamemanagers").writeText("different serialized game")
        assertThrows(IllegalArgumentException::class.java) { verify(p, apk, data) }
    }
    @Test fun ambiguousProfilesFailInsteadOfDependingOnOrder() = check { root, _, _, meta ->
        val first = parse(root, meta)
        val other = parse(root, JSONObject(meta.toString()).put("id", "another.profile"))
        assertThrows(IllegalArgumentException::class.java) { FoundationProfiles.find(listOf(first, other), source, engine) }
        assertThrows(IllegalArgumentException::class.java) { FoundationProfiles.find(listOf(other, first), source, engine) }
    }
    @Test fun malformedProfilesCannotBeImported() = check { root, _, _, original ->
        val mutations: List<(JSONObject) -> Unit> = listOf(
            { it.put("foundationProfiles", "ignored?") },
            { it.getJSONObject("target").remove("gameSha256") },
            { it.getJSONObject("target").put("gameSha256", "0".repeat(64)) },
            { it.getJSONArray("foundationProfiles").getJSONObject(0).put("schemaVersion", 1.5) },
            { it.getJSONArray("foundationProfiles").getJSONObject(0).put("backend", "IL2CPP") },
            { it.getJSONArray("foundationProfiles").getJSONObject(0).put("serializedFormat", 22.5) },
            { it.getJSONArray("foundationProfiles").getJSONObject(0).put("runnerSha256", "*") },
            { it.getJSONArray("foundationProfiles").getJSONObject(0).getJSONArray("sourceFiles").getJSONObject(1).put("path", "Managed/../outside.dll") },
            { it.getJSONArray("foundationProfiles").getJSONObject(0).put("sourceFiles", JSONArray()) },
            { it.getJSONArray("foundationProfiles").put(it.getJSONArray("foundationProfiles").getJSONObject(0)) })
        for (change in mutations) {
            val meta = JSONObject(original.toString()).also(change)
            assertThrows(Exception::class.java) { parse(root, meta) }
        }
    }
    @Test fun linkedSourceFilesAreRejected() = check { root, data, apk, meta ->
        val p = profile(root, meta); val dll = File(data, "Managed/Game.dll")
        val outside = File(root, "outside.dll").apply { writeBytes(dll.readBytes()) }
        dll.delete(); Files.createSymbolicLink(dll.toPath(), outside.toPath())
        assertThrows(IllegalArgumentException::class.java) { verify(p, apk, data) }
    }
}
