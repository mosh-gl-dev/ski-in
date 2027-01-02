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
        // a server that does not count the terms and the plans (no `terms`, no `plans` in its answer): the rows
        // say where they are, with no count
        val s = base.copy(more = StoredMore(termsOnPhone = true, plansOnPhone = 3))
        assertEquals(StoredRow(StoredKind.TERMS, StoredSay.PHONE_ONLY), row(s, StoredKind.TERMS))
        assertEquals(StoredRow(StoredKind.PLANS, StoredSay.PHONE_ONLY), row(s, StoredKind.PLANS))
        assertEquals(StoredSay.NO, row(base, StoredKind.TERMS)!!.say)
        assertEquals(StoredSay.NO, row(base, StoredKind.PLANS)!!.say)
    }

    @Test
    fun theTermsAndThePlansAreWhatTheServerHolds() {
        // `terms` 1 and `plans` 3 of GET /v1/me/stored: "יש" and the count, whatever the phone has
        val s = base.copy(terms = 1, plans = 3, more = StoredMore(termsOnPhone = true, plansOnPhone = 5))
        assertEquals(StoredRow(StoredKind.TERMS, StoredSay.YES), row(s, StoredKind.TERMS))
        assertEquals(StoredRow(StoredKind.PLANS, StoredSay.COUNT, 3), row(s, StoredKind.PLANS))
        // accepted and saved on the phone, not sent yet: the server holds none, and the rows say where they are
        val waiting = base.copy(terms = 0, plans = 0, more = StoredMore(termsOnPhone = true, plansOnPhone = 2))
        assertEquals(StoredSay.PHONE_ONLY, row(waiting, StoredKind.TERMS)!!.say)
        assertEquals(StoredSay.PHONE_ONLY, row(waiting, StoredKind.PLANS)!!.say)
        // nothing anywhere
        val none = base.copy(terms = 0, plans = 0)
        assertEquals(StoredSay.NO, row(none, StoredKind.TERMS)!!.say)
        assertEquals(StoredSay.NO, row(none, StoredKind.PLANS)!!.say)
        // one row a kind still: no row of its own for the shared pages
        assertEquals(1, StoredRules.rows(s).count { it.kind == StoredKind.PLANS })
    }

    @Test
    fun aCountTheServerDoesNotGiveIsUnknown() {
        assertNull(StoredRules.count(has = false, value = 0))
        assertEquals(0, StoredRules.count(has = true, value = 0))
        assertEquals(4, StoredRules.count(has = true, value = 4))
    }

    @Test
    fun theTermsGoOnceForEachAccountAndVersion() {
        val sent = TermsSyncRules.mark("acc1", 1)
        assertTrue(TermsSyncRules.due("acc1", parked = false, version = 1, acceptedMs = 5, sent = null))
        assertFalse(TermsSyncRules.due("acc1", parked = false, version = 1, acceptedMs = 5, sent = sent))
        // a newer version of the document, or another account on the phone: sent again
        assertTrue(TermsSyncRules.due("acc1", parked = false, version = 2, acceptedMs = 5, sent = sent))
        assertTrue(TermsSyncRules.due("acc2", parked = false, version = 1, acceptedMs = 5, sent = sent))
        // no account is made for it, nothing goes from a phone whose account moved, nor before the consent
        assertFalse(TermsSyncRules.due(null, parked = false, version = 1, acceptedMs = 5, sent = null))
        assertFalse(TermsSyncRules.due("acc1", parked = true, version = 1, acceptedMs = 5, sent = null))
        assertFalse(TermsSyncRules.due("acc1", parked = false, version = 1, acceptedMs = 0, sent = null))
        assertFalse(TermsSyncRules.due("acc1", parked = false, version = 0, acceptedMs = 5, sent = null))
        // the note on the phone does not hold the account id
        assertFalse(sent.contains("acc1"))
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
