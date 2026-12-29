package dev.unidroid.player

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.content.SharedPreferences
import android.content.pm.ApplicationInfo
import android.content.res.AssetManager
import android.content.res.Configuration
import android.content.res.Resources
import android.os.Build
import android.os.Bundle
import android.util.Log
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.Window
import android.view.WindowManager
import android.widget.FrameLayout
import java.io.File
import dev.unidroid.runtime.GameLibraries
import dev.unidroid.controls.ControlOverlay
import dev.unidroid.controls.ControlStore
import dev.unidroid.controls.ControlFiles

/**
 * Hosts a Unity player loaded from a runtime pack and makes it believe the
 * game package is its own APK:
 *  - getApplicationInfo().sourceDir / getPackageCodePath() -> game package
 *  - getApplicationInfo().nativeLibraryDir -> runtime pack libs (libunity, mono)
 *  - files dir / external files dir / SharedPreferences -> per-game save folder,
 *    so PlayerPrefs and Application.persistentDataPath don't collide between games.
 */
class GameActivity : Activity() {

    private var cfg: LaunchConfig? = null
    private var patchedInfo: ApplicationInfo? = null
    private var redirectingAppContext: Context? = null
    private var bridge: UnityBridge? = null
    private var overlay: ControlOverlay? = null
    private var menu: GameMenu? = null
    private var frame: GameFrame? = null
    private var logcat: java.lang.Process? = null
    /** The game's first scene is there: from now on its picture is worth keeping. */
    private var playing = false
    /** Since when the game itself is on the screen (ms), for "Did it work?" (ui/Verdict.kt). */
    private var seen = 0L
    private var loading: LoadingCard? = null
    /** Writes the log of this run. */
    private var watch: RunWatch? = null
    private val artDir: File? by lazy { intent.getStringExtra(ART_DIR)?.let { File(it) } }
    private val camera by lazy { android.os.HandlerThread("scene").apply { start() }.let { android.os.Handler(it.looper) } }
    private val again = object : Runnable { override fun run() { keepScene(0); camera.postDelayed(this, 45_000) } }

    override fun onCreate(savedInstanceState: Bundle?) {
        cfg = LaunchConfig.fromIntent(intent)
        requestWindowFeature(Window.FEATURE_NO_TITLE)
        super.onCreate(savedInstanceState)
        val c = cfg ?: run { finish(); return }
        // Android brought this back after the game had stopped: the library is the one to start it again, another way
        if (savedInstanceState != null && notes()?.let { File(it, STOPPED).isFile } == true) { finish(); return }
        startLog(c)
        watch = intent.getStringExtra(RUN)?.let { File(it) }?.takeIf { it.isDirectory }?.let { RunWatch(applicationContext.let { x -> (x as? RedirectingContext)?.baseContext ?: x }, it, RunLog.read(it).began, camera) }
        Log.i(TAG, "Launching ${c.title} runtime=${c.runtimeDir}")

        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON or WindowManager.LayoutParams.FLAG_FULLSCREEN)
        if (Build.VERSION.SDK_INT >= 28) {
            window.attributes = window.attributes.apply {
                layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
            }
        }
        hideSystemUi()

        val b = try {
            val loader = UnityBridge.classLoader(File(c.runtimeDir), classLoader)
            UnityBridge.create(this, loader, onUnloaded = { moveTaskToBack(true) }, onQuit = { quitGame() })
        } catch (t: Throwable) {
            Log.e(TAG, "Failed to start Unity", t)
            showFatal(t)
            return
        }
        bridge = b
        // the engine is loaded and has no picture yet: from here on it gets low-end mode's hands
        val low = runCatching { dev.unidroid.runtime.GamePictures.begin(c.low) }.getOrDefault(0L); Log.i(TAG, "low-end mode ${c.low}: ${if (low == 0L) "the picture can't be watched" else "ready"}")

        val root = GameFrame(this, b.view, c.picture, c.fingerMouse, b::injectEvent).also { frame = it }
        overlay = ControlOverlay(this, b.view, root::toGame, ControlStore(ControlFiles.forGame(c.gameId)), c.keyOverlay, false).also {
            root.addView(it, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
            menu = GameMenu(this, it, c.title, notes()?.let { f -> File(f, "keys.txt") }, { quitGame() }, watch?.let { { w -> wrong(w) } }) { anotherWay(false) }.apply { onMenu = { open -> bridge?.windowFocusChanged(!open) } }
        }
        setContentView(root)
        b.view.requestFocus()
        // under the menu: whoever doesn't want to wait can always leave
        loading = card(c)?.also { root.addView(it, root.indexOfChild(overlay), FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)) }
    }

