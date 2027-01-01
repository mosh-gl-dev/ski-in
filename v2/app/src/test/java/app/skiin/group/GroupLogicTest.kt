package app.skiin.group

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class GroupLogicTest {
    @Test
    fun codeFromLinkOrMessage() {
        assertEquals("AB3XYZ", GroupRepo.codeOf("ab3xyz"))
        assertEquals("AB3XYZ", GroupRepo.codeOf("https://ski-in.app/j/AB3XYZ"))
        assertEquals("AB3XYZ", GroupRepo.codeOf("בוא לקבוצה “החבר׳ה” בסקי-אין. במסך הקבוצה: “יש לי קישור הזמנה”, ואז הקוד AB3XYZ"))
    }

    // ---- my name in the group's state (spec 05: a name saved in "הדמות שלי" shows everywhere at once)

    private fun ui(myName: String = "") = GroupUi(
        loaded = true, me = "me", myName = myName,
        group = GroupView("g", "החבר׳ה", "me", listOf(Member("me", myName, null, false), Member("dana", "דנה", listOf(1, 0, 2), false)), null),
    )

    @Test
    fun aSavedNameIsMyNameAndMyLineInTheGroupAtOnce() {
        val after = ui().named("יואב")
        assertEquals("יואב", after.myName)
        assertEquals(listOf("יואב", "דנה"), after.group!!.members.map { it.name })
        // nobody else changes, and nothing else of the view
        assertEquals(ui().group!!.members[1], after.group!!.members[1])
        assertEquals("me", after.me)
    }

    @Test
    fun aNameIsNeverTakenAwayAndWorksWithoutAGroup() {
        assertEquals(ui("יואב"), ui("יואב").named(""))
        assertEquals("יואב", GroupUi().named("יואב").myName)
        // before the phone knows which member is me, no line of the list is renamed
        val unknown = ui().copy(me = null).named("יואב")
        assertEquals(listOf("", "דנה"), unknown.group!!.members.map { it.name })
        assertEquals("יואב", unknown.myName)
    }

    @Test
    fun myNameAfterAnAnswerOfTheServer() {
        assertEquals("שרת", GroupUi.nameAfter("שרת", "", waiting = false))
        assertEquals("שרת", GroupUi.nameAfter("שרת", "טלפון", waiting = false))     // saved on another phone since
        assertEquals("טלפון", GroupUi.nameAfter("", "טלפון", waiting = false))      // the server has none
        assertEquals("טלפון", GroupUi.nameAfter("שרת", "טלפון", waiting = true))     // my save is still on its way
        assertEquals("שרת", GroupUi.nameAfter("שרת", "", waiting = true))           // a figure waits, no name was given
        assertEquals("", GroupUi.nameAfter("", "", waiting = true))
    }

    // ---- "מחק הכול": nothing of the erased person stays in the group's state or comes back into it

    @Test
    fun afterTheWipeTheErasedNameIsNotInTheGroupsState() {
        try {
            GroupRepo.nameIs("דנה")
            assertEquals("דנה", GroupRepo.state.value.myName)
            GroupRepo.reset()
            // as a phone that never had a name: the name question is asked, and no name is there to hand to a new account
            assertEquals(GroupUi(), GroupRepo.state.value)
            assertTrue(NameFirst.needed(GroupRepo.state.value.myName))
            assertEquals(NoNameStep.ASK, NameFirst.onNoName(GroupRepo.state.value.myName, pushed = false))
        } finally {
            GroupRepo.reset()
        }
    }

    @Test
    fun anAnswerOnItsWayDuringTheWipeIsDropped() {
        try {
            // a call that started before the wipe and comes back after it (GET /v1/me of the erased account)
            val before = GroupRepo.mark()
            GroupRepo.reset()
            var written = false
            GroupRepo.since(before) {
                written = true
                GroupRepo.nameIs("דנה")
            }
            assertFalse(written)
            assertEquals("", GroupRepo.state.value.myName)
            // a call made after the wipe (the new account's) is written as always
            val after = GroupRepo.mark()
            GroupRepo.since(after) { GroupRepo.nameIs("יואב") }
            assertEquals("יואב", GroupRepo.state.value.myName)
        } finally {
            GroupRepo.reset()
        }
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
