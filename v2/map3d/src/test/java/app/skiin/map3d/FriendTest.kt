package app.skiin.map3d

import app.skiin.map3d.avatar.AvatarViewRules
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class FriendTest {
    private fun f(id: String, dim: Boolean = false, marked: Boolean = false) = Friend(id, id, 0.0, 0.0, 0, dim = dim, marked = marked)

    @Test fun dimFriendsLieUnderTheOthersAndTheMarkedOneOnTop() {
        val order = Friend.drawOrder(listOf(f("marked", marked = true), f("a"), f("old", dim = true), f("b")))
        assertEquals(listOf("old", "a", "b", "marked"), order.map { it.id })
    }

    /** Spec 05: the skier's own marker carries the small round figure. It must hide the plain dot and stay in the white ring. */
    @Test fun mySmallFigureCoversTheDotAndStaysInsideTheWhiteRing() {
        assertTrue(AvatarViewRules.ME_FACE_DP >= Map3dRules.ME_DOT_DP)
        assertTrue(AvatarViewRules.ME_FACE_DP < Map3dRules.ME_RING_DP)
        // the view from above draws its white ring at 8 dp (app, map/TopMap.kt): white must show round the figure there too
        assertTrue(AvatarViewRules.ME_FACE_DP < 8f)
        // the light blue ring lies on the edge of the white one and inside the halo, and the figure is not under it
        assertTrue(AvatarViewRules.ME_FACE_EDGE_DP - AvatarViewRules.ME_FACE_EDGE_STROKE_DP / 2 >= AvatarViewRules.ME_FACE_DP)
        assertTrue(AvatarViewRules.ME_FACE_EDGE_DP + AvatarViewRules.ME_FACE_EDGE_STROKE_DP / 2 < Map3dRules.ME_HALO_DP)
        // my own figure is a little bigger than a friend's, as my marker is
        assertTrue(AvatarViewRules.ME_FACE_DP > AvatarViewRules.FRIEND_FACE_DP)
    }

    @Test fun aMarkedFriendIsOnTopEvenWhenDim() {
        val order = Friend.drawOrder(listOf(f("marked", dim = true, marked = true), f("a")))
        assertEquals(listOf("a", "marked"), order.map { it.id })
    }
}
