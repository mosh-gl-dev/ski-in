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
        // the catalogue knows the site: its outline and 2 km, wherever the lines are
        assertEquals(EntryRead.INSIDE, LiveGate.read(0.0, bounds, 50_000.0, 50_000.0))
        assertEquals(EntryRead.INSIDE, LiveGate.read(2000.0, bounds, 50_000.0, 50_000.0))
        assertEquals(EntryRead.OUTSIDE, LiveGate.read(2001.0, bounds, 0.0, 0.0))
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

    @Test
    fun aPositionOutsideByLessThanItsAccuracyDoesNotSayOutside() {
        // a position of the cell network 3 km off: 1 km beyond the outline and its 2 km, accurate to 3 km
        assertEquals(EntryRead.NONE, LiveGate.read(3000.0, bounds, 0.0, 0.0, accuracyM = 3000f))
        assertEquals(EntryRead.NONE, LiveGate.read(3000.0, bounds, 0.0, 0.0, accuracyM = 1000f))
        // the same accuracy far from the site (at home): outside
        assertEquals(EntryRead.OUTSIDE, LiveGate.read(300_000.0, bounds, 0.0, 0.0, accuracyM = 3000f))
        // a sharp position just outside the area is outside
        assertEquals(EntryRead.OUTSIDE, LiveGate.read(2100.0, bounds, 0.0, 0.0, accuracyM = 20f))
        // inside is inside whatever the accuracy, and a position without an accuracy is taken as it is
        assertEquals(EntryRead.INSIDE, LiveGate.read(1500.0, bounds, 0.0, 0.0, accuracyM = 5000f))
        assertEquals(EntryRead.OUTSIDE, LiveGate.read(3000.0, bounds, 0.0, 0.0, accuracyM = null))
        // without the catalogue: the lines of the map, their margin and the accuracy
        val edge = 3000.0 + FriendRules.SITE_MARGIN_M
        assertEquals(EntryRead.NONE, LiveGate.read(null, bounds, edge + 800, 0.0, accuracyM = 800f))
        assertEquals(EntryRead.OUTSIDE, LiveGate.read(null, bounds, edge + 801, 0.0, accuracyM = 800f))
        // past a corner the distance is the straight one: 300 and 400 beyond two sides are 500 m
        val top = 2500.0 + FriendRules.SITE_MARGIN_M
        assertEquals(500.0, LiveGate.outsideBoundsM(bounds, edge + 300, top + 400), 1e-9)
        assertEquals(0.0, LiveGate.outsideBoundsM(bounds, edge, top), 0.0)
        assertEquals(EntryRead.NONE, LiveGate.read(null, bounds, edge + 300, top + 400, accuracyM = 500f))
        assertEquals(EntryRead.OUTSIDE, LiveGate.read(null, bounds, edge + 300, top + 400, accuracyM = 499f))
    }

    @Test
    fun theSatellitesAreAskedOnlyForAVaguePositionThatLeavesTheQuestionOpen() {
        assertTrue(LiveGate.sharper(EntryRead.NONE, 3000f))
        // sharp enough already, decided already, or no accuracy to speak of
        assertFalse(LiveGate.sharper(EntryRead.NONE, 500f))
        assertFalse(LiveGate.sharper(EntryRead.OUTSIDE, 3000f))
        assertFalse(LiveGate.sharper(EntryRead.INSIDE, 3000f))
        assertFalse(LiveGate.sharper(EntryRead.NONE, null))
    }

    @Test
    fun outsideIsTakenBackWhenTheRecordingSaysThePhoneIsAtTheSite() {
        assertEquals(EntryRead.INSIDE, LiveGate.lifted(EntryRead.OUTSIDE, atSite = true, fix = null))
        assertEquals(EntryRead.INSIDE, LiveGate.lifted(EntryRead.OUTSIDE, atSite = false, fix = EntryRead.INSIDE))
        // nothing newer, a position that is outside too, or one that does not say
        assertEquals(EntryRead.OUTSIDE, LiveGate.lifted(EntryRead.OUTSIDE, atSite = false, fix = null))
        assertEquals(EntryRead.OUTSIDE, LiveGate.lifted(EntryRead.OUTSIDE, atSite = false, fix = EntryRead.OUTSIDE))
        assertEquals(EntryRead.OUTSIDE, LiveGate.lifted(EntryRead.OUTSIDE, atSite = false, fix = EntryRead.NONE))
        // one position is read, at the entry: a later one never turns the map to "צפייה"
        for (r in listOf(EntryRead.WAIT, EntryRead.NONE, EntryRead.INSIDE)) {
            assertEquals(r, LiveGate.lifted(r, atSite = false, fix = EntryRead.OUTSIDE))
            assertEquals(r, LiveGate.lifted(r, atSite = true, fix = EntryRead.INSIDE))
        }
    }

    @Test
    fun aMapUnderRunningGuidanceIsLiveAlsoWhenItWasOpenedBeforeIt() {
        // opened from home, then "התחל ניווט", then back from the guidance screen to the map (decision 168)
        assertEquals(LiveEntry.GUIDANCE, LiveGate.now(LiveEntry.CHECKED, guiding = true))
        assertEquals(MapMode.LIVE, LiveGate.mode(MapMode.LIVE, LiveGate.now(LiveEntry.CHECKED, guiding = true), permission = false, read = EntryRead.OUTSIDE))
        assertFalse(LiveGate.reads(MapMode.LIVE, LiveGate.now(LiveEntry.CHECKED, guiding = true), permission = true))
        // guidance ended: the check applies again, also to a map first opened under guidance
        assertEquals(LiveEntry.CHECKED, LiveGate.now(LiveEntry.CHECKED, guiding = false))
        assertEquals(LiveEntry.CHECKED, LiveGate.now(LiveEntry.GUIDANCE, guiding = false))
        // a friend's map and the development map stay what they are
        for (g in listOf(true, false)) {
            assertEquals(LiveEntry.FRIEND, LiveGate.now(LiveEntry.FRIEND, g))
            assertEquals(LiveEntry.DEV, LiveGate.now(LiveEntry.DEV, g))
        }
    }

    @Test
    fun theListOverAPlanOpenedFromAViewMapDoesNotOfferMyPosition() {
        val model = MapModel()
        // the plan screen at depth 3 recorded that it only plans; the list stands at depth 4 and asks for depth - 1
        model.viewPlanDepth = 3
        assertTrue(model.planOnly(4 - 1))
        // the list of a plan elsewhere in the stack, and of a plan that is not such a one
        assertFalse(model.planOnly(5 - 1))
        model.viewPlanDepth = -1
        assertFalse(model.planOnly(4 - 1))
    }

    @Test
    fun theRequestForAPlanThatOnlyPlansIsForTheDepthItOpensAt() {
        val model = MapModel()
        model.askViewPlan(depth = 4, only = true)
        assertEquals(4, model.viewPlanAsk)
        // "ניווט" on a map in "חי" takes an older request back
        model.askViewPlan(depth = 4, only = false)
        assertEquals(-1, model.viewPlanAsk)
    }
}
