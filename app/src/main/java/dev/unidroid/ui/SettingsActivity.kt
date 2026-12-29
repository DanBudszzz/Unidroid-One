package dev.unidroid.ui

import android.app.Activity
import android.content.Intent
import android.os.Bundle
import android.widget.LinearLayout
import dev.unidroid.R
import dev.unidroid.hybrid.CompatibilityManager
import dev.unidroid.hybrid.HybridPrep
import dev.unidroid.patches.PatchStore
import dev.unidroid.player.LowEnd
import dev.unidroid.updates.Fixes
import dev.unidroid.ui.Look.at
import dev.unidroid.ui.Look.column
import dev.unidroid.ui.Look.heading
import dev.unidroid.ui.Look.icon
import dev.unidroid.ui.Look.muted
import dev.unidroid.ui.Look.night
import dev.unidroid.ui.Look.pad
import dev.unidroid.ui.Look.page
import dev.unidroid.ui.Look.row
import dev.unidroid.ui.Look.note
import dev.unidroid.ui.Look.pill
import dev.unidroid.ui.Look.sheet
import dev.unidroid.ui.Look.tell
import dev.unidroid.ui.Look.switchRow
import dev.unidroid.ui.Look.text

/** Everything that isn't about one game. */
class SettingsActivity : Screen() {
    override fun onResume() { super.onResume(); build(null, null); Look.background { low = runCatching { LowEndSheet.now(this, null) }.getOrNull(); val e = runCatching { engine() }.getOrNull(); val f = runCatching { fixes() }.getOrNull(); Look.onMain { if (!isDestroyed) build(e, f) } } }

    private fun engine() = HybridPrep.engines(this).list().let { l -> l.firstOrNull()?.let { "Unity ${it.unity}, built in" + if (l.size > 1) ", and ${l.size - 1} more" else "" } ?: "None inside" }
    private fun fixes() = PatchStore(CompatibilityManager.root(), compatibilityOnly = true).list().let { l -> if (l.isEmpty()) "None added" else "${l.count { it.enabled }} of ${l.size} on" }

    private var low: String? = null
    private fun build(engine: String?, fixes: String?) {
        val next = { icon(R.drawable.ic_next, getColor(R.color.muted)) }; fun go(c: Class<*>, edit: Intent.() -> Unit = {}) = startActivity(Intent(this, c).apply(edit))
        val ok = HybridPrep.hasFileAccess(); val version = version(this)
        page("Settings", column().apply {
            addView(if (ok) row(R.drawable.ic_folder, "Games folder", "${Games.HOME}\nGames from a ZIP are unpacked here. Unidroid finds others wherever they are.")
                else row(R.drawable.ic_warning, "Allow access to files", "Without it no game can be played.", next(), getColor(R.color.warn)) { Play.access(this@SettingsActivity, "Unidroid plays each game from its own folder on your phone. For that, Android asks you to allow access to files.") })
            addView(row(R.drawable.ic_tone, "Colours", Tone.of(this@SettingsActivity).let { if (it == Tone.PHONE) "Like the phone: ${if (night) "black" else "yellow"} now" else it.title }, next()) { Tone.ask(this@SettingsActivity) { build(engine, fixes) } })
            val fix = Fixes.current(this@SettingsActivity)
            addView(row(R.drawable.ic_fix, "Get fixes", if (fix == null) "Repairs for games, without a new app." else "Fix ${fix.number} of ${fix.date} is in use.", next()) { fixes(fix) { build(engine, fixes) } })
            addView(row(R.drawable.ic_download, "Updates", "$version is installed", next()) { go(UpdatesActivity::class.java) })
            addView(heading("Playing"))
            addView(row(R.drawable.ic_tune, "Low-end mode", low ?: "Less memory, faster drawing", next()) { LowEndSheet.ask(this@SettingsActivity, null) { onResume() } })
            addView(switchRow(R.drawable.ic_battery, "Save battery", "Games take it slowly while nothing on the screen moves.", LowEnd.rests(this@SettingsActivity)) { LowEnd.rest(this@SettingsActivity, it) })
            addView(heading("Help"))
            addView(row(R.drawable.ic_info, "What runs and what doesn't", null, next()) { runs() })
            addView(row(R.drawable.ic_check, "Tested games", runCatching { TestedActivity.list(this@SettingsActivity).count { it.how != TestedActivity.NOT } }.getOrNull()?.let { "$it games that ran" }, next()) { go(TestedActivity::class.java) })
            addView(row(R.drawable.ic_share, "Report a problem", "See and share what Unidroid wrote down.", next()) { go(ReportActivity::class.java) })
            addView(heading("For tinkerers"))
            addView(row(R.drawable.ic_edit, "Patches", fixes ?: "Your own, shared by all games", next()) { go(PatchesActivity::class.java) { putExtra(PatchesActivity.EXTRA_GLOBAL, true) } })
            addView(row(R.drawable.ic_engine, "Engines", engine ?: "Built in", next()) { go(EnginesActivity::class.java) })
            addView(heading("About"))
            addView(row(R.drawable.ic_text, "Licences", "The open-source parts inside Unidroid.", next()) { go(LicencesActivity::class.java) })
            addView(muted("Unidroid $version").pad(20, 16, 20, 0))
        })
    }

