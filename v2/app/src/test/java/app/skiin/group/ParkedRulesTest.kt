package app.skiin.group

import app.skiin.net.Api
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ParkedRulesTest {
    @Test
    fun theLineOfAPhoneWhoseAccountMovedStopsInsteadOfGoingRound() {
        assertEquals(LineStep.STOP, ParkedRules.afterFail(401, Api.MOVED))
    }

    @Test
    fun withoutAnAnswerTheLineIsOfflineAndTriesAgain() {
        assertEquals(LineStep.RETRY_OFFLINE, ParkedRules.afterFail(0, Api.OFFLINE))
        // a failure that is not a refusal of the server (a broken answer, a closed socket)
        assertEquals(LineStep.RETRY_OFFLINE, ParkedRules.afterFail(null, null))
    }

    @Test
    fun anyOtherRefusalIsTriedAgainQuietly() {
        assertEquals(LineStep.RETRY, ParkedRules.afterFail(500, "server"))
        assertEquals(LineStep.RETRY, ParkedRules.afterFail(404, "no_group"))
        // a key the server forgot is not a move: the next call makes the account anew
        assertEquals(LineStep.RETRY, ParkedRules.afterFail(401, "no_account"))
        assertEquals(LineStep.RETRY, ParkedRules.afterFail(403, Api.MOVED))
    }

    @Test
    fun onlyTheCodeOfTheMoveWithItsStatusCountsAsMoved() {
        assertTrue(ParkedRules.moved(401, Api.MOVED))
        assertFalse(ParkedRules.moved(401, ""))
        assertFalse(ParkedRules.moved(0, Api.MOVED))
    }

    @Test
    fun aNewAccountIsAskedForOnlyOnAPhoneWhoseAccountMoved() {
        assertTrue(ParkedRules.asksFirst(parked = true))
        assertFalse(ParkedRules.asksFirst(parked = false))
    }
}
