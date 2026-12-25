package app.skiin.core.nav

import app.skiin.core.Rules
import app.skiin.core.sitedoc.Heights
import app.skiin.core.sitedoc.SiteDocParser
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File

/**
 * Navigation on the real Ischgl document: the network is whole, and routes between named places are sane.
 * Needs the heights grid beside the document (or at env SKIIN_HEIGHTS); skipped when it is missing.
 * Writes what it found to build/nav-ischgl-report.txt.
 */
class NavIschglTest {
    private val docFile = File("../app/src/main/assets/maps/3e67d6a45d39.doc.json")
    private val heightsFile = File(System.getenv("SKIIN_HEIGHTS") ?: "../app/src/main/assets/maps/3e67d6a45d39.heights.json")
    private val now = 1_766_660_700_000L // 25.12.2025 11:05 UTC

    private fun planner(): NavPlanner {
        assumeTrue("no Ischgl document", docFile.isFile)
        assumeTrue("no heights grid", heightsFile.isFile)
        return NavPlanner(SiteNet(SiteDocParser.parse(docFile.readText()), Heights.parse(heightsFile.readText()).asGround()))
    }

    private fun NavPlanner.place(id: String): NavEnd = endOf(net.doc.places.first { it.id == id })

    /** No skiing uphill, no riding down an open chair, and times a person would believe. */
    private fun check(r: NavRoute, what: String) {
        assertTrue("$what: no legs", r.legs.isNotEmpty())
        for ((i, l) in r.legs.withIndex()) {
            val w = "$what leg ${i + 1} ${l.id}"
            if (l.isLift) {
                if (l.down) assertTrue("$w rides down an open lift", l.liftKind in SiteNet.TWO_WAY)
                else assertTrue("$w goes down ${l.startH} -> ${l.endH}", l.endH > l.startH - 15f)
                // 2.5 to 5 m/s: a kilometre takes between 3.3 and 6.7 minutes
                assertTrue("$w ${l.meters} m in ${l.minutes} min", l.minutes >= 1 && l.minutes * 60 >= l.meters / 5.5f - 30 && l.minutes * 60 <= l.meters / 2.4f + 30)
                assertEquals(w, 4, l.waitMinutes)
            } else {
                assertTrue("$w climbs ${l.startH} -> ${l.endH}", l.endH <= l.startH + 20f)
                assertEquals(w, maxOf(1, Math.round(l.meters / 250f)), l.minutes)
                assertNotNull(w, l.grade)
            }
            assertTrue("$w has no line", l.points.size >= 4)
            if (i > 0) {
                val p = r.legs[i - 1].points
                val gap = SiteNet.dist(p[p.size - 2].toFloat(), p[p.size - 1].toFloat(), l.points[0].toFloat(), l.points[1].toFloat())
                assertTrue("$w starts $gap m from the end of the leg before", gap <= 300f)
                assertTrue("$w repeats the leg before", r.legs[i - 1].id != l.id || r.legs[i - 1].isLift != l.isLift)
            }
        }
        assertEquals(what, r.legs.sumOf { it.minutes + it.waitMinutes }, r.totalMinutes)
    }

    private fun describe(r: NavRoute): String = r.legs.withIndex().joinToString("\n") { (i, l) ->
        val what = if (l.isLift) "lift ${l.sign} ${l.name} (${l.liftKind}${if (l.down) ", down" else ""}) +${l.waitMinutes} wait"
        else "run ${l.sign.ifEmpty { "?" }} ${l.grade} ${l.pieceIds.size} pieces"
        "      ${i + 1}. $what, ${l.minutes} min, ${Math.round(l.meters)} m, ${Math.round(l.startH)} -> ${Math.round(l.endH)}"
    }

