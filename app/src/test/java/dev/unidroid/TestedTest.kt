package dev.unidroid

import dev.unidroid.ui.TestedActivity
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class TestedTest {
    @Test fun readsHowFarNameVersionAndNote() {
        val l = TestedActivity.read("# a remark\n+Fly|2022.3|\n=日陰サバイバン (trial)|2017.3|\n\n-Living NPC|6000.3|Needs Entities\n")
        assertEquals(listOf("+Fly/2022.3/", "=日陰サバイバン (trial)/2017.3/", "-Living NPC/6000.3/Needs Entities"), l.map { "${it.how}${it.name}/${it.unity}/${it.note}" })
    }

    @Test fun theListInTheAppIsComplete() {
        val f = listOf("app/src/main/assets/tested.txt", "src/main/assets/tested.txt").map(::File).firstOrNull { it.isFile } ?: return
        val l = TestedActivity.read(f.readText())
        assertTrue(l.size > 100); assertEquals(l.size, l.map { it.name }.distinct().size)
        for (g in l) { assertTrue(g.name, g.how in "+=-" && g.name.isNotEmpty() && Regex("""\d+\.\d+""").matches(g.unity)); if (g.how == TestedActivity.NOT) assertTrue(g.name, g.note.isNotEmpty()) }
    }
}
