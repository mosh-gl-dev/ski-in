package app.skiin.nav

import app.skiin.R
import app.skiin.core.Rules
import app.skiin.core.nav.GuideNotice
import app.skiin.core.nav.Level
import app.skiin.core.nav.NavEnd
import app.skiin.core.nav.NavGuide
import app.skiin.core.nav.NavPlanner
import app.skiin.core.nav.OptionKind
import app.skiin.core.nav.PromptKind
import app.skiin.core.nav.Replan
import app.skiin.core.nav.VoicePrompt
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The app's side of a closure ahead during guidance (spec 04, "רכבל או מסלול גלישה בהמשך שנסגר"): the strip and the
 * prompt in words, and the session that plans the new route off its own thread, one planning at a time.
 */
class GuideClosureTest {
    private val words = TestStrings.words

    @Test
    fun theStripAndThePromptSayWhatClosed() {
        assertEquals("המסלול השתנה", TestStrings.text(R.string.nav_closed, emptyArray()))
        assertEquals("רכבל C1 סגור. זה המסלול החדש", TestStrings.text(R.string.nav_closed_lift_sub, arrayOf("C1")))
        assertEquals("מסלול 7 סגור. זה המסלול החדש", TestStrings.text(R.string.nav_closed_run_sub, arrayOf("7")))

        val route = Ischgl.sample()
        val a = route.legs[0]
        val b = route.legs[1]
        assertEquals(
            "רכבל C1 סגור. מסלול חדש: ${words.leg(a)}. ואז ${words.leg(b)}",
            words.prompt(VoicePrompt.closedNew(route, "C1", closedLift = true)),
        )
        assertEquals(
            "מסלול 7 סגור. מסלול חדש: ${words.leg(a)}. ואז ${words.leg(b)}",
            words.prompt(VoicePrompt.closedNew(route, "7", closedLift = false)),
        )
        // a run without a sign
        assertEquals(
            "מסלול סגור. מסלול חדש: ${words.leg(a)}. ואז ${words.leg(b)}",
            words.prompt(VoicePrompt.closedNew(route, "", closedLift = false)),
        )
    }

    @Test
    fun aClosureAheadIsPlannedOffTheSessionsThreadOnceAndThenSaid() {
        var closed = emptySet<String>()
        val planner = NavPlanner(Ischgl.site.planner.net) { closed }
        var now = Ischgl.NOW
        // a way with a lift after its first leg that has a way around it from the start (Alp Bella, say, has none)
        val (route, lift) = Ischgl.ways(Level.ANY).asSequence().flatMap { r -> r.legs.drop(1).filter { it.isLift }.map { r to it } }.first { (r, l) ->
            closed = setOf(l.id)
            val from = NavEnd(r.from.name, r.from.nameHe, r.from.e, r.from.n)
            (planner.replan(from, r.to, Level.ANY, OptionKind.EASIEST, now).route != null).also { closed = emptySet() }
        }
        val speaker = FakeSpeaker()
        val queued = ArrayList<Pair<() -> Replan, (Replan?) -> Unit>>()
        val session = GuideSession(
            NavGuide(planner, route, Level.ANY, OptionKind.EASIEST), { now }, speaker,
            plan = { work, done -> queued.add(work to done) },
        )
        session.start()
        speaker.said.clear()

        closed = setOf(lift.id)
        session.closuresChanged()
        // settling: nothing planned yet
        repeat((Rules.NAV_CLOSED_SETTLE_MS / 1000).toInt() - 1) {
            now += 1000
            assertTrue(session.tick())
        }
        assertTrue(queued.isEmpty())
        now += 2000
        session.tick()
        assertEquals(1, queued.size)
        assertTrue(session.replanning)
        // while it is planned, ticks and new states ask for nothing more, and the route is still the old one
        repeat(5) {
            now += 1000
            session.tick()
            session.closuresChanged()
        }
        assertEquals(1, queued.size)
        assertSame(route, session.ui.snap.route)
        assertTrue(speaker.said.isEmpty())

        // a planning that failed takes nothing and only lets the next look ask again
        queued.single().second(null)
        assertFalse(session.replanning)
        assertSame(route, session.ui.snap.route)
        assertTrue(speaker.said.isEmpty())
        now += 1000
        session.tick()
        assertEquals(2, queued.size)

        // the planning comes back on the session's thread
        val (work, done) = queued.last()
        done(work())
        assertFalse(session.replanning)
        val snap = session.ui.snap
        assertNotSame(route, snap.route)
        assertFalse(snap.route.legs.any { it.id == lift.id })
        assertEquals(GuideNotice.CLOSED, snap.notice)
        assertEquals(lift.sign, snap.closedSign)
        assertTrue(snap.closedLift)
        val said = speaker.said.single()
        assertEquals(PromptKind.CLOSED_NEW, said.kind)
        assertTrue(words.prompt(said).startsWith("רכבל ${lift.sign} סגור. מסלול חדש: "))

        // nothing more for the same closure
        repeat(60) {
            now += 1000
            session.tick()
        }
        assertEquals(2, queued.size)
    }
}
