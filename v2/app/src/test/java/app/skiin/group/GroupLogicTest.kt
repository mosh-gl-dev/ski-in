package app.skiin.group

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Test

class GroupLogicTest {
    @Test
    fun codeFromLinkOrMessage() {
        assertEquals("AB3XYZ", GroupRepo.codeOf("ab3xyz"))
        assertEquals("AB3XYZ", GroupRepo.codeOf("https://ski-in.app/j/AB3XYZ"))
        assertEquals("AB3XYZ", GroupRepo.codeOf("בוא לקבוצה “החבר׳ה” בסקי-אין. במסך הקבוצה: “יש לי קישור הזמנה”, ואז הקוד AB3XYZ"))
    }

    private fun feed(tr: Trend, rate: Double, speed: Float) {
        for (i in 0..30) tr.add(i * 1000L, 2000 + rate * i, speed)
    }

    @Test
    fun doingFromHeight() {
        assertEquals("lift", Trend().also { feed(it, 3.0, 5f) }.doing())
        assertEquals("ski", Trend().also { feed(it, -2.5, 9f) }.doing())
        assertEquals("stand", Trend().also { feed(it, 0.0, 0.2f) }.doing())
        assertEquals("unknown", Trend().also { feed(it, 0.1, 3f) }.doing())
    }

    @Test
    fun listOrder() {
        val me = MyPlace(47.0, 10.3, atSite = true, recording = true)
        val far = Member("a", "Zoe", null, false)
        val near = Member("b", "Yael", null, false)
        val off = Member("c", "Adam", null, false)
        val hid = Member("d", "Beni", null, true)
        val pts = mapOf(
            "a" to Point("a", 47.02, 10.3, null, 0, "ski", "s"),
            "b" to Point("b", 47.001, 10.3, null, 0, "lift", "s"),
        )
        assertEquals(listOf("b", "a", "c", "d"), sortMembers(listOf(hid, off, far, near), pts, me, 0).map { it.id })
    }

    @Test
    fun distance() {
        assertEquals(111_195.0, metres(47.0, 10.0, 48.0, 10.0), 50.0)
    }

    @Test
    fun sameFaceEverywhere() {
        val m = Member("93aca652f3ab7264", "x", null, false)
        assertEquals(faceOf(m), faceOf(m.copy(name = "y")))
    }

    @Test
    fun noFriendLooksLikeMyOwnMarker() {
        // a friend's dot on the map is their jacket; the light blue is my own marker's
        for (v in 0 until 64) {
            val chosen = faceOf(Member("x", "x", List(9) { v }, false))
            assertNotEquals(app.skiin.ui.Ink.Primary, chosen.jacket)
        }
        for (k in 0 until 2_000) assertNotEquals(app.skiin.ui.Ink.Primary, faceOf(Member("id$k", "x", null, false)).jacket)
    }
}
