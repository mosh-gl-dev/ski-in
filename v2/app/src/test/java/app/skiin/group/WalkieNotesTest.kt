package app.skiin.group

import app.skiin.group.WalkieRules.Arrival
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** What a new message does on arrival (spec 05, rule 14) and when it is told by a notification (rule 8). */
class WalkieNotesTest {
    private fun arrival(
        ageMs: Long = 5_000, cameWhileClosed: Boolean = false, walkieOn: Boolean = true, talking: Boolean = false,
        hearingIncoming: Boolean = false, silent: Boolean = false, inCall: Boolean = false,
    ) = WalkieRules.arrival(ageMs, cameWhileClosed, walkieOn, talking, hearingIncoming, silent, inCall)

    @Test
    fun aFreshMessagePlaysByItself() {
        assertEquals(Arrival.Play, arrival())
        assertEquals(Arrival.Play, arrival(ageMs = WalkieRules.AUTOPLAY_MAX_AGE_MS))
    }

    @Test
    fun overTwoMinutesOrFromBeforeTheAppRanItStaysForTheStrip() {
        assertEquals(Arrival.Keep, arrival(ageMs = WalkieRules.AUTOPLAY_MAX_AGE_MS + 1))
        assertEquals(Arrival.Keep, arrival(cameWhileClosed = true))
        assertEquals(Arrival.Keep, arrival(ageMs = WalkieRules.AUTOPLAY_MAX_AGE_MS + 1, silent = true))   // no vibration either
    }

    @Test
    fun silentPhoneVibratesOnceCallPlaysNothing() {
        assertEquals(Arrival.Buzz, arrival(silent = true))
        assertEquals(Arrival.Buzz, arrival(silent = true, inCall = true))
        assertEquals(Arrival.Keep, arrival(inCall = true))
    }

    @Test
    fun whileTalkingOrSwitchedOffItIsKept() {
        assertEquals(Arrival.Keep, arrival(talking = true))
        assertEquals(Arrival.Keep, arrival(walkieOn = false))
    }

    @Test
    fun twoMessagesTogetherPlayOneAfterTheOther() {
        // rule 14: "שתי הודעות קוליות שמגיעות יחד מושמעות זו אחרי זו לפי סדר ההגעה"
        assertEquals(Arrival.Next, arrival(hearingIncoming = true))
        // the phone's own conditions still come first
        assertEquals(Arrival.Buzz, arrival(hearingIncoming = true, silent = true))
        assertEquals(Arrival.Keep, arrival(hearingIncoming = true, inCall = true))
        assertEquals(Arrival.Keep, arrival(hearingIncoming = true, ageMs = WalkieRules.AUTOPLAY_MAX_AGE_MS + 1))
        // it will be heard: its notification makes no sound of its own
        assertFalse(WalkieRules.notificationAlerts(Arrival.Next, inCall = false))
    }

    @Test
    fun theNotificationComesOnlyWhenTheAppIsNotOnScreen() {
        assertTrue(WalkieRules.notifies(mine = false, walkieOn = true, appOnScreen = false))
        assertFalse(WalkieRules.notifies(mine = false, walkieOn = true, appOnScreen = true))
        assertFalse(WalkieRules.notifies(mine = true, walkieOn = true, appOnScreen = false))
        assertFalse(WalkieRules.notifies(mine = false, walkieOn = false, appOnScreen = false))
    }

    @Test
    fun theNotificationMakesNoSoundOverTheMessageOrAfterTheOneVibration() {
        assertFalse(WalkieRules.notificationAlerts(Arrival.Play, inCall = false))
        assertFalse(WalkieRules.notificationAlerts(Arrival.Buzz, inCall = false))
        assertTrue(WalkieRules.notificationAlerts(Arrival.Keep, inCall = false))
        assertFalse(WalkieRules.notificationAlerts(Arrival.Keep, inCall = true))
    }

    @Test
    fun aMaqafBeforeANameInOtherLetters() {
        assertTrue(WalkieRules.hebrewStart("דנה"))
        assertTrue(WalkieRules.hebrewStart("  יוסי 2"))
        assertFalse(WalkieRules.hebrewStart("Dana"))
        assertFalse(WalkieRules.hebrewStart("7up"))
        assertFalse(WalkieRules.hebrewStart(""))
    }
}
