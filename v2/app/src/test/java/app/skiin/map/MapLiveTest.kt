package app.skiin.map

import app.skiin.community.PickFor
import app.skiin.community.PointPick
import app.skiin.core.sitedoc.Grade
import app.skiin.core.sitedoc.Line
import app.skiin.core.sitedoc.Run
import app.skiin.core.sitedoc.SiteDoc
import app.skiin.nav.Ischgl
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** What only the map in "חי" has (spec 04): the data line, the centre button, the shortcuts, the visibility strip. */
class MapLiveTest {
    /** Run "4" (blue) going north at east 0, run "5" (red) parallel to it 40 m east, a connector and a nameless run. */
    private val doc = SiteDoc(
        site = "s", key = "k", titleHe = "אתר", titleEn = "Site", rev = 1, originLat = 47.0, originLon = 10.0, radiusKm = 3.0,
        runs = listOf(
            Run("r4", "4", null, Grade.BLUE, true, listOf(Line("a", intArrayOf(0, 0, 0, 1000)))),
            Run("r5", "5", "Fimba", Grade.RED, true, listOf(Line("b", intArrayOf(40, 0, 40, 1000)))),
            Run("link", null, "Link", Grade.LINK, true, listOf(Line("c", intArrayOf(-30, 0, -30, 1000)))),
            Run("anon", null, null, Grade.BLACK, true, listOf(Line("d", intArrayOf(600, 0, 600, 1000)))),
        ),
        lifts = emptyList(), places = emptyList(), otherKinds = emptyMap(),
    )
    private val live = MapModes.shows(MapMode.LIVE)
    private val view = MapModes.shows(MapMode.VIEW)
    private val pick = MapModes.shows(MapMode.PICK)

    @Test
    fun onlyLiveHasTheLineTheCentreTheShortcutsAndTheStrip() {
        assertTrue(live.dataLine && live.centre && live.shortcuts && live.visibility)
        // spec 04, "צפייה": "אין כפתור מרכוז, אין קיצורי יעד, ואין פס נראות"
        for (s in listOf(view, pick)) assertFalse(s.dataLine || s.centre || s.shortcuts || s.visibility)
    }

    @Test
    fun theShortcutsAreFourAndFriendsOnlyInAGroup() {
        assertEquals(listOf(MapShortcut.FRIENDS, MapShortcut.FOOD, MapShortcut.LIFT, MapShortcut.HOTEL), MapLive.shortcuts(live, inGroup = true))
        assertEquals(listOf(MapShortcut.FOOD, MapShortcut.LIFT, MapShortcut.HOTEL), MapLive.shortcuts(live, inGroup = false))
        assertTrue(MapLive.shortcuts(view, inGroup = true).isEmpty())
        assertTrue(MapLive.shortcuts(pick, inGroup = true).isEmpty())
    }

    @Test
    fun theStripIsOnlyForSomeoneInAGroupOnALiveMap() {
        assertTrue(MapLive.strip(live, inGroup = true))
        assertFalse(MapLive.strip(live, inGroup = false))
        assertFalse(MapLive.strip(view, inGroup = true))
    }

    @Test
    fun theCentreButtonNeedsAPositionInTheSite() {
        val b = doc.bounds
        assertTrue(MapLive.centre(live, b, PickAt(0.0, 500.0)))
        assertFalse(MapLive.centre(live, b, null))
        // farther than the margin of the site outside its lines
        assertFalse(MapLive.centre(live, b, PickAt(0.0, 1000.0 + FriendRules.SITE_MARGIN_M + 1)))
        assertFalse(MapLive.centre(view, b, PickAt(0.0, 500.0)))
    }

    @Test
    fun aViewMovedByHandEndsTheFollow() {
        val held = PickAt(100.0, 200.0)
        assertFalse(MapLive.movedByHand(held, PickAt(100.0, 200.5)))
        assertTrue(MapLive.movedByHand(held, PickAt(103.0, 200.0)))
        // nothing to compare: the follow goes on
        assertFalse(MapLive.movedByHand(null, PickAt(0.0, 0.0)))
        assertFalse(MapLive.movedByHand(held, null))
    }

