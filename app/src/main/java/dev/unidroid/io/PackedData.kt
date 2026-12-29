package dev.unidroid.io

import dev.unidroid.assets.UnityBundle
import java.io.InputStream

/** Compressed PC builds keep globalgamemanagers, scenes and assets in one file, data.unity3d: this shows them as the separate files they are in other builds. */
object PackedData {
    const val FILE = "data.unity3d"
    /** Unity's own shaders and pictures as far as the game uses them; [builtIn] finds it in every kind of build. */
    private const val BUILT_IN = "Resources/unity_builtin_extra"
    fun builtIn(data: GameNode): GameNode? = data.child("Resources")?.child("unity_builtin_extra") ?: data.child("unity_builtin_extra")

    fun open(data: GameNode): GameNode {
        // globalgamemanagers alone means nothing: Prepare puts a copy of it beside data.unity3d for the engine
        if (data.child("globalgamemanagers.assets")?.isDirectory == false) return data
        val packed = data.child(FILE) ?: return data
        val bundle = UnityBundle.open(packed::open, packed.size)
        return Folder(data, bundle)
    }

    /** One inner file of a bundle as a file. */
    fun node(bundle: UnityBundle, node: UnityBundle.Node): GameNode = Inner(bundle, node)

    private class Folder(private val data: GameNode, bundle: UnityBundle) : GameNode {
        override val name get() = data.name
        override val isDirectory get() = true
        override val size get() = 0L
        private val kids: List<GameNode> by lazy {
            val inside = bundle.nodes.filter { '/' !in it.path || it.path == BUILT_IN }.map { Inner(bundle, it) }
            val names = inside.map { it.name.lowercase() }.toSet()
            (data.children().filter { !it.name.equals(FILE, true) && it.name.lowercase() !in names } + inside).sortedBy { it.name.lowercase() }
        }
        override fun children() = kids
        override fun open(): InputStream = error("$name is a folder")
    }

    private class Inner(private val bundle: UnityBundle, private val node: UnityBundle.Node) : GameNode {
        override val name get() = node.path.substringAfterLast('/')
        override val isDirectory get() = false
        override val size get() = node.size
        override fun children() = emptyList<GameNode>()
        override fun open(): InputStream = bundle.stream(node)
    }
}