    // ---- Make Unity see the game package as "our APK" -------------------------

    override fun getApplicationInfo(): ApplicationInfo {
        val base = super.getApplicationInfo()
        val c = cfg ?: return base
        patchedInfo?.let { return it }
        return ApplicationInfo(base).apply {
            sourceDir = c.packagePath
            publicSourceDir = c.packagePath
            nativeLibraryDir = File(c.runtimeDir, "lib").path
            splitSourceDirs = null
            splitPublicSourceDirs = null
        }.also { patchedInfo = it }
    }

    override fun getPackageCodePath(): String = cfg?.packagePath ?: super.getPackageCodePath()
    override fun getPackageResourcePath(): String = cfg?.packagePath ?: super.getPackageResourcePath()

    override fun getFilesDir(): File = cfg?.let { File(it.saveDir, "files").apply { mkdirs() } } ?: super.getFilesDir()

    override fun getExternalFilesDir(type: String?): File? =
        cfg?.let { File(it.saveDir, if (type == null) "external" else "external/$type").apply { mkdirs() } }
            ?: super.getExternalFilesDir(type)

    override fun getExternalFilesDirs(type: String?): Array<File> =
        if (cfg != null) arrayOf(getExternalFilesDir(type)!!) else super.getExternalFilesDirs(type)

    override fun getSharedPreferences(name: String?, mode: Int): SharedPreferences =
        super.getSharedPreferences(cfg?.let { "game_${it.gameId}_$name" } ?: name, mode)

    override fun getApplicationContext(): Context {
        if (cfg == null) return super.getApplicationContext()
        return redirectingAppContext ?: RedirectingContext(super.getApplicationContext(), this).also { redirectingAppContext = it }
    }

    /** Application context that answers path questions the same way the activity does. */
    private class RedirectingContext(base: Context, private val host: GameActivity) : ContextWrapper(base) {
        override fun getApplicationInfo(): ApplicationInfo = host.applicationInfo
        override fun getPackageCodePath(): String = host.packageCodePath
        override fun getPackageResourcePath(): String = host.packageResourcePath
        override fun getFilesDir(): File = host.filesDir
        override fun getExternalFilesDir(type: String?): File? = host.getExternalFilesDir(type)
        override fun getExternalFilesDirs(type: String?): Array<File> = host.getExternalFilesDirs(type)
        override fun getSharedPreferences(name: String?, mode: Int): SharedPreferences = host.getSharedPreferences(name, mode)
        override fun getAssets(): AssetManager = host.assets
        override fun getResources(): Resources = host.resources
        override fun getApplicationContext(): Context = this
    }

    // ---- Lifecycle forwarding (same as Unity's UnityPlayerActivity) ----------

    override fun onResume() {
        super.onResume()
        hideSystemUi()
        if (playing) camera.postDelayed(again, 20_000)
        watch?.event("on the screen"); bridge?.resume(); GameLibraries.quiet(false); seen = android.os.SystemClock.elapsedRealtime(); pulse.restart()
    }

    override fun onPause() {
        overlay?.releaseInputs()
        if (playing) { camera.removeCallbacks(again); keepScene(300) }
        watch?.event("left the screen"); pulse.stop(); super.onPause()
        if (playing) artDir?.parentFile?.let { dev.unidroid.ui.Verdict.add(it, (android.os.SystemClock.elapsedRealtime() - seen) / 1000) }
        bridge?.pause(); GameLibraries.quiet(true)
    }

    override fun onDestroy() {
        overlay?.releaseInputs()
        ended()
        bridge?.destroy()
        bridge = null
        super.onDestroy()
        logcat?.destroy()
        // Unity can't be restarted inside the same process.
        android.os.Process.killProcess(android.os.Process.myPid())
    }