    private fun fixes(now: Fixes.Fix?, then: () -> Unit) = sheet("Fixes") { s ->
        addView(muted("When a game needs a repair, it often fits into one small file. Unidroid gets it from its public page on GitHub and checks its signature. Nothing about your phone or your games is sent.").pad(24, 0, 24, 8))
        if (now != null) { addView(text("Fix ${now.number}, ${now.date}", Look.Type.ITEM).pad(24, 8, 24, 0)); addView(muted(now.repairs.joinToString("\n") { "•  $it" }).pad(24, 4, 24, 8)) }
        addView(switchRow(0, "Get them by themselves", "Looks once a day.", Fixes.byItself(this@SettingsActivity)) { Fixes.byItself(this@SettingsActivity, it) }.pad(24, 8, 24, 8))
        addView(pill("Look for fixes now", R.drawable.ic_fix) { s.close(); note("Looking for fixes"); Look.background { val r = runCatching { Fixes.get(this@SettingsActivity) }
            Look.onMain { if (!isDestroyed) r.onSuccess { f -> then(); if (f == null) tell("Everything is up to date", "There is no newer fix for this version of Unidroid.") else tell("Fix ${f.number} is in use", f.repairs.joinToString("\n") { "•  $it" } + "\n\nIt counts from the next start of a game.") }.onFailure { tell("No fixes right now", Look.why(it)) } } } }.at(l = 24, r = 24, t = 8))
        if (now != null) addView(pill("Take this fix back", kind = Look.Kind.PLAIN) { s.close(); Fixes.byItself(this@SettingsActivity, false); Fixes.takeBack(this@SettingsActivity); then(); note("The app's own files are in use again") }.at(l = 24, r = 24, t = 4))
    }.let { }

    private fun runs() = sheet("What runs and what doesn't") { s ->
        fun part(icon: Int, tint: Int, title: String, words: String) = addView(row(icon, title, words, tint = getColor(tint)))
        part(R.drawable.ic_check, R.color.ok, "Runs", "Unity games for Windows from Unity 5.5 to Unity 6, with a “Managed” folder inside their “_Data” folder.")
        part(R.drawable.ic_info, R.color.warn, "Runs with gaps", "Sound made with FMOD Studio, Wwise or CRIWARE plays without effects such as echo. Movies played with CRIWARE or AVPro Video are skipped. Linux and Mac versions may lack parts of the picture.")
        part(R.drawable.ic_close, R.color.bad, "Doesn't run", "IL2CPP games (with a “GameAssembly.dll”), Unity 5.4 and older, and games that need an online login or copy protection.")
    }

    companion object { fun version(a: Activity): String = runCatching { a.packageManager.getPackageInfo(a.packageName, 0).versionName }.getOrNull() ?: "Unknown version" }
}
