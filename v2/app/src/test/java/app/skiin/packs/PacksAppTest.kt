package app.skiin.packs

import app.skiin.core.Rules
import app.skiin.core.packs.PackNet
import app.skiin.core.packs.QueueItem
import app.skiin.core.packs.QueueState
import app.skiin.sites.SiteText
import app.skiin.ui.Boot
import app.skiin.ui.Dest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The phone side of the downloads that needs no phone: the first-run step, progress, and numbers in Hebrew text. */
class PacksAppTest {
    @Test
    fun aFirstRunCutAtItsFourthStepOpensThereAgain() {
        val step = Rules.ONBOARDING_STEPS
        assertEquals(
            listOf(Dest.Welcome, Dest.Privacy, Dest.Permissions, Dest.MainCountries(firstRun = true)),
            Boot.start(false, step, true),
        )
        // the permissions step not finished yet, or the first run done: as before
        assertEquals(listOf(Dest.Welcome, Dest.Privacy, Dest.Permissions), Boot.start(false, 3, true))
        assertEquals(listOf(Dest.Tabs), Boot.start(true, step, true))
        // never past the privacy step without its consent
        assertEquals(listOf(Dest.Welcome, Dest.Privacy), Boot.start(false, step, false))
    }

    @Test
    fun progressNeverSaysAHundredBeforeTheLastByte() {
        assertEquals(40, PackProgress(400, 1000).percent)
        assertEquals(99, PackProgress(999_999, 1_000_000).percent)
        assertEquals(100, PackProgress(1000, 1000).percent)
        assertEquals(0, PackProgress(5, 0).percent)
    }

    @Test
    fun aRunningItemIsReadyWhateverItsSavedState() {
        val item = QueueItem(QueueItem.ofCountry("AT"), 1L, cellular = false)
        val now = PacksNow(listOf(item), emptyMap(), setOf(item.target), PackNet.Cellular, 1L)
        assertEquals(QueueState.Ready, now.state(item.target))
        val waiting = PacksNow(listOf(item), emptyMap(), emptySet(), PackNet.Cellular, 1L)
        assertEquals(QueueState.WaitingWifi, waiting.state(item.target))
        assertNull(waiting.state(QueueItem.ofCountry("FR")))
    }

    @Test
    fun rangesAndSizesKeepTheirOrderInsideHebrewText() {
        // U+2066 ... U+2069: a left-to-right isolate, so "1,349–2,868" does not turn round in an RTL line
        assertEquals("\u2066" + "1,349–2,868" + "\u2069", SiteText.altitudesShown(1349, 2868))
        assertNull(SiteText.altitudesShown(1349, 0))
        assertEquals("\u2066" + "12 MB" + "\u2069", PackText.mb(11_200_000))
        assertEquals("\u2066" + "40%" + "\u2069", PackText.percent(40))
        assertTrue(PackText.gb(3_456_000_000).contains("3.4 GB"))
    }
}
