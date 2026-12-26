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

    /** The group with Dana, Yoav and Noa at these points, site metres, each with what they are doing and its age. */
    private fun around(vararg at: Pair<String, Triple<Pair<Double, Double>, String, Long>>, hidden: Set<String> = emptySet()): GroupUi {
        val members = listOf("me" to "משה", "dana" to "Dana", "yoav" to "יואב", "noa" to "").map { (id, name) -> Member(id, name, null, id in hidden) }
        return GroupUi(
            loaded = true, me = "me", group = GroupView("g", "החבר׳ה", "me", members, null),
            points = at.toMap().mapValues { (id, w) -> point(doc, id, w.first.first, w.first.second, now - w.third).copy(doing = w.second) },
        )
    }

    @Test
    fun aFriendWaitsAtTheDestinationWhenTheyStandWithinAHundredMetresOfIt() {
        val e = hut[0].end.e.toDouble()
        val n = hut[0].end.n.toDouble()
        fun waiting(ui: GroupUi, friend: String? = null) = FriendTargets.waiting(ui, doc, e, n, friend, now, "חבר")
        // 60 m away and standing: waiting; skiing past or riding over: not
        assertEquals(Waiting("dana", "Dana", 0), waiting(around("dana" to Triple(e + 60 to n, "stand", 0L))))
        assertEquals("Dana", waiting(around("dana" to Triple(e to n + 30, "eat", 0L)))?.name)
        assertNull(waiting(around("dana" to Triple(e + 60 to n, "ski", 0L))))
        assertNull(waiting(around("dana" to Triple(e + 60 to n, "lift", 0L))))
        // 140 m away is not at the destination
        assertNull(waiting(around("dana" to Triple(e + 140 to n, "stand", 0L))))
        // a friend who hides is never named, and a point of 20 minutes ago says nothing of now
        assertNull(waiting(around("dana" to Triple(e + 10 to n, "stand", 0L), hidden = setOf("dana"))))
        assertNull(waiting(around("dana" to Triple(e + 10 to n, "stand", 20 * 60_000L))))
        // I am not my own friend
        assertNull(waiting(around("me" to Triple(e to n, "stand", 0L))))
        // two wait: the nearer is named, with how many more; one without a name has the word for a friend
        val two = waiting(around("noa" to Triple(e + 10 to n, "stand", 0L), "yoav" to Triple(e + 80 to n, "stand", 0L), "dana" to Triple(e + 500 to n, "stand", 0L)))
        assertEquals(Waiting("noa", "חבר", 1), two)
        // the friend the way leads to is the destination wherever they stand
        assertEquals("Dana", waiting(around("dana" to Triple(e + 400 to n, "stand", 0L)), friend = "dana")?.name)
        assertNull(waiting(around("dana" to Triple(e + 400 to n, "ski", 0L)), friend = "dana"))
        assertNull(waiting(around("dana" to Triple(e + 400 to n, "lift", 0L)), friend = "dana"))
        // a phone standing still often says "unknown", and without reception her point grows old: she still waits
        assertEquals("Dana", waiting(around("dana" to Triple(e + 400 to n, "unknown", 0L)), friend = "dana")?.name)
        assertEquals("Dana", waiting(around("dana" to Triple(e + 400 to n, "stand", 40 * 60_000L)), friend = "dana")?.name)
        // hidden, she is not named even as the destination
        assertNull(waiting(around("dana" to Triple(e + 400 to n, "stand", 0L), hidden = setOf("dana")), friend = "dana"))
        // no group, or not knowing who I am: nobody
        assertNull(FriendTargets.waiting(GroupUi(), doc, e, n, null, now, "חבר"))
    }

    /** [f] standing at [t]. */
    private fun at(f: FriendDest, t: NavTarget): FriendDest {
        val p = point(doc, f.id, t.end.e.toDouble(), t.end.n.toDouble(), now)
        return f.copy(lat = p.lat, lon = p.lon)
    }
}
