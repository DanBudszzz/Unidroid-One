package dev.unidroid.ui

import android.app.Activity
import android.app.UiModeManager
import android.content.Context
import android.content.res.Configuration
import android.os.Build
import android.os.Bundle
import android.view.View
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.RadioButton
import dev.unidroid.AppLog
import dev.unidroid.R
import dev.unidroid.ui.Look.dp
import dev.unidroid.ui.Look.icon
import dev.unidroid.ui.Look.night
import dev.unidroid.ui.Look.row
import dev.unidroid.ui.Look.sheet

/** Yellow or black: like the phone's own light and dark, or always the one someone chose. It is for the start and every screen. */
enum class Tone(val key: String, val title: String, val says: String, val sign: Int, val dark: Boolean?) {
    PHONE("phone", "Like the phone", "Black while the phone's dark mode is on, otherwise yellow.", R.drawable.tone_phone, null),
    YELLOW("yellow", "Yellow", "The start is yellow and the screens are light.", R.drawable.tone_yellow, false),
    BLACK("black", "Black", "The start is black and the screens are dark.", R.drawable.tone_black, true);

    companion object {
        private const val PREFS = "look"; private const val KEY = "tone"
        fun read(key: String?): Tone = entries.firstOrNull { it.key == key } ?: PHONE
        fun of(c: Context): Tone = read(c.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(KEY, null))

        fun choose(a: Activity, t: Tone) {
            a.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putString(KEY, t.key).apply()
            // Android 12 and later remember it for the app, so that their own first screen has the right colour as well
            if (Build.VERSION.SDK_INT >= 31) runCatching { a.getSystemService(UiModeManager::class.java).setApplicationNightMode(when (t) { PHONE -> UiModeManager.MODE_NIGHT_AUTO; YELLOW -> UiModeManager.MODE_NIGHT_NO; BLACK -> UiModeManager.MODE_NIGHT_YES }) }
                .onFailure { AppLog.e("Tone", t.key, it) }
        }

        /** [then]: chosen, but it looks the same as before. */
        fun ask(a: Screen, then: () -> Unit) = a.sheet("Colours") { s ->
            val now = of(a)
            for (t in entries) addView(a.row(t.sign, t.title, t.says, if (t == now) a.icon(R.drawable.ic_check, a.getColor(R.color.text)) else null) { s.close(); if (t != now) { choose(a, t); if (!a.keepUp()) then() } }.apply {
                (getChildAt(0) as ImageView).apply { imageTintList = null; (layoutParams as LinearLayout.LayoutParams).let { it.width = a.dp(40); it.height = a.dp(40) } }
                accessibilityDelegate = object : View.AccessibilityDelegate() {
                    override fun onInitializeAccessibilityNodeInfo(host: View, info: AccessibilityNodeInfo) { super.onInitializeAccessibilityNodeInfo(host, info); info.className = RadioButton::class.java.name; info.isCheckable = true; info.isChecked = t == now }
                }
            })
        }.let { }
    }
}

/** A screen in the chosen colours. It is made anew when they change, whether here or in the phone's settings. */
abstract class Screen : Activity() {
    private var made = false

    override fun attachBaseContext(base: Context) {
        super.attachBaseContext(base)
        // only this one thing is laid over the phone's settings: a font scale of 0 means "as it is"
        Tone.of(base).dark?.let { dark -> applyOverrideConfiguration(Configuration().apply { fontScale = 0f; uiMode = (base.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK.inv()) or if (dark) Configuration.UI_MODE_NIGHT_YES else Configuration.UI_MODE_NIGHT_NO }) }
    }
    override fun onCreate(savedInstanceState: Bundle?) { super.onCreate(savedInstanceState); made = night }
    override fun onResume() { super.onResume(); keepUp() }
    override fun onConfigurationChanged(newConfig: Configuration) { super.onConfigurationChanged(newConfig); keepUp() }

    fun keepUp(): Boolean = ((Tone.of(this).dark ?: applicationContext.night) != made).also { if (it) recreate() }
}