    @Test
    fun theLineNamesTheRunItsGradeAndTheHeight() {
        assertEquals(DataLine("4", Grade.BLUE, "2,320"), MapLive.line(WhereNow(doc.runs[0], 2320)))
        // the number before the name
        assertEquals(DataLine("5", Grade.RED, "980"), MapLive.line(WhereNow(doc.runs[1], 980)))
        // off the runs: the height alone
        assertEquals(DataLine(null, null, "2,320"), MapLive.line(WhereNow(null, 2320)))
        // a run with no number and no name is not named
        assertEquals(DataLine(null, null, "2,320"), MapLive.line(WhereNow(doc.runs[3], 2320)))
        // no height: the run alone, and nothing at all without either
        assertEquals(DataLine("4", Grade.BLUE, null), MapLive.line(WhereNow(doc.runs[0], null)))
        assertNull(MapLive.line(WhereNow(null, null)))
        assertNull(MapLive.line(null))
    }

    @Test
    fun theHeightIsAWholeNumberOfMetres() {
        assertEquals(2320, MapLive.altM(2319.6))
        assertNull(MapLive.altM(null))
        assertNull(MapLive.altM(Double.NaN))
        assertNull(MapLive.altM(20_000.0))
    }

    @Test
    fun theDistanceIsToTheNearestPointOfTheLines() {
        val lines = listOf(Line("a", intArrayOf(0, 0, 0, 1000)), Line("b", intArrayOf(500, 0, 500, 10)))
        assertEquals(30.0, MapLive.distance(lines, 30.0, 400.0), 1e-9)
        // past the end of a line: to its end
        assertEquals(50.0, MapLive.distance(lines, 30.0, 1040.0), 1e-9)
        assertEquals(Double.MAX_VALUE, MapLive.distance(emptyList(), 0.0, 0.0), 0.0)
    }

    @Test
    fun thePositionStaysOnItsRunUntilTheNeighbourIsNearerForTenSeconds() {
        val h = RunHold()
        // the first point: the nearest run
        assertEquals("r4", h.next(doc, 5.0, 100.0, 0, 2000.0, 8f)?.id)
        // nearer to run 5 by more than 15 m, but not yet for 10 s
        assertEquals("r4", h.next(doc, 35.0, 110.0, 1_000, 1999.0, 8f)?.id)
        assertEquals("r4", h.next(doc, 35.0, 150.0, 9_000, 1995.0, 8f)?.id)
        assertEquals("r5", h.next(doc, 35.0, 170.0, 11_000, 1993.0, 8f)?.id)
    }

    @Test
    fun aNeighbourThatIsNearerOnlyForAMomentDoesNotTakeTheLine() {
        val h = RunHold()
        assertEquals("r4", h.next(doc, 5.0, 100.0, 0, 2000.0, 8f)?.id)
        assertEquals("r4", h.next(doc, 35.0, 110.0, 1_000, 1999.0, 8f)?.id)
        // back near run 4: the count starts again
        assertEquals("r4", h.next(doc, 10.0, 120.0, 6_000, 1998.0, 8f)?.id)
        assertEquals("r4", h.next(doc, 35.0, 130.0, 12_000, 1997.0, 8f)?.id)
    }

    @Test
    fun fartherThanTheSnapDistanceTheRunIsLeft() {
        val h = RunHold()
        assertEquals("r4", h.next(doc, 5.0, 100.0, 0, 2000.0, 8f)?.id)
        // 46 m from run 4 and 6 m from run 5: at once
        assertEquals("r5", h.next(doc, 46.0, 110.0, 1_000, 1999.0, 8f)?.id)
        // off every run
        assertNull(h.next(doc, 300.0, 120.0, 2_000, 1998.0, 8f))
        // a connector is never the run, although it is the nearest
        assertEquals("r4", h.next(doc, -25.0, 130.0, 3_000, 1997.0, 8f)?.id)
    }

    @Test
    fun aClimbIsNotARunUntilTheWayGoesDownAgain() {
        val h = RunHold()
        assertEquals("r4", h.next(doc, 0.0, 100.0, 0, 2000.0, 8f)?.id)
        assertEquals("r4", h.next(doc, 0.0, 110.0, 1_000, 2020.0, 8f)?.id)
        // 25 m net up: carried up, over the run
        assertNull(h.next(doc, 0.0, 120.0, 2_000, 2026.0, 8f))
        assertNull(h.next(doc, 0.0, 400.0, 60_000, 2200.0, 8f))
        assertNull(h.next(doc, 0.0, 390.0, 61_000, 2185.0, 8f))
        // 20 m net down: skiing again
        assertEquals("r4", h.next(doc, 0.0, 380.0, 62_000, 2179.0, 8f)?.id)
    }

