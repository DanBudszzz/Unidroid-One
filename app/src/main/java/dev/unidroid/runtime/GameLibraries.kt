package dev.unidroid.runtime

/**
 * Some games come with a library of machine code that only a PC can run. Where a free one with the same functions exists,
 * the app has it built for phones, and the engine bridge (PcNative.cs) sends the game's calls there:
 * Live2D's core for moving characters (.moc3) is Purism Core (native/purismcore, MIT), with the functions of version 5 or 6;
 * WebP pictures are Google's own libwebp (native/libwebp, BSD); characters of the E-mote kind (.psb) are drawn by
 * native/src/emote.cpp, in "unidroidshader", which also holds the way to call all of them (unidroid_call);
 * sound made with FMOD Studio is played by "unidroidsound" (native/src/sound).
 */
object GameLibraries {
    private const val SOUND = "unidroidsound"
    @Volatile private var sounds = false   // it is loaded only for games that need it
    private val OURS = setOf("purismcore5", "purismcore6", "unidroidwebp", "unidroidshader", SOUND)

    /** Address of a function in one of these libraries, 0 if there is none. Called by the bridge from the game's side. */
    @JvmStatic fun address(library: String, function: String): Long =
        if (library !in OURS || !ShaderNative.available) 0L
        else try { System.loadLibrary(library); if (library == SOUND) sounds = true; find("lib$library.so", function) } catch (e: UnsatisfiedLinkError) { 0L }

    /** The game left the screen or came back: what the engine plays itself it stops on its own, this library has to be told. */
    fun quiet(on: Boolean) { if (sounds) try { hush(on) } catch (_: UnsatisfiedLinkError) { } }

    /** How loud it got since the last time this was asked (thousandths), -1 for games whose sound the engine plays itself. */
    fun heard(): Int = if (sounds) try { loudest() } catch (_: UnsatisfiedLinkError) { -1 } else -1

    @JvmStatic private external fun loudest(): Int
    @JvmStatic private external fun hush(on: Boolean)
    @JvmStatic private external fun find(library: String, function: String): Long
}
