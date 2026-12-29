package dev.unidroid

import dev.unidroid.ui.Verdict
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.net.URI
import java.net.URLDecoder

class VerdictTest {
    private fun folder() = File.createTempFile("verdict", "").apply { delete(); mkdirs(); deleteOnExit() }

    @Test fun isAskedOnceAndOnlyAboutAGameThatWasPlayed() {
        val d = folder(); assertFalse(Verdict.asks(d)); Verdict.add(d, 200); assertFalse(Verdict.asks(d)); Verdict.add(d, 100); assertTrue(Verdict.asks(d))
        Verdict.said(d, "works"); assertFalse(Verdict.asks(d)); d.deleteRecursively()
    }
    @Test fun aBadEndStartsTheCountAnew() { val d = folder(); Verdict.add(d, 900); Verdict.startOver(d); assertFalse(Verdict.asks(d)); Verdict.add(d, 299); assertFalse(Verdict.asks(d)); d.deleteRecursively() }

    @Test fun theFormsAddressKeepsEveryTitle() {
        val title = "雨 & “Rain” #2 100% a+b=c"; val u = Verdict.form("game-works", "game" to title, "gaps" to " ", "phone" to "A B")
        assertFalse("no empty fields", "gaps=" in u); assertFalse("+" in u)
        val q = URI(u).rawQuery.split("&").associate { p -> p.substringBefore("=") to URLDecoder.decode(p.substringAfter("="), "UTF-8") }
        assertEquals("game-works.yml", q["template"]); assertEquals(title, q["game"]); assertEquals("A B", q["phone"])
        assertTrue(Verdict.form("game", "more" to "x".repeat(9000)).length < 2000)
    }
}
