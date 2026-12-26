package app.skiin.core.nav

import app.skiin.core.Rules
import app.skiin.core.sitedoc.SiteDocParser
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Guidance to a friend of the group (spec 04, "היעד הוא חבר שזז" and "הגעה"): the destination follows their live
 * point when it moves more than 200 m, not more often than once a minute, and arriving is being near them now.
 * On the hand-made hill of [NavTest]: lift A up the middle, the blue run 1 by the hut on the east, the red run 2 west.
 */
class NavFriendGuideTest {
    private val now = 1_766_660_700_000L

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

    // the upper half of the blue run, from the top to the hut: 0.62 east and 0.78 south for every metre
    private val de = 0.6247f
    private val dn = -0.7809f
    private fun onRun(s: Float) = floatArrayOf(de * s, 2000f + dn * s)

    /** Guidance from the top to Dana, who stands at the hut (800, 1000). */
    private fun toDana(p: NavPlanner, friend: Boolean = true): NavGuide {
        val dana = NavEnd("Dana", "Dana", 800f, 1000f)
        val route = p.plan(p.endAt(0f, 2000f, "top"), dana, Level.ANY, now).options[0].route
        assertEquals(listOf("run:1"), route.legs.map { it.id })
        return NavGuide(p, route, Level.ANY, OptionKind.EASIEST, toFriend = friend).also { it.start(now) }
    }

    @Test
    fun aFriendWhoMovesLessThanTwoHundredMetresKeepsTheRoute() {
        val g = toDana(hill())
        val before = g.route
        // 150 m down the lower half of the run
        assertFalse(g.friendAt(now + 5_000, 800f - 0.6247f * 150f, 1000f - 0.7809f * 150f))
        assertSame(before, g.route)
        assertEquals(0, g.retargets)
        assertNull(g.snap(now + 5_000).notice)
        // the destination drawn is where she is now
        assertEquals(800f - 0.6247f * 150f, g.snap(now + 5_000).friendE, 0.01f)
    }

    @Test
    fun aFriendWhoMovesFartherGetsANewRouteThatIsShownAndNotSaid() {
        val g = toDana(hill())
        val at = onRun(200f)
        assertTrue(g.onFix(GuideFix(now + 40_000, at[0], at[1], 5f)).isEmpty())
        // Dana skied on to half way down the lower part of the run: 640 m from where the route leads
        assertTrue(g.friendAt(now + 41_000, 400f, 500f))
        assertEquals(1, g.retargets)
        assertEquals(0, g.replans)
        val snap = g.snap(now + 41_000)
        assertEquals(GuideNotice.DEST_MOVED, snap.notice)
        assertEquals(400f, g.route.to.e, 0.01f)
        assertEquals(500f, g.route.to.n, 0.01f)
        assertEquals("Dana", g.route.to.name)
        // the new route starts where I was last seen
        assertEquals(at[0], g.route.from.e, 0.01f)
        assertEquals(0, snap.current)
        assertFalse(snap.blocked)
        // the strip stays its 30 seconds
        assertEquals(GuideNotice.DEST_MOVED, g.snap(now + 41_000 + Rules.NAV_NOTICE_MS - 1).notice)
        assertNull(g.snap(now + 41_000 + Rules.NAV_NOTICE_MS).notice)
    }

    @Test
    fun newRoutesForAMovingFriendAreAMinuteApartAndTheMoveInsideTheGapIsTakenAfterIt() {
        val g = toDana(hill())
        assertTrue(g.friendAt(now + 10_000, 400f, 500f))
        val first = g.route
        // 20 s later she is in the valley: too soon for another new route
        assertFalse(g.friendAt(now + 30_000, 30f, 40f))
        assertSame(first, g.route)
        // my positions go on; the first one after the minute takes her move
        val at = onRun(100f)
        g.onFix(GuideFix(now + 69_000, at[0], at[1], 5f))
        assertSame(first, g.route)
        g.onFix(GuideFix(now + 10_000 + Rules.NAV_FRIEND_RETARGET_GAP_MS, at[0], at[1], 5f))
        assertEquals(2, g.retargets)
        assertEquals(30f, g.route.to.e, 0.01f)
        assertEquals(0, g.replans)
    }

    @Test
    fun arrivingIsThirtyMetresFromWhereTheFriendIsNowAndNotAtTheEndOfTheRoute() {
        val p = hill()
        val g = toDana(p)
        val plain = toDana(p, friend = false)
        // Dana walked 150 m up the run towards me: too little for a new route
        val danaE = 800f - de * 150f
        val danaN = 1000f - dn * 150f
        assertFalse(g.friendAt(now + 1_000, danaE, danaN))
        var ms = now
        var s = 0f
        val said = ArrayList<VoicePrompt>()
        while (!g.tracker.arrived && s < 1280f) {
            ms += 1000; s += 5f
            val at = onRun(s)
            said += g.onFix(GuideFix(ms, at[0], at[1], 5f))
            plain.onFix(GuideFix(ms, at[0], at[1], 5f))
        }
        assertTrue(g.tracker.arrived)
        val left = SiteNet.dist(onRun(s)[0], onRun(s)[1], danaE, danaN)
        assertTrue("arrived $left m from her", left <= Rules.NAV_ARRIVE_M && left > Rules.NAV_ARRIVE_M - 6f)
        assertEquals(1, said.count { it.kind == PromptKind.ARRIVED })
        assertEquals(PromptKind.ARRIVED, said.last().kind)
        assertEquals(0, g.snap(ms).remaining.minutes)
        // the same skier going to the hut itself is still on the way
        assertFalse(plain.tracker.arrived)
        // after arriving, her moves change nothing
        assertFalse(g.friendAt(ms + 120_000, 400f, 500f))
    }

