package app.skiin.ui

import app.skiin.core.Rules
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Where a cold start leads, spec 01 ("מסך עלייה") and ruling 7 of the rules file. */
class BootTest {
    @Test
    fun firstRunOpensWelcome() = assertEquals(listOf(Dest.Welcome), Boot.route(false, 1, false))

    @Test
    fun aCutFirstRunOpensAtTheLastStepWithTheEarlierOnesUnderIt() {
        assertEquals(listOf(Dest.Welcome, Dest.Privacy), Boot.route(false, 2, false))
        assertEquals(listOf(Dest.Welcome, Dest.Privacy, Dest.Permissions), Boot.route(false, 3, true))
        assertEquals(listOf(Dest.Welcome, Dest.Privacy, Dest.Permissions), Boot.route(false, 4, true))
    }

    @Test
    fun permissionsAreNeverReachedWithoutTheSavedConsent() =
        assertEquals(listOf(Dest.Welcome, Dest.Privacy), Boot.route(false, 3, false))

    @Test
    fun aFinishedFirstRunOpensHome() = assertEquals(listOf(Dest.Tabs), Boot.route(true, 4, true))

    @Test
    fun theResortHomeLastsTwentyFourHours() {
        val hour = 3_600_000L
        val now = 1_000 * hour
        assertTrue(Boot.recentlyInResort(now - 23 * hour, now))
        assertFalse(Boot.recentlyInResort(now - 25 * hour, now))
        assertFalse(Boot.recentlyInResort(0, now))
        assertEquals(24 * hour, Rules.RECENT_RESORT_MS)
    }

    @Test
    fun aSecondQuickTapOpensTheNextScreenOnce() {
        val s = ShellState()
        s.start(Dest.Welcome)
        s.go(Dest.Privacy)
        s.go(Dest.Privacy)
        assertEquals(2, s.depth)
        assertTrue(s.back())
        assertEquals(Dest.Welcome, s.top)
        assertFalse(s.back())
    }

    @Test
    fun aClosedScreenLosesItsSavedStateAndACoveredOneKeepsIt() {
        val welcome = EntryKeys.of(1, Dest.Welcome)
        val privacy = EntryKeys.of(2, Dest.Privacy)
        val terms = EntryKeys.of(3, Dest.Soon(7))
        // going forward closes nothing
        assertEquals(emptyList<String>(), EntryKeys.dead(listOf(welcome, privacy), terms))
        // back from the terms to the privacy screen: only the terms are gone
        assertEquals(listOf(terms), EntryKeys.dead(listOf(welcome, privacy, terms), privacy))
        // the first run ends and the stack starts again from the tabs: all of it is gone
        val tabs = EntryKeys.of(1, Dest.Tabs)
        assertEquals(listOf(welcome, privacy, terms), EntryKeys.dead(listOf(welcome, privacy, terms), tabs))
        // two different screens at the same depth never share a name
        assertFalse(EntryKeys.of(2, Dest.Settings) == EntryKeys.of(2, Dest.Soon(7)))
        assertFalse(EntryKeys.of(2, Dest.Soon(7)) == EntryKeys.of(2, Dest.Soon(8)))
    }
}