    @Test
    fun networkIsWholeAndRoutesAreSane() {
        val p = planner()
        val net = p.net
        val out = StringBuilder()
        out.appendLine("Ischgl network: ${net.size} nodes, ${net.edgeCount} edges, ${net.lines.size} lines, ${net.rides.size} rides")
        var ski = 0; var ride = 0; var join = 0
        for (k in net.edgeKind) when (k) {
            SiteNet.SKI -> ski++
            SiteNet.RIDE -> ride++
            else -> join++
        }
        out.appendLine("  edges: $ski ski, $ride ride, $join join")
        out.appendLine("  run pieces travelled against the drawing: " + net.lines.filter { it.run != null && it.reversed }.joinToString { it.pieceId })
        out.appendLine("  lift sections whose drawn start is the top: " + net.lines.filter { it.lift != null && it.reversed }.joinToString { it.pieceId })

        // ---- what can be reached from the Silvrettabahn A1 valley station
        val a1 = p.endOfLift("lift:a1")!!
        val seen = p.reachableFrom(a1)!!
        val runs = net.doc.runs.filter { it.open }
        val lifts = net.doc.lifts.filter { it.open && it.liftKind != SiteNet.ZIP }
        val runsIn = runs.filter { r -> net.lines.any { l -> l.run === r && (l.first..l.last).any { seen[it] } } }
        val liftsIn = lifts.filter { f -> net.lines.any { l -> l.lift === f && seen[net.bottom(l)] } }
        out.appendLine("From A1 valley station: ${runsIn.size} of ${runs.size} runs and pieces, ${liftsIn.size} of ${lifts.size} lifts")
        out.appendLine("  not reached runs: " + (runs - runsIn.toSet()).joinToString { it.id })
        out.appendLine("  not reached lifts: " + (lifts - liftsIn.toSet()).joinToString { it.id })
        val numbered = runs.filter { it.ref != null }
        val numberedIn = numbered.count { it in runsIn }
        out.appendLine("  numbered runs: $numberedIn of ${numbered.size}")

        // ---- routes between named places
        val ends = linkedMapOf(
            "A1 valley station" to a1,
            "Pardorama" to p.place("place:pardorama"),
            "Idalp" to p.place("place:idalp"),
            "Alp Trida" to p.place("place:osm-w138957789"),
            "Palinkopf" to p.place("place:osm-n632827988"),
            "Paznauner Taja" to p.place("place:paznauner-taja"),
            "Greitspitze" to p.place("place:greitspitze-2872"),
            "Twinliner L1 (Samnaun)" to p.endOfLift("lift:l1")!!,
            "Gampenbahn E4" to p.endOfLift("lift:e4")!!,
            "Hoellboden" to p.place("place:osm-n247908421"),
        )
        val pairs = listOf(
            "A1 valley station" to "Pardorama", "Idalp" to "Alp Trida", "Alp Trida" to "Idalp",
            "Idalp" to "Twinliner L1 (Samnaun)", "Twinliner L1 (Samnaun)" to "Idalp", "Palinkopf" to "A1 valley station",
            "Pardorama" to "Paznauner Taja", "Greitspitze" to "Gampenbahn E4", "A1 valley station" to "Palinkopf",
            "Hoellboden" to "Greitspitze",
        )
        var worstMs = 0L
        for ((a, b) in pairs) for (level in Level.values()) {
            val t = System.nanoTime()
            val plan = p.plan(ends[a]!!, ends[b]!!, level, now)
            val ms = (System.nanoTime() - t) / 1_000_000
            worstMs = maxOf(worstMs, ms)
            out.appendLine("$a -> $b, $level ($ms ms)" + (plan.noRoute?.let { ": $it" } ?: ""))
            assertNull("$a -> $b $level", plan.noRoute)
            assertTrue(plan.options.size in 1..3)
            assertTrue(OptionKind.EASIEST in plan.options[0].kinds)
            for (o in plan.options) {
                val r = o.route
                out.appendLine(
                    "   ${o.kinds}: ${r.totalMinutes} min, ${r.liftCount} lifts, ${"%.1f".format(r.skiMeters / 1000)} km ski, hardest ${r.hardest}" +
                        ", peak ${Math.round(r.peakH)}" + (o.tag?.let { ", $it" } ?: "") + (if (o.recommended) ", recommended" else "") + (if (!o.canOpen) ", does not open" else ""),
                )
                out.appendLine(describe(r))
                check(r, "$a -> $b $level ${o.kinds}")
                assertEquals(o.aboveLevel, r.hardestRank > level.maxRank)
                if (OptionKind.EASIEST !in o.kinds) assertTrue(r.hardestRank >= plan.options[0].route.hardestRank)
                if (OptionKind.FASTEST in o.kinds && !o.aboveLevel) for (x in plan.options) if (!x.aboveLevel) assertTrue("$a -> $b $level: the fastest shows more minutes", r.totalMinutes <= x.route.totalMinutes)
                if (OptionKind.FEWEST_LIFTS in o.kinds && !o.aboveLevel) for (x in plan.options) if (!x.aboveLevel) {
                    assertTrue("$a -> $b $level: fewest lifts", r.liftCount < x.route.liftCount || (r.liftCount == x.route.liftCount && r.totalMinutes <= x.route.totalMinutes))
                }
            }
        }
        out.appendLine("slowest plan: $worstMs ms")
        File("build").mkdirs()
        File("build/nav-ischgl-report.txt").writeText(out.toString())

        assertTrue("runs reached: ${runsIn.size} of ${runs.size}", runsIn.size >= runs.size * 0.9)
        assertTrue("lifts reached: ${liftsIn.size} of ${lifts.size}", liftsIn.size >= lifts.size * 0.9)
    }

