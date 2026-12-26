package app.skiin.core.nav

import app.skiin.core.Rules
import app.skiin.core.sitedoc.Heights
import app.skiin.core.sitedoc.SiteDocParser
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File

/**
 * Guidance from start to arrival ([NavGuide]) fed by the simulated skier ([RouteSim]): on the Ischgl document
 * the app ships, and on the hand-made hill of [NavTest] for the cases that need a known shape.
 * Writes what happened on Ischgl to build/nav-guide-report.txt.
 */
class NavGuideTest {
    private val docFile = File("../app/src/main/assets/maps/3e67d6a45d39.doc.json")
    private val heightsFile = File("../app/src/main/assets/maps/3e67d6a45d39.heights.json")
    private val now = 1_766_660_700_000L

    private fun ischgl(): NavPlanner {
        assumeTrue("no Ischgl document", docFile.isFile && heightsFile.isFile)
        return NavPlanner(SiteNet(SiteDocParser.parse(docFile.readText()), Heights.parse(heightsFile.readText()).asGround()))
    }

    private fun NavPlanner.place(id: String): NavEnd = endOf(net.doc.places.first { it.id == id })

    private fun hill() = NavPlanner(
        SiteNet(
            SiteDocParser.parse(
                """{"doc":"sitedoc/1","site":"t","key":"t","rev":1,"frame":{"origin_ll":[47.0,10.0],"r_km":5},"objects":{
                "lift:a":{"kind":"lift","ref":"A","name":"Alpha","props":{"lift_kind":"chair"},"sections":[{"line":[[0,0],[0,2000]]}]},
                "run:1":{"kind":"run","ref":"1","props":{"grade":"blue"},"segs":[{"line":[[0,2000],[800,1000]]},{"line":[[800,1000],[0,0]]}]},
                "run:2":{"kind":"run","ref":"2","props":{"grade":"red"},"segs":[{"line":[[0,2000],[-300,1000],[0,0]]}]},
                "place:hut":{"kind":"place","name":"Hut","he":"בקתה","at":[800,1000],"props":{"place_kind":"food"}}
                }}""",
            ),
            Ground { _, n -> n * 0.3f },
        ),
    )

    /** One said prompt with where the skier really was: the leg, and the metres and seconds left to its end. */
    private class Said(val prompt: VoicePrompt, val leg: Int, val leftM: Float, val leftS: Float, val tMs: Long)

    /** A simulated trip with everything that was said and every leg change, a position a second. */
    private inner class Trip(val guide: NavGuide, val sim: RouteSim, var ms: Long = now) {
        val said = ArrayList<Said>()
        /** leg index -> metres from the skier to the first point of that leg when it became the current one. */
        val entered = LinkedHashMap<Int, Float>()
        val pos = FloatArray(2)
        private val along = FloatArray(1)
        var maxStepM = 0f
        var seconds = 0

        init {
            note(guide.start(ms))
        }

        /** Each prompt is measured on the leg it is about: its end is spoken of in the very second the next leg takes over. */
        private fun note(prompts: List<VoicePrompt>) {
            val route = guide.route
            for (p in prompts) {
                val about = route.legs.indexOfFirst { it === p.first }.takeIf { it >= 0 && p.kind != PromptKind.START && p.kind != PromptKind.OFF_ROUTE_NEW }
                val leg = about?.let { route.legs[it] }
                var leftM = Float.NaN
                if (leg != null) {
                    leg.path.near(sim.e, sim.n, along)
                    leftM = leg.path.length - along[0]
                }
                said.add(Said(p, about ?: guide.tracker.current, leftM, if (leg != null && leg.isLift) leftM / leg.rideMps else Float.NaN, ms))
            }
        }

        /** Lives one second; false when the simulated skier has nowhere left to go. */
        fun second(accuracy: Float = Rules.NAV_SIM_ACCURACY_M): Boolean {
            val e0 = sim.e; val n0 = sim.n
            val more = sim.step(pos)
            maxStepM = maxOf(maxStepM, SiteNet.dist(e0, n0, sim.e, sim.n))
            ms += 1000; seconds++
            val routeBefore = guide.route
            val before = guide.tracker.current
            val prompts = guide.onFix(GuideFix(ms, pos[0], pos[1], accuracy))
            if (guide.route === routeBefore && guide.tracker.current != before) {
                val leg = guide.route.legs[guide.tracker.current]
                assertEquals("legs are entered in order", before + 1, guide.tracker.current)
                entered[guide.tracker.current] = SiteNet.dist(sim.e, sim.n, leg.points[0].toFloat(), leg.points[1].toFloat())
            }
            note(prompts)
            return more
        }

        fun toTheEnd(limitS: Int = 6 * 3600) {
            while (second() && seconds < limitS) Unit
            // the last positions: standing at the end
            for (q in 0 until 20) if (!guide.tracker.arrived) second()
        }
    }

