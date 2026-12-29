package dev.unidroid.patches

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.file.Files
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

class PatchStoreTest {
    @get:Rule val temp = TemporaryFolder()
    private fun store(limits: PatchStore.Limits = PatchStore.Limits()) = PatchStore(File(temp.root, "patches"), limits)
    private fun archive(vararg entries: Pair<String, String>): ByteArray =
        ByteArrayOutputStream().also { output ->
            ZipOutputStream(output).use { zip ->
                for ((name, content) in entries) {
                    zip.putNextEntry(ZipEntry(name))
                    zip.write(content.toByteArray())
                    zip.closeEntry()
                }
            }
        }.toByteArray()

    private fun install(store: PatchStore, script: String = "log('first')", id: String = "test.patch"): PatchStore.Patch =
        store.import("example.zip", archive(
            "patch.json" to JSONObject().put("id", id).put("name", "Example").put("enabled", true).toString(),
            "patch.lua" to script,
        ).inputStream())

    private fun fails(message: String, action: () -> Unit) {
        try { action(); fail("Expected failure containing: $message") }
        catch (e: Exception) { assertTrue(e.message.orEmpty(), e.message.orEmpty().contains(message, true)) }
    }

    @Test fun importedScriptIsDisabledAndGetsStableIdentity() {
        val s = store()
        val patch = s.import("My fix.lua", "log('hello')".byteInputStream())
        assertFalse(patch.enabled)
        assertEquals("My fix", patch.name)
        assertTrue(patch.id.startsWith("patch-"))
        assertEquals(patch.id, store().list().single().id)
        assertEquals("log('hello')", s.script(patch))
    }

    @Test fun catalogIdentityMismatchPreservesTheEnabledInstalledPack() {
        val s = store()
        val first = s.setEnabled(install(s), true)
        fails("catalog entry") {
            s.import("wrong.zip", archive(
                "patch.json" to JSONObject().put("id", first.id).put("name", "Replacement").toString(),
                "patch.lua" to "log('changed')",
            ).inputStream(), "different.pack")
        }
        val current = s.list().single()
        assertTrue(current.enabled)
        assertEquals("log('first')", s.script(current))
        assertFalse(s.hasPrevious(current))
    }

    @Test fun nestedZipKeepsShaderAssetsAndDisablesIncomingEnabledFlag() {
        val s = store()
        val patch = s.import("effects.zip", archive(
            "effects/patch.json" to """{"name":"Effects","enabled":true}""",
            "effects/patch.lua" to "loadShaders('shaders.bundle')",
            "effects/shaders.bundle" to "fixture asset",
        ).inputStream())
        assertNull(patch.problem)
        assertFalse(patch.enabled)
        assertEquals("fixture asset", File(patch.dir, "shaders.bundle").readText())
    }

    @Test fun rejectsTraversalAndAbsoluteArchivePathsWithoutInstalling() {
        val s = store()
        for (path in listOf("../escape", "/absolute", "C:/windows", "folder/../../escape", "folder\\..\\..\\escape")) {
            fails("Invalid path") { s.import("bad.zip", archive("patch.lua" to "log('ok')", path to "bad").inputStream()) }
            assertTrue(s.list().isEmpty())
        }
        assertFalse(File(temp.root, "escape").exists())
    }

    @Test fun rejectsCaseInsensitiveDuplicatePaths() {
        val s = store()
        fails("Duplicate") { s.import("bad.zip", archive("patch.lua" to "a", "PATCH.LUA" to "b").inputStream()) }
        assertTrue(s.list().isEmpty())
    }

    @Test fun enforcesExpandedBytesRatherThanCompressedSize() {
        val s = store(PatchStore.Limits(expandedBytes = 100, fileBytes = 100))
        fails("size") {
            s.import("large.zip", archive("patch.lua" to "x".repeat(60), "data.txt" to "x".repeat(60)).inputStream())
        }
        assertTrue(s.list().isEmpty())
    }

    @Test fun enforcesArchiveEntryCount() {
        val s = store(PatchStore.Limits(entries = 1))
        fails("entries") { s.import("bad.zip", archive("patch.lua" to "a", "extra.txt" to "b").inputStream()) }
    }

    @Test fun rejectsMetadataOnlyAndMalformedManifests() {
        val s = store()
        fails("non-empty") { s.import("bad.zip", archive("patch.json" to "{}").inputStream()) }
        try {
            s.import("bad.zip", archive("patch.json" to "{broken", "patch.lua" to "log('ok')").inputStream())
            fail("Malformed metadata was accepted")
        } catch (_: org.json.JSONException) { }
        assertTrue(s.list().isEmpty())
    }

