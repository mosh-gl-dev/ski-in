package app.skiin.core.nav

import app.skiin.core.Rules
import app.skiin.core.sitedoc.SiteDocParser
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * A run or lift ahead on the route closes during guidance (spec 04, "רכבל או מסלול גלישה בהמשך שנסגר"): a whole new
 * route from where the skier is, at the same level, once the closure has settled; nothing for a closure behind the
 * skier; one new route per closure, however often guidance looks. A made-up hill, north is up (height = north x 0.3):
 *
 * chairs A, B and C go up at east 0, 1000 and 3000. Run 1 (blue) from A's top to B's bottom, run 5 (blue) along the
 * valley from B's bottom to C's bottom, run 2 (blue) and run 7 (red) from B's top to the hut, run 6 (red) from C's top
 * to the hut. The easiest way from A's top to the hut is 1, B, 2, all blue; without B it is 1, 5, C, 6, with a red.
 */
class NavClosureGuideTest {
    private val now = 1_766_660_700_000L

    private val doc = SiteDocParser.parse(
        """{"doc":"sitedoc/1","site":"t","key":"t","rev":1,"frame":{"origin_ll":[47.0,10.0],"r_km":6},"objects":{
        "lift:a":{"kind":"lift","ref":"A","name":"Alpha","props":{"lift_kind":"chair"},"sections":[{"line":[[0,0],[0,2000]]}]},
        "lift:b":{"kind":"lift","ref":"B","name":"Beta","props":{"lift_kind":"chair"},"sections":[{"line":[[1000,0],[1000,2000]]}]},
        "lift:c":{"kind":"lift","ref":"C","name":"Gamma","props":{"lift_kind":"chair"},"sections":[{"line":[[3000,-200],[3000,2000]]}]},
        "run:1":{"kind":"run","ref":"1","props":{"grade":"blue"},"segs":[{"line":[[0,2000],[500,1000],[1000,0]]}]},
        "run:5":{"kind":"run","ref":"5","props":{"grade":"blue"},"segs":[{"line":[[1000,0],[2000,-100],[3000,-200]]}]},
        "run:2":{"kind":"run","ref":"2","props":{"grade":"blue"},"segs":[{"line":[[1000,2000],[1500,1500],[2000,1000]]}]},
        "run:7":{"kind":"run","ref":"7","props":{"grade":"red"},"segs":[{"line":[[1000,2000],[1300,1200],[2000,1000]]}]},
        "run:6":{"kind":"run","ref":"6","props":{"grade":"red"},"segs":[{"line":[[3000,2000],[2500,1500],[2000,1000]]}]},
        "place:hut":{"kind":"place","name":"Hut","he":"בקתה","at":[2000,1000],"props":{"place_kind":"food"}}
        }}""",
    )

    /** What the site channel says now; the tests change it as the server would. */
    private var closed: Set<String> = emptySet()
    private val planner = NavPlanner(SiteNet(doc, Ground { _, n -> n * 0.3f })) { closed }
    private val top = planner.endAt(0f, 2000f, "top")
    private val hut = planner.endOf(doc.places.first { it.id == "place:hut" })

    private fun NavRoute.ids() = legs.map { it.id }

    private fun route(level: Level = Level.UP_TO_RED, cond: NavConditions = NavConditions(), at: Long = now): NavRoute =
        planner.replan(top, hut, level, OptionKind.EASIEST, at, cond).route!!

    /** A skier who follows the route a position a second, on the guidance clock [ms]. */
    private inner class Skier(val guide: NavGuide) {
        var ms = now
        private val sim = RouteSim(guide.route)
        private val p = FloatArray(2)

        init {
            guide.start(ms)
        }

        fun second() {
            sim.step(p)
            fix(p[0], p[1])
        }

        private fun fix(e: Float, n: Float) {
            ms += 1000
            lastE = e; lastN = n
            guide.onFix(GuideFix(ms, e, n, Rules.NAV_SIM_ACCURACY_M))
        }

        private var lastE = 0f
        private var lastN = 0f

        /** Goes on along [points] from the place on them nearest to where the skier is, [mps] metres a second, to their end. */
        fun along(points: IntArray, mps: Float) {
            val line = Polyline(points)
            val a = FloatArray(1)
            line.near(lastE, lastN, a)
            var d = a[0]
            while (d < line.length) {
                d = minOf(line.length, d + mps)
                line.at(d, p)
                fix(p[0], p[1])
            }
        }

        /** Stands where they are for [seconds], giving positions. */
        fun stand(seconds: Int) = repeat(seconds) { fix(lastE, lastN) }

        /** Skis until [done] holds, looking at the closures every second as the service does. */
        fun until(limitS: Int = 3600, done: () -> Boolean) {
            var s = 0
            while (!done()) {
                second()
                guide.onClosures(ms)
                check(++s < limitS) { "never got there" }
            }
        }

        /** Stands still for [seconds], looking at the closures every second; what was said, in order. */
        fun wait(seconds: Int): List<VoicePrompt> {
            val out = ArrayList<VoicePrompt>()
            repeat(seconds) {
                ms += 1000
                out += guide.onClosures(ms)
            }
            return out
        }

        val currentLeg: Leg get() = guide.route.legs[guide.tracker.current]
    }

