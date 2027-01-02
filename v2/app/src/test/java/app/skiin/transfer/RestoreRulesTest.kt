package app.skiin.transfer

import app.skiin.core.transfer.MergeCount
import app.skiin.net.Api
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class RestoreRulesTest {
    @Test
    fun aPhoneWithoutAnAccountIsSentToTheIdentificationBeforeAnyCall() {
        // a new install that made no account yet
        assertEquals(RestoreStart.IDENTIFY, RestoreRules.before(parked = false, hasAccount = false))
        // the account moved to another phone
        assertEquals(RestoreStart.IDENTIFY, RestoreRules.before(parked = true, hasAccount = false))
        assertEquals(RestoreStart.IDENTIFY, RestoreRules.before(parked = true, hasAccount = true))
        assertEquals(RestoreStart.LOOK, RestoreRules.before(parked = false, hasAccount = true))
    }

    @Test
    fun aNewAccountWithNoBackupOpensTheIdentification() {
        // spec 10, rule 4: "שחזור מגיבוי פותח את זיהוי החשבון ואינו מוריד דבר"
        assertEquals(RestoreStart.IDENTIFY, RestoreRules.afterList(identified = false, backupDays = 0))
        // an account with a backup is looked at, identified or not
        assertEquals(RestoreStart.LOOK, RestoreRules.afterList(identified = false, backupDays = 3))
        assertEquals(RestoreStart.LOOK, RestoreRules.afterList(identified = true, backupDays = 3))
    }

    @Test
    fun anIdentifiedAccountWithNothingInTheBackupIsNotAskedForAgain() {
        // spec 11: "אחרי זיהוי שלא נמצאו בו ימים חסרים מוצג 'אין בגיבוי ימים שחסרים בטלפון'"
        assertEquals(RestoreStart.LOOK, RestoreRules.afterList(identified = true, backupDays = 0))
    }

    @Test
    fun theAccountIsIdentifiedOnlyWhileItIsTheOneTheMoveBrought() {
        assertTrue(RestoreRules.identified(movedIn = "a1", account = "a1"))
        // a new account was started since ("התחל חשבון חדש בטלפון הזה"), or the account moved on
        assertFalse(RestoreRules.identified(movedIn = "a1", account = "a2"))
        assertFalse(RestoreRules.identified(movedIn = "a1", account = null))
        // no move ever came to this phone
        assertFalse(RestoreRules.identified(movedIn = "", account = "a1"))
        assertFalse(RestoreRules.identified(movedIn = "", account = null))
    }

    @Test
    fun onlyTheFailureOfAMovedAccountCountsAsMoved() {
        assertTrue(RestoreRules.movedAway(401, Api.MOVED))
        assertFalse(RestoreRules.movedAway(401, "no_account"))
        assertFalse(RestoreRules.movedAway(0, Api.OFFLINE))
        assertFalse(RestoreRules.movedAway(403, Api.MOVED))
    }

    @Test
    fun afterAMoveTheDaysComeDownOnWifiAndAskOnMobileData() {
        assertEquals(AutoRestore.DOWNLOAD, RestoreRules.auto(due = true, missing = 3, wifi = true, asks = true))
        assertEquals(AutoRestore.DOWNLOAD, RestoreRules.auto(due = true, missing = 3, wifi = true, asks = false))
        // the question the restore already has: "להוריד בסלולר?"
        assertEquals(AutoRestore.ASK, RestoreRules.auto(due = true, missing = 3, wifi = false, asks = true))
        // nobody to ask (the app was just opened): it waits for Wi-Fi
        assertEquals(AutoRestore.WAIT, RestoreRules.auto(due = true, missing = 3, wifi = false, asks = false))
    }

    @Test
    fun aRestoreWithNothingMissingIsOverAndOneThatIsNotDueDoesNothing() {
        assertEquals(AutoRestore.OVER, RestoreRules.auto(due = true, missing = 0, wifi = false, asks = true))
        assertEquals(AutoRestore.OVER, RestoreRules.auto(due = true, missing = 0, wifi = true, asks = false))
        assertEquals(AutoRestore.NOTHING, RestoreRules.auto(due = false, missing = 3, wifi = true, asks = true))
        assertEquals(AutoRestore.NOTHING, RestoreRules.auto(due = false, missing = 0, wifi = true, asks = true))
    }

    @Test
    fun theLineAfterAMoveFollowsTheRestore() {
        assertEquals(RestoreSays.Checking, RestoreLineRules.says(TransferState(busy = Flow.Restore)))
        // "יום N מתוך M": the day being brought, never more than all of them
        assertEquals(RestoreSays.Coming(1, 5), RestoreLineRules.says(TransferState(busy = Flow.Restore, done = 0, of = 5)))
        assertEquals(RestoreSays.Coming(5, 5), RestoreLineRules.says(TransferState(busy = Flow.Restore, done = 5, of = 5)))
        assertEquals(RestoreSays.Reading, RestoreLineRules.says(TransferState(busy = Flow.Restore, done = 5, of = 5, reading = true)))
        assertEquals(RestoreSays.WaitsWifi(12), RestoreLineRules.says(TransferState(ask = Ask.Cellular(Flow.Restore, 12))))
        assertEquals(
            RestoreSays.Came(3, 0, 0),
            RestoreLineRules.says(TransferState(note = Note.Result(Flow.Restore, MergeCount(added = 3)))),
        )
    }

    @Test
    fun theLineSaysNothingOfAnotherFlow() {
        assertEquals(RestoreSays.Hint, RestoreLineRules.says(TransferState()))
        assertEquals(RestoreSays.Hint, RestoreLineRules.says(TransferState(busy = Flow.Sync, done = 1, of = 4)))
        assertEquals(RestoreSays.Hint, RestoreLineRules.says(TransferState(ask = Ask.Cellular(Flow.Sync, 12))))
        assertEquals(RestoreSays.Hint, RestoreLineRules.says(TransferState(note = Note.Result(Flow.Import, MergeCount(added = 3)))))
        assertEquals(RestoreSays.Hint, RestoreLineRules.says(TransferState(ask = Ask.Identify)))
    }

    @Test
    fun aRestoreThatKeepsFailingIsTriedOnceADayAndNeverGivenUp() {
        val day = RestoreRules.AUTO_AGAIN_MS
        // the first failures: tried again at every opening of the app on Wi-Fi
        assertTrue(RestoreRules.autoTries(fails = 0, sinceFailMs = 0))
        assertTrue(RestoreRules.autoTries(fails = RestoreRules.AUTO_TRIES - 1, sinceFailMs = 1_000))
        // after them: not at every opening, so the backup of the phone's own days is not held behind it
        assertFalse(RestoreRules.autoTries(fails = RestoreRules.AUTO_TRIES, sinceFailMs = 1_000))
        assertFalse(RestoreRules.autoTries(fails = 50, sinceFailMs = day - 1))
        // but once a day, for as long as it is due
        assertTrue(RestoreRules.autoTries(fails = RestoreRules.AUTO_TRIES, sinceFailMs = day))
        assertTrue(RestoreRules.autoTries(fails = 50, sinceFailMs = 3 * day))
        // the clock of the phone went back: not held forever
        assertTrue(RestoreRules.autoTries(fails = 50, sinceFailMs = -5_000))
    }

    @Test
    fun noSignalIsNotCountedAsAFailureOfTheRestore() {
        assertFalse(RestoreRules.autoFailCounts(0))
        // the server refused or broke, or the day could not be read or written on the phone
        assertTrue(RestoreRules.autoFailCounts(500))
        assertTrue(RestoreRules.autoFailCounts(401))
        assertTrue(RestoreRules.autoFailCounts(null))
    }

    @Test
    fun theUnansweredQuestionOfTheRestoreAfterAMoveGoesWithTheMoveScreen() {
        val asked = TransferState(ask = Ask.Cellular(Flow.Restore, 12))
        assertTrue(RestoreRules.dropsAsk(asked, auto = true))
        // "שחזר" on the transfer screen asked the same question: it is the person's own and stays
        assertFalse(RestoreRules.dropsAsk(asked, auto = false))
        // other questions and a flow that runs are never touched
        assertFalse(RestoreRules.dropsAsk(TransferState(ask = Ask.Cellular(Flow.Sync, 12)), auto = true))
        assertFalse(RestoreRules.dropsAsk(TransferState(ask = Ask.Restore(3, 1)), auto = true))
        assertFalse(RestoreRules.dropsAsk(TransferState(ask = Ask.Identify), auto = true))
        assertFalse(RestoreRules.dropsAsk(TransferState(busy = Flow.Restore, ask = Ask.Cellular(Flow.Restore, 12)), auto = true))
        assertFalse(RestoreRules.dropsAsk(TransferState(), auto = true))
    }

    @Test
    fun onlyTheVisitThatStartedTheRestoreLeavesForTheIdentification() {
        assertTrue(RestoreRules.leavesToIdentify(startedHere = true))
        // the answer of a check whose screen was closed before it came: "ייצוא" or "ייבוא" opened later stay put
        assertFalse(RestoreRules.leavesToIdentify(startedHere = false))
    }
}
