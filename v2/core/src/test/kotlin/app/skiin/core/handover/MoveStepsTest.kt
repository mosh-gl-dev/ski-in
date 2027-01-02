package app.skiin.core.handover

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MoveStepsTest {
    @Test
    fun aClaimIsKeptUntilTheServerSaysTheCodeIsOver() {
        assertEquals(ClaimStep.DONE, ClaimRules.after(200))
        // no answer: the server may have moved the account already
        assertEquals(ClaimStep.KEEP, ClaimRules.after(0))
        assertEquals(ClaimStep.KEEP, ClaimRules.after(500))
        assertEquals(ClaimStep.KEEP, ClaimRules.after(503))
        // a blocked network or a busy server did not look at the code
        assertEquals(ClaimStep.KEEP, ClaimRules.after(429))
        assertEquals(ClaimStep.KEEP, ClaimRules.after(408))
        assertEquals(ClaimStep.DROP, ClaimRules.after(404))
        assertEquals(ClaimStep.DROP, ClaimRules.after(410))
        assertEquals(ClaimStep.DROP, ClaimRules.after(400))
    }

    @Test
    fun theSecretIsHexTheServerTakes() {
        val s = ClaimRules.secret(ByteArray(ClaimRules.SECRET_BYTES) { (it * 9 - 128).toByte() })
        assertEquals(64, s.length)
        assertTrue(s.all { it in '0'..'9' || it in 'a'..'f' })
        assertTrue(ClaimRules.secretOk(s))
        assertEquals("00ff7f80", ClaimRules.secret(byteArrayOf(0, -1, 127, -128)))
        assertFalse(ClaimRules.secretOk("short"))
        assertFalse(ClaimRules.secretOk(null))
        assertFalse(ClaimRules.secretOk("with a space 0123456789"))
        assertFalse(ClaimRules.secretOk("x".repeat(129)))
    }

    @Test
    fun aKeyTheServerDoesNotKnowMakesANewAccountOnlyWhenItDidNotMove() {
        assertEquals(LostKeyStep.MOVED, LostKeyRules.step(true))
        assertEquals(LostKeyStep.NO_ANSWER, LostKeyRules.step(null))
        assertEquals(LostKeyStep.NEW_ACCOUNT, LostKeyRules.step(false))
    }

    @Test
    fun aParkedPhoneMakesNoAccountByItself() {
        // a new install
        assertTrue(LostKeyRules.mayMake(null, "https://s.example"))
        assertTrue(LostKeyRules.mayMake("", "https://s.example"))
        assertFalse(LostKeyRules.mayMake("https://s.example", "https://s.example"))
        // the app was pointed at another server: the account that moved was not on it
        assertTrue(LostKeyRules.mayMake("https://s.example", "https://other.example"))
    }

    @Test
    fun aPhoneThatHoldsAnotherAccountKeepsItsGroupAndBackup() {
        assertTrue(LostKeyRules.leaves(removed = true, hasKey = false))
        assertTrue(LostKeyRules.leaves(removed = false, hasKey = false))
        assertFalse(LostKeyRules.leaves(removed = false, hasKey = true))
    }

    @Test
    fun aLinkWaitsTenMinutesAtMost() {
        val t = 1_800_000_000_000L
        assertTrue(MoveLinkRules.fresh(t, t))
        assertTrue(MoveLinkRules.fresh(t, t + MoveCode.VALID_MS - 1))
        assertFalse(MoveLinkRules.fresh(t, t + MoveCode.VALID_MS))
        // the clock was set back meanwhile
        assertFalse(MoveLinkRules.fresh(t, t - 1))
        assertFalse(MoveLinkRules.fresh(0, t))
    }
}
