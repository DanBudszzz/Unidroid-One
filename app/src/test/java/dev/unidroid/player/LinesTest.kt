package dev.unidroid.player

import org.junit.Assert.*
import org.junit.Test

class LinesTest {
    @Test fun aLine() { val l = Line.of("Sayori\tHey!\\nWait \\\\n for me")!!; assertEquals("Sayori", l.who); assertEquals("Hey!\nWait \\n for me", l.what) }
    @Test fun halfALineGivesWay() { val f = java.io.File.createTempFile("lines", ".txt"); try { f.writeText("A\tHel\nA\tHello\nB\tHello you\nB\tHello you\nB\tBye\n"); assertEquals(listOf("Hello", "Hello you", "Bye"), Line.read(f).map { it.what }); assertEquals(listOf("Bye"), Line.read(f, 1).map { it.what }) } finally { f.delete() } }
    @Test fun nothing() { assertNull(Line.of("no tab")); assertNull(Line.of("who\t ")); assertEquals("a\\", Line.of("\ta\\")!!.what); assertEquals(emptyList<Line>(), Line.read(java.io.File("/not/there"))) }
}
