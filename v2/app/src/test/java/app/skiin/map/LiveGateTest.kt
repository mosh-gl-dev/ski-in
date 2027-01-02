package app.skiin.map

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Rule 12 of spec 10: the map opened as "חי" that switches by itself to "צפייה" ([LiveGate]). */
class LiveGateTest {
    private val bounds = intArrayOf(-1000, -500, 3000, 2500)

    @Test
    fun aPositionOutsideTheSiteSwitchesLiveToView() {
        assertEquals(MapMode.VIEW, LiveGate.mode(MapMode.LIVE, LiveEntry.CHECKED, permission = true, read = EntryRead.OUTSIDE))
        assertEquals(MapMode.LIVE, LiveGate.mode(MapMode.LIVE, LiveEntry.CHECKED, permission = true, read = EntryRead.INSIDE))
    }

    @Test
    fun whileThePositionIsReadAndWhenNoneCameTheMapStaysLive() {
        // the rule speaks of a position that is outside the site, not of a missing one
        assertEquals(MapMode.LIVE, LiveGate.mode(MapMode.LIVE, LiveEntry.CHECKED, permission = true, read = EntryRead.WAIT))
        assertEquals(MapMode.LIVE, LiveGate.mode(MapMode.LIVE, LiveEntry.CHECKED, permission = true, read = EntryRead.NONE))
    }

    @Test
    fun noLocationPermissionIsViewWhateverWasRead() {
        for (r in EntryRead.entries) {
            assertEquals(MapMode.VIEW, LiveGate.mode(MapMode.LIVE, LiveEntry.CHECKED, permission = false, read = r))
        }
        // and no position is asked for without it
        assertFalse(LiveGate.reads(MapMode.LIVE, LiveEntry.CHECKED, permission = false))
        assertTrue(LiveGate.reads(MapMode.LIVE, LiveEntry.CHECKED, permission = true))
    }

    @Test
    fun aFriendGuidanceAndTheDevelopmentMapStayLive() {
        for (e in listOf(LiveEntry.FRIEND, LiveEntry.GUIDANCE, LiveEntry.DEV)) {
            for (r in EntryRead.entries) for (p in listOf(true, false)) {
                assertEquals("$e $r $p", MapMode.LIVE, LiveGate.mode(MapMode.LIVE, e, p, r))
            }
            // nothing is read where the answer changes nothing
            assertFalse(LiveGate.reads(MapMode.LIVE, e, permission = true))
        }
    }

    @Test
    fun viewAndPickAreNeverChanged() {
        for (m in listOf(MapMode.VIEW, MapMode.PICK)) for (e in LiveEntry.entries) for (r in EntryRead.entries) for (p in listOf(true, false)) {
            assertEquals(m, LiveGate.mode(m, e, p, r))
            assertFalse(LiveGate.reads(m, e, p))
            assertFalse(LiveGate.permissionLine(m, e, p))
        }
    }

    @Test
    fun theKindOfEntryIsTheFirstThatHolds() {
        assertEquals(LiveEntry.CHECKED, LiveGate.entry(dev = false, friend = false, guiding = false))
        assertEquals(LiveEntry.FRIEND, LiveGate.entry(dev = false, friend = true, guiding = false))
        assertEquals(LiveEntry.FRIEND, LiveGate.entry(dev = false, friend = true, guiding = true))
        assertEquals(LiveEntry.GUIDANCE, LiveGate.entry(dev = false, friend = false, guiding = true))
        assertEquals(LiveEntry.DEV, LiveGate.entry(dev = true, friend = true, guiding = true))
    }

    @Test
    fun theNoPermissionLineShowsOnEveryLiveMapButTheDevelopmentOne() {
        assertTrue(LiveGate.permissionLine(MapMode.LIVE, LiveEntry.CHECKED, permission = false))
        assertTrue(LiveGate.permissionLine(MapMode.LIVE, LiveEntry.FRIEND, permission = false))
        assertTrue(LiveGate.permissionLine(MapMode.LIVE, LiveEntry.GUIDANCE, permission = false))
        assertFalse(LiveGate.permissionLine(MapMode.LIVE, LiveEntry.DEV, permission = false))
        for (e in LiveEntry.entries) assertFalse(LiveGate.permissionLine(MapMode.LIVE, e, permission = true))
    }

    @Test
    fun theCatalogueDecidesTheSiteAreaAndTheLinesWithTheirMarginWithoutIt() {
        // the catalogue knows the site: its answer, wherever the lines are
        assertEquals(EntryRead.INSIDE, LiveGate.read(true, bounds, 50_000.0, 50_000.0))
        assertEquals(EntryRead.OUTSIDE, LiveGate.read(false, bounds, 0.0, 0.0))
        // it does not: the lines and "שולי שטח האתר" (2 km)
        assertEquals(EntryRead.INSIDE, LiveGate.read(null, bounds, 0.0, 0.0))
        assertEquals(EntryRead.INSIDE, LiveGate.read(null, bounds, 3000.0 + FriendRules.SITE_MARGIN_M, 2500.0 + FriendRules.SITE_MARGIN_M))
        assertEquals(EntryRead.OUTSIDE, LiveGate.read(null, bounds, 3000.0 + FriendRules.SITE_MARGIN_M + 1, 0.0))
        assertEquals(EntryRead.OUTSIDE, LiveGate.read(null, bounds, 0.0, -500.0 - FriendRules.SITE_MARGIN_M - 1))
    }

    @Test
    fun aPlanOpenedFromAViewMapOnlyPlans() {
        // no plan was opened from a map in "צפייה"
        assertFalse(LiveGate.planOnly(viewPlanDepth = -1, depth = 3))
        // the plan screen that was, standing where it was opened
        assertTrue(LiveGate.planOnly(viewPlanDepth = 3, depth = 3))
        // another plan screen, elsewhere in the stack
        assertFalse(LiveGate.planOnly(viewPlanDepth = 3, depth = 2))
    }
}