    @Test
    fun theEndOfTheRouteIsNoArrivalWhenTheFriendIsNoLongerThere() {
        val g = toDana(hill())
        // Dana went 150 m on down the run, past the hut
        g.friendAt(now + 1_000, 800f - de * 150f, 1000f + dn * 150f)
        var ms = now
        var s = 0f
        while (s < 1280f) {
            ms += 1000; s += 5f
            val at = onRun(s)
            g.onFix(GuideFix(ms, at[0], at[1], 5f))
        }
        // standing at the hut, the end of the route
        for (k in 0 until 5) {
            ms += 1000
            g.onFix(GuideFix(ms, 800f, 1000f, 5f))
        }
        assertFalse(g.tracker.arrived)
    }

    @Test
    fun aFriendWithNoWayToThemKeepsTheOldRouteUntilTheyAreBackOnTheRuns() {
        val g = toDana(hill())
        val before = g.route
        // far off every run and station
        assertFalse(g.friendAt(now + 1_000, 3000f, 3000f))
        assertSame(before, g.route)
        assertFalse(g.snap(now + 1_000).blocked)
        // back on the run, inside the minute of the try: waits for it
        assertFalse(g.friendAt(now + 30_000, 400f, 500f))
        assertTrue(g.friendAt(now + 1_000 + Rules.NAV_FRIEND_RETARGET_GAP_MS, 400f, 500f))
        assertEquals(400f, g.route.to.e, 0.01f)
    }

    @Test
    fun aNewRouteAfterLeavingTheWayLeadsToWhereTheFriendIsNow() {
        val g = toDana(hill())
        // 150 m on: not enough for a new route by itself
        val danaE = 800f - de * 150f
        val danaN = 1000f + dn * 150f
        g.friendAt(now + 1_000, danaE, danaN)
        val at = onRun(320f)
        assertEquals(1, g.replan(now + 10_000, at[0], at[1]).size)
        assertEquals(1, g.replans)
        assertEquals(danaE, g.route.to.e, 0.01f)
        assertEquals(GuideNotice.OFF_ROUTE, g.snap(now + 10_000).notice)
        // she moves 150 m more: measured from where the new route leads, still too little
        assertFalse(g.friendAt(now + 90_000, danaE - de * 150f, danaN + dn * 150f))
        assertEquals(0, g.retargets)
    }

    @Test
    fun theFriendWhoComesToWhereIStandIsAnArrivalAtOnce() {
        val g = toDana(hill())
        val at = onRun(300f)
        g.onFix(GuideFix(now + 60_000, at[0], at[1], 5f))
        // she skis up to 20 m from me; no position of mine comes while I stand
        val said = g.onFriend(now + 65_000, at[0] + 20f, at[1])
        assertEquals(listOf(PromptKind.ARRIVED), said.map { it.kind })
        assertTrue(g.snap(now + 65_000).arrived)
        assertEquals(0, g.retargets)
        // said once
        assertTrue(g.onFriend(now + 66_000, at[0] + 10f, at[1]).isEmpty())
    }

    @Test
    fun aPositionOlderThanTheSearchTimeIsNotWhereIAmWhenTheFriendComes() {
        val g = toDana(hill())
        val at = onRun(300f)
        g.onFix(GuideFix(now + 60_000, at[0], at[1], 5f))
        assertTrue(g.onFriend(now + 60_000 + Rules.NAV_NO_FIX_MS, at[0] + 20f, at[1]).isEmpty())
        assertFalse(g.tracker.arrived)
        // a position that is not usable is not one either
        g.onFix(GuideFix(now + 75_000, at[0], at[1], 80f))
        assertTrue(g.onFriend(now + 76_000, at[0] + 20f, at[1]).isEmpty())
        assertFalse(g.tracker.arrived)
    }

    @Test
    fun aSkierWhoLeftTheWayAndHasNoneAtTheLevelStillArrivesAtTheFriend() {
        val p = hill()
        val dana = NavEnd("Dana", "Dana", 800f, 1000f)
        val route = p.plan(p.endAt(0f, 2000f, "top"), dana, Level.BLUE_ONLY, now).options[0].route
        val g = NavGuide(p, route, Level.BLUE_ONLY, OptionKind.EASIEST, toFriend = true).also { it.start(now) }
        // down the red run instead of the blue one: off the way, and from there only red leads on
        var ms = now
        var s = 0f
        while (!g.blocked && s < 600f) {
            ms += 1000; s += 5f
            g.onFix(GuideFix(ms, -0.2873f * s, 2000f - 0.9578f * s, 5f))
        }
        assertTrue("blocked after $s m", g.blocked)
        assertTrue(g.tracker.offRoute)
        // Dana comes up to me
        val meE = -0.2873f * s
        val meN = 2000f - 0.9578f * s
        val said = g.onFriend(ms + 2_000, meE + 15f, meN)
        assertEquals(listOf(PromptKind.ARRIVED), said.map { it.kind })
        assertTrue(g.snap(ms + 2_000).arrived)
        assertFalse(g.snap(ms + 2_000).blocked)
    }

    @Test
    fun guidanceToAPlaceIgnoresFriendPoints() {
        val g = toDana(hill(), friend = false)
        assertFalse(g.friendAt(now + 1_000, 400f, 500f))
        assertEquals(800f, g.route.to.e, 0.01f)
        assertTrue(g.snap(now + 1_000).friendE.isNaN())
    }
}
