package app.skiin.core.nav

import app.skiin.core.sitedoc.Grade
import app.skiin.core.sitedoc.Heights
import app.skiin.core.sitedoc.SiteDocParser
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Navigation on a hand-made hill that rises 0.3 m for every metre north: chair A (0,0) to (0,2000) with three
 * runs back down it (1 blue by a hut, 2 red, 3 black), gondola G two kilometres east, run 4 (red) from the top
 * of G to the top of A, run 5 (blue) along the valley from A to G.
 */
class NavTest {
    private val now = 1_766_660_700_000L
    private val hill = Ground { _, n -> n * 0.3f }

    private fun doc(extra: String = "") = SiteDocParser.parse(
        """{"doc":"sitedoc/1","site":"t","key":"t","rev":1,"frame":{"origin_ll":[47.0,10.0],"r_km":5},"objects":{
        "lift:a":{"kind":"lift","ref":"A","name":"Alpha","props":{"lift_kind":"chair"},"sections":[{"line":[[0,0],[0,2000]]}]},
        "lift:g":{"kind":"lift","ref":"G","name":"Gamma","props":{"lift_kind":"gondola"},"sections":[{"line":[[2000,2000],[2000,0]]}]},
        "run:1":{"kind":"run","ref":"1","props":{"grade":"blue"},"segs":[{"line":[[0,2000],[800,1000]]},{"line":[[800,1000],[0,0]]}]},
        "run:2":{"kind":"run","ref":"2","props":{"grade":"red"},"segs":[{"line":[[0,2000],[-300,1000],[0,0]]}]},
        "run:3":{"kind":"run","ref":"3","props":{"grade":"black"},"segs":[{"line":[[0,0],[-100,1000],[0,2000]]}]},
        "run:4":{"kind":"run","ref":"4","props":{"grade":"red"},"segs":[{"line":[[2000,2000],[1000,1900],[0,2000]]}]},
        "run:5":{"kind":"run","ref":"5","props":{"grade":"blue"},"segs":[{"line":[[0,0],[2000,0]]}]},
        "place:hut":{"kind":"place","name":"Hut","he":"בקתה","at":[800,1000],"props":{"place_kind":"food"}},
        "place:far":{"kind":"place","name":"Far","at":[4000,4000]}
        $extra}}""",
    )

    private val planner = NavPlanner(SiteNet(doc(), hill))
    private val top get() = planner.endAt(0f, 2000f, "top")
    private val bottomA get() = planner.endOfLift("lift:a")!!
    private val hut get() = planner.endOf(planner.net.doc.places.first { it.id == "place:hut" })

    private fun NavRoute.ids() = legs.map { it.id }
    private fun Plan.of(kind: OptionKind) = options.first { kind in it.kinds }

    @Test
    fun skiMinutesAreFourAKilometreInEveryGrade() {
        assertEquals(8, NavRoute.skiMinutes(1900f))
        assertEquals(6, NavRoute.skiMinutes(1400f))
        assertEquals(3, NavRoute.skiMinutes(800f))
        assertEquals(1, NavRoute.skiMinutes(40f))
    }

    @Test
    fun theNetworkKnowsUpFromDown() {
        val net = planner.net
        // run 3 and the gondola were drawn the wrong way round
        assertTrue(net.lines.first { it.pieceId.startsWith("run:3") }.reversed)
        assertTrue(net.lines.first { it.lift?.id == "lift:g" }.reversed)
        assertFalse(net.lines.first { it.lift?.id == "lift:a" }.reversed)
        assertEquals(0f, net.nodeH[net.liftBottom("lift:g")], 0.1f)
        // without heights everything is travelled as drawn
        assertFalse(SiteNet(doc(), null).lines.any { it.reversed })
    }