    @Test
    fun aClosedLiftIsNotUsedAndABusyOneCostsItsQueue() {
        val p = planner()
        val from = p.endOfLift("lift:a1")!!
        val to = p.place("place:pardorama")
        val open = p.plan(from, to, Level.UP_TO_RED, now).options.first { OptionKind.FASTEST in it.kinds }.route
        val firstLift = open.legs.first { it.isLift }
        val shut = p.plan(from, to, Level.UP_TO_RED, now, NavConditions(closed = setOf(firstLift.id)))
        for (o in shut.options) assertTrue(o.route.legs.none { it.id == firstLift.id })

        val busy = p.plan(from, to, Level.UP_TO_RED, now, NavConditions(queues = mapOf(firstLift.id to LiftQueue(8, now))))
        for (o in busy.options) for (l in o.route.legs) if (l.id == firstLift.id) {
            assertTrue(l.busy)
            assertEquals(8, l.waitMinutes)
            assertEquals(OptionTag.LIFT_BUSY, o.tag)
        }
        val stale = p.plan(from, to, Level.UP_TO_RED, now, NavConditions(queues = mapOf(firstLift.id to LiftQueue(8, now - 16 * 60_000L))))
        assertEquals(open.totalMinutes, stale.options.first { OptionKind.FASTEST in it.kinds }.route.totalMinutes)
    }

    @Test
    fun skiingTheRouteNeverLeavesItAndArrives() {
        val p = planner()
        val route = p.plan(p.place("place:idalp"), p.place("place:osm-w138957789"), Level.UP_TO_RED, now).options[0].route
        val t = RouteTracker(route)
        var ms = now
        val events = ArrayList<NavEvent>(t.start(ms))
        val at = FloatArray(2)
        for (leg in route.legs) {
            // 6 m every second on skis and on the lift alike: the tracker does not look at the pace
            var s = 0f
            while (s <= leg.path.length) {
                leg.path.at(s, at)
                ms += 1000
                events += t.onFix(ms, at[0], at[1])
                s += 6f
            }
        }
        assertTrue("left the route", events.none { it is NavEvent.OffRoute })
        assertTrue("did not arrive", t.arrived)
        assertEquals(route.legs.size - 1, t.current)
        val said = events.filterIsInstance<NavEvent.Say>().map { it.prompt }
        assertEquals(PromptKind.START, said.first().kind)
        assertEquals(PromptKind.ARRIVED, said.last().kind)
        for (i in route.legs.indices) assertTrue("no prompt before the end of leg ${i + 1}", said.any { it.first === route.legs[i] && it.kind != PromptKind.START })
    }

