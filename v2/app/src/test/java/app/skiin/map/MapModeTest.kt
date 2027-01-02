package app.skiin.map

import app.skiin.community.PointPick
import app.skiin.core.planner.SpotKind
import app.skiin.core.sitedoc.Grade
import app.skiin.core.sitedoc.Lift
import app.skiin.core.sitedoc.Line
import app.skiin.core.sitedoc.Place
import app.skiin.core.sitedoc.Run
import app.skiin.core.sitedoc.SiteDoc
import app.skiin.nav.Ischgl
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The modes of the mountain map (spec 10, rule 12) and the rules of "בחירת נקודה" (spec 07, "איפה על ההר"). */
class MapModeTest {
    /** A run "7" going north from the origin, a lift "A1" going east 500 m north of it, and a restaurant. */
    private val doc = SiteDoc(
        site = "s", key = "k", titleHe = "אתר", titleEn = "Site", rev = 1, originLat = 47.0, originLon = 10.0, radiusKm = 3.0,
        runs = listOf(
            Run("r7", "7", null, Grade.RED, true, listOf(Line("a", intArrayOf(0, 0, 0, 1000)))),
            Run("link", null, "Link", Grade.LINK, true, listOf(Line("b", intArrayOf(300, 0, 300, 1000)))),
            Run("anon", null, null, Grade.BLUE, true, listOf(Line("c", intArrayOf(600, 0, 600, 1000)))),
        ),
        lifts = listOf(Lift("l1", "A1", "Silvretta", null, "gondola", 8, true, listOf(Line("d", intArrayOf(1000, 500, 2000, 500))))),
        places = listOf(Place("p1", "Pardorama", "פרדורמה", "food", 1500, 900)),
        otherKinds = emptyMap(),
    )

    @Test
    fun liveShowsEverythingButThePick() {
        val s = MapModes.shows(MapMode.LIVE)
        assertTrue(s.me && s.friends && s.question && s.route && s.plan && s.mic && s.siteLines && s.dev)
        assertFalse(s.pick)
    }

    @Test
    fun viewHasNoMarkerNoFriendsAndNoDevLines() {
        val s = MapModes.shows(MapMode.VIEW)
        // rule 12: "סמן מיקום, דמויות ... לא מוצג"
        assertFalse(s.me)
        assertFalse(s.friends)
        assertFalse(s.question)
        assertFalse(s.dev)
        assertFalse(s.pick)
        // rule 12: "המפה, 'לאן גולשים?' לתכנון בין שתי נקודות, מיקרופון"
        assertTrue(s.route && s.plan && s.mic)
    }

    @Test
    fun pickHasTheCrossAndNoFriendsNoPlanNoMic() {
        val s = MapModes.shows(MapMode.PICK)
        assertTrue(s.pick)
        // rule 12: "דמויות, קיצורי יעד, מיקרופון ... לא מוצג"
        assertFalse(s.friends)
        assertFalse(s.plan)
        assertFalse(s.route)
        assertFalse(s.mic)
        assertFalse(s.question)
        assertFalse(s.dev)
    }

    @Test
    fun opensOnMeOnlyWhileRecordingAtTheSite() {
        val b = doc.bounds
        val me = PickAt(100.0, 200.0)
        assertEquals(me, PickRules.start(b, running = true, me = me))
        assertNull(PickRules.start(b, running = false, me = me))
        assertNull(PickRules.start(b, running = true, me = null))
        // in the village, inside the margin of the site
        val village = PickAt(b[0] - 1_900.0, 0.0)
        assertEquals(village, PickRules.start(b, running = true, me = village))
        // at home, far from the site: the whole site
        assertNull(PickRules.start(b, running = true, me = PickAt(b[2] + 50_000.0, 0.0)))
    }

    @Test
    fun aPointOutsideTheSiteCannotBeChosen() {
        val b = doc.bounds
        assertEquals(PickState.WAIT, PickRules.state(null, null, b))
        // the catalogue knows the site: its answer decides, also against the lines of the map
        assertEquals(PickState.OK, PickRules.state(PickAt(99_000.0, 0.0), true, b))
        assertEquals(PickState.OUTSIDE, PickRules.state(PickAt(0.0, 0.0), false, b))
        // the catalogue does not know it: the lines of the map and 2 km
        assertEquals(PickState.OK, PickRules.state(PickAt(b[2] + 2_000.0, 0.0), null, b))
        assertEquals(PickState.OUTSIDE, PickRules.state(PickAt(b[2] + 2_001.0, 0.0), null, b))
        assertEquals(PickState.OUTSIDE, PickRules.state(PickAt(0.0, b[1] - 2_001.0), null, b))
    }

    @Test
    fun latLonIsTheInverseOfTheDoc() {
        val (lat, lon) = PickRules.latLon(doc, 1234.0, -567.0)
        assertEquals(1234.0, doc.east(lon), 1e-6)
        assertEquals(-567.0, doc.north(lat), 1e-6)
        val real = Ischgl.doc
        val (la, lo) = PickRules.latLon(real, 0.0, 0.0)
        assertEquals(real.originLat, la, 1e-12)
        assertEquals(real.originLon, lo, 1e-12)
    }

    @Test
    fun theNearestNameIsMeasuredAlongTheWholeLine() {
        // beside the middle of run 7, far from both its ends
        val n = PickRules.near(doc, 40.0, 500.0)!!
        assertEquals(SpotKind.RUN, n.spot.kind)
        assertEquals("7", n.spot.name)
        assertEquals(Grade.RED, n.spot.grade)
        assertEquals(40.0, n.distM, 1e-9)
        // the spot stands on the run, at the point nearest the cross
        assertEquals(0.0, doc.east(n.spot.lon), 1e-6)
        assertEquals(500.0, doc.north(n.spot.lat), 1e-6)
    }

