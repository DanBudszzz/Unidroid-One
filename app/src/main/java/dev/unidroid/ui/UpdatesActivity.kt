package dev.unidroid.ui

import android.app.Activity
import android.app.AlertDialog
import android.content.Context
import android.content.Intent
import android.view.View
import android.net.Uri
import android.os.Bundle
import android.text.InputType
import android.widget.EditText
import android.widget.LinearLayout
import dev.unidroid.R
import dev.unidroid.hybrid.CompatibilityManager
import dev.unidroid.hybrid.HybridPrep
import dev.unidroid.runtime.EngineModuleStore
import dev.unidroid.patches.PatchStore
import dev.unidroid.updates.Fixes
import dev.unidroid.updates.GitHubDownloads
import dev.unidroid.updates.ReleaseCatalog
import dev.unidroid.updates.ReleaseCatalog.Entry
import dev.unidroid.updates.ReleaseCatalog.Kind
import dev.unidroid.ui.Look.at
import dev.unidroid.ui.Look.column
import dev.unidroid.ui.Look.dp
import dev.unidroid.ui.Look.iconButton
import dev.unidroid.ui.Look.line
import dev.unidroid.ui.Look.muted
import dev.unidroid.ui.Look.note
import dev.unidroid.ui.Look.pad
import dev.unidroid.ui.Look.page
import dev.unidroid.ui.Look.pill
import dev.unidroid.ui.Look.row
import dev.unidroid.ui.Look.sheet
import dev.unidroid.ui.Look.tell
import dev.unidroid.ui.Look.text
import java.io.File
import java.util.concurrent.CancellationException

