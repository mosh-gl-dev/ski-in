package app.skiin.map

import app.skiin.avatar.MyAvatar
import app.skiin.core.avatar.Avatar
import app.skiin.core.sitedoc.SiteDoc
import app.skiin.group.GroupUi
import app.skiin.group.GroupView
import app.skiin.group.Member
import app.skiin.group.Point
import app.skiin.group.avatarOf
import app.skiin.group.friendFaceOf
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

    /** Spec 05: my own marker on the map carries my figure; "בדמות הקטנה העגולה נראים רק מעיל, עור, קסדה ועדשה". */
    @Test
    fun myMarkerShowsTheFourColoursOfMyFigure() {
        val a = Avatar.DEFAULT
        val face = friendFaceOf(a)
        assertEquals(listOf(a.jacket.argb, a.helmet.argb, a.skin.argb, a.lens.argb), listOf(face.jacket, face.helmet, face.skin, face.lens))
        // a clear lens shows the skin behind the glass, as in the group's list, and not the glass's own tint
        val clear = a.copy(lens = app.skiin.core.avatar.Lens.Clear)
        assertEquals(clear.lensSeen(), friendFaceOf(clear).lens)
        assertFalse(clear.lens.argb == friendFaceOf(clear).lens)
        // before a figure was ever saved, the marker is the default figure, the one "הדמות שלי" opens with
        assertFalse(MyAvatar.saved)
        assertEquals(Avatar.DEFAULT, MyAvatar.avatar)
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
    fun aFriendIsDrawnAsTheirSmallRoundFigure() {
        // who, age, skin, helmet, lens, jacket, gloves, pants, skis: a figure Dana saved
        val saved = Avatar.fromCodes(listOf(1, 0, 2, 3, 1, 3, 4, 0, 0))!!
        val ui = group().let { g ->
            g.copy(group = g.group!!.copy(members = g.group!!.members.map { if (it.id == "dana") it.copy(avatar = saved.codes()) else it }))
        }
        val dana = FriendMarks.of(ui, doc, now, null, "חבר") { "" }.single()
        val face = dana.face!!
        assertEquals(saved.jacket.argb, face.jacket)
        assertEquals(saved.helmet.argb, face.helmet)
        assertEquals(saved.skin.argb, face.skin)
        assertEquals(saved.lensSeen(), face.lens)
        assertEquals(saved.jacket.argb, dana.colour)
    }

    @Test
    fun myOwnFigureIsTheDefaultUntilISaveOneAndIsDroppedByAReset() {
        val me = Member("me-${System.nanoTime()}", "משה", null, false)
        try {
            assertEquals(Avatar.DEFAULT, avatarOf(me))                // not known to be me: as any member who never chose
            MyAvatar.accountIs(me.id)
            assertEquals(Avatar.DEFAULT, avatarOf(me))                // me: the figure the editor opens with
            // a figure the server has for me (a new phone, before it is fetched) still comes first
            val kept = Avatar.DEFAULT.surprise()
            assertEquals(kept, avatarOf(me.copy(avatar = kept.codes())))
            MyAvatar.reset()                                          // "מחק הכול"
            assertNull(MyAvatar.account)
            assertFalse(MyAvatar.isMe(me.id))
            assertEquals(Avatar.DEFAULT, avatarOf(me))
            assertEquals("", MyAvatar.name)
            assertFalse(MyAvatar.saved)
            assertEquals(Avatar.DEFAULT, MyAvatar.avatar)
        } finally {
            MyAvatar.accountIs(null)
        }
    }

    @Test
    fun aMemberWhoNeverSavedAFigureIsTheDefaultFigureOnTheMapToo() {
        // spec 05: the default figure is the figure of whoever saved none; never one made up from the account id
        val friend = Member("never-${System.nanoTime()}", "דנה", null, false)
        assertEquals(Avatar.DEFAULT, avatarOf(friend))
        val face = friendFaceOf(friend)
        assertEquals(Avatar.DEFAULT.jacket.argb, face.jacket)
        assertEquals(Avatar.DEFAULT.helmet.argb, face.helmet)
        assertEquals(Avatar.DEFAULT.skin.argb, face.skin)
        assertEquals(Avatar.DEFAULT.lensSeen(), face.lens)
        // a value the server gave that no row knows falls to that row's default, not to a made-up figure
        assertEquals(Avatar.DEFAULT, avatarOf(friend.copy(avatar = emptyList())))
        val dana = FriendMarks.of(group(), doc, now, null, "חבר") { "" }.first { it.id == "dana" }
        assertEquals(Avatar.DEFAULT.jacket.argb, dana.face?.jacket)
        assertEquals(Avatar.DEFAULT.jacket.argb, dana.colour)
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