    @Test
    fun onIschglLegsChangeAtTheRightPlacesAndEveryPromptIsSaidOnceAtItsLead() {
        val p = ischgl()
        val out = StringBuilder()
        val pairs = listOf(
            p.place("place:idalp") to p.place("place:osm-w138957789"), // Idalp -> Alp Trida
            p.place("place:osm-w138957789") to p.place("place:idalp"),
            p.place("place:osm-n632827988") to p.endOfLift("lift:a1")!!, // Palinkopf -> the valley
            p.place("place:pardorama") to p.place("place:paznauner-taja"),
            p.place("place:osm-n247908421") to p.place("place:greitspitze-2872"), // Hoellboden -> Greitspitze
            p.place("place:idalp") to p.endOfLift("lift:l1")!!, // to Samnaun
        )
        var legsSeen = 0
        var skiLeads = 0
        var liftLeads = 0
        var noSecond = 0
        var coveredFirst = 0
        for ((from, to) in pairs) {
            val route = p.plan(from, to, Level.UP_TO_RED, now).options[0].route
            val trip = Trip(NavGuide(p, route, Level.UP_TO_RED, OptionKind.EASIEST), RouteSim(route))
            trip.toTheEnd()
            val what = "${from.name} -> ${to.name} (" + route.legs.joinToString(" ") { it.sign.ifEmpty { "?" } } + ")"
            out.appendLine("$what: ${trip.seconds} s simulated for ${route.totalMinutes} planned minutes")
            assertTrue("$what: did not arrive", trip.guide.tracker.arrived)
            assertEquals("$what: the route was replaced", 0, trip.guide.replans)
            assertSame(route, trip.guide.route)

            // ---- every leg after the first became the current one, in order, near where it starts
            assertEquals("$what: legs entered", (1 until route.legs.size).toList(), trip.entered.keys.toList())
            for ((i, d) in trip.entered) {
                val leg = route.legs[i]
                out.appendLine("   leg ${i + 1} ${if (leg.isLift) "lift" else "run"} ${leg.sign}: entered ${Math.round(d)} m from its start")
                if (leg.isLift) assertTrue("$what: lift ${leg.sign} entered $d m from its bottom station", d <= Rules.NAV_STATION_M + 3 * Rules.NAV_SIM_NOISE_M)
                else assertTrue("$what: run ${leg.sign} entered $d m from its start", d <= 150f)
                legsSeen++
            }

            // ---- the prompts: the opening first, the arrival last, and before the end of every leg its own
            val kinds = trip.said.map { it.prompt.kind }
            assertEquals(what, PromptKind.START, kinds.first())
            assertEquals(what, PromptKind.ARRIVED, kinds.last())
            assertEquals(what, 1, kinds.count { it == PromptKind.START })
            assertEquals(what, 1, kinds.count { it == PromptKind.ARRIVED })
            assertTrue(what, kinds.none { it == PromptKind.OFF_ROUTE_NEW })
            for ((i, leg) in route.legs.withIndex()) {
                val mine = trip.said.filter { it.prompt.first === leg && it.prompt.kind != PromptKind.START }
                val w = "$what leg ${i + 1} ${leg.sign}"
                // a first leg that begins inside the lead of its prompt: the opening has just named it and the leg
                // after it, so its end is not spoken of on top of the opening (only the 50 m prompt may follow)
                val covered = i == 0 && if (leg.isLift) leg.path.length / leg.rideMps <= Rules.NAV_PROMPT_LIFT_S else leg.path.length <= Rules.NAV_PROMPT_FIRST_M
                if (covered) {
                    assertSame(w, route.legs.getOrNull(1), trip.said.first().prompt.second)
                    assertTrue("$w: said on top of the opening", mine.none { it.prompt.stage != 2 })
                    assertTrue("$w: second prompt", mine.size <= 1)
                    coveredFirst++
                    continue
                }
                assertTrue("$w: nothing said before its end", mine.isNotEmpty())
                // what the prompt names is the leg after this one, or the destination
                for (s in mine) {
                    assertEquals(w, i, s.leg)
                    assertSame(w, route.legs.getOrNull(i + 1), s.prompt.second)
                    if (i == route.legs.size - 1) assertEquals(w, PromptKind.LAST_LEG_END, s.prompt.kind)
                }
                if (leg.isLift) {
                    assertEquals("$w: prompts on a lift", 1, mine.size)
                    val rideS = leg.path.length / leg.rideMps
                    if (rideS > Rules.NAV_PROMPT_LIFT_S + 20) {
                        out.appendLine("   lift ${leg.sign}: said ${Math.round(mine[0].leftS)} s before the top")
                        assertTrue("$w: said ${mine[0].leftS} s before the top", mine[0].leftS in 54f..62f)
                        liftLeads++
                    }
                } else {
                    assertEquals("$w: first prompt", 1, mine.count { it.prompt.stage == 1 })
                    assertTrue("$w: second prompt", mine.count { it.prompt.stage == 2 } <= 1)
                    assertEquals(w, mine.size, mine.map { it.prompt.stage }.distinct().size)
                    val first = mine.first { it.prompt.stage == 1 }
                    val second = mine.firstOrNull { it.prompt.stage == 2 }
                    if (leg.path.length > Rules.NAV_PROMPT_FIRST_M + 200f) {
                        out.appendLine("   run ${leg.sign}: said ${Math.round(first.leftM)} m and ${second?.leftM?.let { Math.round(it) }} m before its end")
                        assertTrue("$w: first said ${first.leftM} m before the end", first.leftM in 285f..306f)
                        if (second == null) {
                            // the bottom station was reached (50 m) before the run was down to its last 50 m:
                            // the lift is the current leg by then, and its run's end is not spoken of any more
                            assertTrue("$w: no second prompt", route.legs.getOrNull(i + 1)?.isLift == true)
                            noSecond++
                        } else {
                            assertTrue("$w: second said ${second.leftM} m before the end", second.leftM in 38f..56f)
                            skiLeads++
                        }
                    }
                }
            }
            // ---- a plausible skier: never faster than a lift, and about as long as the plan said
            assertTrue("$what: ${trip.maxStepM} m in one second", trip.maxStepM <= 6.5f)
            val planned = route.legs.sumOf { it.minutes } * 60
            assertTrue("$what: ${trip.seconds} s for $planned planned", trip.seconds > planned * 0.7 && trip.seconds < planned * 1.5 + 600)
        }
        out.appendLine("legs entered $legsSeen, ski leads checked $skiLeads, lift leads checked $liftLeads, runs left for a lift before their second prompt $noSecond, first legs named by the opening only $coveredFirst")
        File("build").mkdirs()
        File("build/nav-guide-report.txt").writeText(out.toString())
        assertTrue("only $legsSeen leg changes", legsSeen >= 10)
        assertTrue("only $skiLeads ski leads", skiLeads >= 4)
        assertTrue("only $liftLeads lift leads", liftLeads >= 4)
    }