    @Test
    fun theWayAroundIsTheEasiestOneWithoutLiftB() {
        assertEquals(listOf("run:1", "lift:b", "run:2"), route().ids())
        closed = setOf("lift:b")
        assertEquals(listOf("run:1", "run:5", "lift:c", "run:6"), route().ids())
    }

    @Test
    fun aLiftAheadThatClosesGivesANewRouteFromHereAtTheSameLevel() {
        val first = route()
        val guide = NavGuide(planner, first, Level.UP_TO_RED, OptionKind.EASIEST)
        val skier = Skier(guide)
        skier.until { guide.tracker.fraction >= 0.3f }
        assertEquals("run:1", skier.currentLeg.id)

        closed = setOf("lift:b")
        // not at once: the closure must stay for the settle time from when it is first seen
        val early = skier.wait(SETTLE_S)
        assertTrue(early.isEmpty())
        assertSame(first, guide.route)
        val said = skier.wait(1)
        assertEquals(1, guide.closureReroutes)
        val next = guide.route
        assertEquals(listOf("run:1", "run:5", "lift:c", "run:6"), next.ids())
        assertTrue("never above the level", next.hardestRank <= Level.UP_TO_RED.maxRank)
        assertEquals(Level.UP_TO_RED, guide.level)
        // from where the skier is: run 1 starts again near the place they had reached, not at A's top
        val e0 = next.legs[0].points[0].toFloat()
        val n0 = next.legs[0].points[1].toFloat()
        assertTrue("starts at ($e0, $n0)", n0 < 1700f)

        // "רכבל B סגור. מסלול חדש: מסלול 1, כחול. ואז מסלול 5"
        val p = said.single()
        assertEquals(PromptKind.CLOSED_NEW, p.kind)
        assertEquals("B", p.closedSign)
        assertTrue(p.closedLift)
        assertSame(next.legs[0], p.first)
        assertSame(next.legs[1], p.second)

        // the strip "המסלול השתנה" for 30 s
        val snap = guide.snap(skier.ms)
        assertEquals(GuideNotice.CLOSED, snap.notice)
        assertEquals("B", snap.closedSign)
        assertTrue(snap.closedLift)
        assertEquals(0, snap.current)
        assertEquals(GuideNotice.CLOSED, guide.snap(skier.ms + Rules.NAV_NOTICE_MS - 1).notice)
        assertNull(guide.snap(skier.ms + Rules.NAV_NOTICE_MS).notice)

        // looking again and again changes nothing: one new route for one closure
        assertTrue(skier.wait(120).isEmpty())
        assertEquals(1, guide.closureReroutes)
        assertSame(next, guide.route)
        // and the lift opening again does not turn the skier back
        closed = emptySet()
        assertTrue(skier.wait(60).isEmpty())
        assertSame(next, guide.route)
    }

    @Test
    fun aClosureThatFlapsDoesNotReplan() {
        val first = route()
        val guide = NavGuide(planner, first, Level.UP_TO_RED, OptionKind.EASIEST)
        val skier = Skier(guide)
        skier.until { guide.tracker.fraction >= 0.2f }
        val half = (Rules.NAV_CLOSED_SETTLE_MS / 2000).toInt()
        repeat(4) {
            closed = setOf("lift:b")
            assertTrue(skier.wait(half).isEmpty())
            closed = emptySet()
            assertTrue(skier.wait(2).isEmpty())
        }
        assertSame(first, guide.route)
        assertEquals(0, guide.closureReroutes)
        // it stays closed now: one new route
        closed = setOf("lift:b")
        skier.wait(SETTLE_S + 1)
        assertEquals(1, guide.closureReroutes)
    }

