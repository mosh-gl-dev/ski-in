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
    fun aQueueThatWaitsForANameIsAnsweredOnceByTheScreenThatSentIt() {
        // nothing waits: nothing is done, whatever the phone knows
        assertEquals(QueueNameStep.NONE, NameFirst.forQueue(waits = false, nameOnPhone = "", pushed = false, asked = false))
        assertEquals(QueueNameStep.NONE, NameFirst.forQueue(waits = false, nameOnPhone = "דנה", pushed = false, asked = false))
        // no name on the phone: to "הדמות שלי", once; back without a name it is not opened a second time
        assertEquals(QueueNameStep.ASK, NameFirst.forQueue(waits = true, nameOnPhone = "", pushed = false, asked = false))
        assertEquals(QueueNameStep.NONE, NameFirst.forQueue(waits = true, nameOnPhone = "", pushed = false, asked = true))
        // back with a name: it is handed to the server without a second question, and once only
        assertEquals(QueueNameStep.PUSH, NameFirst.forQueue(waits = true, nameOnPhone = "דנה", pushed = false, asked = true))
        assertEquals(QueueNameStep.PUSH, NameFirst.forQueue(waits = true, nameOnPhone = "דנה", pushed = false, asked = false))
        assertEquals(QueueNameStep.NONE, NameFirst.forQueue(waits = true, nameOnPhone = "דנה", pushed = true, asked = true))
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