    @Test
    fun onIschglAWrongTurnIsToldAfterFortyMetresAndTenSecondsAndANewRouteStartsWhereTheSkierIs() {
        val p = ischgl()
        val from = p.place("place:idalp")
        val to = p.place("place:osm-w138957789")
        val route = p.plan(from, to, Level.UP_TO_RED, now).options[0].route
        val trip = Trip(NavGuide(p, route, Level.UP_TO_RED, OptionKind.EASIEST), RouteSim(route, detour = true))
        val along = FloatArray(1)
        var farSinceMs = -1L
        var toldAfterMs = -1L
        var atE = 0f
        var atN = 0f
        var offM = 0f
        while (trip.guide.replans == 0 && trip.seconds < 3 * 3600) {
            assertTrue("the trip ended without a wrong turn", trip.second())
            if (trip.guide.replans > 0) {
                toldAfterMs = trip.ms - farSinceMs
                atE = trip.pos[0]; atN = trip.pos[1]
                break
            }
            // the same measure the spec gives: farther than the limit from the current leg and from the next
            val legs = trip.guide.route.legs
            val cur = trip.guide.tracker.current
            val d = minOf(legs[cur].path.near(trip.pos[0], trip.pos[1], along), legs.getOrNull(cur + 1)?.path?.near(trip.pos[0], trip.pos[1], along) ?: Float.MAX_VALUE)
            offM = d
            if (trip.sim.astray && d > Rules.NAV_OFF_ROUTE_M) {
                if (farSinceMs < 0) farSinceMs = trip.ms
            } else farSinceMs = -1
        }
        assertEquals(1, trip.guide.replans)
        assertTrue("told $toldAfterMs ms after leaving, $offM m away", toldAfterMs in Rules.NAV_OFF_ROUTE_MS..Rules.NAV_OFF_ROUTE_MS + 2000)
        assertTrue("told only $offM m from the route", offM > Rules.NAV_OFF_ROUTE_M)

        // ---- the new route: whole, from where the skier is, to the same place, inside the level, numbered from 1
        val fresh = trip.guide.route
        assertTrue(fresh !== route)
        assertSame(route.to, fresh.to)
        assertTrue(fresh.legs.isNotEmpty())
        assertTrue(fresh.hardestRank <= Level.UP_TO_RED.maxRank)
        val first = fresh.legs[0]
        val start = if (first.approach.size >= 4) first.approach else first.points
        val gap = SiteNet.dist(atE, atN, start[0].toFloat(), start[1].toFloat())
        assertTrue("the new route starts $gap m from the skier", gap <= Rules.NAV_POINT_SNAP_M)
        assertEquals(atE, fresh.from.e, 0.01f)
        val snap = trip.guide.snap(trip.ms)
        assertEquals(0, snap.current)
        assertEquals(GuideNotice.OFF_ROUTE, snap.notice)
        assertEquals(fresh.totalMinutes, snap.remaining.minutes)
        assertFalse(snap.blocked)
        val told = trip.said.last()
        assertEquals(PromptKind.OFF_ROUTE_NEW, told.prompt.kind)
        assertSame(first, told.prompt.first)

        // ---- the strip stays for its 30 seconds, and the skier, now on the new route, arrives
        val replannedMs = trip.ms
        trip.sim.follow(fresh)
        while (trip.ms - replannedMs < Rules.NAV_NOTICE_MS - 1000) {
            trip.second()
            if (trip.guide.replans == 1) assertEquals(GuideNotice.OFF_ROUTE, trip.guide.snap(trip.ms).notice)
        }
        trip.second(); trip.second()
        if (trip.guide.replans == 1) assertNull(trip.guide.snap(trip.ms).notice)
        trip.toTheEnd()
        assertTrue("did not arrive on the new route", trip.guide.tracker.arrived)
        assertEquals("the way back to the route was taken for leaving it again", 1, trip.guide.replans)
        assertEquals(1, trip.said.count { it.prompt.kind == PromptKind.OFF_ROUTE_NEW })
        assertEquals(PromptKind.ARRIVED, trip.said.last().prompt.kind)
        File("build").mkdirs()
        File("build/nav-guide-detour-report.txt").writeText(
            "wrong turn on ${route.legs.joinToString(" ") { it.sign }}: told ${toldAfterMs / 1000} s after passing ${Rules.NAV_OFF_ROUTE_M} m, " +
                "${Math.round(offM)} m from the route; new route ${fresh.legs.joinToString(" ") { it.sign }} starts ${Math.round(gap)} m from the skier\n",
        )
    }