    override fun onLowMemory() {
        super.onLowMemory(); watch?.event("Android is short of memory")
        bridge?.lowMemory()
    }

    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level); watch?.event("Android asks for memory, level $level")
        bridge?.trimMemory(level)
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        bridge?.configurationChanged(newConfig)
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        if (!hasFocus) overlay?.releaseInputs()
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) hideSystemUi()
        bridge?.windowFocusChanged(hasFocus && menu?.isOpen != true)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        val next = LaunchConfig.fromIntent(intent)
        val current = cfg
        if (current != null && next != null &&
            (current.gameId != next.gameId || current.runtimeDir != next.runtimeDir || current.packagePath != next.packagePath)) {
            // Unity's native globals cannot switch engines in a live process.
            menu?.ask("${current.title} is still open", "Close it first, then start ${next.title} from the library. What you didn't save is lost.", "Close this game", "Go on playing") { quitGame() }
            return
        }
        setIntent(intent)
        bridge?.newIntent(intent)
    }

    // ---- Input -------------------------------------------------------------

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        // the menu first: it lies over everything else
        if (event.keyCode == KeyEvent.KEYCODE_BACK && menu?.busy == true) { if (event.action == KeyEvent.ACTION_UP) menu?.back(); return true }
        if (event.keyCode == KeyEvent.KEYCODE_BACK && loading != null) { if (event.action == KeyEvent.ACTION_UP) quitGame(); return true }
        if (event.keyCode == KeyEvent.KEYCODE_BACK && pulse.asks) { if (event.action == KeyEvent.ACTION_UP) pulse.restart(); return true }
        val b = bridge
        if (b != null && listening && event.action == KeyEvent.ACTION_MULTIPLE) return b.injectEvent(event)
        return super.dispatchKeyEvent(event)
    }

    /** Nothing goes to the game while the menu is open. */
    private val listening get() = menu?.isOpen != true
    override fun onKeyDown(keyCode: Int, event: KeyEvent): Boolean = bridge?.takeIf { listening }?.injectEvent(event) ?: super.onKeyDown(keyCode, event)
    override fun onKeyUp(keyCode: Int, event: KeyEvent): Boolean = bridge?.takeIf { listening }?.injectEvent(event) ?: super.onKeyUp(keyCode, event)
    override fun onTouchEvent(event: MotionEvent): Boolean = frame?.takeIf { listening }?.fromWindow(event) ?: super.onTouchEvent(event)
    override fun onGenericMotionEvent(event: MotionEvent): Boolean = frame?.takeIf { listening }?.fromWindow(event) ?: super.onGenericMotionEvent(event)

    override fun dispatchTouchEvent(ev: MotionEvent): Boolean {
        touched = android.os.SystemClock.uptimeMillis(); if (ev.actionMasked == MotionEvent.ACTION_DOWN) watch?.touch()
        // while the card is there nobody plays yet: a tap must not press something behind it
        if (loading != null || pulse.asks) return super.dispatchTouchEvent(ev)
        val o = overlay
        if (o?.gameTouch(ev) == true) return true
        return super.dispatchTouchEvent(ev)
    }

    // ---- Helpers -------------------------------------------------------------

    @Suppress("DEPRECATION")
    private fun hideSystemUi() {
        window.decorView.systemUiVisibility = (View.SYSTEM_UI_FLAG_LAYOUT_STABLE
            or View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
            or View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN
            or View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
            or View.SYSTEM_UI_FLAG_FULLSCREEN
            or View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY)
    }

    private fun quitGame() {
        ended()
        runOnUiThread { finish() }
    }
    /** The library then knows that the game didn't stop by itself. */
    private fun ended() { watch?.end("by the player"); artDir?.parentFile?.let { File(it, dev.unidroid.ui.Play.RUNNING).delete() } }

    // ---- when it doesn't go well -----------------------------------------------------------------------------

    /** Where the bridge and the engine's watch write: beside the game's prepared files. */
    private fun notes(): File? = intent.getStringExtra("unidroid.runner")?.let { File(it).parentFile }

    /** Counts what the game shows. If nothing comes for a while, a sheet says so; it goes away by itself when the game goes on. */
    private val pulse = object : Runnable {
        private val hand = android.os.Handler(android.os.Looper.getMainLooper()); private var last = -2; private var since = 0L; private var sheet: View? = null
        val asks get() = sheet != null
        private fun away() { sheet?.let { frame?.removeView(it) }; sheet = null }
        /** From now on; also when someone chose to wait on. */
        fun restart() { stop(); away(); since = android.os.SystemClock.uptimeMillis(); hand.postDelayed(this, 2000) }
        fun stop() { hand.removeCallbacks(this); watch?.rest() }
        override fun run() {
            val now = android.os.SystemClock.uptimeMillis(); val n = runCatching { dev.unidroid.runtime.GameWatch.beats() }.getOrDefault(-1)
            val alive = n != last; if (alive || !playing || n < 0) { last = n; since = now; if (!empty) away() }
            else if (now - since > QUIET && sheet == null) { watch?.event("no new picture for ${QUIET / 1000} s"); sheet = frame?.let { StuckSheet.on(this@GameActivity, it, { anotherWay(true) }) { quitNow() } } }
            if (playing && n >= 0) watch?.beat(n)
            if (alive && playing && menu?.isOpen != true) runCatching { eyes() }
            hand.postDelayed(this, 2000)
        }
        /** The game goes on, but what does it show? */
        private fun eyes() {
            val e = eye ?: Noticer(Noticed.of(notes() ?: return)).also { eye = it }
            val g = dev.unidroid.runtime.GamePictures
            fun n(what: Int) = g.look(what)
            val w = e.look(android.os.SystemClock.uptimeMillis(), Noticer.Look(n(g.LOOKS), n(g.STILL), n(g.DARK), n(g.WHITE), n(g.PINK), n(g.PACE)), touched)
            if (empty && maxOf(n(g.DARK), n(g.WHITE)) < 990) { empty = false; away() }
            when (w ?: return) {
                Noticer.Word.ASK -> { note("empty=${e.colour}"); report("empty", "The picture stayed ${e.colour}."); if (sheet == null) { empty = true; sheet = frame?.let { StuckSheet.empty(this@GameActivity, it, e.colour, { anotherWay(false) }) { empty = false; away() } } } }
                // only as long as there is another way
                Noticer.Word.ACT -> if (Rescue.next(Ways.of(notes()!!), Trouble(Trouble.Kind.PICTURE), true) != null) anotherWay(false)
                Noticer.Word.PINK -> report("pink", "Parts of the picture are pink.")
                Noticer.Word.SLOW -> { note(e.line); if (Noticed.of(notes()!!).slowForGood) report("slow", "The game is slow, and a smaller picture doesn't help enough.") }
            }
        }
        private var eye: Noticer? = null; private var empty = false
    }
    private var touched = 0L
    private fun note(line: String) { notes()?.let { Noticed.add(it, line) }; watch?.event("noticed $line"); Log.i(TAG, "noticed: $line") }
    /** The library writes it; here is only what is to be seen now, and why (ui/Reports.kt). */
    private fun report(kind: String, why: String) {
        watch?.event(RunLog.mark(Wrong.found(kind), "unidroid", null, why)); val to = notes() ?: return; if ("reported=$kind" in Noticed.of(to).lines) return
        picture(0) { b -> runCatching { File(to, dev.unidroid.ui.Reports.PICTURE).outputStream().use { b.compress(android.graphics.Bitmap.CompressFormat.JPEG, 85, it) } }; File(to, dev.unidroid.ui.Reports.DUE).writeText("$kind\n$why\n") }
    }

    /** The player says that something is wrong right now: this moment goes into the log, with its picture. Back comes what Unidroid can say about it at once. */
    private fun wrong(what: Wrong): String? {
        val w = watch ?: return null; var n = 1; while (w.file("wrong-$n.jpg").exists() || n in marked) n++; marked += n; val name = "wrong-$n.jpg"
        w.event(RunLog.mark(what, "player", name)); picture(0) { b -> runCatching { w.file(name).outputStream().use { b.compress(android.graphics.Bitmap.CompressFormat.JPEG, 85, it) } } }
        return when { what == Wrong.SOUND && w.volume == 0 -> "Your phone's media volume is at 0."; what == Wrong.SLOW && cfg?.low == 0 -> "Low-end mode can make it faster. You find it on the game's page."; else -> null }
    }
    private val marked = HashSet<Int>()

    /** Ends the game so that the library starts it differently (ui/Play.kt). [hangs]: find out first what it hangs in. */
    fun anotherWay(hangs: Boolean) {
        val to = notes() ?: return quitGame(); watch?.end(if (hangs) "because it stopped answering" else "to be drawn another way")
        kotlin.concurrent.thread {
            // a game that hangs may keep whoever asks it waiting: then it goes without an answer
            val asked = kotlin.concurrent.thread { if (hangs) runCatching { dev.unidroid.runtime.GameWatch.look() } }; asked.join(4000)
            runCatching { File(to, WISH).writeText(if (hangs) "stuck" else "picture") }; android.os.Process.killProcess(android.os.Process.myPid())
        }
    }
    /** Without the engine's goodbye, which waits for a game that doesn't answer. */
    private fun quitNow() { ended(); android.os.Process.killProcess(android.os.Process.myPid()) }

    private fun card(c: LaunchConfig): LoadingCard? {
        val f = intent.getIntArrayExtra(CARD)?.takeIf { it.size == 3 } ?: return null; val runner = intent.getStringExtra("unidroid.runner") ?: return null
        return LoadingCard(this, c.title, dev.unidroid.library.Field(f[0], f[1], f[2]), intent.getStringExtra(ART)?.let { File(it) }, File(File(runner).parentFile, "runner.log"), intent.getIntExtra(AGAIN, 0), { anotherWay(true) }) { playing = true; watch?.event("first picture"); loading = null; seen = android.os.SystemClock.elapsedRealtime(); artDir?.parentFile?.let { File(it, dev.unidroid.ui.Play.RUNNING).appendText("\n${System.currentTimeMillis()}") }; pulse.restart(); camera.postDelayed(again, 20_000) }
    }

    /** What is on the screen becomes the game's picture in the library. [wait]: how long the caller can stand still for it (ms). */
    private fun keepScene(wait: Long) {
        val dir = artDir ?: return; picture(wait) { b -> dev.unidroid.ui.Art.keepScene(dir, b) }
    }
    private fun picture(wait: Long, then: (android.graphics.Bitmap) -> Unit) {
        val view = bridge?.view?.let { surface(it) } ?: return; if (view.width < 16 || view.height < 16 || !view.holder.surface.isValid) return
        val w = 1080; val b = android.graphics.Bitmap.createBitmap(w, maxOf(1, w * view.height / view.width), android.graphics.Bitmap.Config.ARGB_8888); val done = java.util.concurrent.CountDownLatch(1)
        runCatching { android.view.PixelCopy.request(view, b, { r -> done.countDown(); if (r == android.view.PixelCopy.SUCCESS) camera.post { then(b) } }, android.os.Handler(android.os.Looper.getMainLooper()).takeIf { wait == 0L } ?: camera) }.onFailure { Log.w(TAG, "scene not kept", it); return }
        if (wait > 0) done.await(wait, java.util.concurrent.TimeUnit.MILLISECONDS)
    }
    private fun surface(v: View): android.view.SurfaceView? = v as? android.view.SurfaceView ?: (v as? ViewGroup)?.let { g -> (0 until g.childCount).firstNotNullOfOrNull { surface(g.getChildAt(it)) } }

    private fun startLog(c: LaunchConfig) {
        if (c.logPath.isEmpty()) return
        runCatching {
            val f = File(c.logPath)
            f.parentFile?.mkdirs()
            f.delete()
            // Apps can only read their own log lines, so no filter is needed;
            // this also catches native crash dumps from the game process.
            logcat = ProcessBuilder("logcat", "-v", "threadtime", "-T", "1", "-r", "2048", "-n", "1", "-f", f.path)
                .redirectErrorStream(true)
                .start()
        }.onFailure { Log.w(TAG, "logcat capture failed", it) }
    }

    private fun showFatal(t: Throwable) {
        val msg = buildString {
            append(t.toString())
            var cause = t.cause
            while (cause != null) {
                append("\n\nCaused by: ").append(cause.toString())
                cause = cause.cause
            }
        }
        with(dev.unidroid.ui.Look) {
            val words = column(text("The game didn't start", dev.unidroid.ui.Look.Type.HEADLINE), text("More about it: Report a problem, in the menu of the game's page.").at(t = 10), muted(msg).at(t = 16))
            val scroll = android.widget.ScrollView(this@GameActivity).apply { addView(words); isVerticalScrollBarEnabled = false }
            setContentView(column(scroll.at(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f), pill("Close") { finish() }.at(t = 12)).pad(40, 28, 40, 20).apply { setBackgroundColor(getColor(dev.unidroid.R.color.ground)) })
        }
    }

    companion object {
        const val TAG = "Unidroid"
        /** The colours of the game's card, its picture, and where a new one is kept. */
        const val CARD = "dev.unidroid.card"; const val ART = "dev.unidroid.art"; const val ART_DIR = "dev.unidroid.art_dir"
        /** How many other ways were tried before this start. */
        const val AGAIN = "dev.unidroid.again"
        /** The folder for the log of this run (RunLog.kt). */
        const val RUN = "unidroid.run"
        const val STOPPED = "stopped.txt"; const val STUCK = "stuck.txt"; const val WISH = "wish.txt"
        /** So long nothing new may come before it is worth a word (ms): large scenes load for a while on a slow phone. */
        const val QUIET = 25_000L
    }
}
