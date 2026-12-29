package dev.unidroid

import dev.unidroid.assets.BundleWriter
import dev.unidroid.assets.EngineTrees
import dev.unidroid.assets.UnityBundle
import dev.unidroid.io.FileNode
import dev.unidroid.io.PackedData
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import kotlin.random.Random

class PackedDataTest {
    @get:Rule val tmp = TemporaryFolder()

    @Test fun compressedBuildLooksLikeSeparateFiles() {
        val data = tmp.newFolder("Game_Data"); File(data, "Managed").mkdir(); File(data, "app.info").writeText("x")
        val r = Random(7); val ggm = r.nextBytes(5000); val level = ByteArray(700_000) { (it / 9).toByte() }; val extra = r.nextBytes(33)
        fun node(n: String, b: ByteArray) = BundleWriter.Node(n, b.size.toLong(), true) { it.write(b) }
        BundleWriter.write(File(data, "data.unity3d"), 6, "2020.3.1f1", listOf(node("globalgamemanagers", ggm), node("level0", level), node("Resources/unity_builtin_extra", extra), node("resources.assets", extra)))
        File(data, "globalgamemanagers").writeBytes(ggm)   // what an earlier Prepare left there
        val open = PackedData.open(FileNode(data))
        assertEquals(listOf("app.info", "globalgamemanagers", "level0", "Managed", "resources.assets", "unity_builtin_extra").toSet(), open.children().map { it.name }.toSet())
        assertArrayEquals(ggm, open.child("globalgamemanagers")!!.head(ggm.size)); assertArrayEquals(level, open.child("LEVEL0")!!.open().readBytes())
        assertArrayEquals(extra, open.child("resources.assets")!!.open().readBytes())
        open.child("level0")!!.open().use { s -> UnityBundle.skipFully(s, 600_001); assertArrayEquals(level.copyOfRange(600_001, 600_101), UnityBundle.readFully(s, 100)); UnityBundle.skipFully(s, 99_899); assertEquals(-1, s.read()) }
    }

    @Test fun aNormalBuildIsLeftAlone() {
        val data = tmp.newFolder("B_Data"); for (f in listOf("globalgamemanagers", "globalgamemanagers.assets")) File(data, f).writeText("a"); File(data, "data.unity3d").writeText("not read")
        val n = FileNode(data); assertSame(n, PackedData.open(n))
    }

    @Test fun classLayoutsReadWithAndWithoutLevels() {
        fun node(type: String, level: Int?, subs: String = "") = """{"TypeName":"$type","Name":"n","ByteSize":4,"Version":1,"TypeFlags":0,"MetaFlag":0${if (level != null) ",\"Level\":$level,\"Index\":0" else ""},"SubNodes":[$subs]}"""
        fun json(l: Boolean) = """{"Version":"x","Strings":[],"Classes":[{"Name":"A","TypeID":1,"IsAbstract":false,"ReleaseRootNode":${node("A", if (l) 0 else null, node("B", if (l) 1 else null, node("int", if (l) 2 else null)) + "," + node("float", if (l) 1 else null))}}]}"""
        for (levels in listOf(true, false)) assertEquals("levels $levels", listOf(0, 1, 2, 1), EngineTrees.parse(json(levels)).getValue(1).map { it.level })
    }
}