    @Test
    fun positionsThatAreNotUsableNeverSayOffTheRoute() {
        val p = hill()
        val route = p.plan(p.endAt(0f, 2000f, "top"), p.endOfLift("lift:a")!!, Level.ANY, now).options[0].route
        assertEquals(listOf("run:1"), route.legs.map { it.id })
        val guide = NavGuide(p, route, Level.ANY, OptionKind.EASIEST)
        guide.start(now)
        var ms = now
        // down the blue run for a while, properly: it goes 0.62 east and 0.78 south for every metre
        val de = 0.6247f; val dn = -0.7809f
        var s = 0f
        while (s <= 300f) {
            ms += 1000
            guide.onFix(GuideFix(ms, de * s, 2000f + dn * s, 5f))
            s += 5f
        }
        assertFalse(guide.snap(ms).searching)
        // then 60 m beside it for 30 seconds, every position 30 to 50 m accurate
        val sideE = -dn * 60f; val sideN = de * 60f
        for (k in 0 until 30) {
            ms += 1000; s += 5f
            assertTrue(guide.onFix(GuideFix(ms, de * s + sideE, 2000f + dn * s + sideN, 30f + k % 20)).isEmpty())
        }
        assertEquals(0, guide.replans)
        val snap = guide.snap(ms)
        assertEquals(0, snap.current)
        assertTrue("no usable position for 30 s", snap.searching)
        assertEquals(de * s + sideE, snap.meE, 0.01f) // the marker still moves
        // the same walk with usable positions is a wrong turn after ten seconds
        var told = -1
        for (k in 1..15) {
            ms += 1000; s += 5f
            guide.onFix(GuideFix(ms, de * s + sideE, 2000f + dn * s + sideN, 5f))
            if (guide.replans == 1 && told < 0) told = k
        }
        assertEquals(11, told)
        assertFalse(guide.snap(ms).searching)
    }

