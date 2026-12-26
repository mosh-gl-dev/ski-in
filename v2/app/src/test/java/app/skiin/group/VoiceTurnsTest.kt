package app.skiin.group

import app.skiin.core.Rules
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Rule 14 ("עדיפות שמע") between the guidance voice and the walkie-talkie, on a clock of our own. */
class VoiceTurnsTest {
    @Test
    fun aMessageWaitsForThePromptAndStartsWithinTwoSecondsOfItsEnd() {
        val b = TurnBook()
        assertEquals(0L, b.walkieWait(1_000))                      // nothing spoken: at once
        b.guidanceStarted(10_000)
        assertTrue(b.walkieWait(10_500) > 0)
        assertTrue(b.walkieWait(13_000) > 0)                       // a prompt is up to 5 s
        assertEquals(Turn.Guidance, b.turn(13_000))
        b.guidanceEnded(13_200)
        val wait = b.walkieWait(13_200)
        assertTrue(wait in 1..WalkieRules.AFTER_PROMPT_MAX_MS)
        // a message looking only every poll step still starts inside "השמעת הודעה קולית שהמתינה להנחיה"
        assertTrue(WalkieRules.AFTER_PROMPT_GAP_MS + WalkieRules.AFTER_PROMPT_POLL_MS <= WalkieRules.AFTER_PROMPT_MAX_MS)
        assertEquals(0L, b.walkieWait(13_200 + WalkieRules.AFTER_PROMPT_GAP_MS))
        assertEquals(Turn.None, b.turn(14_000))
    }

    @Test
    fun aPromptThatNeverReportsItsEndHoldsTheMessageNoLongerThanTheLimit() {
        val b = TurnBook()
        b.guidanceStarted(0)
        assertEquals(TurnBook.GUIDANCE_STUCK_MS, b.walkieWait(0))
        assertTrue(TurnBook.GUIDANCE_STUCK_MS >= Rules.NAV_PROMPT_MAX_MS)
        assertEquals(0L, b.walkieWait(TurnBook.GUIDANCE_STUCK_MS))
        assertFalse(b.guidanceSpeaking(TurnBook.GUIDANCE_STUCK_MS))
    }

    @Test
    fun aNewPromptInPlaceOfTheOldStartsTheCountAgain() {
        val b = TurnBook()
        b.guidanceStarted(0)
        b.guidanceStarted(4_000)
        assertTrue(b.guidanceSpeaking(TurnBook.GUIDANCE_STUCK_MS + 1_000))
        b.guidanceEnded(6_000)
        b.guidanceEnded(9_000)                                       // a second end report changes nothing
        assertEquals(0L, b.walkieWait(6_000 + WalkieRules.AFTER_PROMPT_GAP_MS))
    }

    @Test
    fun noGuidanceIsSpokenWhileTalkIsHeld() {
        val b = TurnBook()
        assertTrue(b.guidanceMaySpeak())
        assertTrue(b.hold(true))                                    // the hold begins: a prompt being spoken stops
        assertFalse(b.hold(true))                                   // still held: not a new beginning
        assertFalse(b.guidanceMaySpeak())
        assertEquals(Turn.Recording, b.turn(0))
        b.hold(false)
        assertTrue(b.guidanceMaySpeak())
    }

    @Test
    fun whoHasTheSound() {
        val b = TurnBook()
        b.walkie(true)
        assertEquals(Turn.Walkie, b.turn(0))
        b.guidanceStarted(100)                                       // the prompt comes first; the message pauses
        assertEquals(Turn.Guidance, b.turn(200))
        b.guidanceEnded(2_000)
        assertEquals(Turn.Walkie, b.turn(2_100))
        b.walkie(false)
        assertEquals(Turn.None, b.turn(2_200))
    }
}
