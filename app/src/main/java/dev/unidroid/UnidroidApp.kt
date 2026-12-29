package dev.unidroid

import android.app.Application
import android.os.Build
import java.io.File

class UnidroidApp : Application() {
    override fun onCreate() {
        super.onCreate()
        // Games run in their own process; only the main app process owns (and resets) the session log.
        val proc = if (Build.VERSION.SDK_INT >= 28) getProcessName()
            else runCatching { File("/proc/self/cmdline").readText().trim('\u0000', ' ') }.getOrDefault(packageName)
        if (proc == packageName) AppLog.start(this)
    }
}