    @Test
    fun withoutAWayInsideTheLevelTheSkierIsAskedAndNothingHarderIsTakenUnasked() {
        val p = hill()
        val bottom = p.endOfLift("lift:a")!!
        val route = p.plan(p.endAt(0f, 2000f, "top"), bottom, Level.BLUE_ONLY, now).options[0].route
        assertEquals(listOf("run:1"), route.legs.map { it.id })
        val guide = NavGuide(p, route, Level.BLUE_ONLY, OptionKind.EASIEST)
        guide.start(now)
        // half way down the red run: from here only red leads to the valley
        assertTrue(guide.replan(now + 60_000, -300f, 1000f).isEmpty())
        var snap = guide.snap(now + 60_000)
        assertTrue(snap.blocked)
        assertNotNull(snap.harder)
        assertEquals(listOf("run:2"), snap.harder!!.legs.map { it.id })
        assertSame(route, guide.route)
        assertEquals(0, guide.replans)
        assertNull(snap.notice)
        // standing there changes nothing; nothing is said
        assertTrue(guide.onFix(GuideFix(now + 61_000, -300f, 1000f, 5f)).isEmpty())
        assertTrue(guide.snap(now + 61_000).blocked)

        val said = guide.acceptHarder(now + 70_000)
        assertEquals(listOf(PromptKind.OFF_ROUTE_NEW), said.map { it.kind })
        snap = guide.snap(now + 70_000)
        assertFalse(snap.blocked)
        assertEquals(listOf("run:2"), snap.route.legs.map { it.id })
        assertEquals(Level.UP_TO_RED, guide.level)
        assertEquals(GuideNotice.OFF_ROUTE, snap.notice)
    }