    @Test fun rejectsNewCapabilitiesInsteadOfSilentlyRunningThemOnOldRunners() {
        val s = store()
        fails("newer") {
            s.import("v2.zip", archive("patch.json" to """{"schemaVersion":2}""", "patch.lua" to "log('ok')").inputStream())
        }
        fails("newer") {
            s.import("v2.zip", archive("patch.lua" to "log('ok')", "prepare.json" to "{}").inputStream())
        }
    }

    @Test fun editsAreDraftsUntilAppliedAndPreviousScriptCanBeRestored() {
        val s = store()
        var patch = s.setEnabled(install(s), true)
        s.saveDraft(patch, "log('second')")
        assertEquals("log('first')", s.script(patch))
        assertTrue(s.read(patch.dir).enabled)
        assertEquals("log('second')", s.draft(patch))
        patch = s.applyDraft(patch)
        assertEquals("log('second')", s.script(patch))
        assertFalse(patch.enabled)
        assertFalse(s.hasDraft(patch))
        assertTrue(s.hasPrevious(patch))
        patch = s.restorePrevious(patch)
        assertEquals("log('first')", s.script(patch))
        assertFalse(patch.enabled)
        assertEquals(1, s.list().size)
        assertTrue(File(temp.root, "patches-workspace/history").isDirectory)
        assertFalse(File(patch.dir, "history").exists())
    }

    @Test fun matchingIdUpdatesInPlaceAndRetainsPreviousVersion() {
        val s = store()
        val first = install(s)
        val second = install(s, "log('updated')")
        assertEquals(first.dir, second.dir)
        assertEquals(1, s.list().size)
        assertTrue(s.hasPrevious(second))
        assertEquals("log('first')", s.script(s.restorePrevious(second)))
    }

    @Test fun invalidUpdateDoesNotChangeActivePatch() {
        val s = store()
        val first = s.setEnabled(install(s), true)
        fails("non-empty") { install(s, "") }
        assertEquals("log('first')", s.script(first))
        assertTrue(s.read(first.dir).enabled)
        assertFalse(s.hasPrevious(first))
    }

    @Test fun exportPreservesIdentityButExcludesLocalStateAndGameCode() {
        val s = store()
        val patch = s.setEnabled(install(s), true)
        File(patch.dir, "shader.bundle").writeText("asset")
        File(patch.dir, "Assembly-CSharp.dll").writeText("not exportable")
        File(patch.dir, "native.so").writeText("not exportable")
        File(patch.dir, "runner.log").writeText("private log")
        File(patch.dir, ".env").writeText("private")
        s.saveDraft(patch, "not yet applied")
        val bytes = ByteArrayOutputStream().also { s.export(patch, it) }.toByteArray()
        val entries = linkedMapOf<String, String>()
        ZipInputStream(bytes.inputStream()).use { zip ->
            while (true) {
                val entry = zip.nextEntry ?: break
                entries[entry.name] = zip.readBytes().toString(Charsets.UTF_8)
            }
        }
        assertEquals(setOf("patch.json", "patch.lua", "shader.bundle"), entries.keys)
        val meta = JSONObject(entries.getValue("patch.json"))
        assertEquals(patch.id, meta.getString("id"))
        assertFalse(meta.has("enabled"))
        assertEquals("log('first')", entries["patch.lua"])
        val other = PatchStore(File(temp.newFolder(), "patches"))
        val imported = other.import("shared.zip", bytes.inputStream())
        assertEquals(patch.id, imported.id)
        assertFalse(imported.enabled)
    }

    @Test fun legacyFolderIdentitySurvivesDisplayRename() {
        val root = File(temp.root, "patches")
        val dir = File(root, "Original folder").apply { mkdirs() }
        File(dir, "patch.lua").writeText("log('legacy')")
        File(dir, "patch.json").writeText("""{"name":"Old name","enabled":true}""")
        val s = store()
        val before = s.list().single()
        val after = s.rename(before, "New name", "Edited description")
        assertEquals(before.id, after.id)
        assertEquals(dir, after.dir)
        assertTrue(after.enabled)
    }

    @Test fun rejectsManuallyAddedSymbolicLinks() {
        val s = store()
        val patch = install(s)
        val outside = File(temp.root, "outside").apply { writeText("private") }
        Files.createSymbolicLink(File(patch.dir, "leak.txt").toPath(), outside.toPath())
        assertNotNull(s.read(patch.dir).problem)
        fails("Symbolic") { s.export(patch, ByteArrayOutputStream()) }
    }

    @Test fun recoversAnInterruptedActivationByRestoringOldDirectory() {
        val s = store()
        val patch = install(s)
        val work = File(temp.root, "patches-workspace")
        val backup = File(work, "history/" + patch.id + "/0001").apply { parentFile!!.mkdirs() }
        assertTrue(patch.dir.renameTo(backup))
        val stage = File(work, "staging/interrupted").apply { mkdirs() }
        File(stage, "patch.lua").writeText("incomplete")
        File(work, "transaction.json").writeText(JSONObject()
            .put("id", patch.id).put("target", patch.dir.name).put("stage", stage.name).put("backup", backup.name).toString())
        val recovered = store()
        assertEquals("log('first')", recovered.script(recovered.list().single()))
        assertFalse(stage.exists())
        assertFalse(File(work, "transaction.json").exists())
    }

