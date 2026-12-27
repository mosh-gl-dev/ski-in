package app.skiin.core.nav

import app.skiin.core.Rules
import app.skiin.core.sitedoc.SiteDocParser
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The new routes of guidance planned off its thread (decision 112, now for leaving the route as well as for closures):
 * asked for by [NavGuide.onFix], handed out once, planned anywhere, and taken only while still wanted. The made-up hill
 * of [NavClosureGuideTest]: chairs A, B and C at east 0, 1000 and 3000; run 1 (blue) from A's top to B's bottom, run 5
 * (blue) along the valley to C's bottom, run 2 (blue) and 7 (red) from B's top to the hut, run 6 (red) from C's top.
 */
class NavReplanLaterTest {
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

    private var closed: Set<String> = emptySet()
    private val planner = NavPlanner(SiteNet(doc, Ground { _, n -> n * 0.3f })) { closed }
    private val top = planner.endAt(0f, 2000f, "top")
    private val hut = planner.endOf(doc.places.first { it.id == "place:hut" })

    private fun NavRoute.ids() = legs.map { it.id }

    private fun route(level: Level = Level.UP_TO_RED): NavRoute = planner.replan(top, hut, level, OptionKind.EASIEST, now).route!!

    /** A skier fed by hand, a position a second on the guidance clock. */
    private inner class Skier(val guide: NavGuide) {
        var ms = now
        var e = 0f
        var n = 2000f
        val said = ArrayList<VoicePrompt>()

        init {
            guide.start(ms)
        }

        fun at(e: Float, n: Float): List<VoicePrompt> {
            ms += 1000
            this.e = e; this.n = n
            return guide.onFix(GuideFix(ms, e, n, Rules.NAV_SIM_ACCURACY_M)).also { said += it }
        }

        /** Along [points] from their start, [mps] metres a second, for [seconds], [side] metres to the right of them. */
        fun along(points: IntArray, mps: Float, seconds: Int, side: Float = 0f, from: Float = 0f) {
            val line = Polyline(points)
            val p = FloatArray(2)
            val q = FloatArray(2)
            for (s in 1..seconds) {
                val d = minOf(line.length, from + s * mps)
                line.at(d, p)
                line.at(minOf(line.length, d + 1f), q)
                // to the right of the way down: (dn, -de) turned from the direction (de, dn)
                val de = q[0] - p[0]; val dn = q[1] - p[1]
                val len = maxOf(1e-3f, kotlin.math.hypot(de, dn))
                at(p[0] + side * dn / len, p[1] - side * de / len)
            }
        }
    }

    private val run1 = intArrayOf(0, 2000, 500, 1000, 1000, 0)
    private val run5 = intArrayOf(1000, 0, 2000, -100, 3000, -200)

    /** Skis 300 m down run 1, then 100 m to the side of it until guidance says they left the route. */
    private fun Skier.leaveRun1(stopWhen: () -> Boolean) {
        along(run1, 10f, 30)
        var s = 0
        while (!stopWhen()) {
            along(run1, 10f, 1, side = 100f, from = 300f + s * 10f)
            check(++s < 60) { "never left the route" }
        }
    }

    @Test
    fun leavingTheRouteAsksForANewOneAndPlansNothingOnTheThreadOfGuidance() {
        val first = route()
        val guide = NavGuide(planner, first, Level.UP_TO_RED, OptionKind.EASIEST, planLater = true)
        val skier = Skier(guide)
        skier.leaveRun1 { guide.replanPending }
        // nothing taken and nothing said yet: the old route is still shown
        assertSame(first, guide.route)
        assertEquals(0, guide.replans)
        assertTrue(skier.said.none { it.kind == PromptKind.OFF_ROUTE_NEW })
        assertNull(guide.snap(skier.ms).notice)
        val ask = guide.nextAsk()!!
        assertEquals(GuideNotice.OFF_ROUTE, ask.why)
        assertSame(first, ask.route)
        assertEquals(skier.e, ask.from.e, 0f)
        assertEquals(skier.n, ask.from.n, 0f)
        // handed out once; more positions while it is planned ask for nothing more
        assertNull(guide.nextAsk())
        repeat(5) { skier.along(run1, 10f, 1, side = 110f, from = 600f + it * 10f) }
        assertNull(guide.nextAsk())
        assertTrue(guide.replanPending)

        // planned on another thread, as the service does, and handed back
        var found: Replan? = null
        Thread { found = guide.planRoute(ask) }.apply { start(); join() }
        val told = guide.replanned(skier.ms, ask, found)
        assertFalse(guide.replanPending)
        assertNotSame(first, guide.route)
        assertEquals(listOf("run:1", "lift:b", "run:2"), guide.route.ids())
        assertEquals(1, guide.replans)
        assertEquals(GuideNotice.OFF_ROUTE, guide.snap(skier.ms).notice)
        assertEquals(PromptKind.OFF_ROUTE_NEW, told.single().kind)
        assertSame(guide.route.legs[0], told.single().first)
        // the same new route the planning at once gives for the same skiing
        val sync = NavGuide(planner, first, Level.UP_TO_RED, OptionKind.EASIEST)
        val other = Skier(sync)
        other.leaveRun1 { sync.replans > 0 }
        assertEquals(sync.route.signature, guide.route.signature)
        assertEquals(sync.route.from.e, guide.route.from.e, 0f)
    }

