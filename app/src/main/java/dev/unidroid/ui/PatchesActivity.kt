package dev.unidroid.ui

import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.provider.OpenableColumns
import android.text.InputType
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.Switch
import dev.unidroid.R
import dev.unidroid.hybrid.HybridPrep
import dev.unidroid.library.GameEntry
import dev.unidroid.library.GameLibrary
import dev.unidroid.patches.PatchStore
import dev.unidroid.ui.Look.ask
import dev.unidroid.ui.Look.column
import dev.unidroid.ui.Look.dp
import dev.unidroid.ui.Look.iconButton
import dev.unidroid.ui.Look.muted
import dev.unidroid.ui.Look.note
import dev.unidroid.ui.Look.pad
import dev.unidroid.ui.Look.page
import dev.unidroid.ui.Look.row
import dev.unidroid.ui.Look.sheet
import dev.unidroid.ui.Look.switchRow
import dev.unidroid.ui.Look.tell
import java.io.File
import java.util.UUID

/** Fixes for one game, or (global) those shared by all. Only what is applied and switched on reaches a game. */
class PatchesActivity : Screen() {
    private lateinit var game: GameEntry
    private lateinit var store: PatchStore
    private val global get() = intent.getBooleanExtra(EXTRA_GLOBAL, false)
    private var renderRequest = 0
    private data class DisplayPatch(val patch: PatchStore.Patch, val draft: Boolean, val previous: Boolean)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (!global) game = GameLibrary.get(this).get(intent.getStringExtra(EXTRA_ID) ?: "") ?: run { finish(); return }
        try { store = PatchStore(if (global) dev.unidroid.hybrid.CompatibilityManager.root() else patchesDir(this, game), compatibilityOnly = global) }
        catch (e: Exception) { tell("The patches can't be read", Look.why(e)) { finish() } }
    }

    override fun onResume() { super.onResume(); if (::store.isInitialized) render() }

    private fun render() {
        val request = ++renderRequest
        Look.background {
            val result = runCatching { store.list().map { DisplayPatch(it, store.hasDraft(it), store.hasPrevious(it)) } }
            Look.onMain { if (!isDestroyed && !isFinishing && request == renderRequest) result.onSuccess { renderList(it) }.onFailure { tell("The patches can't be read", Look.why(it)) } }
        }
    }

    private fun renderList(list: List<DisplayPatch>) {
        page(if (global) "Patches" else "Patches for this game", column().apply {
            addView(muted(if (global) "Shared by all games they fit. Most games need none." else "Only for ${game.title}. Most games need none. A change counts from the next start.").pad(20, 4, 20, 12))
            list.forEach { (p, draft, previous) ->
                addView(switchRow(0, p.name, listOfNotNull(p.description.takeIf { it.isNotBlank() }, "Version ${p.version}", p.problem, if (draft) "There is a draft that isn't applied yet." else null).joinToString("\n"), p.enabled, p.problem == null) { on -> change(if (on) "On from the next start" else "Off from the next start") { store.setEnabled(p, on) } }
                    .apply { addView(iconButton(R.drawable.ic_more, "More for ${p.name}") { patchActions(p, draft, previous) }, childCount) })
            }
            if (list.isEmpty()) addView(muted("None added yet.").pad(20, 8, 20, 16))
            addView(row(R.drawable.ic_zip, "Add from a file", "A fix is a ZIP or a Lua file. It starts switched off.") { pick() })
            if (global) addView(row(R.drawable.ic_download, "Look for patches online") { startActivity(Intent(this@PatchesActivity, UpdatesActivity::class.java).putExtra(UpdatesActivity.EXTRA_SECTION, "PACK")) })
            else {
                addView(row(R.drawable.ic_edit, "Write one in Lua") { newPatch() })
                addView(row(R.drawable.ic_fix, "Patches shared by all games") { startActivity(Intent(this@PatchesActivity, PatchesActivity::class.java).putExtra(EXTRA_GLOBAL, true)) })
                if (dev.unidroid.patches.PreparedStore(HybridPrep.dir(this@PatchesActivity, game)).hasPrevious()) addView(row(R.drawable.ic_refresh, "Go back to the conversion before", "If the game got worse after converting it again.") {
                    runCatching { HybridPrep.rollbackPrepared(this@PatchesActivity, game) }.onSuccess { note("The conversion before is used again") }.onFailure { tell("That didn't work", Look.why(it)) } })
            }
        })
    }

    private fun details(p: PatchStore.Patch) {
        val result = runCatching {
            val meta = org.json.JSONObject(File(p.dir, "patch.json").readText())
            val lines = arrayListOf(p.description, "Version ${p.version}", "ID: ${p.id}")
            meta.optJSONObject("target")?.let { target ->
                lines.add("Unity ${target.optString("unity")}")
                lines.add(if (target.optString("gameSha256").isBlank()) "Scope: games matching the engine and requirements" else "Scope: one matching game build")
            }
            for ((key, label) in listOf("requires" to "Requirements", "conflicts" to "Cannot enable alongside")) {
                meta.optJSONArray(key)?.let { values ->
                    if (values.length() > 0) lines.add(label + ": " + (0 until values.length()).joinToString { values.getString(it) })
                }
            }
            meta.optJSONArray("dependencies")?.let { dependencies ->
                if (dependencies.length() > 0) lines.add("Dependencies: " + (0 until dependencies.length()).joinToString {
                    dependencies.getJSONObject(it).let { d -> d.getString("id") + " " + d.getString("version") }
                })
            }
            p.problem?.let { lines.add("Needs attention: $it") }
            lines.filter { it.isNotBlank() }.joinToString("\n\n")
        }
        tell(p.name, result.getOrElse { p.problem ?: Look.why(it) })
    }

    private fun patchActions(p: PatchStore.Patch, hasDraft: Boolean, hasPrevious: Boolean) = sheet(p.name) { s ->
        fun entry(icon: Int, title: String, tint: Int = getColor(R.color.text), action: () -> Unit) = addView(row(icon, title, tint = tint) { s.close(); action() })
        entry(R.drawable.ic_info, "Details") { details(p) }
        if (p.problem == null) {
            if (File(p.dir, "patch.lua").isFile) entry(R.drawable.ic_edit, "Edit the Lua draft") { edit(p) }
            if (hasDraft) entry(R.drawable.ic_check, "Apply the draft") { change("Applied, and switched off until you turn it on") { store.applyDraft(p) } }
            if (hasPrevious) entry(R.drawable.ic_refresh, "Back to the version before") { change("The version before is back, switched off") { store.restorePrevious(p) } }
            entry(R.drawable.ic_share, "Share") { share(p) }
            entry(R.drawable.ic_edit, "Rename") { rename(p) }
        }
        entry(R.drawable.ic_trash, "Delete", getColor(R.color.bad)) { delete(p) }
    }

    private fun change(done: String, action: () -> Any?) = Look.background {
        val r = runCatching { action() }; Look.onMain { if (!isDestroyed) { render(); r.onSuccess { note(done) }.onFailure { tell("That didn't work", Look.why(it)) } } }
    }

    private fun input(value: String, multiline: Boolean = false) = EditText(this).apply {
        setText(value)
        if (multiline) {
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
            typeface = android.graphics.Typeface.MONOSPACE
            textSize = 12f
            minLines = 12
            gravity = android.view.Gravity.TOP
        }
    }

    private fun wrap(vararg views: android.view.View) = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        pad(20, 8, 20, 0)
        views.forEach { addView(it) }
    }

    private fun rename(p: PatchStore.Patch) {
        val name = input(p.name)
        val description = input(p.description).apply { hint = "Description" }
        AlertDialog.Builder(this).setTitle("Rename").setView(wrap(name, description))
            .setPositiveButton("Save") { _, _ ->
                change("Saved") { store.rename(p, name.text.toString(), description.text.toString()) }
            }.setNegativeButton("Cancel", null).show()
    }

    private fun edit(p: PatchStore.Patch) = Look.background {
        val r = runCatching { store.draft(p) ?: store.script(p) }
        Look.onMain { if (!isDestroyed) r.onSuccess { original ->
            val code = input(original, multiline = true)
            AlertDialog.Builder(this).setTitle(p.name).setView(wrap(muted("Saving a draft doesn't change what is applied."), code)).setPositiveButton("Save draft") { _, _ -> change("Draft saved") { store.saveDraft(p, code.text.toString()) } }.setNegativeButton("Cancel", null).show()
        }.onFailure { tell("The draft can't be opened", Look.why(it)) } }
    }

    private fun delete(p: PatchStore.Patch) = ask("Delete ${p.name}?", "Its draft and its version before go with it.", "Delete", danger = true) { change("Deleted") { store.delete(p) } }

    private fun newPatch() {
        val name = input("My fix")
        AlertDialog.Builder(this).setTitle("Name of the fix").setView(wrap(name))
            .setPositiveButton("Create") { _, _ -> change("Created, switched off") { store.create(name.text.toString().trim(), TEMPLATE) } }
            .setNegativeButton("Cancel", null).show()
    }

    private fun pick() {
        startActivityForResult(Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("*/*"), REQ_IMPORT)
    }

    @Deprecated("Framework-only app")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode != REQ_IMPORT || resultCode != RESULT_OK) return
        val uri = data?.data ?: return
        change("Added, switched off until you turn it on") {
            val name = displayName(uri)
            contentResolver.openInputStream(uri)?.use { store.import(name, it) } ?: error("The file can't be opened")
        }
    }

    private fun displayName(uri: Uri): String =
        contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use {
            if (it.moveToFirst()) it.getString(0) else null
        } ?: uri.lastPathSegment ?: "patch"

    private fun share(p: PatchStore.Patch) = Look.background {
        val r = runCatching {
            val dir = File(cacheDir, "patch-exports").apply { mkdirs() }
            dir.listFiles().orEmpty().filter { it.isFile && System.currentTimeMillis() - it.lastModified() > 24L * 60 * 60 * 1000 }.forEach { it.delete() }
            val name = p.name.replace(Regex("[^A-Za-z0-9._-]"), "_").take(70).ifBlank { "fix" }
            val file = File(dir, name + "-" + UUID.randomUUID().toString().take(8) + ".zip")
            try { file.outputStream().use { store.export(p, it) }; file } catch (e: Exception) { file.delete(); throw e }
        }
        Look.onMain { if (!isDestroyed) r.onSuccess { ReportActivity.sendZip(this, it, "Share fix") }.onFailure { tell("The fix can't be shared", Look.why(it)) } }
    }

    companion object {
        const val EXTRA_ID = "id"
        const val EXTRA_GLOBAL = "globalCompatibility"
        private const val REQ_IMPORT = 41
        fun patchesDir(activity: Activity, g: GameEntry) = File(HybridPrep.dir(activity, g), "patches")

        fun summary(activity: Activity, g: GameEntry): String = runCatching {
            val list = PatchStore(patchesDir(activity, g)).list()
            if (list.isEmpty()) "None added" else "${list.count { it.enabled }} of ${list.size} on"
        }.getOrDefault("Need your attention")

        val TEMPLATE = """
            -- Save a draft, apply it, enable this patch, then restart the game.
            -- These hooks target supported methods in the game's own assemblies.
            -- before("Type::Method", function(self, ...) end)
            -- replace("Type::Method", function(self, ...) return value end)
            -- after("Type::Method", function(self, result, ...) end)
            -- returns("Type::Method", value) / skip("Type::Method")
            -- onScene("*", function(name) end)
            -- find("Root/Child") / disable("Root/Child")
            -- shader("Game/Shader", "Unidroid/Crossfade", { _GameProp = "_Progress" })
            -- get(obj, "field") / set(obj, "field", value) / call(obj, "Method", ...)
            -- setting("Reports", true) / ignoreController("Name") / log(...)

            log("hello from " .. patchName)
        """.trimIndent()
    }
}