    @Test
    fun twoWrongTurnsWithinAMinuteAreSpokenOfOnceAndShownTwice() {
        val p = hill()
        val bottom = p.endOfLift("lift:a")!!
        val route = p.plan(p.endAt(0f, 2000f, "top"), bottom, Level.ANY, now).options[0].route
        val guide = NavGuide(p, route, Level.ANY, OptionKind.EASIEST)
        guide.start(now)
        assertEquals(1, guide.replan(now + 10_000, -150f, 1500f).size)
        assertEquals(GuideNotice.OFF_ROUTE, guide.snap(now + 10_000).notice)
        assertEquals(0, guide.replan(now + 50_000, 400f, 1500f).size)
        assertEquals(2, guide.replans)
        // the second strip runs its own 30 seconds
        assertEquals(GuideNotice.OFF_ROUTE, guide.snap(now + 79_000).notice)
        assertNull(guide.snap(now + 80_000).notice)
        // and a third, later than the repeat time, is spoken of again
        assertEquals(1, guide.replan(now + 50_000 + Rules.NAV_PROMPT_REPEAT_MS + 21_000, -150f, 1500f).size)
    }

    @Test
    fun aPromptSaidOnTheOldRouteIsNotSaidAgainOnTheNewOneWithinAMinute() {
        val p = hill()
        val route = p.plan(p.endAt(0f, 2000f, "top"), p.endOfLift("lift:a")!!, Level.ANY, now).options[0].route
        assertEquals(listOf("run:1"), route.legs.map { it.id })
        val guide = NavGuide(p, route, Level.ANY, OptionKind.EASIEST)
        guide.start(now)
        // down the lower half of the blue run, from the hut towards the valley, 5 m a second
        val de = -0.6247f; val dn = -0.7809f
        var ms = now + 600_000
        var s = 700f
        val said = ArrayList<VoicePrompt>()
        while (said.isEmpty()) {
            ms += 1000; s += 5f
            said += guide.onFix(GuideFix(ms, 800f + de * s, 1000f + dn * s, 5f))
            assertTrue("nothing was said by the end of the run", s < 1300f)
        }
        assertEquals(listOf(PromptKind.LAST_LEG_END), said.map { it.kind })
        assertEquals(1, said[0].stage)
        // a new route from the very same place (the skier drifted off for a moment): its tracker knows nothing of the old one
        ms += 1000; s += 5f
        val told = guide.replan(ms, 800f + de * s, 1000f + dn * s)
        assertEquals(listOf(PromptKind.OFF_ROUTE_NEW), told.map { it.kind })
        assertEquals(listOf("run:1"), guide.route.legs.map { it.id })
        val again = ArrayList<VoicePrompt>()
        for (k in 0 until 20) {
            ms += 1000; s += 5f
            again += guide.onFix(GuideFix(ms, 800f + de * s, 1000f + dn * s, 5f))
        }
        assertTrue("said again: " + again.map { "${it.kind}/${it.stage}" }, again.none { it.kind == PromptKind.LAST_LEG_END && it.stage == 1 })
        // the second prompt of the leg is another prompt and is still said
        while (s < 1270f && again.none { it.stage == 2 }) {
            ms += 1000; s += 5f
            again += guide.onFix(GuideFix(ms, 800f + de * s, 1000f + dn * s, 5f))
        }
        assertEquals(1, again.count { it.kind == PromptKind.LAST_LEG_END && it.stage == 2 })
    }

