package app.skiin.nav

import app.skiin.R
import app.skiin.group.GroupUi
import app.skiin.group.GroupView
import app.skiin.group.Member
import app.skiin.map.MapFriendsTest.Companion.point
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The friends on the map of the guidance screen and the card a tap opens (spec 04, "סימון 'היעד', עם דמות החבר";
 * spec 05, what a friend whose position is shown carries), on the map of Ischgl that the app ships. Made-up friends.
 */
class NavFriendCardTest {
    private val doc = Ischgl.doc
    private val now = Ischgl.NOW
    private val hut = Ischgl.site.targets.first { it.onMap && it.kind == app.skiin.nav.TargetKind.FOOD }
    private val e = hut.end.e.toDouble()
    private val n = hut.end.n.toDouble()

    /** The group with Dana, Yoav and Noa at these points, site metres, each with what they are doing and its age. */
    private fun around(vararg at: Pair<String, Triple<Pair<Double, Double>, String, Long>>, hidden: Set<String> = emptySet()): GroupUi {
        val members = listOf("me" to "משה", "dana" to "Dana", "yoav" to "יואב", "noa" to "").map { (id, name) -> Member(id, name, null, id in hidden) }
        return GroupUi(
            loaded = true, me = "me", group = GroupView("g", "החבר׳ה", "me", members, null),
            points = at.toMap().mapValues { (id, w) -> point(doc, id, w.first.first, w.first.second, now - w.third).copy(doing = w.second) },
        )
    }

    private fun figures(ui: GroupUi, friend: String? = null) =
        GuideFriends.figures(ui, doc, e, n, friend, now, "חבר") { TestStrings.text(R.string.friends_age, arrayOf(it)) }

    @Test
    fun theFriendTheWayLeadsToAndThoseWhoWaitThereStandAtTheDestination() {
        // Dana is the destination and skis 400 m off: her figure is there, ringed; Yoav waits 60 m away; Noa skis past
        val ui = around(
            "dana" to Triple(e + 400 to n, "ski", 0L), "yoav" to Triple(e + 60 to n, "stand", 0L), "noa" to Triple(e + 40 to n, "ski", 0L),
        )
        val f = figures(ui, friend = "dana")
        assertEquals(setOf("dana", "yoav"), f.map { it.id }.toSet())
        val dana = f.first { it.id == "dana" }
        assertTrue(dana.marked)
        assertFalse(dana.dim)
        assertNull(dana.note)
        assertEquals(e + 400, dana.e, 1.0)
        assertFalse(f.first { it.id == "yoav" }.marked)
        // the row "[שם] מחכה ביעד" names the same people
        assertEquals(setOf("dana", "yoav"), FriendTargets.waitingNear(ui, doc, e, n, "dana", now, "חבר").map { it.first.id }.toSet() + "dana")
        // without a friend as the destination only those who wait
        assertEquals(listOf("yoav"), figures(ui).map { it.id })
        assertTrue(figures(around("noa" to Triple(e + 40 to n, "ski", 0L))).isEmpty())
    }

    @Test
    fun anOldPointTellsItsAgeAfterTwoMinutesAndIsDimAfterTen() {
        fun dana(ageMs: Long) = figures(around("dana" to Triple(e + 400 to n, "stand", ageMs)), friend = "dana").single()
        assertNull(dana(60_000L).note)
        val three = dana(3 * 60_000L)
        assertEquals("לפני 3 דק׳", three.note)
        assertFalse(three.dim)
        val twelve = dana(12 * 60_000L)
        assertEquals("לפני 12 דק׳", twelve.note)
        assertTrue(twelve.dim)
    }

    @Test
    fun aFriendWhoHidesHasNoFigureAndNoCard() {
        val ui = around("dana" to Triple(e + 30 to n, "stand", 0L), hidden = setOf("dana"))
        assertTrue(figures(ui, friend = "dana").isEmpty())
        assertNull(GuideFriends.card(ui, doc, "dana", e.toFloat(), n.toFloat(), "dana", now, "חבר"))
        // nor does one without a point, or myself
        val none = around()
        assertNull(GuideFriends.card(none, doc, "dana", e.toFloat(), n.toFloat(), null, now, "חבר"))
        assertNull(GuideFriends.card(around("me" to Triple(e to n, "stand", 0L)), doc, "me", e.toFloat(), n.toFloat(), null, now, "חבר"))
    }

    @Test
    fun theCardSaysWhatTheyDoHowFarAndHowOldThePointIs() {
        val ui = around("dana" to Triple(e + 300 to n + 400, "lift", 6 * 60_000L), "noa" to Triple(e + 20 to n, "stand", 0L))
        val dana = GuideFriends.card(ui, doc, "dana", e.toFloat(), n.toFloat(), "dana", now, "חבר")!!
        assertEquals("Dana", dana.name)
        assertEquals("lift", dana.doing)
        assertEquals(6, dana.ageMinutes)
        assertEquals(500.0, dana.distanceM!!, 2.0)
        assertTrue(dana.destination)
        assertFalse(dana.dim)
        // Noa: no name yet, a fresh point, not the destination: "נווט אל" is offered
        val noa = GuideFriends.card(ui, doc, "noa", e.toFloat(), n.toFloat(), "dana", now, "חבר")!!
        assertEquals("חבר", noa.name)
        assertNull(noa.ageMinutes)
        assertFalse(noa.destination)
        assertTrue(noa.canNavigate)
        // without a position of mine there is no distance and no "נווט אל"
        val blind = GuideFriends.card(ui, doc, "noa", Float.NaN, Float.NaN, "dana", now, "חבר")!!
        assertNull(blind.distanceM)
        assertFalse(blind.canNavigate)
    }

    @Test
    fun theTextsOfTheCardAreThoseOfTheGroupScreen() {
        assertEquals("‏הראה את Dana במפה", TestStrings.text(R.string.grp_show_on_map, arrayOf("Dana")).replace("&#x200F;", "‏"))
        assertEquals("350 מ׳ ממך", TestStrings.text(R.string.grp_m_away, arrayOf(350)))
        assertEquals("עודכן לפני 6 דק׳", TestStrings.text(R.string.grp_updated, arrayOf(6)))
        assertEquals("היעד של הניווט", TestStrings.text(R.string.nav_friend_card_dest, emptyArray()))
        assertNotNull(TestStrings.text(R.string.nav_friend_figure, arrayOf("Dana")))
    }
}