    @Test
    fun anAnswerForARouteReplacedMeanwhileIsDropped() {
        val first = route()
        val guide = NavGuide(planner, first, Level.UP_TO_RED, OptionKind.EASIEST, planLater = true)
        val skier = Skier(guide)
        skier.leaveRun1 { guide.replanPending }
        val ask = guide.nextAsk()!!
        val found = guide.planRoute(ask)
        // a new route came another way first
        guide.replan(skier.ms, 250f, 1500f)
        val other = guide.route
        assertNotSame(first, other)
        assertTrue(guide.replanned(skier.ms, ask, found).isEmpty())
        assertSame(other, guide.route)
        assertFalse(guide.replanPending)
        assertNull(guide.nextAsk())
    }

    @Test
    fun leavingTheRouteReplacesTheAskOfAFriendWhoMovedAndItsAnswerIsDropped() {
        val first = route()
        val guide = NavGuide(planner, first, Level.ANY, OptionKind.EASIEST, toFriend = true, planLater = true)
        val skier = Skier(guide)
        skier.along(run1, 10f, 30)
        // the friend went from the hut to C's top: a new route to them is asked for, and planned
        guide.onFriend(skier.ms, 3000f, 1950f)
        val friendAsk = guide.nextAsk()!!
        assertEquals(GuideNotice.DEST_MOVED, friendAsk.why)
        val friendFound = guide.planRoute(friendAsk)
        // meanwhile the skier left the route: that ask replaces the friend's, and goes to where the friend is now
        var off: RouteAsk? = null
        var s = 0
        while (off == null) {
            skier.along(run1, 10f, 1, side = 100f, from = 300f + s * 10f)
            off = guide.nextAsk()
            check(++s < 60) { "never left the route" }
        }
        assertEquals(GuideNotice.OFF_ROUTE, off.why)
        assertEquals(3000f, off.to.e, 0f)
        assertTrue(guide.replanned(skier.ms, friendAsk, friendFound).isEmpty())
        assertSame("the friend's answer is dropped", first, guide.route)
        assertEquals(PromptKind.OFF_ROUTE_NEW, guide.replanned(skier.ms, off, guide.planRoute(off)).single().kind)
        assertEquals(GuideNotice.OFF_ROUTE, guide.snap(skier.ms).notice)
        assertEquals(1, guide.replans)
        assertEquals(0, guide.retargets)
        assertEquals(3000f, guide.route.to.e, 0f)
    }

    @Test
    fun aClosureIsNotPlannedWhileANewRouteIsAskedForAndItsAnswerIsDroppedAfterLeaving() {
        val first = route()
        val guide = NavGuide(planner, first, Level.UP_TO_RED, OptionKind.EASIEST, planLater = true)
        val skier = Skier(guide)
        skier.along(run1, 10f, 30)
        closed = setOf("lift:b")
        assertNull(guide.closureAhead(skier.ms))
        skier.ms += Rules.NAV_CLOSED_SETTLE_MS
        val closure = guide.closureAhead(skier.ms)!!
        val closureFound = guide.planClosure(closure)
        // the skier leaves the route while the closure is planned
        var s = 0
        while (!guide.replanPending) {
            skier.along(run1, 10f, 1, side = 100f, from = 300f + s * 10f)
            check(++s < 60) { "never left the route" }
        }
        assertTrue(guide.closed(skier.ms, closure, closureFound).isEmpty())
        assertSame(first, guide.route)
        assertEquals(0, guide.closureReroutes)
        assertNull("no closure while a new route is asked for", guide.closureAhead(skier.ms + 30_000))
        // the new route of leaving leaves out what is closed now anyway
        val ask = guide.nextAsk()!!
        guide.replanned(skier.ms, ask, guide.planRoute(ask))
        assertFalse("lift:b" in guide.route.ids())
        assertEquals(1, guide.replans)
    }

