package dev.unidroid

import dev.unidroid.player.FingerMouse
import org.junit.Assert.assertEquals
import org.junit.Test

class FingerMouseTest {
    private val sent = ArrayList<String>(); private val waiting = ArrayList<Pair<Long, () -> Unit>>(); private var now = 0L
    private val mouse = FingerMouse({ ms, what -> waiting += now + ms to what }) { a, x, y -> sent += "$now $a ${x.toInt()},${y.toInt()}" }
    private fun until(t: Long) { while (true) { val n = waiting.filter { it.first <= t }.minByOrNull { it.first } ?: break; waiting -= n; now = n.first; n.second() }; now = t }

    @Test fun aQuickTapHoversPressesAndStays() {
        mouse.down(5f, 6f, now); until(20); mouse.up(5f, 6f, now); until(500)
        assertEquals(listOf("0 HOVER 5,6", "45 PRESS 5,6", "105 RELEASE 5,6", "105 HOVER 5,6"), sent)
    }
    @Test fun aLongPressEndsWithTheFinger() {
        mouse.down(5f, 6f, now); until(400); mouse.up(7f, 8f, now); until(900)
        assertEquals(listOf("0 HOVER 5,6", "45 PRESS 5,6", "400 RELEASE 7,8", "400 HOVER 7,8"), sent)
    }
    @Test fun aDragStaysPressed() {
        mouse.down(0f, 0f, now); until(10); mouse.move(1f, 0f); until(60); mouse.move(9f, 0f); until(200); mouse.up(10f, 0f, now)
        assertEquals(listOf("0 HOVER 0,0", "10 HOVER 1,0", "45 PRESS 1,0", "60 DRAG 9,0", "200 RELEASE 10,0", "200 HOVER 10,0"), sent)
    }
    @Test fun twoFastTapsAreTwoClicks() {
        mouse.down(1f, 1f, now); until(10); mouse.up(1f, 1f, now); until(70); mouse.down(2f, 2f, now); until(80); mouse.up(2f, 2f, now); until(500)
        assertEquals(2, sent.count { "PRESS" in it }); assertEquals(2, sent.count { "RELEASE" in it })
    }
    @Test fun aCancelledGestureLetsGo() {
        mouse.down(1f, 1f, now); until(100); mouse.cancel(); until(500)
        assertEquals(1, sent.count { "RELEASE" in it })
        sent.clear(); mouse.down(1f, 1f, now); mouse.cancel(); until(900); assertEquals(0, sent.count { "PRESS" in it })
    }
}
