package app.skiin.nav

import app.skiin.core.Rules
import app.skiin.core.nav.GuideFix
import app.skiin.core.nav.GuideNotice
import app.skiin.core.nav.Level
import app.skiin.core.nav.NavGuide
import app.skiin.core.nav.NavRoute
import app.skiin.core.nav.OptionKind
import app.skiin.core.nav.PromptKind
import app.skiin.core.nav.Replan
import app.skiin.core.nav.RouteSim
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Leaving the route during guidance is planned off the session's thread too (decision 112 said only closures were):
 * one planning at a time, nothing taken or said until it is back, and a failed one asked again only further on.
 */
class GuideReplanTest {
    /** A guidance on Ischgl whose made-up skier takes a wrong turn, and whose plannings wait in [queued] until a test runs them. */
    private inner class Wrong {
        val route: NavRoute = Ischgl.ways().first { r -> r.legs.any { !it.isLift && it.meters >= Rules.NAV_SIM_DETOUR_MIN_LEG_M } }
        val sim = RouteSim(route, detour = true)
        var now = Ischgl.NOW
        val speaker = FakeSpeaker()
        val routes = ArrayList<NavRoute>()
        val queued = ArrayList<Pair<() -> Replan, (Replan?) -> Unit>>()
        val session = GuideSession(
            NavGuide(Ischgl.site.planner, route, Level.UP_TO_RED, OptionKind.EASIEST, planLater = true), { now }, speaker,
            onRoute = { routes.add(it); sim.follow(it) }, plan = { work, done -> queued.add(work to done) },
        )
        private val p = FloatArray(2)

        init {
            session.start()
        }

        /** One second: a position and a tick, as the service gives them. */
        fun step() {
            now += 1000
            sim.step(p)
            session.onFix(GuideFix(now, p[0], p[1], 5f))
            session.tick()
        }

        fun until(stop: () -> Boolean) {
            repeat(3 * 3600) {
                step()
                if (stop()) return
            }
            error("never got there")
        }
    }

    @Test
    fun leavingTheRouteIsPlannedOffTheSessionsThreadOnceAndThenTaken() {
        val w = Wrong()
        w.until { w.queued.isNotEmpty() }
        assertTrue(w.session.replanning)
        // nothing taken or said until the planning is back: the old route is still on the screen
        assertSame(w.route, w.session.ui.snap.route)
        assertTrue(w.routes.isEmpty())
        assertTrue(w.speaker.said.none { it.kind == PromptKind.OFF_ROUTE_NEW })
        // more positions and ticks while it is planned ask for nothing more
        repeat(20) { w.step() }
        assertEquals(1, w.queued.size)

        // back on the session's thread
        val (work, done) = w.queued.single()
        done(work())
        assertFalse(w.session.replanning)
        assertEquals(1, w.routes.size)
        val snap = w.session.ui.snap
        assertNotSame(w.route, snap.route)
        assertEquals(GuideNotice.OFF_ROUTE, snap.notice)
        assertEquals(1, w.speaker.said.count { it.kind == PromptKind.OFF_ROUTE_NEW })
        assertEquals(w.route.to.e, snap.route.to.e, 0f)
    }

    @Test
    fun aFailedPlanningIsAskedAgainOnlyFurtherOn() {
        val w = Wrong()
        w.until { w.queued.isNotEmpty() }
        val (_, failed) = w.queued.single()
        failed(null)
        assertFalse(w.session.replanning)
        assertSame(w.route, w.session.ui.snap.route)
        // not again at once: the next position that is far enough from where it was asked asks again
        assertEquals(1, w.queued.size)
        w.until { w.queued.size == 2 }
        val (work, done) = w.queued[1]
        done(work())
        assertEquals(1, w.routes.size)
        assertEquals(GuideNotice.OFF_ROUTE, w.session.ui.snap.notice)
        assertEquals(1, w.speaker.said.count { it.kind == PromptKind.OFF_ROUTE_NEW })
    }
}
