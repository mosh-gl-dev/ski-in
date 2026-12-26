package app.skiin.map3d

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Friends win over the names of places: no name is laid out under a friend's marker. */
class FriendPlatesTest {
    private val d = 2.75f

    @Test fun theRoomOfAFriendIsTheDotAndThePlateAboveIt() {
        val plates = FriendPlates()
        val textH = FriendPlate.textHeight(false, d)
        plates.add(500f, 800f, 60f, textH, false, d)
        assertEquals(1, plates.count)
        val r = plates.rects
        val half = 30f + Map3dRules.LABEL_PLATE_PAD_X_DP * d
        assertEquals(500f - half, r[0], 0.01f)
        assertEquals(500f + half, r[2], 0.01f)
        // down to the bottom of the dot, up to the top of the plate as drawFriend draws it
        assertEquals(800f + Map3dRules.FRIEND_EDGE_DP * d, r[3], 0.01f)
        val bottom = 800f - (Map3dRules.FRIEND_EDGE_DP + Map3dRules.LABEL_STEM_DP) * d
        assertEquals(bottom - textH - 2 * Map3dRules.LABEL_PLATE_PAD_Y_DP * d, r[1], 0.01f)
        // a line under the name makes the plate taller; the marked friend's amber ring is wider than a short name
        plates.add(500f, 800f, 2f, FriendPlate.textHeight(true, d), true, d)
        assertTrue(plates.rects[5] < r[1])
        assertEquals(500f + FriendPlate.dotRadius(true, d), plates.rects[6], 0.01f)
    }

    @Test fun aNameNearAFriendHitsAndOneFarAwayDoesNot() {
        val plates = FriendPlates()
        plates.add(500f, 800f, 60f, FriendPlate.textHeight(false, d), false, d)
        val gap = Map3dRules.LABEL_GAP_DP * d
        assertTrue(plates.hits(480f, 740f, 600f, 770f, gap))             // on the plate
        assertTrue(plates.hits(520f, 805f, 600f, 830f, gap))             // just under the dot, within the gap
        assertFalse(plates.hits(520f, 900f, 600f, 930f, gap))            // well below
        assertFalse(plates.hits(800f, 740f, 900f, 770f, gap))            // well to the side
        plates.clear()
        assertFalse(plates.hits(480f, 740f, 600f, 770f, gap))
        for (k in 0 until 50) plates.add(k * 400f, 100f, 40f, 30f, false, d)  // grows past its first size
        assertEquals(50, plates.count)
        assertTrue(plates.hits(49 * 400f - 5f, 60f, 49 * 400f + 5f, 70f, 0f))
    }

    @Test fun aReservedRectangleIsTakenWhateverStandsThere() {
        val layout = LabelLayout()
        assertTrue(layout.take(0f, 0f, 100f, 20f, 6f))
        layout.reserve(50f, 0f, 150f, 20f)                               // over the label: still kept
        assertFalse(layout.take(140f, 0f, 200f, 20f, 6f))                // the reserved room is taken
        assertTrue(layout.take(160f, 0f, 200f, 20f, 6f))
    }

    @Test fun aPlaceNameUnderAFriendIsNotShownAndComesBackWhenTheFriendMoves() {
        val doc = Fixtures.toyDoc
        val ground = Ground.around(Fixtures.hills, doc.bounds)
        val labels = Labels.of(doc, ground).filter { it.kind != LabelKind.RUN && it.kind != LabelKind.LIFT }
        val peak = labels.indexOfFirst { it.kind == LabelKind.PEAK }
        assertTrue(peak >= 0)
        val c = MapCamera()
        c.setViewport(1080, 2340)
        c.setGround(ground, doc.bounds)
        c.fit()
        c.lookAt(labels[peak].x, labels[peak].y, 2500.0)
        val widths = FloatArray(labels.size) { labels[it].text.length * 0.6f * LabelLayout.textSp(labels[it].kind) * d }
        val layout = LabelLayout()
        val plates = FriendPlates()
        fun shown(): Boolean {
            val n = layout.lay(c, labels, widths, d, plates)
            return (0 until n).any { layout.shown[it] == peak }
        }
        assertTrue("the peak shows with no friend", shown())

        val dana = Friend("dana", "Dana", labels[peak].x, labels[peak].y, 0)
        plates.place(c, listOf(dana), floatArrayOf(4 * 0.6f * Map3dRules.FRIEND_NAME_SP * d), d)
        assertEquals(1, plates.count)
        assertFalse("a friend on the peak hides its name", shown())

        // two kilometres away the name is free again
        val away = Friend("dana", "Dana", labels[peak].x - 2_000, labels[peak].y - 2_000, 0)
        plates.place(c, listOf(away), floatArrayOf(4 * 0.6f * Map3dRules.FRIEND_NAME_SP * d), d)
        assertTrue("the name comes back once the friend has moved", shown())
    }
}
