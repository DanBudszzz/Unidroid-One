package dev.unidroid.ui

import android.app.Activity
import android.os.Bundle
import android.view.KeyEvent
import android.view.View
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.ImageView
import dev.unidroid.controls.ControlFiles
import dev.unidroid.controls.ControlOverlay
import dev.unidroid.controls.ControlStore
import dev.unidroid.hybrid.HybridPrep
import dev.unidroid.library.GameLibrary
import dev.unidroid.player.GameMenu
import java.io.File

/** Arranging a game's buttons without starting it, over the last thing seen of it. */
class ControlsActivity : Activity() {
    private var overlay: ControlOverlay? = null; private var menu: GameMenu? = null
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val game = GameLibrary.get(this).get(intent.getStringExtra(EXTRA_ID) ?: "") ?: run { finish(); return }
        window.addFlags(WindowManager.LayoutParams.FLAG_FULLSCREEN)
        if (android.os.Build.VERSION.SDK_INT >= 28) window.attributes = window.attributes.apply { layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES }
        val root = FrameLayout(this).apply { setBackgroundColor(0xff14181D.toInt()) }
        val picture = ImageView(this).apply { scaleType = ImageView.ScaleType.CENTER_CROP; setColorFilter(0x66000000); importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO }
        root.addView(picture, FrameLayout.LayoutParams(-1, -1)); Art.of(this, game, true).picture?.let { f -> Art.load(f, 1280) { picture.setImageBitmap(it) } }
        overlay = ControlOverlay(this, picture, { true }, ControlStore(ControlFiles.forGame(game.id)), game.settings.keyOverlay, true).also {
            root.addView(it, FrameLayout.LayoutParams(-1, -1)); menu = GameMenu(this, it, game.title, File(HybridPrep.dir(this, game), "keys.txt"), { finish() })
        }
        setContentView(root); overlay?.arrange()
    }
    override fun onPause() { overlay?.releaseInputs(); super.onPause() }
    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus); if (!hasFocus) { overlay?.releaseInputs(); return }
        @Suppress("DEPRECATION") window.decorView.systemUiVisibility = View.SYSTEM_UI_FLAG_LAYOUT_STABLE or View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN or View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION or
            View.SYSTEM_UI_FLAG_FULLSCREEN or View.SYSTEM_UI_FLAG_HIDE_NAVIGATION or View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
    }
    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (event.keyCode == KeyEvent.KEYCODE_BACK && menu?.busy == true) { if (event.action == KeyEvent.ACTION_UP) menu?.back(); return true }
        return super.dispatchKeyEvent(event)
    }
    companion object { const val EXTRA_ID = "game" }
}