    @Test
    fun aWeakSignalKeepsTheRunForTenSecondsAndThenOnlyTheHeightIsLeft() {
        val h = RunHold()
        assertEquals("r4", h.next(doc, 0.0, 100.0, 0, 2000.0, 8f)?.id)
        assertEquals("r4", h.next(doc, 200.0, 100.0, 1_000, 2000.0, 80f)?.id)
        assertEquals("r4", h.next(doc, 200.0, 100.0, 9_000, 2000.0, null)?.id)
        assertNull(h.next(doc, 200.0, 100.0, 11_500, 2000.0, 80f))
        // a good position again
        assertEquals("r5", h.next(doc, 41.0, 100.0, 12_000, 2000.0, 8f)?.id)
    }

    @Test
    fun aPointIsHandedBackOnlyToThePurposeItWasPickedFor() {
        PointPick.choose("a", 47.1, 10.2, "7", PickFor.NAV_DEST)
        // the form of "הוספת מידע" does not take a point of a route, and leaves it for the list
        assertNull(PointPick.take("a"))
        assertNull(PointPick.take("a", PickFor.NAV_START))
        assertEquals(Triple(47.1, 10.2, "7"), PointPick.take("a", PickFor.NAV_DEST))
        assertNull(PointPick.take("a", PickFor.NAV_DEST))
        // the same purpose on another site drops it
        PointPick.choose("a", 47.1, 10.2, "7", PickFor.NAV_START)
        assertNull(PointPick.take("b", PickFor.NAV_START))
        assertNull(PointPick.take("a", PickFor.NAV_START))
        assertFalse(PickFor.INFO.route)
        assertTrue(PickFor.NAV_DEST.route && PickFor.NAV_START.route)
    }

    @Test
    fun aPointOfARouteMustBeNearAWay() {
        val b = doc.bounds
        val at = PickAt(0.0, 500.0)
        assertEquals(PickState.OK, PickRules.state(at, null, b))
        assertEquals(PickState.OK, PickRules.state(at, null, b, routable = true))
        assertEquals(PickState.OFF_WAYS, PickRules.state(at, null, b, routable = false))
        // the network is not built yet
        assertEquals(PickState.WAIT, PickRules.state(at, null, b, routable = null))
        // outside the site comes first
        assertEquals(PickState.OUTSIDE, PickRules.state(at, false, b, routable = false))
        assertEquals(PickState.WAIT, PickRules.state(null, null, b, routable = false))
    }

    @Test
    fun aPickedPointIsATargetThePlannerLeadsTo() {
        val site = Ischgl.site
        // a point on a run of the real map: the first point of the first graded run
        val run = site.doc.runs.first { it.grade != Grade.LINK && it.lines.isNotEmpty() }
        val xy = run.lines.first().xy
        val (lat, lon) = PickRules.latLon(site.doc, xy[0].toDouble(), xy[1].toDouble())
        assertTrue(PickedPoint.routable(site, xy[0].toDouble(), xy[1].toDouble()))
        val t = PickedPoint.target(site, lat, lon, "מסלול · 1")
        assertTrue(t.id.startsWith(PickedPoint.ID_PREFIX))
        assertTrue(t.onMap)
        assertEquals("מסלול · 1", t.title)
        assertEquals(xy[0].toFloat(), t.end.e, 2f)
        assertEquals(xy[1].toFloat(), t.end.n, 2f)
        // the planner snaps it to the network like any point of the map
        assertTrue(site.planner.nodeOf(t.end) >= 0)
        // far outside every run and station: not a point of a route
        val far = site.doc.bounds[2] + 5_000.0
        assertFalse(PickedPoint.routable(site, far, 0.0))
        val (flat, flon) = PickRules.latLon(site.doc, far, 0.0)
        assertFalse(PickedPoint.target(site, flat, flon, "נקודה במפה").onMap)
    }

    @Test
    fun theListTakesItsOwnPointOnce() {
        val site = Ischgl.site
        val xy = site.doc.runs.first { it.grade != Grade.LINK && it.lines.isNotEmpty() }.lines.first().xy
        val (lat, lon) = PickRules.latLon(site.doc, xy[0].toDouble(), xy[1].toDouble())
        PointPick.choose("ischgl", lat, lon, "", PickedPoint.purpose(start = false))
        assertNull(PickedPoint.take(site, "ischgl", start = true, noName = "נקודה במפה"))
        val t = PickedPoint.take(site, "ischgl", start = false, noName = "נקודה במפה")!!
        assertEquals("נקודה במפה", t.title)
        assertNull(PickedPoint.take(site, "ischgl", start = false, noName = "נקודה במפה"))
    }
}
