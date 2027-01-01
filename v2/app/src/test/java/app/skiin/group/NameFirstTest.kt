package app.skiin.group

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Spec 10, rule 2: a display name before a group and before the first contribution, then back to the action. */
class NameFirstTest {
    @Test
    fun anActionWaitsForANameOnlyWhenThereIsNone() {
        assertTrue(NameFirst.needed(""))
        assertFalse(NameFirst.needed("דנה"))
    }

    @Test
    fun afterTheNameWasSavedTheCutActionGoesOn() {
        assertEquals(NameFor.CreateGroup, NameFirst.resume(NameFor.CreateGroup.key, "דנה"))
        assertEquals(NameFor.JoinGroup, NameFirst.resume(NameFor.JoinGroup.key, "דנה"))
        assertEquals(NameFor.Send, NameFirst.resume(NameFor.Send.key, "דנה"))
        assertEquals(NameFor.Resend, NameFirst.resume(NameFor.Resend.key, "דנה"))
    }

    @Test
    fun comingBackWithoutANameGoesOnWithNothing() {
        for (f in NameFor.entries) assertNull(NameFirst.resume(f.key, ""))
    }

    @Test
    fun aScreenThatWasNotLeftForANameHasNothingToGoOnWith() {
        assertNull(NameFirst.resume(null, "דנה"))
        assertNull(NameFirst.resume("something else", "דנה"))
    }

    @Test
    fun everyActionHasItsOwnKey() {
        assertEquals(NameFor.entries.size, NameFor.entries.map { it.key }.toSet().size)
        for (f in NameFor.entries) assertEquals(f, NameFor.of(f.key))
    }

    @Test
    fun aRefusalForTheNameAsksOnlyWhenThePhoneHasNoneAndNeverGoesRound() {
        assertEquals(NoNameStep.ASK, NameFirst.onNoName("", pushed = false))
        // the phone has the name and the server not yet (the save is still on its way): no second question
        assertEquals(NoNameStep.PUSH, NameFirst.onNoName("דנה", pushed = false))
        assertEquals(NoNameStep.FAIL, NameFirst.onNoName("דנה", pushed = true))
        assertEquals(NoNameStep.FAIL, NameFirst.onNoName("", pushed = true))
    }
}