    @Test
    fun nobodyIsSentUphillOnSkis() {
        val net = planner().net
        var joins = 0
        for (u in 0 until net.size) for (e in net.head[u] until net.head[u + 1]) if (net.edgeKind[e] == SiteNet.JOIN) {
            joins++
            val rise = net.nodeH[net.edgeTo[e]] - net.nodeH[u]
            assertTrue("a crossing climbs $rise m", rise <= Rules.NAV_JOIN_MAX_RISE_M)
        }
        assertTrue("only $joins crossings", joins > 5000)
        for (l in net.lines) if (l.twoWay && l.run != null) {
            assertTrue("${l.pieceId} is skied up", Math.abs(net.nodeH[l.last] - net.nodeH[l.first]) <= Rules.NAV_RUN_WRONG_WAY_M)
        }
        // whole ways between random places: the climb between two lifts stays what one pushes with the poles
        val router = Router(net)
        val rnd = java.util.Random(7)
        var ways = 0
        var worst = 0f
        for (k in 0 until 300) {
            val a = rnd.nextInt(net.size); val b = rnd.nextInt(net.size)
            val edges = router.search(a, listOf(b), Level.ANY.maxRank, Goal.values()[k % 3], now, NavConditions()) ?: continue
            ways++
            var at = a
            var climb = 0f
            for (e in edges) {
                val to = net.edgeTo[e]
                climb = if (net.edgeKind[e] == SiteNet.RIDE) 0f else maxOf(0f, climb + net.nodeH[to] - net.nodeH[at])
                worst = maxOf(worst, climb)
                at = to
            }
        }
        assertTrue("only $ways ways", ways > 200)
        assertTrue("a way climbs $worst m without a lift", worst <= 40f)
    }

    /**
     * Walks the very way the search found, crossings and dropped pieces included, a position a second with
     * 7 m of noise, and no ride events: the tracker must follow it to the end without ever saying "off the route".
     */
    @Test
    fun followingAnyPlannedWayIsNeverOffTheRoute() {
        val p = planner()
        val net = p.net
        val router = Router(net)
        val rnd = java.util.Random(11)
        val pt = FloatArray(2)
        var ways = 0
        var gaps = 0
        for (k in 0 until 400) {
            val a = rnd.nextInt(net.size); val b = rnd.nextInt(net.size)
            val targets = (net.within(net.nodeE[b], net.nodeN[b], Rules.NAV_ARRIVE_M) + b).distinct()
            val edges = router.search(a, targets, Level.ANY.maxRank, Goal.values()[k % 3], now, NavConditions()) ?: continue
            val route = router.route(p.endAt(net.nodeE[a], net.nodeN[a]), p.endAt(net.nodeE[b], net.nodeN[b]), a, edges, now, NavConditions())
            if (route.legs.isEmpty()) continue
            ways++
            gaps += route.legs.count { it.approach.isNotEmpty() }
            val what = "way $k, node $a to node $b: " + route.legs.joinToString { it.sign }
            val t = RouteTracker(route)
            val said = ArrayList<VoicePrompt>()
            var ms = now
            fun fix(e: Float, n: Float) {
                ms += 1000
                val ev = t.onFix(ms, e + rnd.nextGaussian().toFloat() * 7f, n + rnd.nextGaussian().toFloat() * 7f)
                assertTrue("$what: off the route on leg ${t.current + 1}", ev.none { it is NavEvent.OffRoute })
                for (x in ev) if (x is NavEvent.Say) said.add(x.prompt)
            }
            var at = a
            for (e in edges) {
                val to = net.edgeTo[e]
                if (net.edgeKind[e] == SiteNet.RIDE) {
                    val r = net.rides[net.edgeRef[e]]
                    for (l in r.lines) {
                        val asDrawn = (net.bottom(l) == l.first) != r.down
                        var s = 0f
                        while (s <= l.path.length) {
                            l.path.at(if (asDrawn) s else l.path.length - s, pt)
                            fix(pt[0], pt[1])
                            s += 5f
                        }
                    }
                } else {
                    // 5 m a second on a run, 1.5 on foot between lines
                    val d = net.flat(at, to)
                    val step = if (net.edgeKind[e] == SiteNet.JOIN) 1.5f else 5f
                    var s = 0f
                    while (s < d) {
                        fix(net.nodeE[at] + (net.nodeE[to] - net.nodeE[at]) * s / d, net.nodeN[at] + (net.nodeN[to] - net.nodeN[at]) * s / d)
                        s += step
                    }
                }
                at = to
            }
            for (q in 0 until 15) if (!t.arrived) fix(net.nodeE[at], net.nodeN[at])
            assertTrue("$what: did not arrive, on leg ${t.current + 1} of ${route.legs.size}", t.arrived)
            for (l in route.legs) assertTrue("$what: nothing said before the end of ${l.sign}", said.any { it.first === l && it.kind != PromptKind.START })
        }
        assertTrue("only $ways ways", ways > 250)
        assertTrue("no way had a gap between legs, so the test proved nothing", gaps > 20)
    }
}
