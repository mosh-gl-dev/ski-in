package app.skiin.community

import app.skiin.core.planner.ItemKind
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** "התרומות שלי" (spec 08): the server's list as read, the total, the pages, and what may be taken back. */
class MyItemsTest {
    // the shape of community.py `mine`; the items are made up
    private val body = """{"items":[
        {"id":"aaaaaaaaaaaaaaa4","site":"3e67d6a45d39","kind":"tip","name":"Waiting tip","detail":"d","price":null,"rating":null,
         "lat":null,"lon":null,"status":"review","points":0,"expect":20,"date":"2026-12-27","reason":null},
        {"id":"aaaaaaaaaaaaaaa3","site":"3e67d6a45d39","kind":"food","name":"Good hut","detail":"","price":25,"rating":4,
         "lat":47.0,"lon":10.3,"status":"approved","points":20,"expect":0,"date":"2026-12-26","reason":null},
        {"id":"aaaaaaaaaaaaaaa2","site":"3e67d6a45d39","kind":"tip","name":"Wrong tip","detail":"d","status":"rejected",
         "points":0,"expect":0,"date":"2026-12-25","reason":"מידע שגוי: the lift moved"},
        {"id":"aaaaaaaaaaaaaaa1","site":"3e67d6a45d39","kind":"photo","name":"A new kind","status":"approved","points":20},
        {"id":"aaaaaaaaaaaaaaa0","site":"3e67d6a45d39","kind":"tip","name":"Gone","status":"withdrawn","points":0},
        "not an item"]}"""

    private fun item(id: String, state: MyItemState, points: Int = 0, expect: Int = 0) =
        MyItem(id, "s", ItemKind.TIP, "n", "2026-12-27", state, points, expect, "")

    @Test
    fun readsTheServersList() {
        val items = MyItemsJson.items(body)
        // a kind or a state this version does not know is skipped, not fatal
        assertEquals(listOf("aaaaaaaaaaaaaaa4", "aaaaaaaaaaaaaaa3", "aaaaaaaaaaaaaaa2"), items.map { it.id })
        assertEquals(listOf(MyItemState.REVIEW, MyItemState.APPROVED, MyItemState.REJECTED), items.map { it.state })
        assertEquals(ItemKind.FOOD, items[1].kind)
        assertEquals("2026-12-26", items[1].date)
        // "תרומה שנדחתה מוצגת עם ... סיבת הדחייה"
        assertEquals("מידע שגוי: the lift moved", items[2].reason)
        assertEquals("", items[0].reason)
        assertEquals(20, items[0].expect)
        assertEquals(emptyList<MyItem>(), MyItemsJson.items("""{"items":null}"""))
        assertEquals(emptyList<MyItem>(), MyItemsJson.items("[]"))
    }

    /** An answer of a server that does not send the new fields yet still reads. */
    @Test
    fun anOlderAnswerHasNoReasonAndNoExpectedPoints() {
        val items = MyItemsJson.items("""{"items":[{"id":"a","site":"s","kind":"tip","name":"n","status":"rejected","points":0,"date":"2026-12-25"}]}""")
        assertEquals(1, items.size)
        assertEquals("", items[0].reason)
        assertEquals(0, items[0].expect)
    }

    /** A reason belongs to a rejected item only, whatever an answer carries. */
    @Test
    fun onlyARejectedItemHasAReason() {
        val items = MyItemsJson.items("""{"items":[{"id":"a","site":"s","kind":"tip","name":"n","status":"approved","points":20,"reason":"x"}]}""")
        assertEquals("", items[0].reason)
    }

    @Test
    fun theTotalIsTheApprovedPointsOnly() {
        // "סך הנקודות כולל רק תוכן שהשרת אישר"
        assertEquals(20, MyItemsRules.total(MyItemsJson.items(body)))
        val items = listOf(
            item("a", MyItemState.APPROVED, points = 20), item("b", MyItemState.APPROVED, points = 20),
            item("c", MyItemState.REVIEW, expect = 20), item("d", MyItemState.REJECTED), item("e", MyItemState.QUEUED),
            // points on a state that is not approved are not counted, whatever an answer says
            item("f", MyItemState.REVIEW, points = 20),
        )
        assertEquals(40, MyItemsRules.total(items))
        assertEquals(0, MyItemsRules.total(emptyList()))
    }

    @Test
    fun theNumberOfARow() {
        assertEquals(20, MyItemsRules.pointsShown(item("a", MyItemState.APPROVED, points = 20)))
        // "תוכן בבדיקה מוצג עם הנקודות הצפויות"; "תוכן שנדחה מוצג עם '0'"; waiting to be sent: "בלי נקודות"
        assertEquals(20, MyItemsRules.pointsShown(item("c", MyItemState.REVIEW, expect = 20)))
        assertEquals(0, MyItemsRules.pointsShown(item("d", MyItemState.REJECTED, points = 20)))
        assertNull(MyItemsRules.pointsShown(item("e", MyItemState.QUEUED)))
    }

    @Test
    fun twentyRowsAPage() {
        // "עם 25 תרומות מוצגות 20 שורות, וגלילה לסוף טוענת את 5 הנותרות"
        assertEquals(20, MyItemsRules.PAGE_ROWS)
        assertEquals(20, MyItemsRules.shown(25, pages = 1))
        assertTrue(MyItemsRules.more(25, pages = 1))
        assertEquals(25, MyItemsRules.shown(25, pages = 2))
        assertFalse(MyItemsRules.more(25, pages = 2))
        assertEquals(7, MyItemsRules.shown(7, pages = 1))
        assertFalse(MyItemsRules.more(20, pages = 1))
        assertEquals(0, MyItemsRules.shown(0, pages = 1))
        assertEquals(20, MyItemsRules.shown(25, pages = 0))
    }

    @Test
    fun onlyAnUndecidedItemIsTakenBack() {
        assertTrue(MyItemsRules.canWithdraw(item("a", MyItemState.REVIEW)))
        assertTrue(MyItemsRules.canWithdraw(item("q:1", MyItemState.QUEUED)))
        assertFalse(MyItemsRules.canWithdraw(item("b", MyItemState.APPROVED)))
        assertFalse(MyItemsRules.canWithdraw(item("c", MyItemState.REJECTED)))
    }

    @Test
    fun theQueueComesFirstAndATakenBackItemGoes() {
        val server = listOf(item("b", MyItemState.REVIEW), item("a", MyItemState.APPROVED, points = 20))
        val queued = listOf(item("q:2", MyItemState.QUEUED), item("q:1", MyItemState.QUEUED))
        val all = MyItemsRules.list(server, queued)
        assertEquals(listOf("q:2", "q:1", "b", "a"), all.map { it.id })
        assertEquals(listOf("q:2", "q:1", "a"), MyItemsRules.without(all, "b").map { it.id })
    }

    @Test
    fun theDayAsTheRowWritesIt() {
        assertEquals("27.12.2026", MyItemsRules.dateText("2026-12-27"))
        assertEquals("05.01.2027", MyItemsRules.dateText("2027-01-05"))
        assertEquals("", MyItemsRules.dateText(""))
        assertEquals("", MyItemsRules.dateText("yesterday"))
    }
}
