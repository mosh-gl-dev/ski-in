package app.skiin.account

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** "מה שמור עליי בשרת" (spec 11): every kind the spec names, each with its amount, and nothing guessed. */
class StoredRulesTest {
    private val base = Stored(name = 1, avatar = 0, group = 1, backupDays = 14, proposals = 2, points = 3, push = 0)

    private fun row(s: Stored, k: StoredKind) = StoredRules.rows(s).firstOrNull { it.kind == k }

    @Test
    fun theCountsOfTheServerKeepTheirRows() {
        assertEquals(StoredRow(StoredKind.ALWAYS, StoredSay.ALWAYS), row(base, StoredKind.ALWAYS))
        assertEquals(StoredSay.YES, row(base, StoredKind.NAME)!!.say)
        assertEquals(StoredSay.NO, row(base, StoredKind.AVATAR)!!.say)
        assertEquals(StoredSay.YES, row(base, StoredKind.GROUP)!!.say)
        assertEquals(StoredRow(StoredKind.DAYS, StoredSay.COUNT, 14), row(base, StoredKind.DAYS))
        assertEquals(StoredRow(StoredKind.PROPOSALS, StoredSay.COUNT, 2), row(base, StoredKind.PROPOSALS))
        assertEquals(StoredRow(StoredKind.POINTS, StoredSay.COUNT, 3), row(base, StoredKind.POINTS))
        assertEquals(StoredSay.NO, row(base, StoredKind.PUSH)!!.say)
    }

    @Test
    fun theKindsThatWereMissingAreListed() {
        val s = base.copy(more = StoredMore(items = 4, hidden = true, walkie = false, notesOff = 2, termsOnPhone = true, plansOnPhone = 3))
        val rows = StoredRules.rows(s)
        // one row a kind, in the order of the spec's list
        assertEquals(StoredKind.entries.toList(), rows.map { it.kind })
        assertEquals(StoredRow(StoredKind.ITEMS, StoredSay.COUNT, 4), row(s, StoredKind.ITEMS))
        assertEquals(StoredSay.YES, row(s, StoredKind.LANGUAGE)!!.say)
        assertEquals(StoredSay.ON, row(s, StoredKind.HIDE)!!.say)
        assertEquals(StoredSay.OFF, row(s, StoredKind.WALKIE)!!.say)
        assertEquals(StoredRow(StoredKind.NOTES_OFF, StoredSay.COUNT, 2), row(s, StoredKind.NOTES_OFF))
    }

    @Test
    fun whatOnlyThePhoneKeepsIsNeverShownAsOnTheServer() {
        // the terms acceptance and the trip plans are not sent in this version: the rows say so, with no count
        val s = base.copy(more = StoredMore(termsOnPhone = true, plansOnPhone = 3))
        assertEquals(StoredRow(StoredKind.TERMS, StoredSay.PHONE_ONLY), row(s, StoredKind.TERMS))
        assertEquals(StoredRow(StoredKind.PLANS, StoredSay.PHONE_ONLY), row(s, StoredKind.PLANS))
        assertEquals(StoredSay.NO, row(base, StoredKind.TERMS)!!.say)
        assertEquals(StoredSay.NO, row(base, StoredKind.PLANS)!!.say)
    }

    @Test
    fun whatNobodyCouldTellIsLeftOut() {
        // no answer of `GET /v1/me` and no list of my items: no row, instead of "off" or 0
        val kinds = StoredRules.rows(base).map { it.kind }
        assertFalse(StoredKind.ITEMS in kinds)
        assertFalse(StoredKind.HIDE in kinds)
        assertFalse(StoredKind.WALKIE in kinds)
        assertTrue(StoredKind.NOTES_OFF in kinds)
        assertEquals(0, row(base, StoredKind.NOTES_OFF)!!.count)
    }

    @Test
    fun itemsStillInThePhonesQueueAreNotOnTheServer() {
        assertEquals(2, StoredRules.serverItems(listOf(true, false, false), known = true))
        assertEquals(0, StoredRules.serverItems(emptyList(), known = true))
        assertEquals(0, StoredRules.serverItems(listOf(true), known = true))
        // neither the server nor a kept copy: unknown, not zero
        assertNull(StoredRules.serverItems(listOf(true), known = false))
        assertNull(StoredRules.serverItems(null, known = true))
    }
}
