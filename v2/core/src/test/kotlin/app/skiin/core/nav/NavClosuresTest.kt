package app.skiin.core.nav

import app.skiin.core.sitedoc.SiteDocParser
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The runs and lifts that the site channel says are not open (spec 12, "closed_today" / "closed") never take part in
 * a route: the planner asks for them on every plan and every new route (spec 04, "אינם נכללים בחישוב"). The hill of
 * NavTest: chair A up, runs 1 (blue), 2 (red), 3 (black) down it; gondola G to the east, run 4 from G to A's top, run
 * 5 along the valley.
 */
class NavClosuresTest {
    private val now = 1_766_660_700_000L
    private val hill = Ground { _, n -> n * 0.3f }

    private val doc = SiteDocParser.parse(
        """{"doc":"sitedoc/1","site":"t","key":"t","rev":1,"frame":{"origin_ll":[47.0,10.0],"r_km":5},"objects":{
        "lift:a":{"kind":"lift","ref":"A","name":"Alpha","props":{"lift_kind":"chair"},"sections":[{"line":[[0,0],[0,2000]]}]},
        "lift:g":{"kind":"lift","ref":"G","name":"Gamma","props":{"lift_kind":"gondola"},"sections":[{"line":[[2000,2000],[2000,0]]}]},
        "run:1":{"kind":"run","ref":"1","props":{"grade":"blue"},"segs":[{"line":[[0,2000],[800,1000]]},{"line":[[800,1000],[0,0]]}]},
        "run:2":{"kind":"run","ref":"2","props":{"grade":"red"},"segs":[{"line":[[0,2000],[-300,1000],[0,0]]}]},
        "run:3":{"kind":"run","ref":"3","props":{"grade":"black"},"segs":[{"line":[[0,0],[-100,1000],[0,2000]]}]},
        "run:4":{"kind":"run","ref":"4","props":{"grade":"red"},"segs":[{"line":[[2000,2000],[1000,1900],[0,2000]]}]},
        "run:5":{"kind":"run","ref":"5","props":{"grade":"blue"},"segs":[{"line":[[0,0],[2000,0]]}]}
        }}""",
    )

    /** What the site channel would say now; the test changes it between plans, as the server does. */
    private var closed: Set<String> = emptySet()
    private val planner = NavPlanner(SiteNet(doc, hill)) { closed }
    private val top get() = planner.endAt(0f, 2000f, "top")
    private val bottomA get() = planner.endOfLift("lift:a")!!

    private fun NavRoute.ids() = legs.map { it.id }

    @Test
    fun aLiftClosedByTheServerIsNotRidden() {
        assertEquals(listOf("lift:a"), planner.plan(bottomA, top, Level.ANY, now).options[0].route.ids())
        closed = setOf("lift:a")
        val round = planner.plan(bottomA, top, Level.ANY, now)
        assertTrue(round.options.all { "lift:a" !in it.route.ids() })
        assertEquals(listOf("run:5", "lift:g", "run:4"), round.options[0].route.ids())
        // both lifts shut: no way up at all
        closed = setOf("lift:a", "lift:g")
        assertEquals(NoRoute.NO_WAY, planner.plan(bottomA, top, Level.ANY, now).noRoute)
        // open again: the chair is back
        closed = emptySet()
        assertEquals(listOf("lift:a"), planner.plan(bottomA, top, Level.ANY, now).options[0].route.ids())
    }

    @Test
    fun aRunClosedByTheServerIsNotSkied() {
        closed = setOf("run:1")
        val plan = planner.plan(top, bottomA, Level.ANY, now)
        assertTrue(plan.options.isNotEmpty())
        assertTrue(plan.options.all { "run:1" !in it.route.ids() })
        assertEquals(listOf("run:2"), plan.options.first { OptionKind.EASIEST in it.kinds }.route.ids())
    }

    @Test
    fun theClosuresAddToThoseOfTheCall() {
        closed = setOf("run:1")
        val plan = planner.plan(top, bottomA, Level.ANY, now, NavConditions(closed = setOf("run:2")))
        assertTrue(plan.options.all { it.route.ids() == listOf("run:3") })
        assertEquals(setOf("run:1"), planner.closures())
    }

    @Test
    fun aNewRouteDuringGuidanceLeavesOutWhatClosedMeanwhile() {
        assertEquals(listOf("run:1"), planner.replan(top, bottomA, Level.BLUE_ONLY, OptionKind.EASIEST, now).route!!.ids())
        closed = setOf("run:1")
        val re = planner.replan(top, bottomA, Level.BLUE_ONLY, OptionKind.EASIEST, now)
        // no blue way left: offered above the level, never taken without the skier
        assertNull(re.route)
        assertEquals(listOf("run:2"), re.aboveLevel!!.ids())
        assertFalse(re.aboveLevel!!.ids().contains("run:1"))
    }

    @Test
    fun aProviderThatFailsClosesNothing() {
        val p = NavPlanner(SiteNet(doc, hill)) { throw IllegalStateException("no channel") }
        assertEquals(listOf("lift:a"), p.plan(p.endOfLift("lift:a")!!, p.endAt(0f, 2000f), Level.ANY, now).options[0].route.ids())
    }
}