    @Test
    fun aFailedPlanningIsAskedAgainOnlyOnceTheSkierMovedOn() {
        val first = route()
        val guide = NavGuide(planner, first, Level.UP_TO_RED, OptionKind.EASIEST, planLater = true)
        val skier = Skier(guide)
        skier.leaveRun1 { guide.replanPending }
        val ask = guide.nextAsk()!!
        // the planning threw: nothing changes, and nothing is asked while the skier stays near where it was asked
        assertTrue(guide.replanned(skier.ms, ask, null).isEmpty())
        assertSame(first, guide.route)
        assertFalse(guide.replanPending)
        repeat(30) { skier.at(ask.from.e + 10f, ask.from.n) }
        assertNull(guide.nextAsk())
        assertFalse(guide.blocked)
        // 50 m on: asked again, and taken as leaving the route
        skier.at(ask.from.e + 50f, ask.from.n)
        val again = guide.nextAsk()!!
        assertEquals(GuideNotice.OFF_ROUTE, again.why)
        assertEquals(PromptKind.OFF_ROUTE_NEW, guide.replanned(skier.ms, again, guide.planRoute(again)).single().kind)
        assertEquals(1, guide.replans)
    }

    @Test
    fun withNoWayInsideTheLevelTheQuestionComesUpAndIsTriedAgainOnlyAfterMoving() {
        val first = route(Level.BLUE_ONLY)
        val guide = NavGuide(planner, first, Level.BLUE_ONLY, OptionKind.EASIEST, planLater = true)
        val skier = Skier(guide)
        skier.along(run1, 10f, 20)
        // off to run 5: from there only red 6 leads to the hut
        var s = 0
        while (!guide.replanPending) {
            skier.along(run5, 10f, 1, from = 300f + s * 10f)
            check(++s < 60) { "never left the route" }
        }
        val ask = guide.nextAsk()!!
        assertTrue(guide.replanned(skier.ms, ask, guide.planRoute(ask)).isEmpty())
        assertTrue(guide.blocked)
        assertEquals(listOf("run:5", "lift:c", "run:6"), guide.harder!!.ids())
        // standing: no storm of new tries
        val stand = ask.from
        repeat(60) { skier.at(stand.e, stand.n) }
        assertNull(guide.nextAsk())
        // moved on: one new try, and while it is planned no other
        skier.at(stand.e + 60f, stand.n - 6f)
        val retry = guide.nextAsk()!!
        repeat(10) { skier.at(stand.e + 120f + it * 50f, stand.n - 12f) }
        assertNull(guide.nextAsk())
        assertTrue(guide.replanned(skier.ms, retry, guide.planRoute(retry)).isEmpty())
        assertTrue(guide.blocked)
        assertNotNull(guide.harder)
        assertEquals(Level.BLUE_ONLY, guide.level)
    }

    @Test
    fun aFriendWhoMovesWhereNoWayLeadsDoesNotPutOffTheNextTryOfTheQuestion() {
        val first = route(Level.BLUE_ONLY)
        val guide = NavGuide(planner, first, Level.BLUE_ONLY, OptionKind.EASIEST, toFriend = true, planLater = true)
        val skier = Skier(guide)
        skier.along(run1, 10f, 20)
        var s = 0
        while (!guide.replanPending) {
            skier.along(run5, 10f, 1, from = 300f + s * 10f)
            check(++s < 60) { "never left the route" }
        }
        val ask = guide.nextAsk()!!
        guide.replanned(skier.ms, ask, guide.planRoute(ask))
        assertTrue(guide.blocked)
        val stand = ask.from
        // 30 m on the friend goes far off the site: asked for, and no way to them at all
        skier.at(stand.e + 30f, stand.n)
        guide.onFriend(skier.ms, 9000f, 9000f)
        val friendAsk = guide.nextAsk()!!
        assertEquals(GuideNotice.DEST_MOVED, friendAsk.why)
        assertTrue(guide.replanned(skier.ms, friendAsk, guide.planRoute(friendAsk)).isEmpty())
        assertTrue(guide.blocked)
        // 50 m from where the question came up (20 from the friend's try): the next try of the question is made
        skier.at(stand.e + 50f, stand.n)
        assertEquals(GuideNotice.OFF_ROUTE, guide.nextAsk()?.why)
    }
}