    @Test
    fun threeOptionsAndTheLevelLimit() {
        val any = planner.plan(top, bottomA, Level.ANY, now)
        assertNull(any.noRoute)
        assertEquals(listOf(listOf(OptionKind.EASIEST), listOf(OptionKind.FASTEST, OptionKind.FEWEST_LIFTS)), any.options.map { it.kinds })
        assertEquals(listOf("run:1"), any.options[0].route.ids())
        assertEquals(10, any.options[0].route.totalMinutes) // 2,561 m
        assertTrue(any.options[0].recommended)
        assertEquals(listOf("run:3"), any.options[1].route.ids())
        assertEquals(8, any.options[1].route.totalMinutes)
        assertEquals(OptionTag.BLACK_RUN, any.options[1].tag)
        assertEquals(0, any.options[1].tagLeg)
        assertEquals(now + 8 * 60_000L, any.options[1].route.arrivalMs(now))

        val red = planner.plan(top, bottomA, Level.UP_TO_RED, now)
        assertEquals(listOf("run:2"), red.of(OptionKind.FASTEST).route.ids())
        assertEquals(Grade.RED, red.of(OptionKind.FASTEST).route.hardest)
        assertNull(red.of(OptionKind.FASTEST).tag)

        val blue = planner.plan(top, bottomA, Level.BLUE_ONLY, now)
        assertEquals(1, blue.options.size)
        assertEquals(3, blue.options[0].kinds.size)
        assertEquals(listOf("run:1"), blue.options[0].route.ids())
    }

    @Test
    fun theEasiestIsOfferedEvenAboveTheLevelAndTheOthersDoNotOpen() {
        val shut = NavConditions(closed = setOf("run:1"))
        val blue = planner.plan(top, bottomA, Level.BLUE_ONLY, now, shut)
        val easy = blue.of(OptionKind.EASIEST)
        assertEquals(listOf("run:2"), easy.route.ids())
        assertEquals(OptionTag.NO_ALL_BLUE_WAY, easy.tag)
        assertTrue(easy.canOpen)
        assertFalse(easy.recommended)
        val fast = blue.of(OptionKind.FASTEST)
        assertEquals(listOf("run:3"), fast.route.ids())
        assertEquals(OptionTag.ABOVE_LEVEL, fast.tag)
        assertFalse(fast.canOpen)

        val black = planner.plan(top, bottomA, Level.UP_TO_RED, now, NavConditions(closed = setOf("run:1", "run:2")))
        assertEquals(OptionTag.NO_WAY_WITHOUT_BLACK, black.options[0].tag)
        assertEquals(1, black.options.size)

        // a chair is not ridden down, so with every run shut there is no way
        assertEquals(NoRoute.NO_WAY, planner.plan(top, bottomA, Level.ANY, now, NavConditions(closed = setOf("run:1", "run:2", "run:3"))).noRoute)
        // the re-plan never goes above the level by itself
        val re = planner.replan(top, bottomA, Level.BLUE_ONLY, OptionKind.FASTEST, now, shut)
        assertNull(re.route)
        assertEquals(listOf("run:2"), re.aboveLevel!!.ids())
        assertEquals(listOf("run:1"), planner.replan(top, bottomA, Level.BLUE_ONLY, OptionKind.FASTEST, now).route!!.ids())
    }

    @Test
    fun liftsGoUpRunsGoDownAndAGondolaGoesBothWays() {
        val up = planner.plan(bottomA, top, Level.ANY, now).options[0].route
        assertEquals(listOf("lift:a"), up.ids())
        assertEquals(7, up.legs[0].minutes) // 2,000 m at 5 m/s
        assertEquals(4, up.legs[0].waitMinutes)
        assertEquals(11, up.totalMinutes)
        assertEquals(0f, up.startH, 0.5f); assertEquals(600f, up.peakH, 0.5f)

        // the chair shut: along the valley, up the gondola, across on run 4
        val round = planner.plan(bottomA, top, Level.BLUE_ONLY, now, NavConditions(closed = setOf("lift:a")))
        assertEquals(listOf("run:5", "lift:g", "run:4"), round.options[0].route.ids())
        assertEquals(OptionTag.NO_ALL_BLUE_WAY, round.options[0].tag)
        // run 4 is red and the easiest keeps red metres few: it is left for the station a little early
        assertTrue(round.options[0].route.totalMinutes in 26..27)
        assertEquals(listOf(0, 1, 2, 3), round.options[0].route.profileLabels().map { it.first })

        val down = planner.plan(planner.endAt(2000f, 2000f), planner.endOfLift("lift:g")!!, Level.BLUE_ONLY, now).options[0].route
        assertEquals(listOf("lift:g"), down.ids())
        assertTrue(down.legs[0].down)
        assertEquals(listOf(2000, 2000, 2000, 0), down.legs[0].points.toList())
    }

