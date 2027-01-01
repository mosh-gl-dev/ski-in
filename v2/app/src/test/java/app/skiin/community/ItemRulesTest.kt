package app.skiin.community

import app.skiin.core.planner.AddDraft
import app.skiin.core.planner.AddError
import app.skiin.core.planner.AddField
import app.skiin.core.planner.AddRules
import app.skiin.core.planner.ItemKind
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** The text of an item as the server counts it (community.py `_clean`, `_text`), and what the queue does on a refusal. */
class ItemRulesTest {
    @Test
    fun aNameIsCountedWithSingleSpaces() {
        assertEquals("Alpen Haus", ItemRules.clean("  Alpen \t  Haus\u00A0 "))
        assertEquals("a b", ItemRules.clean("a\u0085\u2028b"))
        assertEquals("", ItemRules.clean(" \n "))
    }

    @Test
    fun freeTextKeepsItsLinesButNotRunsOfEmptyOnes() {
        assertEquals("one two\n\nthree", ItemRules.text("\n one   two \r\n\n\n  \nthree\n\n"))
        assertEquals("", ItemRules.text("  \n \n"))
    }

    /** "כדאי  לבוא" is 10 characters as typed and 9 for the server: the form must not let it into the queue. */
    @Test
    fun theFormCountsAsTheServerDoes() {
        val tip = AddDraft("s", ItemKind.TIP, name = "Morning", detail = "כדאי  לבוא")
        assertNull(AddRules.errors(tip)[AddField.DETAIL])                       // the raw text passes the phone's count
        assertEquals(AddError.DETAIL_LENGTH, AddRules.errors(ItemRules.normal(tip))[AddField.DETAIL])
        val ok = ItemRules.normal(tip.copy(detail = " כדאי  לבוא  מוקדם "))
        assertEquals("כדאי לבוא מוקדם", ok.detail)
        assertNull(AddRules.errors(ok)[AddField.DETAIL])
        // a title that is long enough only by its run of spaces
        assertEquals(AddError.TITLE_LENGTH, AddRules.errors(ItemRules.normal(tip.copy(name = "a    ")))[AddField.NAME])
        assertNull(AddRules.errors(ItemRules.normal(tip.copy(name = "a  b")))[AddField.NAME])
    }

    @Test
    fun whatAFailedTryOfTheQueueMeans() {
        assertEquals(QueueStep.STOP, ItemRules.afterFail(0, ""))
        assertEquals(QueueStep.STOP, ItemRules.afterFail(503, "server"))
        assertEquals(QueueStep.KEEP_FOR_NAME, ItemRules.afterFail(409, "no_name"))
        assertEquals(QueueStep.KEEP, ItemRules.afterFail(429, "items_full"))
        assertEquals(QueueStep.REFUSED, ItemRules.afterFail(400, "bad_detail"))
        assertEquals(QueueStep.REFUSED, ItemRules.afterFail(404, "no_item"))
    }
}