/** New versions of the app, fixes and engines from the owner's releases, each checked against its published fingerprint. */
class UpdatesActivity : Screen() {
    private var selected = Kind.APP
    private var entries: List<Entry>? = null
    private var installedPacks: Map<String, String> = emptyMap()
    private val expanded = HashSet<String>()
    private var pendingInstall: Pair<Entry, File>? = null
    private var refreshing = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        selected = runCatching { Kind.valueOf(savedInstanceState?.getString("section")
            ?: intent.getStringExtra(EXTRA_SECTION) ?: Kind.APP.name) }.getOrDefault(Kind.APP)
        savedInstanceState?.getStringArrayList("expanded")?.let { expanded.addAll(it) }
        render()
        if (open(this)) refresh()
    }
    override fun onSaveInstanceState(outState: Bundle) {
        outState.putString("section", selected.name)
        outState.putStringArrayList("expanded", ArrayList(expanded))
        super.onSaveInstanceState(outState)
    }
    override fun onResume() {
        super.onResume()
        if (android.os.Build.VERSION.SDK_INT >= 26 && packageManager.canRequestPackageInstalls()) {
            pendingInstall?.let { (entry, file) -> pendingInstall = null; launchInstaller(entry, file) }
        }
    }

    private fun render(error: String? = null) {
        val connected = open(this); val all = entries
        page("Updates", column().apply {
            if (!connected) {
                addView(text("Connect to GitHub", Look.Type.TITLE).pad(20, 8, 20, 4))
                addView(muted("New versions are kept in a private place there (${repo(this@UpdatesActivity)}). Unidroid needs a key that may read it.").pad(20, 0, 20, 16))
                addView(pill("Enter the key", height = 56) { askToken() }.at(l = 20, r = 20))
                return@apply
            }
            addView(tabs())
            if (refreshing) addView(Bar(this@UpdatesActivity, getColor(R.color.ink), getColor(R.color.tonal)).at(h = 6, l = 20, t = 24, r = 20, b = 8))
            if (error != null) { addView(row(R.drawable.ic_warning, "GitHub can't be reached", error)); addView(pill("Try again", R.drawable.ic_refresh, Look.Kind.SOFT) { refresh() }.at(l = 20, r = 20, t = 8)) }
            if (all != null) when (selected) { Kind.APP -> appSection(this, all); else -> downloadGroups(this, all, selected) }
        }, if (connected) line(iconButton(R.drawable.ic_refresh, "Look again") { refresh() }, iconButton(R.drawable.ic_more, "Connection") { askToken() }) else null)
    }

    private fun tabs(): LinearLayout = line(*listOf(Kind.APP to "Unidroid", Kind.PACK to "Patches", Kind.RUNNER to "Engines").map { (kind, label) ->
        val on = selected == kind
        pill(label, kind = if (on) Look.Kind.MAIN else Look.Kind.PLAIN) { selected = kind; render() }.apply { isSelected = on; contentDescription = if (on) "$label, selected" else label }.at(0, 48, 1f)
    }.toTypedArray()).apply { background = Look.shape(getColor(R.color.tonal), dp(24).toFloat()) }.at(l = 20, t = 4, r = 20, b = 12)

    private fun appSection(page: LinearLayout, all: List<Entry>) {
        val version = SettingsActivity.version(this); val installed = version.removePrefix("Alpha ").substringBefore(' ').toIntOrNull() ?: 0
        val apps = ReleaseCatalog.newestApps(all, "lite"); val newest = apps.firstOrNull()
        if (newest != null && newest.version > installed) { page.addView(muted("$version is installed. A newer one is there.").pad(20, 8, 20, 0)); page.addView(download(newest, true)) }
        else page.addView(row(R.drawable.ic_check, "You have the newest version", version, tint = getColor(R.color.ok)))
        history(page, "app", apps.filter { it !== newest || newest.version <= installed }.take(10))
    }

    private fun downloadGroups(page: LinearLayout, all: List<Entry>, kind: Kind) {
        page.addView(muted(if (kind == Kind.PACK) "Patches start switched off. You turn them on under Settings, Patches." else "Your games run on the engine inside. These are for trying another one.").pad(20, 8, 20, 4))
        val groups = ReleaseCatalog.groups(all, kind); if (groups.isEmpty()) page.addView(muted("Nothing there yet.").pad(20, 12, 20, 12))
        for (g in groups) { page.addView(download(g.first(), false)); history(page, kind.name + "/" + g.first().group, g.drop(1).take(12)) }
    }

    private fun history(page: LinearLayout, key: String, older: List<Entry>) {
        if (older.isEmpty()) return
        page.addView(pill(if (key in expanded) "Hide older versions" else "Older versions (${older.size})", kind = Look.Kind.PLAIN) { if (!expanded.add(key)) expanded.remove(key); render() }.at(l = 12, r = 12))
        if (key in expanded) older.forEach { page.addView(download(it, false)) }
    }

    private fun download(entry: Entry, main: Boolean): View {
        val here = if (entry.kind == Kind.PACK) installedPacks[entry.packId] else null
        val words = listOfNotNull(entry.note.takeIf { it.isNotBlank() }, entry.compatibility.takeIf { entry.kind != Kind.APP }, listOfNotNull(Look.size(entry.asset.size), when (entry.status) { "working" -> "tried on a phone"; "untested" -> "not tried yet"; else -> "experimental" }, here?.let { "version $it is here" }).joinToString(", ")).joinToString("\n")
        return if (main) column(text(entry.title, Look.Type.TITLE), muted(words).at(t = 4), pill("Download", R.drawable.ic_download, height = 56) { download(entry) }.at(t = 16)).pad(20, 16, 20, 16)
            else row(0, entry.title, words, iconButton(R.drawable.ic_download, "Download ${entry.title}") { download(entry) })
    }

    private fun refresh() {
        if (refreshing) return; if (!open(this)) { askToken(); return }
        refreshing = true; render()
        Look.background {
            val r = runCatching { GitHubDownloads(repo(this), token(this)) { isDestroyed }.catalog() to runCatching { PatchStore(CompatibilityManager.root(), compatibilityOnly = true).list().associate { it.id to it.version } }.getOrDefault(emptyMap()) }
            Look.onMain { refreshing = false; if (!isDestroyed) r.onSuccess { (d, installed) -> entries = d.entries; installedPacks = installed; render() }.onFailure { if (it !is CancellationException) render(Look.why(it)) } }
        }
    }

    private fun download(entry: Entry) {
        var stop = false; val bar = Bar(this, getColor(R.color.ink), getColor(R.color.tonal)); val step = muted("Starting")
        val s = sheet(entry.title, held = true) { addView(bar.at(h = 6, l = 24, t = 12, r = 24, b = 12)); addView(step.pad(24, 0, 24, 12)); addView(pill("Cancel", kind = Look.Kind.SOFT) { stop = true }.at(l = 24, r = 24)) }
        Look.background {
            val r = runCatching {
                val file = GitHubDownloads(repo(this), token(this)) { stop || isDestroyed }.download(entry.asset, File(cacheDir, "updates")) { done, total -> Look.onMain { bar.share = done.toFloat() / total; step.text = "${Look.size(done)} of ${Look.size(total)}" } }
                when (entry.kind) {
                    Kind.APP -> file
                    Kind.PACK -> file.inputStream().use { PatchStore(CompatibilityManager.root(), compatibilityOnly = true).import(file.name, it, entry.packId.takeIf(String::isNotBlank)) }
                    Kind.RUNNER -> { require(EngineModuleStore.isBackend(file)) { "This one is a separate app for older versions of Unidroid. The engine inside replaces it." }; HybridPrep.engines(this).importApk(file) }
                }
            }
            Look.onMain { s.close(); if (!isDestroyed) r.onSuccess { when (it) {
                is File -> launchInstaller(entry, it)
                is PatchStore.Patch -> { installedPacks = installedPacks + (it.id to it.version); render(); note("${it.name} added, switched off", "Patches") { startActivity(Intent(this, PatchesActivity::class.java).putExtra(PatchesActivity.EXTRA_GLOBAL, true)) } }
                else -> note("Engine added", "Engines") { startActivity(Intent(this, EnginesActivity::class.java)) }
            } }.onFailure { if (it !is CancellationException && !stop) tell("The download didn't work", Look.why(it)) } }
        }
    }

    private fun launchInstaller(entry: Entry, file: File) {
        runCatching {
            require(file.isFile) { "The cached download is no longer available. Download it again." }
            val info = packageManager.getPackageArchiveInfo(file.path, 0) ?: error("This file is not a valid APK")
            require(info.packageName == entry.packageName) { "The APK package does not match this download" }
            if (android.os.Build.VERSION.SDK_INT >= 26 && !packageManager.canRequestPackageInstalls()) {
                pendingInstall = entry to file
                startActivity(Intent(android.provider.Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:$packageName")))
            } else {
                startActivity(Intent(Intent.ACTION_VIEW).setDataAndType(ApkProvider.uri(this, file.name), "application/vnd.android.package-archive")
                    .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION))
            }
        }.onFailure { tell("Android's installer didn't open", Look.why(it)) }
    }

    private fun askToken() {
        val input = EditText(this).apply { hint = "Key (fine-grained token)"; inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD; setText(token(this@UpdatesActivity) ?: "") }
        AlertDialog.Builder(this).setTitle("Connection to GitHub").setMessage("A fine-grained token for ${repo(this)} that may only read its contents. It stays on this phone. Empty the field to disconnect.")
            .setView(LinearLayout(this).apply { pad(20, 8, 20, 0); addView(input, LinearLayout.LayoutParams(-1, -2)) }).setPositiveButton("Save") { _, _ ->
                prefs(this).edit().putString("token", input.text.toString().trim().ifEmpty { null }).apply(); entries = null; render(); if (open(this)) refresh()
            }.setNegativeButton("Cancel", null).show()
    }
    companion object {
        /** Where this build looks for new versions (AndroidManifest.xml). The public place needs no key. */
        fun repo(c: Context): String = runCatching { c.packageManager.getApplicationInfo(c.packageName, android.content.pm.PackageManager.GET_META_DATA).metaData?.getString("dev.unidroid.updates") }.getOrNull() ?: Fixes.REPO
        private fun open(c: Context) = token(c) != null || repo(c) == Fixes.REPO
        const val EXTRA_SECTION = "download_section"
        private fun prefs(c: Context) = c.getSharedPreferences("updates", Context.MODE_PRIVATE)
        fun token(c: Context): String? = prefs(c).getString("token", null)
    }
}