    @Test
    fun anObjectThatIsNotOpenInTheDocumentIsNotInTheNetwork() {
        val p = NavPlanner(SiteNet(doc(""","run:9":{"kind":"run","ref":"9","props":{"grade":"blue","state":"closed"},"segs":[{"line":[[0,2000],[0,0]]}]}"""), hill))
        assertTrue(p.net.lines.none { it.ownerId == "run:9" })
        assertEquals(listOf("run:1"), p.plan(p.endAt(0f, 2000f), p.endOfLift("lift:a")!!, Level.BLUE_ONLY, now).options[0].route.ids())
    }

    @Test
    fun queuesAndClosingTimes() {
        val busy = planner.plan(bottomA, top, Level.ANY, now, NavConditions(queues = mapOf("lift:a" to LiftQueue(8, now - 60_000))))
        assertEquals(15, busy.options[0].route.totalMinutes) // the queue replaces the usual wait
        assertTrue(busy.options[0].route.legs[0].busy)
        assertEquals(OptionTag.LIFT_BUSY, busy.options[0].tag)
        val short = planner.plan(bottomA, top, Level.ANY, now, NavConditions(queues = mapOf("lift:a" to LiftQueue(4, now))))
        assertEquals(11, short.options[0].route.totalMinutes)
        assertFalse(short.options[0].route.legs[0].busy)

        val soon = planner.plan(bottomA, top, Level.ANY, now, NavConditions(closesAtMs = mapOf("lift:a" to now + 20 * 60_000L)))
        assertEquals(OptionTag.LIFT_CLOSING, soon.options[0].tag)
        assertEquals(now + 20 * 60_000L, soon.options[0].route.legs[0].closingAtMs)
        val later = planner.plan(bottomA, top, Level.ANY, now, NavConditions(closesAtMs = mapOf("lift:a" to now + 5 * 3_600_000L)))
        assertNull(later.options[0].tag)
        val gone = planner.plan(bottomA, top, Level.ANY, now, NavConditions(closesAtMs = mapOf("lift:a" to now - 1)))
        assertEquals(listOf("run:5", "lift:g", "run:4"), gone.options[0].route.ids())
    }

    @Test
    fun endsOffTheMap() {
        val far = planner.endOf(planner.net.doc.places.first { it.id == "place:far" })
        assertEquals(NoRoute.DESTINATION_OFF_MAP, planner.plan(top, far, Level.ANY, now).noRoute)
        assertEquals(NoRoute.START_OFF_MAP, planner.plan(far, top, Level.ANY, now).noRoute)
        assertNull(planner.endOfLift("lift:nope"))
        // 100 m beside run 5 still snaps to it
        assertNull(planner.plan(top, planner.endAt(1000f, -100f), Level.ANY, now).noRoute)
    }

    @Test
    fun legWindows() {
        assertEquals(listOf(0, 4, 0, 0), LegWindow.plan(4).let { listOf(it.first, it.count, it.hiddenBefore, it.hiddenAfter) })
        assertEquals(listOf(0, 6, 0, 2), LegWindow.plan(8).let { listOf(it.first, it.count, it.hiddenBefore, it.hiddenAfter) })
        assertEquals(listOf(1, 6, 1, 1), LegWindow.go(8, 1).let { listOf(it.first, it.count, it.hiddenBefore, it.hiddenAfter) })
        assertEquals(listOf(2, 6, 2, 0), LegWindow.go(8, 7).let { listOf(it.first, it.count, it.hiddenBefore, it.hiddenAfter) })
    }

    @Test
    fun theSiteHeightGridIsTheGround() {
        val g = Heights.of(100, -50, -50, 2, 2) { e, _ -> if (e < 0) 0.0 else 100.0 }.asGround()
        assertEquals(50f, g.heightM(0f, 0f), 0.2f)
        assertEquals(0f, g.heightM(-500f, 0f), 0.2f)
    }

    // ---------------------------------------------------------------- guidance

    /** Up the chair and down run 1 to the hut. */
    private fun toHut(): NavRoute = planner.plan(bottomA, hut, Level.ANY, now).options[0].route

    private class Walk(val t: RouteTracker, var ms: Long) {
        val events = ArrayList<NavEvent>()
        var offAtMs = 0L
        val said get() = events.filterIsInstance<NavEvent.Say>().map { it.prompt }