    @Test
    fun linksAndNamelessRunsAreNotNamed() {
        // on the link, and between it and the nameless run: run 7 is still the nearest name
        assertEquals("7", PickRules.near(doc, 300.0, 100.0)!!.spot.name)
        assertEquals("7", PickRules.near(doc, 450.0, 100.0)!!.spot.name)
    }

    @Test
    fun aLiftIsNamedByItsNearerStation() {
        val low = PickRules.near(doc, 1100.0, 480.0)!!
        assertEquals(SpotKind.LIFT_BOTTOM, low.spot.kind)
        assertEquals("Silvretta", low.spot.name)
        assertEquals(20.0, low.distM, 1e-9)
        assertEquals(SpotKind.LIFT_TOP, PickRules.near(doc, 1900.0, 480.0)!!.spot.kind)
    }

    @Test
    fun aPlaceIsNamedInHebrewWhenItIsNearest() {
        val n = PickRules.near(doc, 1510.0, 900.0)!!
        assertEquals(SpotKind.PLACE, n.spot.kind)
        assertEquals("פרדורמה", n.spot.name)
        assertEquals(10.0, n.distM, 1e-9)
    }

    @Test
    fun aMapWithoutNamesNamesNothing() {
        val bare = SiteDoc("s", "k", "", "", 1, 47.0, 10.0, 3.0, doc.runs.drop(1), emptyList(), emptyList(), emptyMap())
        assertNull(PickRules.near(bare, 0.0, 0.0))
        assertNull(PickRules.nearestOn(emptyList(), 0.0, 0.0))
    }

    @Test
    fun everyPointOfTheShippedMapHasAName() {
        val real = Ischgl.doc
        val b = real.bounds
        assertNotNull(PickRules.near(real, (b[0] + b[2]) / 2.0, (b[1] + b[3]) / 2.0))
    }

    @Test
    fun thePickedPointIsTakenOnceAndOnlyByItsSite() {
        PointPick.choose("a", 47.1, 10.2, "7")
        assertEquals(47.1 to 10.2, PointPick.chosen)
        assertNull(PointPick.take("b"))
        assertNull(PointPick.chosen)
        PointPick.choose("a", 47.1, 10.2, "7")
        assertEquals(Triple(47.1, 10.2, "7"), PointPick.take("a"))
        assertNull(PointPick.take("a"))
        // the old hook: chosen set alone, with no site and no name
        PointPick.chosen = 1.0 to 2.0
        assertEquals(Triple(1.0, 2.0, null), PointPick.take("a"))
    }

    @Test
    fun theHereCardOpensLiveAndEveryOtherSiteOpensView() {
        // spec 11, the globe: on the "אתה כאן" card the map opens in "חי" and not in "צפייה"
        assertEquals(MapMode.LIVE, MapModes.opens("ischgl", here = "ischgl"))
        assertEquals(MapMode.VIEW, MapModes.opens("val-thorens", here = "ischgl"))
        // the phone is at no site
        assertEquals(MapMode.VIEW, MapModes.opens("ischgl", here = ""))
        assertEquals(MapMode.VIEW, MapModes.opens("", here = ""))
    }

    @Test
    fun thePointIsAlwaysChosenFromAbove() {
        assertFalse(MapModes.view3d(MapMode.PICK, wanted = true))
        assertFalse(MapModes.view3d(MapMode.PICK, wanted = false))
        // the other modes keep the user's choice
        for (m in listOf(MapMode.LIVE, MapMode.VIEW)) {
            assertTrue(MapModes.view3d(m, wanted = true))
            assertFalse(MapModes.view3d(m, wanted = false))
        }
    }

    @Test
    fun viewModeGivesTheVoiceEditNoPosition() {
        // the gate of "where I stand" and of today's track for the microphone (MapScreen): spec 11, a subject is marked
        assertFalse(MapModes.shows(MapMode.VIEW).me)
        assertTrue(MapModes.shows(MapMode.VIEW).mic)
        assertTrue(MapModes.shows(MapMode.LIVE).me)
    }

    @Test
    fun theFormGetsTheNameWithItsKindAndNeverAnEmptyText() {
        val of = { kind: SpotKind, name: String -> "$kind:$name" }
        assertEquals("RUN:7", PickRules.label(PickRules.near(doc, 40.0, 500.0), "none", of = of))
        // the station of a lift is kept
        assertEquals("LIFT_TOP:Silvretta", PickRules.label(PickRules.near(doc, 1900.0, 480.0), "none", of = of))
        assertEquals("LIFT_BOTTOM:Silvretta", PickRules.label(PickRules.near(doc, 1100.0, 480.0), "none", of = of))
        // a map that names nothing, and a place with a blank name: the point still has a text
        assertEquals("none", PickRules.label(null, "none", of = of))
        val blank = SiteDoc("s", "k", "", "", 1, 47.0, 10.0, 3.0, emptyList(), emptyList(), listOf(Place("p", " ", null, "food", 0, 0)), emptyMap())
        assertEquals("none", PickRules.label(PickRules.near(blank, 0.0, 0.0), "none", of = of))
    }

    @Test
    fun aPointInTheVillageOutsideTheLinesCanBeChosen() {
        // 300 m below the lowest end of the lines: inside the 2 km of the site
        val b = doc.bounds
        assertEquals(PickState.OK, PickRules.state(PickAt(0.0, b[1] - 300.0), null, b))
    }
}
