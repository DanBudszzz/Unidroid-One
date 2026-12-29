package dev.unidroid

import dev.unidroid.assets.Bc7
import dev.unidroid.io.GameNode
import dev.unidroid.library.ExeIcon
import dev.unidroid.library.Field
import dev.unidroid.library.GameSettings
import dev.unidroid.player.LoadingCard
import dev.unidroid.ui.Games
import dev.unidroid.ui.Look
import dev.unidroid.ui.Preparing
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.io.ByteArrayInputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder

class LookTest {
    /** Whatever colour a game's picture has, everything on its card can be read. */
    @Test fun everyCardCanBeRead() {
        for (night in listOf(false, true)) {
            for (hue in 0 until 360 step 3) for (c in 0..10) { val f = Field.of(Field.Companion.Tone(hue.toFloat(), c / 10f), night)
                assertTrue("title at $hue/$c night=$night: ${Field.contrast(f.over, f.ground)}", Field.contrast(f.over, f.ground) >= 6f); assertTrue("small text at $hue/$c night=$night: ${Field.contrast(f.quiet, f.ground)}", Field.contrast(f.quiet, f.ground) >= 4.5f) }
            Field.own(night).let { assertTrue(Field.contrast(it.over, it.ground) >= 7f); assertTrue(Field.contrast(it.quiet, it.ground) >= 4.5f) }
        }
    }
    @Test fun aCardTakesTheColourOfItsPicture() {
        val red = IntArray(100) { if (it < 60) 0xFFC03020.toInt() else 0xFFEEEEEE.toInt() }; assertEquals(6f, Field.tone(red).hue, 4f)
        val grey = IntArray(100) { 0xFF808080.toInt() }; assertEquals(0f, Field.tone(grey).colour, 0f)
        assertEquals(Field.toneOf("Fly").hue, Field.toneOf("Fly").hue, 0f)
    }
    @Test fun convertingIsToldInPlainWords() {
        assertEquals("Converting scene 3 of 12", Preparing.plain("Converting scene 3 of 12")!!.first)
        val steps = listOf("Reading Assembly-CSharp.dll", "Converting shared data", "Converting pictures and sounds, part 1 of 4", "Converting pictures and sounds, part 4 of 4", "Converting scene 1 of 4", "Converting scene 4 of 4", "Converting StreamingAssets/a", "Setting up the engine for this game").map { Preparing.plain(it)!!.second }
        assertEquals("never goes back", steps.sorted(), steps); assertTrue(steps.last() < 1f)
        assertNull("notes for the log stay there", Preparing.plain("Compatibility packs: none"))
    }
    @Test fun theLoadingCardKnowsWhenTheGameIsThere() {
        assertEquals(LoadingCard.DONE, LoadingCard.stage("  21.35s [Log] [Unidroid] started scene 0 (Assets/Scenes/mainmenu.unity)"))
        assertTrue(LoadingCard.stage("[Unidroid] engine bridge: fitting the game's code to this engine (first start only)")!!.contains("only this once")); assertNull(LoadingCard.stage("GfxDevice"))
    }
    @Test fun gamesWithoutANameGetTheirFolders() {
        assertEquals("Shi Guang", Games.niceTitle("My project (4)", "Shi_Guang")); assertEquals("My project", Games.niceTitle("My project", "Build"))
        assertEquals("飞 Fly", Games.niceTitle("飞 Fly", "Windows")); assertEquals("Project Zero", Games.niceTitle("Project Zero", "x"))
    }
    @Test fun buttonsAreOffUntilSomeoneWantsThem() {
        assertFalse(GameSettings().keyOverlay); assertFalse("the old default wasn't anyone's choice", GameSettings.fromJson(JSONObject().put("api", "AUTO").put("overlay", true)).keyOverlay)
        assertTrue(GameSettings.fromJson(GameSettings(keyOverlay = true).toJson()).keyOverlay)
    }
    @Test fun timesAreTold() {
        val now = 1_000_000_000_000L; fun a(minutes: Long) = Look.ago(now - minutes * 60000, now)
        assertEquals(listOf("just now", "1 minute ago", "1 hour ago", "5 hours ago", "yesterday", "3 days ago"), listOf(0L, 1, 60, 300, 1500, 4400).map { a(it) })
    }

    /** One block of BC7's plainest kind (mode 6): two colours and everything between them. */
    @Test fun bc7() {
        val d = ByteArray(16); var pos = 0; fun put(v: Int, n: Int) { for (i in 0 until n) { if ((v shr i) and 1 == 1) d[pos shr 3] = (d[pos shr 3].toInt() or (1 shl (pos and 7))).toByte(); pos++ } }
        put(1 shl 6, 7); put(127, 7); put(0, 7); put(0, 7); put(127, 7); put(0, 7); put(0, 7); put(127, 7); put(127, 7); put(1, 1); put(0, 1); put(0, 3); for (i in 1 until 16) put(i, 4)
        val out = IntArray(16); Bc7.block(d, 0, out); assertEquals(0xFFFF0101.toInt(), out[0]); assertEquals(0xFE00FE00.toInt(), out[15]); assertTrue((out[8] shr 16) and 255 in 100..150)
        for (n in 2..3) for (p in 0 until 64) for (s in 0 until n) assertEquals("the fixed pixel of part $s lies in it ($n, $p)", s, Bc7.subset(n, p, Bc7.anchor(n, p, s)))
    }

    /** The smallest .exe with an icon in it. */
    @Test fun iconOfAnExe() {
        val png = byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 1, 2, 3, 4, 5, 6); val res = ByteBuffer.allocate(512).order(ByteOrder.LITTLE_ENDIAN); val base = 0x3000
        fun dir(at: Int, vararg e: Pair<Int, Int>) { res.putShort(at + 14, e.size.toShort()); e.forEachIndexed { i, (id, to) -> res.putInt(at + 16 + i * 8, id); res.putInt(at + 20 + i * 8, to) } }
        val sub = Int.MIN_VALUE; dir(0, 3 to (sub or 32), 14 to (sub or 56)); dir(32, 7 to (sub or 80)); dir(56, 1 to (sub or 104)); dir(80, 0 to 128); dir(104, 0 to 144)
        res.putInt(128, base + 200); res.putInt(132, png.size); res.putInt(144, base + 160); res.putInt(148, 20); res.putShort(164, 1); res.putShort(172, 32); res.putInt(174, png.size); res.putShort(178, 7); res.position(200); res.put(png)
        val exe = ByteBuffer.allocate(1024 + 512).order(ByteOrder.LITTLE_ENDIAN); exe.putShort(0, 0x5A4D); exe.putInt(0x3C, 128); exe.putInt(128, 0x4550); exe.putShort(134, 1); exe.putShort(148, 240); exe.putShort(152, 0x20B); exe.putInt(152 + 112 + 16, base)
        val s = 152 + 240; exe.putInt(s + 8, 512); exe.putInt(s + 12, base); exe.putInt(s + 16, 512); exe.putInt(s + 20, 1024); exe.position(1024); exe.put(res.array()); val bytes = exe.array()
        val node = object : GameNode { override val name = "Game.exe"; override val isDirectory = false; override val size = bytes.size.toLong(); override fun children() = emptyList<GameNode>(); override fun open() = ByteArrayInputStream(bytes) }
        val i = ExeIcon.read(node)!!; assertEquals(256, i.size); assertArrayEquals(png, i.png); assertNull(ExeIcon.read(object : GameNode by node { override fun open() = ByteArrayInputStream(ByteArray(2000)) }))
    }
}
