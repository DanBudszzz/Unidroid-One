package dev.unidroid.player

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class RescueTest {
    // as the engine really wrote it when UsoNatsu ran without the repair for its structs
    private val uso = """stopped 11 7b00000020
thread UnityMain
in libil2cpp.so 1d02cb8
from libil2cpp.so 10d8f70
game UnityEngine.CoreModule.dll|UnityEngine.UnitySynchronizationContext|Exec|
game U0__.dll|Naninovel.Async.Internal.ContinuationQueue|RunCore|
game U0__.dll|Naninovel.Commands.Wait/<WaitForTimerAsync>d__5|MoveNext|
game U0__.dll|Naninovel.AsyncToken|get_Completed|
end
"""
    @Test fun leavesOutExactlyWhereItStopped() {
        val t = Trouble.stopped(uso); assertEquals("libil2cpp.so", t.library); assertEquals("UnityMain", t.thread); assertEquals(3, t.functions.size)
        val w = Rescue.next(Ways(), t, sure = true)!!; assertEquals(listOf("U0__.dll|Naninovel.AsyncToken|get_Completed|"), w.left); assertEquals(1, w.tries)
        // the same place again although it is left out: then who called it
        assertEquals("U0__.dll|Naninovel.Commands.Wait/<WaitForTimerAsync>d__5|MoveNext|", Rescue.next(w, t, sure = true)!!.left[1])
    }
    @Test fun chanceInTheMiddleOfAGameCostsNothing() {
        val t = Trouble.stopped(uso); val once = Rescue.next(Ways(), t, sure = false)!!; assertFalse(once.any); assertEquals(1, once.seen.size)
        assertTrue(Rescue.next(once, t, sure = false)!!.any)
        assertFalse(Rescue.next(Ways(), Trouble(Trouble.Kind.STOPPED), sure = false)!!.any)
    }
    @Test fun eachOfOurHelpersCanBeTheCause() {
        fun step(text: String, w: Ways = Ways()) = Rescue.next(w, Trouble.stopped(text), true)!!
        assertEquals(listOf("Cry.Aes::Round"), step("stopped 11 0\nthread UnityMain\nloop Cry.Aes::Round\ngame A.dll|B|C|\nend\n").slow)
        assertEquals(listOf("loops"), step("stopped 11 0\nthread UnityMain\nloop Cry.Aes::Round\nend\n", Ways(slow = listOf("Cry.Aes::Round"))).off)
        assertEquals(listOf("twins"), step("stopped 11 0\nthread UnityMain\nin libpurismcore5.so 12\ngame A.dll|B|C|\nend\n").off)
        val gfx = "stopped 11 0\nthread UnityGfxDeviceW\nin libGLESv2_adreno.so 12\nend\n"; assertEquals(listOf("shaders"), step(gfx).off); assertEquals(listOf("shaders", "pipeline"), step(gfx, step(gfx)).off)
    }
    @Test fun findsWhatItHangsIn() {
        val t = Trouble.stuck("sample\ngame A.dll|Main|Update|\ngame A.dll|Main|Wait|8\ngame A.dll|Net|Ask|\nsample\ngame A.dll|Main|Update|\ngame A.dll|Main|Wait|8\nsample\ngame A.dll|Main|Update|\ngame A.dll|Main|Wait|8\ngame A.dll|Clock|Now|\nend\n")
        assertEquals("A.dll|Main|Wait|8", t.functions.first()); assertEquals("A.dll|Main|Wait|8", Rescue.next(Ways(), t, true)!!.left.single())
        assertTrue(Trouble.stuck("").functions.isEmpty())
    }
    @Test fun endsAfterAWhile() {
        var w = Ways(); var n = 0; val t = Trouble(Trouble.Kind.STOPPED); while (true) { w = Rescue.next(w, t, true) ?: break; n++ }; assertEquals(5, n)
        assertNull(Rescue.next(Ways(tries = Rescue.MOST), Trouble.stopped(uso), true))
    }
    @Test fun survivesTheFileAndAnUpdate() {
        val dir = File.createTempFile("ways", "").apply { delete(); mkdirs() }
        try {
            File(dir, "patched").mkdirs(); val w = Rescue.next(Ways(app = "41"), Trouble.stopped(uso), true)!!; Ways.keep(dir, w); assertFalse(File(dir, "patched").exists())
            assertEquals(w.text(), Ways.of(dir).text()); Ways.afterUpdate(dir, "41"); assertTrue(Ways.of(dir).any); Ways.afterUpdate(dir, "42"); assertFalse(Ways.of(dir).any); assertFalse(File(dir, Ways.FILE).exists())
        } finally { dir.deleteRecursively() }
    }
}
