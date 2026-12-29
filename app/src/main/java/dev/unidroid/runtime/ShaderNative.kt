package dev.unidroid.runtime

/** The Direct3D → OpenGL ES converter (native/src/shader.cpp, built on HLSLcc). */
object ShaderNative {
    /** Why the library doesn't load, null if it does. Never keep this quiet: without it shaders, moving characters and quick loops are all missing. */
    val problem: String? by lazy { try { System.loadLibrary("unidroidshader"); null } catch (e: UnsatisfiedLinkError) { e.message?.substringBefore(" needed by") ?: "unidroidshader" } }
    val available: Boolean get() = problem == null
    @JvmStatic external fun translate(program: ByteArray): ByteArray
}
