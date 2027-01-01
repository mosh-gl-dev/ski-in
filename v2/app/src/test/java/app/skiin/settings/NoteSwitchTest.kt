package app.skiin.settings

import app.skiin.R
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class NoteSwitchTest {
    @Test
    fun fiveSwitchesInTheOrderOfRule8() {
        // spec 10, rule 8: "מצב ההקלטה", "הודעות קבוצה וווקי-טוקי", "שאלות על מצב מסלול", "מפות", "עדכוני תוכנית השותפים"
        assertEquals(
            listOf(NoteSwitch.Rec, NoteSwitch.Group, NoteSwitch.Questions, NoteSwitch.Maps, NoteSwitch.Partners),
            NoteSwitch.entries.toList(),
        )
        assertTrue(NoteSwitch.DEFAULT_ON)
    }

    @Test
    fun keysChannelsAndKindsAreDistinct() {
        for (field in listOf<(NoteSwitch) -> Any>({ it.key }, { it.channel }, { it.kind }, { it.title })) {
            assertEquals(NoteSwitch.entries.size, NoteSwitch.entries.map(field).toSet().size)
        }
    }

    @Test
    fun shippedIdsStay() {
        // a channel or a key that was already on phones must keep its id: Android remembers a blocked channel by it,
        // and the questions switch was saved under this key before the notifications screen existed
        assertEquals("rec_state", NoteSwitch.Rec.channel)
        assertEquals("group", NoteSwitch.Group.channel)
        assertEquals("site_questions", NoteSwitch.Questions.channel)
        assertEquals("siteQuestions", NoteSwitch.Questions.key)
    }

    @Test
    fun theChannelHasTheNameOfItsSwitch() {
        // rule 8: "לכל מתג יש ערוץ התראות אחד באנדרואיד, באותו שם"; these are the strings the posters name their channels by
        assertEquals(R.string.note_channel_state, NoteSwitch.Rec.title)
        assertEquals(R.string.walkie_note_channel, NoteSwitch.Group.title)
        assertEquals(R.string.site_note_channel, NoteSwitch.Questions.title)
    }

    @Test
    fun onlyTheQuestionsHaveNoLineUnderTheName() {
        assertEquals(listOf(NoteSwitch.Questions), NoteSwitch.entries.filter { it.sub == null })
    }

    @Test
    fun kindsOnLeaveOutTheSwitchesThatAreOff() {
        assertEquals(listOf("rec", "group", "questions", "maps", "partners"), NoteSwitch.kindsOn { true })
        assertEquals(listOf("rec", "maps", "partners"), NoteSwitch.kindsOn { it != NoteSwitch.Group && it != NoteSwitch.Questions })
        assertEquals(emptyList<String>(), NoteSwitch.kindsOn { false })
    }

    @Test
    fun aNormalRowShowsTheSavedValueAndToggles() {
        for (saved in listOf(true, false)) {
            val r = NoteRow.of(saved, permission = true, channelBlocked = false)
            assertEquals(saved, r.checked)
            assertTrue(r.enabled)
            assertFalse(r.offInPhone)
            assertEquals(NoteTap.Toggle, r.tap)
        }
    }

    @Test
    fun aBlockedChannelShowsOffAndOpensTheChannel() {
        // spec 11: "מוצג כבוי עם הטקסט 'כבוי בהגדרות המכשיר', ולחיצה עליו פותחת את מסך הערוץ ... ואינה מדליקה אותו"
        val r = NoteRow.of(saved = true, permission = true, channelBlocked = true)
        assertFalse(r.checked)
        assertTrue(r.enabled)
        assertTrue(r.offInPhone)
        assertEquals(NoteTap.OpenChannel, r.tap)
    }

    @Test
    fun withoutThePermissionEverySwitchIsGrey() {
        // spec 11: "כל המתגים במסך ההתראות מוצגים אפורים", also one whose channel is blocked
        for (blocked in listOf(true, false)) {
            val r = NoteRow.of(saved = true, permission = false, channelBlocked = blocked)
            assertTrue(r.checked)
            assertFalse(r.enabled)
            assertFalse(r.offInPhone)
            assertEquals(NoteTap.Nothing, r.tap)
        }
    }

    @Test
    fun theSwitchesTheServerKnowsAsOff() {
        // the mark NoteSync keeps of the last set the server took: "account|kinds that are on"
        assertEquals(0, NoteSwitch.offIn("a1|rec,group,questions,maps,partners", "a1"))
        assertEquals(2, NoteSwitch.offIn("a1|rec,group,maps", "a1"))
        assertEquals(5, NoteSwitch.offIn("a1|", "a1"))
        // never told, or told for an account that is gone: the server keeps no switch as off
        assertEquals(0, NoteSwitch.offIn(null, "a1"))
        assertEquals(0, NoteSwitch.offIn("a0|rec", "a1"))
        assertEquals(0, NoteSwitch.offIn("a1|rec", null))
        // an account whose id only begins like another's is not that account
        assertEquals(0, NoteSwitch.offIn("a11|rec", "a1"))
    }
}
