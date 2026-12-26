package app.skiin.nav

import app.skiin.core.nav.Level
import app.skiin.group.GroupUi
import app.skiin.group.GroupView
import app.skiin.group.Member
import app.skiin.map.MapFriendsTest.Companion.point
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

/** A friend of the group as a destination, on the map of Ischgl that the app ships. */
class NavFriendsTest {
    private val site = Ischgl.site
    private val doc = Ischgl.doc
    private val now = Ischgl.NOW
    /** Two restaurants of the site that can be navigated to: where the friends stand. */
    private val hut = site.targets.filter { it.onMap && it.kind == TargetKind.FOOD }
    private val start = site.target("lift:a1")!!

    private fun group(points: Map<String, Pair<NavTarget, Long>>, hidden: Set<String> = emptySet()): GroupUi {
        val members = listOf("me" to "משה", "dana" to "דנה", "yoav" to "יואב", "noa" to "נועה").map { (id, name) -> Member(id, name, null, id in hidden) }
        return GroupUi(
            loaded = true, me = "me", group = GroupView("g", "החבר׳ה", "me", members, null),
            points = points.mapValues { (id, at) -> point(doc, id, at.first.end.e.toDouble(), at.first.end.n.toDouble(), at.second) },
        )
    }

    @Test
    fun aFriendIsTheirLastPointSnappedToTheMap() {
        val f = FriendDest("dana", "דנה", 0.0, 0.0).let { at(it, hut[0]) }
        val t = FriendTargets.target(f, site)
        assertEquals("friend:dana", t.id)
        assertEquals("דנה", t.title)
        assertEquals("דנה", t.end.nameHe)
        assertEquals(hut[0].end.e, t.end.e, 0.5f)
        assertEquals(hut[0].end.n, t.end.n, 0.5f)
        assertTrue(t.onMap)
        // the planner finds a way to it as to the restaurant itself
        assertNotNull(site.planner.plan(start.end, t.end, Level.ANY, now).options.firstOrNull())
    }

    @Test
    fun theListPutsTheFriendsThatCanBePickedFirstAndThoseWhoHideLast() {
        val ui = group(mapOf("me" to (start to now), "dana" to (hut[0] to now - 5 * 60_000L), "yoav" to (hut[1] to now)), hidden = setOf("yoav"))
        val lines = FriendTargets.lines(site, ui, start.end, Level.ANY, now, "חבר")
        assertEquals(listOf("dana", "noa", "yoav"), lines.map { it.id }) // never myself
        assertEquals(listOf(FriendState.PICK, FriendState.OFF_MOUNTAIN, FriendState.HIDDEN), lines.map { it.state })
        val dana = lines[0]
        assertNotNull(dana.minutes)
        assertEquals(5, dana.ageMinutes)
        assertNotNull(dana.dest)
        assertNull(lines[2].dest)
    }

    @Test
    fun theNearestFriendInMinutesComesFirstAndAFreshPointHasNoAge() {
        val ui = group(mapOf("dana" to (hut[0] to now), "noa" to (hut[1] to now - 60_000L)))
        val lines = FriendTargets.lines(site, ui, start.end, Level.ANY, now, "חבר").filter { it.state == FriendState.PICK }
        assertEquals(2, lines.size)
        assertTrue(lines[0].minutes!! <= lines[1].minutes!!)
        assertTrue(lines.all { it.ageMinutes == null })
        // without a start nothing is planned: by name, and every friend at the site can be picked
        val byName = FriendTargets.lines(site, ui, null, Level.ANY, now, "חבר").filter { it.state == FriendState.PICK }
        assertEquals(listOf("דנה", "נועה"), byName.map { it.name })
        assertTrue(byName.all { it.minutes == null })
    }

    @Test
    fun theDestinationFollowsAFriendWhoMovedMoreThan200Metres() {
        val nav = NavModel()
        val dana = at(FriendDest("dana", "דנה", 0.0, 0.0), hut[0])
        // chosen before the network is built: put on the map when it arrives
        nav.pickFriend(dana)
        assertNull(nav.to)
        assertEquals(Quick.FRIEND, nav.quick)
        nav.use(site, now)
        assertEquals("friend:dana", nav.to?.id)
        val first = nav.to
        nav.followFriend(dana.copy(lat = dana.lat + 150.0 / 111_200.0))
        assertSame(first, nav.to)
        nav.followFriend(dana.copy(lat = dana.lat + 250.0 / 111_200.0))
        assertEquals(dana.lat + 250.0 / 111_200.0, nav.friend!!.lat, 1e-9)
        assertTrue(nav.to !== first && nav.to?.id == "friend:dana")
        // another destination forgets the friend
        nav.pickTo(hut[1])
        assertNull(nav.friend)
        nav.followFriend(dana)
        assertSame(hut[1], nav.to)
    }

    @Test
    fun aFriendStopsSharingWhenHiddenOrTheirPointIsGone() {
        val sharing = group(mapOf("dana" to (hut[0] to now)))
        assertFalse(FriendTargets.stoppedSharing("dana", sharing))
        assertTrue(FriendTargets.stoppedSharing("dana", sharing.copy(points = emptyMap())))
        assertTrue(FriendTargets.stoppedSharing("dana", group(mapOf("dana" to (hut[0] to now)), hidden = setOf("dana"))))
        // before the group is known nothing is said
        assertFalse(FriendTargets.stoppedSharing("dana", GroupUi()))
    }

    /** [f] standing at [t]. */
    private fun at(f: FriendDest, t: NavTarget): FriendDest {
        val p = point(doc, f.id, t.end.e.toDouble(), t.end.n.toDouble(), now)
        return f.copy(lat = p.lat, lon = p.lon)
    }
}
