package dev.unidroid.ui

import android.app.Activity
import dev.unidroid.R
import dev.unidroid.library.GameEntry
import dev.unidroid.library.GameLibrary
import dev.unidroid.hybrid.HybridPrep
import dev.unidroid.player.LowEnd
import dev.unidroid.player.LowEnd.Mode
import dev.unidroid.player.Noticed
import dev.unidroid.player.Ways
import dev.unidroid.ui.Look.icon
import dev.unidroid.ui.Look.muted
import dev.unidroid.ui.Look.pad
import dev.unidroid.ui.Look.row
import dev.unidroid.ui.Look.sheet

/** Low-end mode in words, for all games or for one. */
object LowEndSheet {
    /** What it comes to right now. The first time it asks the graphics chip for its name, so call it in the background. */
    fun now(a: Activity, g: GameEntry?): String {
        val phone = LowEnd.phone(a); if (g == null) return LowEnd.mode(a).let { m -> (if (m == Mode.AUTO) "Automatic. " else "") + LowEnd.words(LowEnd.decide(m, phone, Ways(), Noticed(emptyList())), phone).let { if (m == Mode.OFF) "Off for all games." else if (m == Mode.ON) "On for all games." else it } }
        val own = Mode.of(g.settings.lowEnd); val p = LowEnd.plan(a, g.settings.lowEnd, HybridPrep.dir(a, g)); val where = if (own == Mode.AUTO) "" else " Set for this game."
        return if (p.level == 0) (if (own == Mode.OFF || LowEnd.mode(a) == Mode.OFF) "Off." else "Off: this phone is strong enough.") + where else LowEnd.words(p, phone) + where
    }

    fun ask(a: Activity, g: GameEntry?, then: () -> Unit) = a.sheet("Low-end mode") { s ->
        addView(a.muted("Games need much less memory and draw faster: pictures are packed while they load, and the screen is drawn in 1280 × 720. Pictures look a little softer.").pad(24, 0, 24, 8))
        val now = if (g == null) LowEnd.mode(a) else Mode.of(g.settings.lowEnd)
        for (m in Mode.entries) addView(a.row(0, if (m == Mode.AUTO && g != null) "As in the settings" else m.title, when { m == Mode.AUTO && g == null -> "On where the phone needs it, and after a game was slow or ran out of memory."; else -> null }, if (m == now) a.icon(R.drawable.ic_check) else null) {
            if (g == null) LowEnd.choose(a, m) else { g.settings.lowEnd = m.key; GameLibrary.get(a).put(g) }; s.close(); then() }.pad(24, 8, 20, 8))
        addView(a.muted("It counts from the next start of a game.").pad(24, 8, 24, 4))
    }.let { }
}
