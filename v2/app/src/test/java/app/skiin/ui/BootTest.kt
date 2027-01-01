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

    @Test
    fun theNamesRestoredAfterTheProcessDiedAreClearedByTheFirstScreen() {
        // killed with "הדמות שלי" open over the group screen, which had cut "צור קבוצה" for a name. The names come
        // back with the saved state (AppShell keeps them in it); the stack does not, it starts again from the tabs
        val restored = listOf(
            EntryKeys.of(1, Dest.Tabs), EntryKeys.of(2, Dest.Group), EntryKeys.of(3, Dest.Avatar(nameFirst = true, nameNeeded = true)),
        )
        val dead = EntryKeys.dead(restored, EntryKeys.of(1, Dest.Tabs))
        // so the group screen opened later at the same depth does not get the old cut action back
        assertTrue(EntryKeys.of(2, Dest.Group) in dead)
        assertEquals(restored.drop(1), dead)
        // without the restored names nothing would be removed: the defect this guards against
        assertEquals(emptyList<String>(), EntryKeys.dead(emptyList(), EntryKeys.of(1, Dest.Tabs)))
    }

    @Test
    fun theAvatarScreenAsksForANameOnlyWhenAnActionWaitsForOne() {
        // "החשבון שלי" opens on the name field and no more: a figure alone may be saved there (spec 05)
        val fromAccount = Dest.Avatar(nameFirst = true)
        assertTrue(fromAccount.nameFirst)
        assertFalse(fromAccount.nameNeeded)
        assertTrue(app.skiin.avatar.AvatarEdit.open("", null).nameOkFor(fromAccount.nameNeeded))
        // "עוד" and home: neither
        assertFalse(Dest.Avatar().nameFirst || Dest.Avatar().nameNeeded)
        // before a group or a first contribution: the field, and "שמור" needs a name
        val forAction = Dest.Avatar(nameFirst = true, nameNeeded = true)
        assertFalse(app.skiin.avatar.AvatarEdit.open("", null).nameOkFor(forAction.nameNeeded))
        // the two never share the saved state of one screen
        assertFalse(EntryKeys.of(3, fromAccount) == EntryKeys.of(3, forAction))
    }
}