        /** A position every second along a straight line, [step] metres apart. */
        fun go(e0: Float, n0: Float, e1: Float, n1: Float, step: Float = 5f) {
            val len = SiteNet.dist(e0, n0, e1, n1)
            var s = 0f
            while (s <= len) {
                ms += 1000
                events += t.onFix(ms, e0 + (e1 - e0) * s / len, n0 + (n1 - n0) * s / len)
                if (t.offRoute && offAtMs == 0L) offAtMs = ms
                s += step
            }
        }
    }

    @Test
    fun theWholeRouteWithItsPromptsAndSums() {
        val route = toHut()
        assertEquals(listOf("lift:a", "run:1"), route.ids())
        assertEquals(1281f, route.legs[1].meters, 30f)
        val t = RouteTracker(route)
        val w = Walk(t, now)
        w.events += t.start(now)
        assertEquals(PromptKind.START, w.said[0].kind)
        assertEquals("A", w.said[0].first!!.sign)
        assertEquals("1", w.said[0].second!!.sign)
        assertEquals(route.totalMinutes, t.remaining().minutes)

        w.go(0f, 0f, 0f, 1650f)
        assertEquals(0, t.current)
        assertEquals(1, w.said.size) // more than a minute from the top: nothing said yet
        assertEquals(1, t.remaining().lifts)
        assertEquals(1 + 5, t.remaining().minutes) // the wait is behind, 350 m of the lift and the run are left
        w.go(0f, 1650f, 0f, 2000f)
        assertEquals(PromptKind.LIFT_END_RUN, w.said[1].kind)
        assertEquals(Grade.BLUE, w.said[1].second!!.grade)
        assertEquals(2, w.said.size)

        w.go(0f, 2000f, 800f, 1000f)
        assertTrue(t.arrived)
        assertEquals(1, t.current)
        assertEquals(listOf(PromptKind.START, PromptKind.LIFT_END_RUN, PromptKind.LAST_LEG_END, PromptKind.LAST_LEG_END, PromptKind.ARRIVED), w.said.map { it.kind })
        assertEquals(listOf(1, 2), w.said.filter { it.kind == PromptKind.LAST_LEG_END }.map { it.stage })
        assertEquals("Hut", w.said.last().destination!!.name)
        assertEquals(1, w.events.count { it is NavEvent.LegStarted })
        assertTrue(w.events.none { it is NavEvent.OffRoute })
        assertEquals(0, t.remaining().minutes)
    }

    @Test
    fun leavingTheRouteIsToldAfterTenSecondsButNotWhileStandingOrAtAStation() {
        val t = RouteTracker(toHut())
        val w = Walk(t, now)
        w.go(0f, 0f, 0f, 2000f)
        val topMs = w.ms
        // down run 2 instead of run 1
        w.go(0f, 2000f, -300f, 1000f)
        assertTrue(t.offRoute)
        assertEquals(1, w.events.count { it is NavEvent.OffRoute })
        // 5 m a second. The top of run 1 is within reach for the first 50 m, so run 1 becomes the current leg;
        // 40 m from it and out of the station's 50 m after 55 m, then ten seconds
        assertEquals(1, t.current)
        val secondsDown = (w.offAtMs - topMs) / 1000
        assertTrue("told after $secondsDown s on the wrong run", secondsDown in 20L..22L)

        // standing 200 m off the route says nothing
        val still = RouteTracker(toHut())
        val s = Walk(still, now)
        for (i in 0 until 60) s.go(-200f, 500f, -200f, 500.5f, 1f)
        assertFalse(still.offRoute)

        // walking about at the top station says nothing either
        val station = RouteTracker(toHut())
        val q = Walk(station, now)
        for (i in 0 until 5) q.go(-45f, 2000f, 0f, 2040f, 4f)
        assertFalse(station.offRoute)
    }

    @Test
    fun aRideOnALiftThatIsNotOnTheWayIsOffTheRoute() {
        val t = RouteTracker(toHut())
        assertTrue(t.onRide(now, "lift:a", true).none { it is NavEvent.OffRoute })
        val ev = t.onRide(now + 500_000, "lift:a", false)
        assertEquals(1, (ev.first { it is NavEvent.LegStarted } as NavEvent.LegStarted).index)
        val wrong = t.onRide(now + 600_000, "lift:g", true)
        assertEquals("lift:g", (wrong.single() as NavEvent.OffRoute).wrongLiftId)
        assertTrue(t.offRoute)
    }

