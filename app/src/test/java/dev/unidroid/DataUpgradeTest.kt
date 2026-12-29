package dev.unidroid

import dev.unidroid.assets.Bin
import dev.unidroid.assets.BinOut
import dev.unidroid.assets.TreeNode
import dev.unidroid.hybrid.DataUpgrade
import dev.unidroid.hybrid.MenuUpgrade
import org.junit.Assert.*
import org.junit.Test

class DataUpgradeTest {
    private val parent = -1
    @Test fun aGroupIsWorkedOutBeforeWhatFeedsIt() {
        // 0 Master; 1 Music and 2 Effects under it; 3 Steps under Effects; Steps also sends into 4 Reverb (under Master) with effect 7
        val c = DataUpgrade.connections(listOf(-1, 0, 0, 2, 0), listOf(Triple(3, 4, 7)))
        assertEquals(setOf(Triple(1, 0, parent), Triple(2, 0, parent), Triple(3, 2, parent), Triple(4, 0, parent), Triple(3, 4, 7)), c.toSet())
        for ((i, e) in c.withIndex()) assertTrue("$e before its target is ready", c.drop(i).none { it.first == e.second })
    }
    @Test fun oneGroupHasNoConnectionsAndALoopStillEnds() {
        assertEquals(emptyList<Any>(), DataUpgrade.connections(listOf(-1), emptyList()))
        assertEquals(4, DataUpgrade.connections(listOf(-1, 0, 0), listOf(Triple(1, 2, 0), Triple(2, 1, 1))).size)
        assertEquals("a send to nowhere is left out", 1, DataUpgrade.connections(listOf(-1, 0), listOf(Triple(1, 9, 0))).size)
    }
    private fun text(vararg s: String) = BinOut().also { o -> o.i32(7); for (x in s) { val b = x.toByteArray(); o.i32(b.size); o.bytes(b); o.align(4) }; o.i32(9) }.toByteArray()
    @Test fun whatAButtonCallsNamesTheDllAsTheEngineKnowsIt() {
        val names = mapOf("Shop" to "U0__", "Shop.Runtime" to "U0_longer____")
        fun check(from: String, to: String) = assertArrayEquals("$from -> $to", text("Buy", to, "end"), DataUpgrade.typeNames(text("Buy", from, "end"), names))
        check("Menu.Item, Shop", "Menu.Item, U0__"); check("Menu.Item, Shop.Runtime", "Menu.Item, U0_longer____")
        check("Menu.Item, Shop, Version=1.0.0.0", "Menu.Item, U0__, Version=1.0.0.0")
        for (same in listOf("Menu.Item, Shopping", "Welcome to the Shop", "Shop", "UnityEngine.Object, UnityEngine")) check(same, same)
    }
    @Test fun aFontsSizeIsAWholeNumberAgain() {
        fun font(type: String) = MenuUpgrade.own(listOf(TreeNode("MonoBehaviour", "Base", 0, -1)), "string m_Version\nFaceInfo m_FaceInfo\n int m_FaceIndex\n $type m_PointSize\n float m_Scale\nint m_AtlasWidth")
        val bytes = text("1.1.0").let { b -> b.copyOfRange(4, b.size - 4) } + BinOut().also { it.i32(0); it.f32(89.6f); it.f32(1f); it.i32(1024) }.toByteArray()
        val t = font("float"); val b = Bin(DataUpgrade.script(t, null)!!(1, bytes), 0, false)
        assertEquals("1.1.0", b.str()); assertEquals(0, b.i32()); assertEquals(90, b.i32())
        assertEquals("int", DataUpgrade.script(t).single { it.name == "m_PointSize" }.type)
        assertNull("nothing to do", DataUpgrade.script(font("int"), null)); font("int").let { assertSame(it, DataUpgrade.script(it)) }
    }

    /** A font's picture that isn't made yet is 1 x 1 in Unity 6 and has to be 0 x 0 here; Unity's edition for China writes 24 bytes behind every picture. */
    @Test fun aFontPictureNotMadeYetIsEmptyInEveryEdition() {
        val dir = createTempDir(); val layout = try { java.io.File("src/main/assets/layouts/2021.3.29f1.utt").copyTo(java.io.File(dir, "2021.3.29f1.utt")); dev.unidroid.assets.EngineTrees.load(dir, "2021.3.29f1") { error("no download needed") }.forClass(28)!! } finally { dir.deleteRecursively() }
        val tree = dev.unidroid.assets.TypeTree(layout.map { dev.unidroid.assets.TypeTree.Node(it.type, it.name, it.byteSize, it.level, it.meta) })
        fun picture(name: String, size: Int) = BinOut().also { tree.write(mapOf("m_Name" to name, "m_Width" to size, "m_Height" to size, "m_CompleteImageSize" to size * size, "m_TextureFormat" to 1, "image data" to ByteArray(size * size) { 5 }), it) }.toByteArray()
        fun size(b: ByteArray) = tree.read(Bin(b, 0, false)).let { listOf(it["m_Width"], it["m_Height"], (it["image data"] as ByteArray).size).map { n -> (n as Number).toInt() } }
        val china = ByteArray(24) { (it + 1).toByte() }
        for (more in listOf(ByteArray(0), china)) {
            val made = DataUpgrade.apply(DataUpgrade.TEXTURE, picture("Kana Atlas", 1) + more, layout, layout)
            assertEquals(listOf(0, 0, 0), size(made)); assertArrayEquals("what follows stays", more, made.copyOfRange(made.size - more.size, made.size))
            for (same in listOf(picture("Kana Atlas", 4) + more, picture("White", 1) + more)) assertArrayEquals(same, DataUpgrade.apply(DataUpgrade.TEXTURE, same.copyOf(), layout, layout))
        }
        val odd = picture("Kana Atlas", 1) + ByteArray(8); assertArrayEquals("an unknown layout isn't touched", odd, DataUpgrade.apply(DataUpgrade.TEXTURE, odd.copyOf(), layout, layout))
    }

    /** Unity 6 keeps a sound source's sound under a new name and leaves the old field empty. */
    @Test fun soundOfASource() {
        fun link(name: String) = listOf(TreeNode("PPtr<AudioClip>", name, 1, 12), TreeNode("int", "m_FileID", 2, 4), TreeNode("SInt64", "m_PathID", 2, 8))
        val old = listOf(TreeNode("AudioSource", "Base", 0, -1)) + link("m_audioClip") + TreeNode("float", "m_Volume", 1, 4)
        val new = listOf(TreeNode("AudioSource", "Base", 0, -1)) + link("m_audioClip") + link("m_Resource") + TreeNode("float", "m_Volume", 1, 4)
        assertTrue(DataUpgrade.needed(DataUpgrade.SOUND, new, old)); assertFalse(DataUpgrade.needed(DataUpgrade.SOUND, old, old))
        fun bytes(vararg n: Number) = java.nio.ByteBuffer.allocate(28).order(java.nio.ByteOrder.LITTLE_ENDIAN).apply { n.forEach { when (it) { is Int -> putInt(it); is Long -> putLong(it); else -> putFloat(it.toFloat()) } } }.array()
        assertArrayEquals(bytes(2, 40L, 2, 40L, 0.5f), DataUpgrade.apply(DataUpgrade.SOUND, bytes(0, 0L, 2, 40L, 0.5f), new, old))
        assertArrayEquals("a sound under the old name stays", bytes(1, 7L, 0, 0L, 0.5f), DataUpgrade.apply(DataUpgrade.SOUND, bytes(1, 7L, 0, 0L, 0.5f), new, old))
    }
}
