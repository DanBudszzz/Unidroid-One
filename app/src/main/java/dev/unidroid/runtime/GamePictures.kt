package dev.unidroid.runtime

/**
 * Low-end mode's hands and eyes (native/src/pictures.cpp): packs a game's pictures on their way to the graphics chip and looks at
 * a tiny copy of the screen a few times a second.
 */
object GamePictures {
    init { if (ShaderNative.available) runCatching { System.loadLibrary("unidroidshader") } }
    /** To be called when the engine is loaded and has no surface yet. 0: only look, 1: pack pictures, 2: also halve the large ones. 0 comes back if it isn't possible. */
    @JvmStatic external fun begin(level: Int): Long
    /** For the bridge: the address of the numbers below, 0 if nobody looks. */
    @JvmStatic external fun board(): Long
    @JvmStatic external fun look(what: Int): Int

    /** 0: the graphics chip's name, 1: what its driver said to the effects it refused. */
    @JvmStatic external fun text(what: Int): String

    // the numbers, in the order of "Board" in pictures.cpp
    const val STILL = 3; const val DARK = 4; const val WHITE = 5; const val PINK = 6; const val PLAIN = 7; const val SMALL = 8; const val KEPT = 9; const val LOOKS = 10
    /** How long a picture takes while something moves (ms * 10), of the slow quarter of the last ones. 0: not known yet. */
    const val PACE = 11; const val REFUSED = 12
    /** What the game can do by itself: 1 quick saving, 2 quick loading, 3 both (PcQuick in PcRead.cs). */
    const val CAN = 14
    /** Asks the game for it: 1 quick save, 2 quick load. */
    @JvmStatic external fun wish(what: Int)
}