    @Test
    fun withoutAPositionTheAltitudeMovesALiftLegOn() {
        val t = RouteTracker(toHut())
        var ev = t.onAltitude(now, 300f)
        assertTrue(t.estimated)
        assertEquals(0.5f, t.fraction, 0.01f)
        assertTrue(ev.none { it is NavEvent.LegStarted })
        ev = t.onAltitude(now + 60_000, 596f)
        assertTrue((ev.first { it is NavEvent.LegStarted } as NavEvent.LegStarted).estimated)
        assertEquals(1, t.current)
        // on the run: half way down by the altitude, and far below its end the place is not known
        t.onAltitude(now + 120_000, 450f)
        assertEquals(0.5f, t.fraction, 0.02f)
        t.onAltitude(now + 180_000, 200f)
        assertTrue(t.searching)
        // a position puts it right, and the altitude is not listened to for ten seconds after it
        t.onFix(now + 181_000, 400f, 1500f)
        assertFalse(t.searching || t.estimated)
        t.onAltitude(now + 182_000, 100f)
        assertFalse(t.searching)
    }

    @Test
    fun aRunThatEndsAtALiftIsLeftByTheAltitudeWhenItRisesAgain() {
        // from the hut: the rest of run 1, then the chair
        val route = planner.plan(hut, top, Level.ANY, now).options[0].route
        assertEquals(listOf("run:1", "lift:a"), route.ids())
        val t = RouteTracker(route)
        t.onAltitude(now, 150f)
        t.onAltitude(now + 60_000, 8f)
        assertEquals(0, t.current)
        t.onAltitude(now + 400_000, 20f)
        assertEquals(0, t.current)
        val ev = t.onAltitude(now + 460_000, 34f)
        assertEquals(1, t.current)
        assertTrue(ev.any { it is NavEvent.LegStarted })
        // and with a position: 50 m from the bottom station is enough
        val g = RouteTracker(route)
        val w = Walk(g, now)
        w.go(800f, 1000f, 0f, 0f)
        assertEquals(1, g.current)
        assertEquals(PromptKind.RUN_END_LIFT, w.said.first().kind)
        assertEquals(listOf(1, 2), w.said.filter { it.kind == PromptKind.RUN_END_LIFT }.map { it.stage })
        assertEquals(-1, g.warningLeg())
    }

    // ---------------------------------------------------------------- found in review

    @Test
    fun aCrossingDoesNotClimbAndASteepConnectorIsOneWay() {
        // chair H east of everything; run 7 starts 60 m above its top station (18 m higher), run 8 starts 30 m below it
        val p = NavPlanner(
            SiteNet(
                doc(
                    ""","lift:h":{"kind":"lift","ref":"H","props":{"lift_kind":"chair"},"sections":[{"line":[[3000,0],[3000,1000]]}]},
                    "run:7":{"kind":"run","ref":"7","props":{"grade":"blue"},"segs":[{"line":[[3000,1060],[3400,1060],[3400,0]]}]},
                    "run:8":{"kind":"run","ref":"8","props":{"grade":"blue"},"segs":[{"line":[[3000,970],[2600,970],[2600,0]]}]},
                    "seg:steep":{"kind":"seg","props":{"grade":"link"},"line":[[-1000,0],[-1000,400]]},
                    "seg:level":{"kind":"seg","props":{"grade":"link"},"line":[[-1000,0],[-600,0]]}""",
                ),
                hill,
            ),
        )
        val net = p.net
        for (u in 0 until net.size) for (e in net.head[u] until net.head[u + 1]) if (net.edgeKind[e] == SiteNet.JOIN) {
            assertTrue(net.nodeH[net.edgeTo[e]] - net.nodeH[u] <= 10f)
        }
        val from = p.endOfLift("lift:h")!!
        assertEquals(listOf("lift:h", "run:8"), p.plan(from, p.endAt(2600f, 500f), Level.ANY, now).options[0].route.ids())
        assertEquals(NoRoute.NO_WAY, p.plan(from, p.endAt(3400f, 500f), Level.ANY, now).noRoute)
        // down from run 7 to the station is still a crossing
        val top7 = net.lines.first { it.ownerId == "run:7" }.first
        assertTrue((net.head[top7] until net.head[top7 + 1]).any { net.edgeKind[it] == SiteNet.JOIN && net.lines[net.nodeLine[net.edgeTo[it]]].ownerId == "lift:h" })
        // without heights nothing is known to climb, so the crossing is there
        assertNull(NavPlanner(SiteNet(net.doc, null)).let { it.plan(it.endOfLift("lift:h")!!, it.endAt(3400f, 500f), Level.ANY, now).noRoute })

        val steep = net.lines.first { it.pieceId == "seg:steep" }
        assertFalse(steep.twoWay); assertTrue(steep.reversed)
        assertTrue(net.lines.first { it.pieceId == "seg:level" }.twoWay)
    }