    @Test
    fun theEndOfAShortFirstLegDoesNotCutTheOpeningPromptOff() {
        val p = hill()
        // 200 m above the valley on the blue run: the whole leg is inside the lead of its first prompt
        val de = -0.6247f; val dn = -0.7809f
        val s0 = 1080f
        val route = p.plan(p.endAt(800f + de * s0, 1000f + dn * s0, "low"), p.endOfLift("lift:a")!!, Level.ANY, now).options[0].route
        assertEquals(listOf("run:1"), route.legs.map { it.id })
        assertTrue(route.legs[0].path.length < Rules.NAV_PROMPT_FIRST_M)
        val guide = NavGuide(p, route, Level.ANY, OptionKind.EASIEST)
        assertEquals(listOf(PromptKind.START), guide.start(now).map { it.kind })
        var ms = now
        var s = s0
        val said = ArrayList<VoicePrompt>()
        for (k in 0 until 4) {
            ms += 1000; s += 4f
            said += guide.onFix(GuideFix(ms, 800f + de * s, 1000f + dn * s, 5f))
        }
        assertTrue("the opening was cut off by " + said.map { "${it.kind}/${it.stage}" }, said.isEmpty())
        while (!guide.tracker.arrived && s < 1290f) {
            ms += 1000; s += 4f
            said += guide.onFix(GuideFix(ms, 800f + de * s, 1000f + dn * s, 5f))
        }
        // the prompt 50 m before the end is still said, then the arrival
        assertEquals(listOf(PromptKind.LAST_LEG_END, PromptKind.ARRIVED), said.map { it.kind })
        assertEquals(2, said[0].stage)
    }

    @Test
    fun arrivingIsSaidOnceAndGuidanceEndsTenSecondsLater() {
        val p = hill()
        val hut = p.place("place:hut")
        val route = p.plan(p.endAt(0f, 2000f, "top"), hut, Level.ANY, now).options[0].route
        val trip = Trip(NavGuide(p, route, Level.ANY, OptionKind.EASIEST), RouteSim(route))
        trip.toTheEnd()
        val snap = trip.guide.snap(trip.ms)
        assertTrue(snap.arrived)
        assertEquals(0, snap.remaining.minutes)
        assertEquals(1, trip.said.count { it.prompt.kind == PromptKind.ARRIVED })
        assertEquals("בקתה", trip.said.last().prompt.destination!!.nameHe)
        val arrivedMs = trip.said.last().tMs
        assertFalse(trip.guide.ended(arrivedMs + Rules.NAV_ARRIVED_SHOW_MS - 1))
        assertTrue(trip.guide.ended(arrivedMs + Rules.NAV_ARRIVED_SHOW_MS))
        // more positions at the hut say nothing more
        for (k in 0 until 5) assertTrue(trip.guide.onFix(GuideFix(trip.ms + k * 1000, 800f, 1000f, 5f)).isEmpty())
    }

    @Test
    fun aRouteTheSkierChoseAboveTheLevelIsTheLevelNewRoutesArePlannedAt() {
        val p = hill()
        val bottom = p.endOfLift("lift:a")!!
        // the red run, although the level says blue only: the easiest way from half way down it
        val red = p.plan(p.endAt(-300f, 1000f), bottom, Level.BLUE_ONLY, now).options[0].route
        assertEquals(listOf("run:2"), red.legs.map { it.id })
        val guide = NavGuide(p, red, Level.BLUE_ONLY, OptionKind.EASIEST)
        assertEquals(Level.UP_TO_RED, guide.level)
        guide.start(now)
        assertEquals(1, guide.replan(now + 5_000, -200f, 700f).size)
        assertFalse(guide.blocked)
    }
}