/** Only verified APK files inside the update cache can be shared with the installer. */
class ApkProvider : android.content.ContentProvider() {
    override fun onCreate() = true
    override fun getType(uri: Uri) = "application/vnd.android.package-archive"
    private fun file(uri: Uri): File {
        val name = uri.lastPathSegment ?: error("Missing file")
        require(name.matches(Regex("[A-Za-z0-9][A-Za-z0-9._-]{0,179}\\.apk"))) { "Invalid APK name" }
        val root = File(context!!.cacheDir, "updates").canonicalFile
        return File(root, name).canonicalFile.also { require(it.parentFile == root && it.isFile) { "No such download" } }
    }
    override fun openFile(uri: Uri, mode: String): android.os.ParcelFileDescriptor {
        require(mode == "r") { "Downloads are read-only" }
        return android.os.ParcelFileDescriptor.open(file(uri), android.os.ParcelFileDescriptor.MODE_READ_ONLY)
    }
    override fun query(uri: Uri, p: Array<String>?, s: String?, a: Array<String>?, o: String?): android.database.Cursor {
        val f = file(uri)
        return android.database.MatrixCursor(arrayOf(android.provider.OpenableColumns.DISPLAY_NAME, android.provider.OpenableColumns.SIZE))
            .apply { addRow(arrayOf<Any>(f.name, f.length())) }
    }
    override fun insert(uri: Uri, values: android.content.ContentValues?): Uri? = null
    override fun delete(uri: Uri, s: String?, a: Array<String>?) = 0
    override fun update(uri: Uri, v: android.content.ContentValues?, s: String?, a: Array<String>?) = 0
    companion object {
        fun uri(c: Context, name: String): Uri = Uri.Builder().scheme("content").authority("${c.packageName}.apks").appendPath(name).build()
    }
}
