package dev.unidroid.player

import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class LowEndTest {
    @get:Rule val folder = TemporaryFolder()
    private val none = Noticed(emptyList())
    private fun plan(memory: Int, chip: String = "Adreno (TM) 740", mode: LowEnd.Mode = LowEnd.Mode.AUTO, w: Ways = Ways(), n: Noticed = none, short: Int = 1080) = LowEnd.decide(mode, LowEnd.Phone(memory, chip, short), w, n)

    @Test fun strongPhonesAreLeftAlone() { assertEquals(0, plan(7400).level); assertEquals(0, plan(11000, "Mali-G715-Immortalis MC11").level); assertEquals(0, plan(11000, "Adreno (TM) 660").level) }
    @Test fun littleMemoryTurnsItOn() { assertEquals(1, plan(3700).level); assertEquals(900, plan(3700).height); assertEquals(2, plan(2800).level); assertEquals(720, plan(2800).height) }
    @Test fun unknownMemoryIsNotLittle() = assertEquals(0, plan(0).level)
    @Test fun weakChipsTurnItOn() {
        for (c in listOf("Mali-G52", "Mali-G52 MC2", "Mali-G57 MC2", "Mali-G31", "Mali-T830", "Adreno (TM) 506", "Adreno (TM) 610", "Adreno (TM) 619", "Adreno (TM) 702", "PowerVR Rogue GE8320", "PowerVR B-Series BXM-8-256", "Mali-G72 MP3")) assertTrue(c, LowEnd.weak(c))
        for (c in listOf("Mali-G77 MC9", "Mali-G78", "Mali-G710 MC10", "Mali-G610 MC6", "Mali-G68 MC4", "Mali-G615", "Mali-G720-Immortalis", "Adreno (TM) 620", "Adreno (TM) 650", "Adreno (TM) 710", "Adreno (TM) 730", "Adreno (TM) 830", "Xclipse 920", "")) assertFalse(c, LowEnd.weak(c))
        plan(7400, "Mali-G57 MC2").let { assertEquals(1, it.level); assertEquals(720, it.height); assertEquals(LowEnd.Why.CHIP, it.why) }
    }
    @Test fun aSmallScreenNeedsNoLargePicture() = assertEquals(720, plan(5000, short = 720).height)
    @Test fun theChoiceCounts() { assertEquals(0, plan(2800, mode = LowEnd.Mode.OFF).level); assertEquals(1, plan(11000, mode = LowEnd.Mode.ON).level); assertEquals(720, plan(11000, mode = LowEnd.Mode.ON).height) }
    @Test fun runningOutOfMemoryGoesFurther() { val p = plan(7400, w = Ways(off = listOf("detail"))); assertEquals(2, p.level); assertEquals(LowEnd.Why.FULL, p.why) }
    @Test fun aSlowRunMakesThePictureSmaller() {
        assertEquals(720, plan(11000, n = Noticed(listOf("slow=600"))).height); assertEquals(540, plan(11000, n = Noticed(listOf("slow=600", "slow=520"))).height)
        assertEquals("full size again when it didn't help", 0, plan(11000, n = Noticed(listOf("slow=600", "nohelp=590"))).level)
    }
    @Test fun sizes() { assertEquals(1280 to 720, LowEnd.fit(1920, 1080, 720)); assertEquals(1600 to 900, LowEnd.fit(1920, 1080, 900)); assertEquals(960 to 720, LowEnd.fit(1440, 1080, 720)); assertEquals(1280 to 720, LowEnd.fit(1280, 720, 900)); assertEquals(1920 to 1080, LowEnd.fit(1920, 1080, 0)); assertEquals(0 to 720, LowEnd.fit(0, 1080, 720)) }

    // ---- noticing ---------------------------------------------------------------------------------------------------

    /** Feeds the same look every two seconds; what was said and when. */
    private fun watch(n: Noticer, seconds: Int, from: Int = 0, touched: Long = -1, look: (Int) -> Noticer.Look): List<Pair<Int, Noticer.Word>> =
        (from..from + seconds step 2).mapNotNull { s -> n.look(s * 1000L, look(s), touched)?.let { s to it } }
    private fun look(dark: Int = 0, white: Int = 0, pink: Int = 0, pace: Int = 166, still: Int = 0, looks: Int = 9) = Noticer.Look(looks, still, dark, white, pink, pace)

    @Test fun aGameThatRunsWellSaysNothing() = assertEquals(emptyList<Any>(), watch(Noticer(none), 600) { look() })
    @Test fun nobodyLooksNothingIsSaid() = assertEquals(emptyList<Any>(), watch(Noticer(none), 600) { look(dark = 1000, looks = 0) })
    @Test fun blackFromTheStartAsksThenActs() = assertEquals(listOf(30 to Noticer.Word.ASK, 76 to Noticer.Word.ACT), watch(Noticer(none), 300) { look(dark = 1000, still = 9000) })
    @Test fun blackWhileSomebodyPlaysOnlyAsks() = assertEquals(listOf(30 to Noticer.Word.ASK), watch(Noticer(none), 300, touched = 35_000) { look(dark = 1000, still = 9000) })
    @Test fun aBlackSceneInBetweenIsNoTrouble() = assertEquals(emptyList<Any>(), watch(Noticer(none), 300) { s -> if (s in 50..100) look(dark = 1000) else look() })
    @Test fun whiteForLongLaterAsksButNeverActs() { val n = Noticer(none); assertEquals(listOf(72 to Noticer.Word.ASK), watch(n, 300) { s -> if (s > 10) look(white = 1000) else look() }); assertEquals("white", n.colour) }
    @Test fun pinkThatStays() = assertEquals(listOf(58 to Noticer.Word.PINK), watch(Noticer(none), 300) { look(pink = 40) })
    @Test fun slowIsSaidOnce() { val n = Noticer(none); assertEquals(1, watch(n, 300) { look(pace = 700) }.size); assertEquals("slow=700", n.line) }
    @Test fun thirtyPicturesASecondAreFine() = assertEquals(emptyList<Any>(), watch(Noticer(none), 300) { look(pace = 420) })
    @Test fun slowOnlyWhileLoadingIsFine() = assertEquals(emptyList<Any>(), watch(Noticer(none), 300) { s -> look(pace = if (s < 30) 2000 else 170) })
    @Test fun stillPicturesSayNothingAboutSpeed() = assertEquals(emptyList<Any>(), watch(Noticer(none), 300) { look(pace = 900, still = 4000) })
    @Test fun aSmallerPictureThatDoesNotHelpIsTakenBack() { val n = Noticer(Noticed(listOf("slow=700"))); watch(n, 300) { look(pace = 690) }; assertEquals("nohelp=690", n.line) }
    @Test fun aSmallerPictureThatHelpsALittleGoesOn() { val n = Noticer(Noticed(listOf("slow=700"))); watch(n, 300) { look(pace = 560) }; assertEquals("slow=560", n.line) }

    @Test fun theListIsKeptForOneVersion() {
        val d = folder.root; Noticed.begin(d, "a"); Noticed.add(d, "plain=UI/Glow"); Noticed.add(d, "plain=UI/Glow"); Noticed.begin(d, "a")
        assertEquals(listOf("UI/Glow"), Noticed.of(d).plain); assertEquals(1, Noticed.of(d).words().size); Noticed.begin(d, "b"); assertEquals(emptyList<String>(), Noticed.of(d).plain)
    }
}