    @Test
    fun aClosureBehindTheSkierChangesNothing() {
        val first = route()
        val guide = NavGuide(planner, first, Level.UP_TO_RED, OptionKind.EASIEST)
        val skier = Skier(guide)
        skier.until { skier.currentLeg.id == "run:2" }
        // run 1 and lift B are behind
        closed = setOf("run:1", "lift:b")
        assertTrue(skier.wait(120).isEmpty())
        assertSame(first, guide.route)
        assertEquals(0, guide.closureReroutes)
        // the run being skied is not turned away from either
        closed = setOf("run:2")
        assertTrue(skier.wait(120).isEmpty())
        assertSame(first, guide.route)
    }

    @Test
    fun theLiftBeingRiddenStaysAndARunAheadThatClosesIsAvoidedFromItsTop() {
        val first = route()
        val guide = NavGuide(planner, first, Level.UP_TO_RED, OptionKind.EASIEST)
        val skier = Skier(guide)
        skier.until { guide.tracker.riding }
        assertEquals("lift:b", skier.currentLeg.id)
        // the lift under the skier closes: they are on it, nothing to do
        closed = setOf("lift:b")
        assertTrue(skier.wait(30).isEmpty())
        assertSame(first, guide.route)

        closed = setOf("run:2")
        val said = skier.wait(SETTLE_S + 1)
        val next = guide.route
        assertEquals(listOf("lift:b", "run:7"), next.ids())
        assertSame("the lift ridden is the same leg", first.legs[1], next.legs[0])
        // "מסלול 2 סגור. מסלול חדש: רכבל B. ואז מסלול 7, אדום"
        val p = said.single()
        assertEquals("2", p.closedSign)
        assertFalse(p.closedLift)
        assertEquals("lift:b", p.first!!.id)
        assertEquals("run:7", p.second!!.id)
        val snap = guide.snap(skier.ms)
        assertFalse(snap.closedLift)

        // the skier rides on and skis the new way to the hut, without leaving the route
        closed = emptySet()
        skier.along(next.legs[0].points, Rules.LIFT_MPS.toFloat())
        skier.along(next.legs[1].points, 10f)
        skier.stand(15)
        assertTrue(guide.tracker.arrived)
        assertEquals(0, guide.replans)
        assertEquals(1, guide.closureReroutes)
    }

    @Test
    fun theLiftKeptUnderTheSkierGoesOnBeingRidden() {
        val first = route()
        val guide = NavGuide(planner, first, Level.UP_TO_RED, OptionKind.EASIEST)
        val skier = Skier(guide)
        skier.until { guide.tracker.riding }
        val before = guide.tracker.fraction
        // the wind shuts the lift under the skier and the run after it
        closed = setOf("lift:b", "run:2")
        skier.wait(SETTLE_S + 1)
        assertEquals(listOf("lift:b", "run:7"), guide.route.ids())
        // the new route knows the ride has begun, with no position since (a gondola may give none for minutes) ...
        assertTrue(guide.tracker.riding)
        assertTrue(guide.tracker.fraction >= before)
        // ... so the closed lift they sit on never turns them away
        assertTrue(skier.wait(120).isEmpty())
        assertEquals(1, guide.closureReroutes)
        skier.along(guide.route.legs[0].points, Rules.LIFT_MPS.toFloat())
        skier.along(guide.route.legs[1].points, 10f)
        skier.stand(15)
        assertTrue(guide.tracker.arrived)
        assertEquals(0, guide.replans)
        assertEquals(1, guide.closureReroutes)
    }

    @Test
    fun noWayInsideTheLevelSeenOnALiftIsNotAskedAgainBeforeItsTop() {
        val first = route(Level.BLUE_ONLY)
        val guide = NavGuide(planner, first, Level.BLUE_ONLY, OptionKind.EASIEST)
        val skier = Skier(guide)
        skier.until { guide.tracker.riding }
        // from B's top only red 7 is left
        closed = setOf("run:2")
        assertTrue(skier.wait(SETTLE_S + 1).isEmpty())
        assertTrue(guide.blocked)
        val harder = guide.harder!!
        assertEquals(listOf("lift:b", "run:7"), harder.ids())
        // riding on: no new try from the lift line, which would lose the offer or snap to a run under it
        skier.along(first.legs[1].points, Rules.LIFT_MPS.toFloat())
        assertTrue(guide.blocked)
        assertSame(harder, guide.harder)
        assertEquals(0, guide.replans)
        // "המשך ברמה גבוהה יותר" at the top: taken, and skied to the hut without leaving the route
        assertEquals(PromptKind.CLOSED_NEW, guide.acceptHarder(skier.ms).single().kind)
        assertSame(harder, guide.route)
        skier.along(harder.legs[1].points, 10f)
        skier.stand(15)
        assertTrue(guide.tracker.arrived)
        assertEquals(0, guide.replans)
    }

