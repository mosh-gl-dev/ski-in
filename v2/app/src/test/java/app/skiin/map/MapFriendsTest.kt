package app.skiin.map

import app.skiin.core.sitedoc.SiteDoc
import app.skiin.group.GroupUi
import app.skiin.group.GroupView
import app.skiin.group.Member
import app.skiin.group.Point
import app.skiin.nav.Ischgl
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.cos

/** The friends of the group on the map of Ischgl that the app ships: who is drawn, where, and how. */
class MapFriendsTest {
    private val doc = Ischgl.doc
    private val now = Ischgl.NOW

    /** A group of me, Dana, Yoav (hidden), Noa (no point) and Omer (in the valley 30 km away). */
    private fun group(danaAgeMs: Long = 30_000): GroupUi {
        val members = listOf(
            Member("me", "משה", null, false), Member("dana", "דנה", null, false), Member("yoav", "יואב", null, true),
            Member("noa", "", null, false), Member("omer", "עומר", null, false),
        )
        val mid = mid(doc)
        val far = point(doc, "omer", mid.first + 30_000.0, mid.second, now)
        return GroupUi(
            loaded = true, me = "me", group = GroupView("g", "החבר׳ה", "me", members, null),
            points = mapOf(
                "me" to point(doc, "me", mid.first, mid.second, now),
                "dana" to point(doc, "dana", mid.first + 100.0, mid.second - 50.0, now - danaAgeMs),
                "yoav" to point(doc, "yoav", mid.first, mid.second, now),
                "omer" to far,
            ),
        )
    }

    @Test
    fun onlyVisibleFriendsAtTheSiteAreDrawn() {
        val fs = FriendMarks.of(group(), doc, now, null, "חבר") { "לפני $it דק׳" }
        assertEquals(listOf("dana"), fs.map { it.id })
        val dana = fs.single()
        val mid = mid(doc)
        // the point comes back in the site metres it was made from
        assertEquals(mid.first + 100.0, dana.e, 0.01)
        assertEquals(mid.second - 50.0, dana.n, 0.01)
        assertEquals("דנה", dana.name)
        assertFalse(dana.dim)
        assertNull(dana.note)
        assertFalse(dana.marked)
    }

    @Test
    fun anOldPointTellsItsAgeAfterTwoMinutesAndGoesFaintAfterTen() {
        fun dana(ageMs: Long) = FriendMarks.of(group(ageMs), doc, now, "dana", "חבר") { "לפני $it דק׳" }.single()
        assertNull(dana(2 * 60_000L).note)
        assertEquals("לפני 2 דק׳", dana(2 * 60_000L + 1_000).note)
        assertFalse(dana(10 * 60_000L).dim)
        val old = dana(10 * 60_000L + 1_000)
        assertTrue(old.dim)
        assertEquals("לפני 10 דק׳", old.note)
        assertTrue(old.marked)
    }

    @Test
    fun aPointCountsAsAtTheSiteWithinTwoKilometresOfItsLines() {
        val b = doc.bounds
        val n = (b[1] + b[3]) / 2.0
        assertTrue(FriendMarks.at(point(doc, "x", b[2] + 1_900.0, n, now), doc) != null)
        assertNull(FriendMarks.at(point(doc, "x", b[2] + 2_100.0, n, now), doc))
    }

    @Test
    fun noFriendIsDrawnInTheColourOfMyOwnMarker() {
        val members = (0 until 300).map { Member("m$it", "x", null, false) }
        val mid = mid(doc)
        val ui = GroupUi(
            loaded = true, me = "me", group = GroupView("g", "g", "me", members, null),
            points = members.associate { it.id to point(doc, it.id, mid.first, mid.second, now) },
        )
        val fs = FriendMarks.of(ui, doc, now, null, "חבר") { "" }
        assertEquals(300, fs.size)
        assertTrue(fs.none { it.colour == app.skiin.map3d.MapColors.PRIMARY })
    }

    @Test
    fun aFriendWithNoNameIsStillShown() {
        val ui = group().let { it.copy(points = it.points + ("noa" to it.points.getValue("dana").copy(member = "noa"))) }
        val noa = FriendMarks.of(ui, doc, now, null, "חבר") { "" }.first { it.id == "noa" }
        assertEquals("חבר", noa.name)
    }

    companion object {
        /** The middle of the lines of [doc], site metres. */
        fun mid(doc: SiteDoc): Pair<Double, Double> = doc.bounds.let { (it[0] + it[2]) / 2.0 to (it[1] + it[3]) / 2.0 }

        /** A point of [member] at site metres [e], [n] of [doc]: the reverse of SiteDoc.east and north. */
        fun point(doc: SiteDoc, member: String, e: Double, n: Double, t: Long): Point {
            val lat = doc.originLat + n / 111_200.0
            val lon = doc.originLon + e / (111_320.0 * cos(Math.toRadians(doc.originLat)))
            return Point(member, lat, lon, null, t, "ski", doc.site)
        }
    }
}
