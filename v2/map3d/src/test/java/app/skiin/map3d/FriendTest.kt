package app.skiin.map3d

import org.junit.Assert.assertEquals
import org.junit.Test

class FriendTest {
    private fun f(id: String, dim: Boolean = false, marked: Boolean = false) = Friend(id, id, 0.0, 0.0, 0, dim = dim, marked = marked)

    @Test fun dimFriendsLieUnderTheOthersAndTheMarkedOneOnTop() {
        val order = Friend.drawOrder(listOf(f("marked", marked = true), f("a"), f("old", dim = true), f("b")))
        assertEquals(listOf("old", "a", "b", "marked"), order.map { it.id })
    }

    @Test fun aMarkedFriendIsOnTopEvenWhenDim() {
        val order = Friend.drawOrder(listOf(f("marked", dim = true, marked = true), f("a")))
        assertEquals(listOf("a", "marked"), order.map { it.id })
    }
}
