package dev.unidroid.ui

import android.app.Activity
import android.content.Context
import android.os.Build
import android.os.Bundle
import android.text.Editable
import android.text.InputType
import android.text.TextWatcher
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.view.inputmethod.EditorInfo
import android.widget.EditText
import android.widget.LinearLayout
import dev.unidroid.R
import dev.unidroid.ui.Look.at
import dev.unidroid.ui.Look.column
import dev.unidroid.ui.Look.dp
import dev.unidroid.ui.Look.heading
import dev.unidroid.ui.Look.icon
import dev.unidroid.ui.Look.line
import dev.unidroid.ui.Look.muted
import dev.unidroid.ui.Look.pad
import dev.unidroid.ui.Look.page
import dev.unidroid.ui.Look.shape
import dev.unidroid.ui.Look.text

/** The games that were tried on Unidroid's engine, and how far (assets/tested.txt). */
class TestedActivity : Screen() {
    class Game(val how: Char, val name: String, val unity: String, val note: String)

    private var all: List<Game> = emptyList(); private var wanted = ""
    private lateinit var rows: LinearLayout

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState); all = runCatching { list(this) }.getOrDefault(emptyList()); rows = column()
        val field = EditText(this).apply {
            hint = "Search"; setSingleLine(); inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS; imeOptions = EditorInfo.IME_ACTION_SEARCH; textSize = 16f; background = null; setTextColor(getColor(R.color.text)); setHintTextColor(getColor(R.color.muted)); contentDescription = "Search the tested games"; minimumHeight = dp(48)
            addTextChangedListener(object : TextWatcher { override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {} ; override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {} ; override fun afterTextChanged(s: Editable) { wanted = s.toString().trim(); fill() } })
        }
        val run = all.count { it.how != NOT }
        page("Tested games", column(muted("$run of ${all.size} games ran on the engine inside Unidroid. Each was tried off-screen on a phone, most of them only for their first minutes. A game that isn't listed can run just as well.").pad(20, 4, 20, 14),
            line(icon(R.drawable.ic_search, getColor(R.color.muted)), field.at(0, WRAP_CONTENT, 1f, l = 10)).pad(16, 0, 12, 0).apply { background = shape(getColor(R.color.tonal), dp(24).toFloat()) }.at(MATCH_PARENT, WRAP_CONTENT, l = 20, r = 20), rows))
        fill()
    }

    private fun fill() {
        rows.removeAllViews(); val hit = all.filter { wanted.isEmpty() || it.name.contains(wanted, true) || it.unity.startsWith(wanted) }
        for ((how, title) in listOf(PLAYED to "Played into the game", STARTS to "Start and show their first screens", NOT to "Don't run")) {
            val part = hit.filter { it.how == how }.sortedBy { it.name.lowercase() }; if (part.isEmpty()) continue
            rows.addView(heading(if (wanted.isEmpty()) "$title (${part.size})" else title))
            for (g in part) rows.addView(entry(g))
        }
        if (hit.isEmpty()) rows.addView(muted("“$wanted” hasn't been tried yet. Add it to find out: if it stops, Unidroid looks for another way to run it by itself.").pad(20, 24, 20, 0))
    }

    /** Nothing to tap here, so a game takes one line; two with a note. */
    private fun entry(g: Game) = column(line(text(g.name).at(0, WRAP_CONTENT, 1f, r = 16), muted("Unity ${g.unity}"))).pad(20, 9, 20, 9).apply {
        if (g.note.isNotEmpty()) addView(muted(g.note).at(t = 2)); contentDescription = "${g.name}, Unity ${g.unity}. ${g.note}"; if (Build.VERSION.SDK_INT >= 28) isScreenReaderFocusable = true
    }

    companion object {
        const val PLAYED = '+'; const val STARTS = '='; const val NOT = '-'
        fun list(context: Context) = read((dev.unidroid.updates.Fixes.part(context, "tested.txt") ?: context.assets.open("tested.txt").use { it.readBytes() }).decodeToString())
        /** One game a line: how far it got, its name, its Unity version and, if there is one, a note, with "|" in between. */
        fun read(text: String): List<Game> = text.lines().filter { it.isNotBlank() && !it.startsWith("#") }.map { l -> val p = l.split("|"); Game(l[0], p[0].substring(1).trim(), p.getOrElse(1) { "" }.trim(), p.getOrElse(2) { "" }.trim()) }
    }
}