    /** Gondola G, 140 m of nameless snow from its top station, then chair K: the snow is no leg, but it is the route. */
    private fun twoLifts() = NavPlanner(
        SiteNet(
            doc(
                ""","seg:c":{"kind":"seg","props":{"grade":"blue"},"line":[[2000,2000],[2140,2000]]},
                "lift:k":{"kind":"lift","ref":"K","props":{"lift_kind":"chair"},"sections":[{"line":[[2140,2000],[2140,3000]]}]}""",
            ),
            hill,
        ),
    )

    @Test
    fun theWayBetweenTwoLegsIsNotOffTheRoute() {
        val p = twoLifts()
        val route = p.plan(p.endOfLift("lift:g")!!, p.endAt(2140f, 3000f), Level.ANY, now).options[0].route
        assertEquals(listOf("lift:g", "lift:k"), route.ids())
        assertEquals(listOf(2000, 2000), route.legs[1].approach.take(2))
        assertEquals(listOf(2140, 2000), route.legs[1].approach.takeLast(2))
        assertTrue(route.legs[0].approach.isEmpty())
        val t = RouteTracker(route)
        val w = Walk(t, now)
        w.go(2000f, 0f, 2000f, 2000f)
        // 2 m a second: twenty seconds farther than 40 m from both lifts and 50 m from both stations
        w.go(2000f, 2000f, 2140f, 2000f, 2f)
        assertFalse(t.offRoute)
        assertEquals(1, t.current)
        w.go(2140f, 2000f, 2140f, 3000f)
        assertTrue(t.arrived)
        // the same distance to the other side of the station is not on the way
        val lost = RouteTracker(route)
        val l = Walk(lost, now)
        l.go(2000f, 0f, 2000f, 2000f)
        l.go(2000f, 2000f, 1860f, 2000f, 2f)
        assertTrue(lost.offRoute)
    }

    @Test
    fun aSmallPieceThatIsDroppedDoesNotHideTheHardestGrade() {
        // three chairs in a row with 60 m of red snow between each two
        val p = NavPlanner(
            SiteNet(
                doc(
                    ""","lift:k1":{"kind":"lift","ref":"K1","props":{"lift_kind":"chair"},"sections":[{"line":[[3000,0],[3000,1000]]}]},
                    "run:r1":{"kind":"run","ref":"R1","props":{"grade":"red"},"segs":[{"line":[[3000,1000],[3060,1000]]}]},
                    "lift:k2":{"kind":"lift","ref":"K2","props":{"lift_kind":"chair"},"sections":[{"line":[[3060,1000],[3060,2000]]}]},
                    "run:r2":{"kind":"run","ref":"R2","props":{"grade":"red"},"segs":[{"line":[[3060,2000],[3120,2000]]}]},
                    "lift:k3":{"kind":"lift","ref":"K3","props":{"lift_kind":"chair"},"sections":[{"line":[[3120,2000],[3120,3000]]}]}""",
                ),
                hill,
            ),
        )
        // the quickest way in seconds skis both pieces; one of them stays a leg, so the route still says "red"
        val router = Router(p.net)
        val start = p.net.liftBottom("lift:k1")
        val end = p.net.lines.first { it.ownerId == "lift:k3" }.last
        val edges = router.search(start, listOf(end), Level.ANY.maxRank, Goal.TIME, now, NavConditions())!!
        assertEquals(6, edges.count { p.net.edgeKind[it] == SiteNet.SKI })
        val fast = router.route(p.endOfLift("lift:k1")!!, p.endAt(3120f, 3000f), start, edges, now, NavConditions())
        assertEquals(3, fast.liftCount)
        assertEquals(Grade.RED, fast.hardest)
        assertEquals(listOf("lift:k1", "lift:k2", "run:r2", "lift:k3"), fast.ids())
        // its card would show a minute more than the way on foot, so the plan does not call it the fastest
        val any = p.plan(p.endOfLift("lift:k1")!!, p.endAt(3120f, 3000f), Level.ANY, now)
        assertEquals(1, any.options.size)
        assertEquals(listOf("lift:k1", "lift:k2", "lift:k3"), any.options[0].route.ids())
        // inside "blue only" the red snow is not skied at all: on foot from station to station
        val blue = p.plan(p.endOfLift("lift:k1")!!, p.endAt(3120f, 3000f), Level.BLUE_ONLY, now).options[0]
        assertEquals(listOf("lift:k1", "lift:k2", "lift:k3"), blue.route.ids())
        assertFalse(blue.aboveLevel)
    }

