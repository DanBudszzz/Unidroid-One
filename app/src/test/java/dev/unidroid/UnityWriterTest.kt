package dev.unidroid

import dev.unidroid.assets.Bin
import dev.unidroid.assets.BinOut
import dev.unidroid.assets.BundleWriter
import dev.unidroid.assets.SerializedFile
import dev.unidroid.assets.SerializedLayout
import dev.unidroid.assets.TypeTree
import dev.unidroid.assets.UnityBundle
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class UnityWriterTest {
    private fun typeEntry(classId: Int): ByteArray {
        val o = BinOut(); o.i32(classId); o.u8(0); o.i16(-1); o.bytes(ByteArray(16) { it.toByte() }); return o.toByteArray()
    }

    @Test fun format22RoundTripsThroughIndependentReader() {
        val payload = ByteArray(257) { (it * 11).toByte() }
        val file = SerializedLayout.build(22, "2021.3.29f1", 19, typeEntry(142), false, payload,
            listOf(SerializedLayout.external("sharedassets0.assets")))
        val header = Bin(file, 0, true)
        assertEquals(0, header.i32()); assertEquals(0, header.i32()); assertEquals(22, header.i32())
        header.pos = 20
        val metaSize = header.u32(); assertEquals(file.size.toLong(), header.i64())
        val dataStart = header.i64()
        assertEquals(48L + metaSize, SerializedFile.metadataLength(file)!!.toLong())
        val parsed = SerializedFile.parse(file)
        assertEquals(dataStart, parsed.objects.single().offset)
        assertArrayEquals(payload, file.copyOfRange(dataStart.toInt(), file.size))
        val layout = SerializedLayout.parse(file, file.size.toLong())
        val (prefix, rewrittenStart) = layout.rewrite(listOf(SerializedLayout.external("archive:/longer/bundle")), newPlatform = 13)
        val rewritten = prefix + payload
        val readBack = SerializedFile.parse(rewritten)
        assertEquals(13, readBack.platform)
        assertEquals(listOf("archive:/longer/bundle"), readBack.externals)
        assertEquals(rewrittenStart, readBack.objects.single().offset)
        assertArrayEquals(payload, rewritten.copyOfRange(rewrittenStart.toInt(), rewritten.size))
    }

    @Test fun format22KeepsObjectOffsetsBeyondFourGiB() {
        val file = SerializedLayout.build(22, "2021.3.29f1", 19, typeEntry(142), false, byteArrayOf(1), emptyList())
        val layout = SerializedLayout.parse(file, file.size.toLong())
        val offset = 0x1_0000_0123L
        val (prefix, start) = layout.rewrite(emptyList(), newObjects = listOf(offset to 17L), newDataLen = offset + 17)
        val parsed = SerializedLayout.parse(prefix, start + offset + 17)
        assertEquals(offset, parsed.objects.single().start)
        assertEquals(17L, parsed.objects.single().size)
        assertEquals(start + offset, SerializedFile.parse(prefix).objects.single().offset)
    }

    @Test fun format22MultipleObjectsAndAddedTrees() {
        val bytes = SerializedLayout.buildMulti(22, "2021.3.29f1", 19, listOf(typeEntry(142)), false,
            listOf(99L to (0 to byteArrayOf(1, 2, 3)), 101L to (0 to byteArrayOf(4, 5)))
                .map { (id, value) -> Triple(id, value.first, value.second) }, emptyList())
        val layout = SerializedLayout.parse(bytes, bytes.size.toLong())
        val (prefix, start) = layout.rewriteWithTrees({ listOf(dev.unidroid.assets.TreeNode("AssetBundle", "Base", 0, -1)) }, emptyList())
        val result = prefix + bytes.copyOfRange(layout.dataOffset.toInt(), bytes.size)
        val parsed = SerializedFile.parse(result)
        assertEquals(listOf(99L, 101L), parsed.objects.map { it.pathId })
        assertEquals(listOf(start, start + 8), parsed.objects.map { it.offset })
        assertEquals(true, parsed.hasTypeTrees)
        assertEquals(142, parsed.objects[0].classId)
    }

    @Test(expected = IllegalArgumentException::class)
    fun format22RejectsTruncatedExtendedHeader() {
        val bytes = ByteArray(20); java.nio.ByteBuffer.wrap(bytes).putInt(8, 22)
        SerializedLayout.parse(bytes, 100)
    }

    @Test fun buildParseRewriteRoundTrip() {
        val payload = ByteArray(1000) { (it * 7).toByte() }
        val file = SerializedLayout.build(21, "2019.4.20f1", 19, typeEntry(142), false, payload,
            listOf(SerializedLayout.external("library/unity default resources"), SerializedLayout.external("sharedassets0.assets")))
        val l = SerializedLayout.parse(file, file.size.toLong())
        assertEquals(21, l.format); assertEquals("2019.4.20f1", l.version); assertEquals(19, l.platform)
        assertEquals(142, l.classOf(l.objects[0])); assertEquals(1000L, l.objects[0].size)
        assertEquals(listOf("library/unity default resources", "sharedassets0.assets"), l.externals.map { it.path })
        // the existing reader agrees
        val sf = SerializedFile.parse(file)
        assertEquals(142, sf.objects[0].classId); assertEquals("sharedassets0.assets", sf.externals[1])
        assertArrayEquals(payload, file.copyOfRange(sf.objects[0].offset.toInt(), (sf.objects[0].offset + 1000).toInt()))

        // rewrite externals + platform; object data copied after the new header
        val (head, dataStart) = l.rewrite(l.externals.map { if (it.path == "sharedassets0.assets") SerializedLayout.external("archive:/CAB-x/sharedassets0.assets") else it }, 13)
        val re = head + file.copyOfRange(l.dataOffset.toInt(), file.size)
        val sf2 = SerializedFile.parse(re)
        assertEquals(13, sf2.platform); assertEquals("archive:/CAB-x/sharedassets0.assets", sf2.externals[1])
        assertEquals(dataStart + sf2.objects[0].offset - dataStart, sf2.objects[0].offset)
        assertArrayEquals(payload, re.copyOfRange(sf2.objects[0].offset.toInt(), (sf2.objects[0].offset + 1000).toInt()))
    }

    @Test fun versionStampKeepsLayout() {
        val payload = ByteArray(64) { it.toByte() }
        val file = SerializedLayout.build(21, "2019.4.20f1", 19, typeEntry(142), false, payload, listOf(SerializedLayout.external("x")))
        val l = SerializedLayout.parse(file, file.size.toLong())
        val (head, _) = l.rewrite(l.externals, 13, "2019.4.40f1")
        val re = head + file.copyOfRange(l.dataOffset.toInt(), file.size)
        val sf = SerializedFile.parse(re)
        assertEquals("2019.4.40f1", sf.unityVersion); assertEquals(13, sf.platform)
        assertArrayEquals(payload, re.copyOfRange(sf.objects[0].offset.toInt(), sf.objects[0].offset.toInt() + 64))
    }

    @Test fun bundleWriteRead() {
        val a = ByteArray(5_000_000) { (it % 251).toByte() }
        val b = "hello".toByteArray()
        val f = File.createTempFile("unidroid", ".bundle")
        BundleWriter.write(f, 7, "2019.4.20f1", listOf(
            BundleWriter.Node("CAB-unidroid-x", a.size.toLong(), true) { it.write(a) },
            BundleWriter.Node("CAB-unidroid-x.resS", b.size.toLong(), false) { it.write(b) }))
        val ub = UnityBundle.open({ f.inputStream() }, f.length())
        assertEquals("2019.4.20f1", ub.engineVersion)
        assertEquals(listOf("CAB-unidroid-x", "CAB-unidroid-x.resS"), ub.nodes.map { it.path })
        assertEquals(4, ub.nodes[0].flags)
        assertArrayEquals(a, ub.readAll(ub.nodes[0]))
        assertArrayEquals(b, ub.readAll(ub.nodes[1]))
        assertArrayEquals(a.copyOfRange(4_194_000, 4_194_500), ub.read(ub.nodes[0], 4_194_000, 500))
        f.delete()
    }

    /** Pictures are packed, films stay as they are (Android's player reads them straight from the file), noise is not blown up, and all of it reads back the same. */
    @Test fun bundlesArePackedButNotTheirFilms() {
        val picture = ByteArray(3_000_000) { (it / 700 % 97).toByte() }; val film = ByteArray(1_000_003) { (it % 100).toByte() }; val noise = kotlin.random.Random(5).nextBytes(400_000)
        for (key in listOf(0, 0x55)) {
            val f = File.createTempFile("unidroid", ".bundle")
            BundleWriter.write(f, 7, "2021.3.29f1", listOf(
                BundleWriter.Node("CAB-a", picture.size.toLong(), true) { it.write(picture) },
                BundleWriter.Node("CAB-a.resource", film.size.toLong(), false) { o -> film.toList().chunked(77_777).forEach { o.write(it.toByteArray()) } },
                BundleWriter.Node("CAB-a.resS", noise.size.toLong(), false) { it.write(noise) }), key)
            assertTrue("${f.length()}", f.length() < film.size + noise.size + 700_000)
            val plain = f.readBytes().let { b -> if (key == 0) b else ByteArray(b.size) { (b[it].toInt() xor key).toByte() } }
            assertTrue(String(plain, Charsets.ISO_8859_1).contains(String(film, Charsets.ISO_8859_1)))
            val ub = UnityBundle.open({ plain.inputStream() }, plain.size.toLong())
            assertArrayEquals(picture, ub.readAll(ub.nodes[0])); assertArrayEquals(film, ub.readAll(ub.nodes[1])); assertArrayEquals(noise, ub.readAll(ub.nodes[2]))
            f.delete()
        }
    }

    @Test fun typeTreeWriteRoundTrip() {
        fun n(type: String, name: String, size: Int, level: Int, meta: Int = 0) = TypeTree.Node(type, name, size, level, meta)
        val t = TypeTree(listOf(
            n("AssetBundle", "Base", -1, 0),
            n("string", "m_Name", -1, 1, 0x8000), n("Array", "Array", -1, 2, 0x4000), n("int", "size", 4, 3), n("char", "data", 1, 3),
            n("vector", "m_PreloadTable", -1, 1), n("Array", "Array", -1, 2), n("int", "size", 4, 3),
            n("PPtr<Object>", "data", -1, 3), n("int", "m_FileID", 4, 4), n("SInt64", "m_PathID", 8, 4),
            n("map", "m_Container", -1, 1), n("Array", "Array", -1, 2, 0x4000), n("int", "size", 4, 3),
            n("pair", "data", -1, 3), n("string", "first", -1, 4), n("Array", "Array", -1, 5, 0x4000), n("int", "size", 4, 6), n("char", "data", 1, 6),
            n("AssetInfo", "second", -1, 4), n("int", "preloadIndex", 4, 5), n("int", "preloadSize", 4, 5),
            n("PPtr<Object>", "asset", -1, 5), n("int", "m_FileID", 4, 6), n("SInt64", "m_PathID", 8, 6),
            n("bool", "m_IsStreamedSceneAssetBundle", 1, 1, 0x4000),
            n("int", "m_PathFlags", 4, 1),
        ))
        val m = mapOf(
            "m_Name" to "level0",
            "m_PreloadTable" to listOf(mapOf("m_FileID" to 1, "m_PathID" to 5L)),
            "m_Container" to listOf("r0" to mapOf("preloadIndex" to 0, "preloadSize" to 1, "asset" to mapOf("m_FileID" to 1, "m_PathID" to 5L))),
            "m_IsStreamedSceneAssetBundle" to false, "m_PathFlags" to 7)
        val o = BinOut(); t.write(m, o)
        val back = t.read(Bin(o.toByteArray(), 0, false))
        assertEquals("level0", back["m_Name"])
        assertEquals(5L, ((back["m_PreloadTable"] as List<*>)[0] as Map<*, *>)["m_PathID"])
        val c = (back["m_Container"] as List<*>)[0] as Pair<*, *>
        assertEquals("r0", c.first); assertEquals(1, (c.second as Map<*, *>)["preloadSize"])
        assertEquals(false, back["m_IsStreamedSceneAssetBundle"]); assertEquals(7, back["m_PathFlags"])
    }
}
