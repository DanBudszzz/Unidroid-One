package dev.unidroid.player

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.res.Configuration
import android.util.Log
import android.view.InputEvent
import android.view.View
import dalvik.system.DexClassLoader
import java.io.File
import java.lang.reflect.InvocationHandler
import java.lang.reflect.InvocationTargetException
import java.lang.reflect.Modifier
import java.lang.reflect.Proxy

/**
 * Talks to com.unity3d.player.UnityPlayer by reflection, so one launcher can
 * host Unity 2017 through 6 without compiling against any of them.
 * Mirrors what Unity's own UnityPlayerActivity does.
 */
class UnityBridge private constructor(private val player: Any, val view: View) {
    private val cls = player.javaClass

    private fun call(names: Array<String>, types: Array<Class<*>>, vararg args: Any?): Any? {
        for (n in names) {
            val m = try {
                cls.getMethod(n, *types)
            } catch (_: NoSuchMethodException) {
                continue
            }
            return try {
                m.invoke(player, *args)
            } catch (e: InvocationTargetException) {
                Log.e(TAG, "UnityPlayer.$n failed", e.targetException)
                null
            }
        }
        return null
    }

    private fun has(name: String, vararg types: Class<*>) = runCatching { cls.getMethod(name, *types) }.isSuccess

    fun resume() = call(arrayOf("onResume", "resume"), emptyArray())
    fun pause() = call(arrayOf("onPause", "pause"), emptyArray())
    fun destroy() = call(arrayOf("destroy", "quit"), emptyArray())
    fun lowMemory() = call(arrayOf("lowMemory", "onLowMemory"), emptyArray())

    fun trimMemory(level: Int) {
        if (has("onTrimMemory", Int::class.javaPrimitiveType!!)) {
            call(arrayOf("onTrimMemory"), arrayOf(Int::class.javaPrimitiveType!!), level)
        } else if (level >= android.content.ComponentCallbacks2.TRIM_MEMORY_RUNNING_CRITICAL) {
            lowMemory()
        }
    }

    fun windowFocusChanged(focus: Boolean) =
        call(arrayOf("windowFocusChanged"), arrayOf(Boolean::class.javaPrimitiveType!!), focus)

    fun configurationChanged(c: Configuration) =
        call(arrayOf("configurationChanged"), arrayOf(Configuration::class.java), c)

    fun newIntent(i: Intent) = call(arrayOf("newIntent"), arrayOf(Intent::class.java), i)

    fun injectEvent(e: InputEvent): Boolean =
        call(arrayOf("injectEvent"), arrayOf(InputEvent::class.java), e) as? Boolean ?: false

    companion object {
        private const val TAG = "Unidroid"

        fun classLoader(runtimeDir: File, parent: ClassLoader): ClassLoader {
            val dex = (File(runtimeDir, "dex").listFiles() ?: emptyArray())
                .filter { it.name.endsWith(".dex") }
                .sortedBy { it.name }
            require(dex.isNotEmpty()) { "Runtime has no dex files: $runtimeDir" }
            // librarySearchPath makes System.loadLibrary("main") inside UnityPlayer find the pack's libs.
            return DexClassLoader(
                dex.joinToString(File.pathSeparator) { it.path },
                null,
                File(runtimeDir, "lib").path,
                parent,
            )
        }

        fun create(activity: Activity, loader: ClassLoader, onUnloaded: () -> Unit, onQuit: () -> Unit): UnityBridge {
            val events = runCatching { loader.loadClass("com.unity3d.player.IUnityPlayerLifecycleEvents") }.getOrNull()
            val listener = events?.let { iface ->
                Proxy.newProxyInstance(loader, arrayOf(iface), InvocationHandler { proxy, m, args ->
                    when (m.name) {
                        "onUnityPlayerUnloaded" -> { onUnloaded(); null }
                        "onUnityPlayerQuitted" -> { onQuit(); null }
                        "hashCode" -> System.identityHashCode(proxy)
                        "equals" -> proxy === args?.getOrNull(0)
                        "toString" -> "UnidroidLifecycle"
                        else -> null
                    }
                })
            }

            var lastError: Throwable? = null
            // 2023.1+ splits the player; older versions have a single UnityPlayer view.
            for (name in listOf("com.unity3d.player.UnityPlayerForActivityOrService", "com.unity3d.player.UnityPlayer")) {
                val c = runCatching { loader.loadClass(name) }.getOrNull() ?: continue
                if (Modifier.isAbstract(c.modifiers)) continue
                try {
                    val withListener = if (listener != null) {
                        c.constructors.firstOrNull { k ->
                            val p = k.parameterTypes
                            p.size == 2 && p[0].isAssignableFrom(Context::class.java) && p[1] == events
                        }
                    } else null
                    val obj = withListener?.newInstance(activity, listener)
                        ?: c.getConstructor(Context::class.java).newInstance(activity)
                    val view = runCatching { c.getMethod("getFrameLayout").invoke(obj) as? View }.getOrNull()
                        ?: obj as? View
                        ?: error("$name is not a View")
                    return UnityBridge(obj, view)
                } catch (t: Throwable) {
                    lastError = (t as? InvocationTargetException)?.targetException ?: t
                    Log.e(TAG, "Could not create $name", lastError)
                }
            }
            throw IllegalStateException("Could not start the Unity player from this runtime", lastError)
        }
    }
}
