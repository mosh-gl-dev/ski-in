package app.skiin.onboard

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class HaveAccountTest {
    @After
    fun forget() {
        HaveAccount.asked = false
    }

    @Test
    fun theLinkLeadsToTheMoveOnlyThroughTheSavedConsent() {
        assertEquals(FirstRunNext.MOVE_IN, HaveAccount.afterConsent(asked = true, consentSaved = true))
        // nothing is sent to the server before the privacy screen was confirmed (spec 02)
        assertEquals(FirstRunNext.PERMISSIONS, HaveAccount.afterConsent(asked = true, consentSaved = false))
    }

    @Test
    fun withoutTheLinkTheFirstRunGoesOnToThePermissions() {
        assertEquals(FirstRunNext.PERMISSIONS, HaveAccount.afterConsent(asked = false, consentSaved = true))
        assertEquals(FirstRunNext.PERMISSIONS, HaveAccount.afterConsent(asked = false, consentSaved = false))
    }

    @Test
    fun theLinkIsRememberedUntilTheOrdinaryWayIsTakenOrTheAccountMoved() {
        assertFalse(HaveAccount.asked)
        HaveAccount.linkTapped()
        assertTrue(HaveAccount.asked)
        // back from the move without an account, and on with "ממשיכים"
        HaveAccount.nextTapped()
        assertFalse(HaveAccount.asked)
        HaveAccount.linkTapped()
        HaveAccount.moved()
        assertFalse(HaveAccount.asked)
    }
}
