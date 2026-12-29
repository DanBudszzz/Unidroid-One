package dev.unidroid.ui

import android.app.Activity
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import dev.unidroid.AppLog
import dev.unidroid.R
import dev.unidroid.hybrid.HybridPrep
import dev.unidroid.runtime.EngineModuleStore
import dev.unidroid.ui.Look.column
import dev.unidroid.ui.Look.iconButton
import dev.unidroid.ui.Look.muted
import dev.unidroid.ui.Look.note
import dev.unidroid.ui.Look.pad
import dev.unidroid.ui.Look.page
import dev.unidroid.ui.Look.row
import dev.unidroid.ui.Look.tell
import java.io.File

/** The engine inside, and any others someone added. */
class EnginesActivity : Screen() {
    override fun onCreate(savedInstanceState: Bundle?) { super.onCreate(savedInstanceState); build() }

    private fun build() {
        val all = runCatching { HybridPrep.engines(this).list() }.getOrDefault(emptyList())
        page("Engines", column().apply {
            addView(muted("Unidroid has one engine inside and fits every game to it. You need nothing here. An engine you add is used for games of exactly its Unity version, or when you choose it on a game's page.").pad(20, 4, 20, 12))
            all.forEachIndexed { i, m -> addView(row(R.drawable.ic_engine, "Unity ${m.unity}", (if (i == all.size - 1) "Built in" else "Added") + ", ${Look.size(m.apk.length())}, ${m.sha256.take(8)}")) }
        }, iconButton(R.drawable.ic_add, "Add an engine") { @Suppress("DEPRECATION") startActivityForResult(Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("*/*").putExtra(Intent.EXTRA_MIME_TYPES, arrayOf("application/vnd.android.package-archive", "application/zip", "application/octet-stream")), 10) })
    }

    @Deprecated("Framework-only app")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) { super.onActivityResult(requestCode, resultCode, data); if (requestCode == 10 && resultCode == RESULT_OK) data?.data?.let { add(it) } }

    private fun add(uri: Uri) {
        note("Reading the engine")
        Look.background {
            val tmp = File(cacheDir, "engine-${System.nanoTime()}.apk")
            val r = runCatching { contentResolver.openInputStream(uri)!!.use { EngineModuleStore.copyBounded(it, tmp) }; require(EngineModuleStore.isBackend(tmp)) { "This file isn't an engine for Unidroid. Engines are APK files made with tools/engine-modules." }; HybridPrep.engines(this).importApk(tmp) }
            tmp.delete(); Look.onMain { if (!isDestroyed) { r.onSuccess { build(); note("Unity ${it.unity} added") }.onFailure { AppLog.e("Engine", "add", it); tell("The engine was not added", Look.why(it)) } } }
        }
    }
}
