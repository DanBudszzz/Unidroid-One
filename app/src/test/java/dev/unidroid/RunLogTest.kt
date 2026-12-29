package dev.unidroid

import dev.unidroid.player.Evidence
import dev.unidroid.player.RunLog
import dev.unidroid.player.Wrong
import dev.unidroid.ui.Reports
import dev.unidroid.ui.Verdict
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.net.URLDecoder

class RunLogTest {
    private fun folder() = File.createTempFile("runs", "").apply { delete(); mkdirs(); deleteOnExit() }
    private val t0 = 1_790_000_000_000L

    @Test fun aRunIsReadAsItWasWritten() {
        val d = folder(); val r = RunLog.begin(d, listOf("app" to "Alpha 46", "game" to "雨=の\n夜"), t0)
        RunLog.add(r, t0, "first picture", t0 + 9_000)
        RunLog.add(r, t0, "now fps=58 slow=16.9 mem=812 free=2100 volume=0", t0 + 20_000); RunLog.add(r, t0, "in longest=830 sound=0.3 playing=1 errors=2", t0 + 20_000)
        RunLog.add(r, t0, RunLog.mark(Wrong.SOUND, "player", "wrong-1.jpg"), t0 + 25_000); RunLog.add(r, t0, RunLog.mark(Wrong.STOPS, "unidroid", null, "It stopped by itself."), t0 + 70_000); RunLog.add(r, t0, "ended by the player", t0 + 71_000)
        val x = RunLog.read(r); assertEquals("雨=の 夜", x.head["game"]); assertEquals(t0, x.began); assertEquals(9, x.first); assertEquals(71, x.seconds); assertEquals("by the player", x.end); assertTrue(x.muted); assertEquals(true, x.heard)
        val (a, b) = x.marks; assertEquals(Wrong.SOUND, a.what); assertTrue(a.player); assertEquals("wrong-1.jpg", a.picture); assertEquals("", a.why)
        assertFalse(b.player); assertEquals(null, b.picture); assertEquals("It stopped by itself.", b.why)
        RunLog.add(r, "wrong=text by=player said afterwards"); assertEquals(71, RunLog.read(r).seconds); assertEquals(Wrong.TEXT, RunLog.read(r).marks.last().what)
        assertTrue(x.summary().toString(), x.summary().any { "59 pictures a second" in it && "830 ms" in it } && x.summary().any { "volume was at 0" in it }); d.deleteRecursively()
    }
    @Test fun aNewRunTakesNothingFromTheOneBefore() {
        val d = folder(); val names = ArrayList<String>()
        for (i in 0..6) { val r = RunLog.begin(d, listOf("n" to "$i"), t0 + i * 60_000); names += r.name; File(d, "runner.log").apply { writeText("log $i"); setLastModified(t0 + i * 60_000 + 5000) } }
        val all = RunLog.all(d); assertEquals(5, all.size); assertEquals(names.last(), all[0].name)
        assertEquals("log 5", RunLog.engine(d, all[1]).readText()); assertEquals("log 6", RunLog.engine(d, all[0]).readText()); assertFalse(File(all[0], RunLog.ENGINE).exists())
        assertNotEquals(RunLog.begin(d, emptyList(), t0 + 900_000).name, RunLog.begin(d, emptyList(), t0 + 900_000).name)
        assertTrue(RunLog.parse("").summary().isNotEmpty()); d.deleteRecursively()
    }
    @Test fun oneReportForOneRunUntilThereIsMoreToSay() {
        val d = folder(); val r = RunLog.begin(d, emptyList(), t0); val zip = File(d, "a.zip"); assertFalse(Reports.fresh(zip, r)); zip.writeText("x"); File(r, RunLog.FILE).setLastModified(t0); zip.setLastModified(t0 + 5000); assertTrue(Reports.fresh(zip, r))
        RunLog.add(r, "wrong=text by=player"); assertFalse(Reports.fresh(zip, r)); d.deleteRecursively()
    }
    @Test fun findsTheErrorsAndWhereTheyCameFrom() {
        val log = "Unidroid runner\n   3.27s [Log] [Unidroid]   redirects done (0), stubs 0\n   4.00s [Log] Hello\n   5.10s [Exception] NullReferenceException: no 12\nUnityEngine.Object.Get (System.Int32 a) (at <00>:0)\nGame.Scene+<Run>d__4.MoveNext () (at <00>:0)\n" +
            "   6.10s [Exception] NullReferenceException: no 13\nUnityEngine.Object.Get (System.Int32 a) (at <00>:0)\nGame.Scene+<Run>d__4.MoveNext () (at <00>:0)\n   7.00s [Error] No file\n"
        val f = Evidence.faults(log); assertEquals(2, f.size); assertEquals(2, f[0].times); assertEquals("Game.Scene+<Run>d__4.MoveNext", f[0].where); assertEquals("5.10", f[0].at); assertEquals("", f[1].where)
        val q = Evidence.quiet(log); assertFalse("redirects done" in q); assertTrue("Hello" in q && q.startsWith("(1 lines"))
    }
    @Test fun readsHowTheProcessBrokeDown() {
        val log = "12-29 17:00:00.000  10  10 I Unity   : fine\n12-29 17:00:01.000  10  12 F libc    : Fatal signal 11 (SIGSEGV), code 1 in tid 12\n12-29 17:00:01.100  20  20 F DEBUG   : *** *** ***\n12-29 17:00:01.100  20  20 F DEBUG   : signal 11 (SIGSEGV)\n12-29 17:00:01.100  20  20 F DEBUG   :     x0  0000\n" +
            "12-29 17:00:01.200  20  20 F DEBUG   :       #00 pc 0000000000123456  /data/app/x/lib/arm64/libunity.so (Foo::Bar(int)+44) (BuildId: abc)\n12-29 17:00:01.200  20  20 F DEBUG   :       #01 pc 01  /data/app/x/lib/arm64/libil2cpp.so\n"
        val c = Evidence.crash(log); assertTrue(c.toString(), c.any { it.startsWith("#00") } && c.none { it.startsWith("x0") }); assertEquals("libunity.so (Foo::Bar(int)", Evidence.place(c)); assertTrue(Evidence.crash("nothing").isEmpty())
    }
    @Test fun theSameTroubleHasTheSameCode() {
        val a = Evidence.code("Rain", Wrong.STOPS, "libunity.so (Foo+44"); assertTrue(Regex("U-[A-HJ-NP-Z2-9]{6}").matches(a)); assertEquals(a, Evidence.code(" rain", Wrong.STOPS, "libunity.so (Foo+91"))
        assertNotEquals(a, Evidence.code("Rain", Wrong.STOPS, "libil2cpp.so")); assertNotEquals(a, Evidence.code("Rain", Wrong.SOUND)); assertEquals(Evidence.code("Rain", Wrong.SOUND, "x"), Evidence.code("Rain", Wrong.SOUND))
    }
    @Test fun nothingAboutThePhonesFoldersGetsOut() {
        assertEquals("No …/Rain_Data/a b.txt", Evidence.scrub("No /storage/emulated/0/Books/Jo's things/Rain_Data/a b.txt")); assertEquals("at …/x.dll", Evidence.scrub("at /data/user/0/dev.unidroid/files/x.dll")); assertEquals("1/2 and/or", Evidence.scrub("1/2 and/or"))
    }
    @Test fun theFormTakesWhatFits() {
        val long = (1..500).joinToString("\n") { "line $it 雨 & more" }; val u = Verdict.fill(Verdict.form("game", "game" to "雨"), "facts", long)
        assertTrue(u.length <= 4600); val got = URLDecoder.decode(u.substringAfter("&facts="), "UTF-8"); assertTrue(long.startsWith(got) && got.lines().size > 20); assertEquals("a", Verdict.fill("a", "facts", " "))
    }
}