    @Test fun refusesToApplyStaleDraftAfterAnImportedUpdate() {
        val s = store()
        val patch = install(s)
        s.saveDraft(patch, "log('draft based on first')")
        val updated = install(s, "log('updated')")
        fails("changed") { s.applyDraft(updated) }
        assertEquals("log('updated')", s.script(updated))
        assertTrue(s.hasDraft(updated))
    }

    @Test fun deletingInvalidPatchDoesNotFollowDirectorySymlink() {
        val s = store()
        val patch = install(s)
        val outside = temp.newFolder("saved-game")
        val save = File(outside, "save.dat").apply { writeText("keep this") }
        Files.createSymbolicLink(File(patch.dir, "outside").toPath(), outside.toPath())
        s.delete(patch)
        assertEquals("keep this", save.readText())
        assertFalse(patch.dir.exists())
    }

    @Test fun rejectsMalformedVersionFieldsInsteadOfDefaultingToLegacy() {
        val s = store()
        fails("unsupported") {
            s.import("bad.zip", archive("patch.json" to """{"schemaVersion":"invalid"}""", "patch.lua" to "log('ok')").inputStream())
        }
        fails("true or false") {
            s.import("bad.zip", archive("patch.json" to """{"enabled":"true"}""", "patch.lua" to "log('ok')").inputStream())
        }
        assertTrue(s.list().isEmpty())
    }

    @Test fun cannotDeleteAPatchOutsideTheGameRoot() {
        val s = store()
        val outside = temp.newFolder("other-game")
        val file = File(outside, "patch.lua").apply { writeText("keep this") }
        val forged = PatchStore.Patch(outside, "test", "Other", "", "1.0.0", false, null)
        fails("outside") { s.delete(forged) }
        assertEquals("keep this", file.readText())
    }

    @Test fun rejectsImplicitDirectoryCaseCollisions() {
        val s = store()
        fails("Duplicate") {
            s.import("bad.zip", archive("patch.lua" to "log('ok')", "assets/one.txt" to "a", "Assets/two.txt" to "b").inputStream())
        }
        assertTrue(s.list().isEmpty())
    }

    @Test fun generatedMetadataMustFitThePackageLimitBeforeInstallation() {
        val s = store(PatchStore.Limits(expandedBytes = 20, fileBytes = 1024))
        fails("size") { s.import("small.lua", "log('ok')".byteInputStream()) }
        assertTrue(s.list().isEmpty())
    }

    @Test fun sameLegacyFolderNameInDifferentGamesGetsDifferentIds() {
        val first = store()
        val second = PatchStore(File(temp.newFolder("second-game"), "patches"))
        for (s in listOf(first, second)) {
            val dir = File(s.root, "My patch").apply { mkdirs() }
            File(dir, "patch.lua").writeText("log('legacy')")
        }
        assertNotEquals(first.list().single().id, second.list().single().id)
    }

    @Test fun doesNotReplaceUnrelatedFileAtAnIncomingPatchId() {
        val s = store()
        s.root.mkdirs()
        val file = File(s.root, "test.patch").apply { writeText("keep this") }
        fails("destination") { install(s) }
        assertEquals("keep this", file.readText())
    }

    @Test fun rejectsDataHiddenInDirectoryEntries() {
        val s = store()
        fails("cannot contain") {
            s.import("bad.zip", archive("patch.lua" to "log('ok')", "assets/" to "not a folder").inputStream())
        }
        assertTrue(s.list().isEmpty())
    }

    @Test fun doesNotReplaceAnUnrelatedPatchFolderAtAnIncomingId() {
        val s = store()
        val dir = File(s.root, "test.patch").apply { mkdirs() }
        File(dir, "patch.lua").writeText("log('keep this legacy patch')")
        val existing = s.list().single()
        fails("destination") { install(s) }
        assertEquals(existing.id, s.list().single().id)
        assertEquals("log('keep this legacy patch')", s.script(existing))
        assertFalse(s.hasPrevious(existing))
    }

    @Test fun latestPreviousVersionDoesNotDependOnWallClockOrder() {
        val s = store()
        val first = install(s)
        val second = install(s, "log('second')")
        val history = File(temp.root, "patches-workspace/history/" + first.id)
        val oldBackup = history.listFiles()!!.single()
        assertTrue(oldBackup.renameTo(File(history, "9999999999999999999-future-clock")))
        val third = install(s, "log('third')")
        assertEquals(1, history.listFiles()!!.size)
        assertEquals("log('second')", s.script(s.restorePrevious(third)))
        assertEquals(second.id, third.id)
    }
}
