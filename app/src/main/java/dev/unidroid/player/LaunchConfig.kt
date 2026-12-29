package dev.unidroid.player

import android.content.Context
import android.content.Intent

/** Everything the game process needs, passed through the launch Intent. */
class LaunchConfig(
    val gameId: String,
    val title: String,
    /** The APK Unity takes for its own: the engine with this game's project settings. */
    val packagePath: String,
    val runtimeDir: String,
    val saveDir: String,
    val logPath: String,
    val keyOverlay: Boolean,
    /** The size the game is drawn in, see [Picture]. */
    val picture: Picture = Picture(0, 0),
    /** See [FingerMouse]. */
    val fingerMouse: Boolean = false,
    /** See [LowEnd.Plan]. */
    val low: Int = 0,
) {
    fun toIntent(context: Context): Intent = Intent(context, GameActivity::class.java)
        .putExtra(K_ID, gameId)
        .putExtra(K_TITLE, title)
        .putExtra(K_PKG, packagePath)
        .putExtra(K_RUNTIME, runtimeDir)
        .putExtra(K_SAVE, saveDir)
        .putExtra(K_LOG, logPath)
        .putExtra(K_OVERLAY, keyOverlay)
        .putExtra(K_PICTURE, intArrayOf(picture.width, picture.height))
        .putExtra(K_MOUSE, fingerMouse)
        .putExtra(K_LOW, low)
        // The Unity player reads its command line from this extra.
        .putExtra("unity", "")

    companion object {
        private const val K_ID = "dev.unidroid.id"
        private const val K_TITLE = "dev.unidroid.title"
        private const val K_PKG = "dev.unidroid.pkg"
        private const val K_RUNTIME = "dev.unidroid.runtime"
        private const val K_SAVE = "dev.unidroid.save"
        private const val K_LOG = "dev.unidroid.log"
        private const val K_OVERLAY = "dev.unidroid.overlay"
        private const val K_PICTURE = "dev.unidroid.picture"
        private const val K_MOUSE = "dev.unidroid.mouse"
        private const val K_LOW = "dev.unidroid.low"

        fun fromIntent(i: Intent?): LaunchConfig? {
            if (i == null) return null
            return LaunchConfig(
                gameId = i.getStringExtra(K_ID) ?: return null,
                title = i.getStringExtra(K_TITLE) ?: "",
                packagePath = i.getStringExtra(K_PKG) ?: return null,
                runtimeDir = i.getStringExtra(K_RUNTIME) ?: return null,
                saveDir = i.getStringExtra(K_SAVE) ?: return null,
                logPath = i.getStringExtra(K_LOG) ?: "",
                keyOverlay = i.getBooleanExtra(K_OVERLAY, false),
                picture = i.getIntArrayExtra(K_PICTURE)?.takeIf { it.size == 2 }?.let { Picture(it[0], it[1]) } ?: Picture(0, 0),
                fingerMouse = i.getBooleanExtra(K_MOUSE, false),
                low = i.getIntExtra(K_LOW, 0),
            )
        }
    }
}