    @Test
    fun aRouteToWhereOneAlreadyStandsHasNoLegsAndArrivesAtOnce() {
        val plan = planner.plan(top, planner.endAt(5f, 1995f), Level.ANY, now)
        assertNull(plan.noRoute)
        val route = plan.options[0].route
        assertTrue(route.legs.isEmpty())
        assertEquals(0, route.totalMinutes)
        assertNull(route.hardest)
        assertTrue(route.profileLabels().isEmpty())
        assertEquals(0, LegWindow.plan(0).count)
        val t = RouteTracker(route)
        assertEquals(PromptKind.START, (t.start(now).single() as NavEvent.Say).prompt.kind)
        assertEquals(-1, t.warningLeg())
        assertEquals(0, t.remaining().minutes)
        assertTrue(t.onAltitude(now, 600f).isEmpty())
        assertTrue(t.onRide(now, "lift:a", true).isEmpty())
        assertTrue(t.onFix(now + 1000, 0f, 2000f).any { it is NavEvent.Arrived })
    }

    @Test
    fun promptsComeAtTheDistancesOfTheConstantsTable() {
        val route = toHut()
        val t = RouteTracker(route)
        var ms = now
        // up the chair, 5 m a second, which is its pace: the prompt comes 60 seconds before the top
        var saidAt = -1f
        var n = 0f
        while (n <= 2000f) {
            ms += 1000
            if (t.onFix(ms, 0f, n).any { it is NavEvent.Say } && saidAt < 0) saidAt = n
            n += 5f
        }
        assertEquals(1700f, saidAt, 0.1f)
        // down run 1, 4 m a second: 300 m and 50 m before the hut, along the run
        val len = route.legs[1].path.length
        val at = ArrayList<Float>()
        val pt = FloatArray(2)
        var s = 0f
        while (s <= len && !t.arrived) {
            route.legs[1].path.at(s, pt)
            ms += 1000
            for (ev in t.onFix(ms, pt[0], pt[1])) if (ev is NavEvent.Say && ev.prompt.kind == PromptKind.LAST_LEG_END) at.add(len - s)
            s += 4f
        }
        assertEquals(2, at.size)
        assertTrue("first at ${at[0]} m before the end", at[0] in 296f..300f)
        assertTrue("second at ${at[1]} m before the end", at[1] in 46f..50f)
    }

    @Test
    fun onASkiLegOffTheRouteIsToldTenSecondsAfterFortyMetres() {
        // from the hut down run 1 to the chair; after 300 m straight east instead, 5 m a second
        val t = RouteTracker(planner.plan(hut, top, Level.ANY, now).options[0].route)
        val w = Walk(t, now)
        w.go(800f, 1000f, 612.6f, 765.7f)
        assertFalse(t.offRoute)
        val leftMs = w.ms
        w.go(612.6f, 765.7f, 1200f, 765.7f)
        assertTrue(t.offRoute)
        // east of a line that runs south-west: 40 m from it after 51 m, and ten seconds more
        val seconds = (w.offAtMs - leftMs) / 1000
        assertTrue("told after $seconds s", seconds in 21L..23L)
    }
}
