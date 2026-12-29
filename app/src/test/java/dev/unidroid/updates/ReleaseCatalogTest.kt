package dev.unidroid.updates

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.security.MessageDigest
import java.util.concurrent.CancellationException

class ReleaseCatalogTest {
    private fun asset(name: String, release: String = "runners", id: Long = 1, bytes: ByteArray = byteArrayOf(1)) =
        ReleaseCatalog.Asset(id, name, bytes.size.toLong(), id * 1000, release,
            "sha256:" + MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it.toInt() and 255) })
    private fun catalog(vararg entries: Pair<String, JSONObject>) = JSONObject().put("schemaVersion", 1)
        .put("assets", JSONObject().apply { entries.forEach { (name, value) -> put(name, value) } })
    private fun rejects(action: () -> Unit) {
        try { action(); fail("Expected rejection") } catch (_: IllegalArgumentException) { }
    }

    @Test fun excludesBrokenWithdrawnAndUnknownStatusEvenWhenOnlyBuild() {
        val old = asset("unidroid-runner-unity-2021.3-old.apk")
        val pack = asset("fix-v2.zip", "compatibility-packs", 2)
        val legacy = JSONObject().put("assets", JSONObject().put(old.name, JSONObject().put("status", "broken")))
        for (status in listOf("withdrawn", "broken", "future-status")) {
            val metadata = catalog("compatibility-packs/${pack.name}" to JSONObject().put("status", status))
            assertTrue(ReleaseCatalog.entries(listOf(old, pack), legacy, metadata).isEmpty())
        }
    }

    @Test fun usesMetadataForExactCompatibilityWithoutPromisingAllGames() {
        val a = asset("unidroid-runner-unity-2019.4-20261106-0159.apk")
        val metadata = catalog("runners/${a.name}" to JSONObject().put("status", "experimental")
            .put("title", "Unity 2019.4.40f1").put("engines", JSONArray().put("2019.4.40f1"))
            .put("games", JSONArray().put("DDLC Plus")))
        val item = ReleaseCatalog.entries(listOf(a), null, metadata).single()
        assertEquals("dev.unidroid.runner.u2019_4", item.packageName)
        assertEquals(listOf("2019.4.40f1"), item.engines)
        assertTrue(item.compatibility.contains("DDLC Plus"))
        assertFalse(item.verified)
        assertFalse(item.compatibility.contains("any game"))
    }

    @Test fun picksLatestNumericPackVersionAndRetainsHistory() {
        val items = ReleaseCatalog.entries(listOf(asset("controls-v2.zip", "compatibility-packs"),
            asset("controls-v10.zip", "compatibility-packs", 2), asset("other-v1.zip", "compatibility-packs", 3)), null, null)
        val groups = ReleaseCatalog.groups(items, ReleaseCatalog.Kind.PACK)
        assertEquals(2, groups.size)
        val controls = groups.first { it.first().group == "controls" }
        assertEquals(listOf(10, 2), controls.map { it.version })
    }

    @Test fun prefersWorkingRunnerAndDoesNotDiscardExperimentalHistory() {
        val a = asset("unidroid-runner-unity-2021.3-20261106-0159.apk")
        val b = asset("unidroid-runner-unity-2021.3-20261108-0159.apk", id = 2)
        val status = JSONObject().put("assets", JSONObject().put(a.name, JSONObject().put("status", "working")))
        val group = ReleaseCatalog.groups(ReleaseCatalog.entries(listOf(a, b), status, null), ReleaseCatalog.Kind.RUNNER).single()
        assertEquals(a, group.first().asset); assertEquals(2, group.size)
    }

    @Test fun findsNewLiteReleaseWhenFullIsNotPublished() {
        val files = listOf(asset("unidroid-alpha-31-lite.apk", "alpha-31"),
            asset("unidroid-alpha-28-full.apk", "alpha-28", 2), asset("unidroid-alpha-28-lite.apk", "alpha-28", 3))
        val entries = ReleaseCatalog.entries(files, null, null)
        for (flavor in listOf("lite", "full")) {
            val apps = ReleaseCatalog.newestApps(entries, flavor)
            assertEquals(31, apps.first().version)
            assertEquals(2, apps.size)
            assertTrue(apps[1].asset.name.endsWith("-$flavor.apk"))
        }
    }

    @Test fun unavailableRunnerHasNoDownloadAndBoundsItsNotes() {
        val note = JSONObject().put("title", "Samurai Vandalism").put("engine", "2018.3.14f1")
            .put("note", "Use your local game-specific runner.")
        val catalog = JSONObject().put("schemaVersion", 1).put("unavailableRunners", JSONArray().put(note))
        assertTrue(ReleaseCatalog.entries(emptyList(), null, catalog).isEmpty())
        assertEquals("Samurai Vandalism", ReleaseCatalog.unavailableRunners(catalog).single().title)
        note.put("note", "x".repeat(1601))
        rejects { ReleaseCatalog.unavailableRunners(catalog) }
    }

    @Test fun refusesUnverifiedNamesAndUnexpectedCatalogSchema() {
        val good = asset("fix-v1.zip", "compatibility-packs")
        for (a in listOf(good.copy(name = "../fix.zip"), good.copy(name = "folder/fix.zip"),
            good.copy(digest = ""), good.copy(size = 0), good.copy(id = -1))) {
            assertFalse(ReleaseCatalog.validDownload(a))
            assertTrue(ReleaseCatalog.entries(listOf(a), null, null).isEmpty())
        }
        rejects { ReleaseCatalog.entries(listOf(good), null, JSONObject().put("schemaVersion", 99)) }
    }

    @Test fun validatesEntireStreamAndRejectsTruncationCorruptionAndExtraBytes() {
        val bytes = "a real downloaded payload".toByteArray()
        val a = asset("payload.apk", bytes = bytes)
        val output = ByteArrayOutputStream()
        VerifiedDownload.copy(bytes.inputStream(), output, a)
        assertArrayEquals(bytes, output.toByteArray())
        for (bad in listOf(bytes.copyOf(bytes.size - 1), bytes + byteArrayOf(0), ByteArray(bytes.size) { 0 })) {
            rejects { VerifiedDownload.copy(bad.inputStream(), ByteArrayOutputStream(), a) }
        }
    }

    @Test fun cancellingDoesNotReportACompletedDownload() {
        val a = asset("payload.apk")
        var progress = false
        try {
            VerifiedDownload.copy(byteArrayOf(1).inputStream(), ByteArrayOutputStream(), a, { true }) { _, _ -> progress = true }
            fail("Expected cancellation")
        } catch (_: CancellationException) { }
        assertFalse(progress)
    }
}
