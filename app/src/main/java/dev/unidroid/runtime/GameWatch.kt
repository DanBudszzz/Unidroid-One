package dev.unidroid.runtime

/**
 * What the game is doing when it stops by itself or no longer answers (native/src/watch.cpp). The engine bridge starts it from
 * the game's side (PcWays.cs); the app asks from outside whether the game still answers, and reads the files it leaves.
 */
object GameWatch {
    init { if (ShaderNative.available) runCatching { System.loadLibrary("unidroidshader") } }
    /** Called by the bridge on the engine's thread. The address of the number the game counts its pictures in. */
    @JvmStatic external fun start(folder: String): Long
    /** That number, -1 before there is one. */
    @JvmStatic external fun beats(): Int
    /** Writes down what a game that doesn't answer is busy with. It can't go on after that. */
    @JvmStatic external fun look(): Int
}
