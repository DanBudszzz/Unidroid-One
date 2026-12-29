package dev.unidroid

import dev.unidroid.ui.Intro
import dev.unidroid.ui.Tone
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ToneTest {
    @Test fun nothingChosenOrUnknownFollowsThePhone() { assertEquals(Tone.PHONE, Tone.read(null)); assertEquals(Tone.PHONE, Tone.read("green")); assertEquals(null, Tone.PHONE.dark) }
    @Test fun aChoiceIsReadBack() { for (t in Tone.entries) assertEquals(t, Tone.read(t.key)); assertEquals(false, Tone.YELLOW.dark); assertEquals(true, Tone.BLACK.dark) }
    /** The name must stand still long enough to be read, and the whole must not keep anyone waiting. */
    @Test fun theIntroHasTimeToBeSeen() {
        assertTrue(Intro.DRAWN >= 800 && Intro.CUT >= Intro.DRAWN && Intro.NAME >= Intro.CUT)
        assertTrue(Intro.OPEN - (Intro.NAME + 540) >= 400); assertTrue(Intro.END in 2500f..3200f)
    }
}