    @Test
    fun whatSettledAsShutIsLeftOutOfThePlanningItself() {
        // a lift reached too late by the route's whole minutes but in time by the planner's seconds: left out anyway
        val first = route()
        val guide = NavGuide(planner, first, Level.UP_TO_RED, OptionKind.EASIEST)
        val b = first.legs[1]
        val ask = ClosureAsk(first, b, top, hut, Level.UP_TO_RED, OptionKind.EASIEST, null, now, setOf(b.id))
        assertEquals(listOf("run:1", "run:5", "lift:c", "run:6"), guide.planClosure(ask).route!!.ids())
    }

    @Test
    fun noWayInsideTheLevelPutsUpTheQuestionAndTakesNothingHarder() {
        val first = route(Level.BLUE_ONLY)
        assertEquals(listOf("run:1", "lift:b", "run:2"), first.ids())
        val guide = NavGuide(planner, first, Level.BLUE_ONLY, OptionKind.EASIEST)
        val skier = Skier(guide)
        skier.until { guide.tracker.fraction >= 0.3f }
        closed = setOf("lift:b")
        assertTrue(skier.wait(SETTLE_S + 1).isEmpty())
        assertTrue(guide.blocked)
        val harder = guide.harder!!
        assertEquals(listOf("run:1", "run:5", "lift:c", "run:6"), harder.ids())
        assertEquals(Level.BLUE_ONLY, guide.level)
        assertEquals(0, guide.closureReroutes)
        // the question stays: no storm of new tries while standing
        assertTrue(skier.wait(120).isEmpty())
        // "המשך ברמה גבוהה יותר": taken, and told as the closure that caused it
        val said = guide.acceptHarder(skier.ms)
        assertSame(harder, guide.route)
        assertEquals(PromptKind.CLOSED_NEW, said.single().kind)
        assertEquals("B", said.single().closedSign)
        assertEquals(GuideNotice.CLOSED, guide.snap(skier.ms).notice)
    }

    @Test
    fun aLiftReachedOnlyAfterItStopsIsTreatedAsClosed() {
        val closes = now + 20 * 60_000L
        val cond = NavConditions(closesAtMs = mapOf("lift:b" to closes))
        val first = route(cond = cond)
        assertEquals(listOf("run:1", "lift:b", "run:2"), first.ids())
        assertNotNull("warned as closing soon", first.legs[1].closingAtMs)
        val guide = NavGuide(planner, first, Level.UP_TO_RED, OptionKind.EASIEST, cond)
        val skier = Skier(guide)
        skier.second()
        val toB = guide.tracker.minutesTo(1)
        assertTrue(toB in 5..15)
        // standing at the top: in time for B until closes - toB minutes from now
        val inTime = ((closes - skier.ms) / 1000 - toB * 60 - 5).toInt()
        assertTrue(skier.wait(inTime).isEmpty())
        assertSame(first, guide.route)
        // now arriving at B would be after it stops, and that stays so for the settle time
        skier.wait(10 + (Rules.NAV_CLOSED_SETTLE_MS / 1000).toInt())
        assertEquals(1, guide.closureReroutes)
        assertFalse("lift:b" in guide.route.ids())
        assertEquals("B", guide.snap(skier.ms).closedSign)
    }

    @Test
    fun aResultForARouteThatWasReplacedMeanwhileIsDropped() {
        val first = route()
        val guide = NavGuide(planner, first, Level.UP_TO_RED, OptionKind.EASIEST)
        val skier = Skier(guide)
        skier.until { guide.tracker.fraction >= 0.3f }
        closed = setOf("lift:b")
        skier.ms += Rules.NAV_CLOSED_SETTLE_MS
        assertNull(guide.closureAhead(skier.ms))       // first look: the count starts
        skier.ms += Rules.NAV_CLOSED_SETTLE_MS
        val ask = guide.closureAhead(skier.ms)!!
        val found = guide.planClosure(ask)
        // reopened while the planning ran: dropped, the route stays
        closed = emptySet()
        assertTrue(guide.closed(skier.ms, ask, found).isEmpty())
        assertSame(first, guide.route)
        // closed again and planned, but another new route came first: dropped as well
        closed = setOf("lift:b")
        guide.replan(skier.ms, 250f, 1500f)
        val other = guide.route
        assertTrue(guide.closed(skier.ms, ask, found).isEmpty())
        assertSame(other, guide.route)
        assertEquals(0, guide.closureReroutes)
    }

    private companion object {
        val SETTLE_S = (Rules.NAV_CLOSED_SETTLE_MS / 1000).toInt()
    }
}
