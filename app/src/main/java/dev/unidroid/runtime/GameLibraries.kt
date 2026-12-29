package dev.unidroid.runtime

/**
 * Some games come with a library of machine code that only a PC can run. Where a free one with the same functions exists,
 * the app has it built for phones, and the engine bridge (PcNative.cs) sends the game's calls there:
 * Live2D's core for moving characters (.moc3) is Purism Core (native/purismcore, MIT), with the functions of version 5 or 6;
 * WebP pictures are Google's own libwebp (native/libwebp, BSD); characters of the E-mote kind (.psb) are drawn by
 * native/src/emote.cpp, in "unidroidshader", which also holds the way to call all of them (unidroid_call).
 */
object GameLibraries {
    private val OURS = setOf("purismcore5", "purismcore6", "unidroidwebp", "unidroidshader")

    /** Address of a function in one of these libraries, 0 if there is none. Called by the bridge from the game's side. */
    @JvmStatic fun address(library: String, function: String): Long =
        if (library !in OURS || !ShaderNative.available) 0L
        else try { System.loadLibrary(library); find("lib$library.so", function) } catch (e: UnsatisfiedLinkError) { 0L }

    @JvmStatic private external fun find(library: String, function: String): Long
}
