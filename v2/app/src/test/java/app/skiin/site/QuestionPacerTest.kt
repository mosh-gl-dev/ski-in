package app.skiin.site

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** The pacing of rule 18 and spec 11: 2 a day, 20 minutes apart, not in guidance or a descent, once per question. */
class QuestionPacerTest {
    private val t0 = 1_766_052_000_000L
    private val day = "2026-12-18"

    private fun q(id: String, closesIn: Long = 3_600_000L, now: Long = t0) =
        Question(id, "closed", "piste:run:7", emptyList(), "היית במסלול 7. הוא סגור?", listOf(Answer("yes", "כן")), now + closesIn, Condition())

    private fun QuestionPacer.free(q: Question, now: Long, today: String = day, on: Boolean = true, guidance: Boolean = false, still: Boolean = true) =
        blocked(q, now, today, on, guidance, still)

    @Test
    fun twoADayAtLeastTwentyMinutesApart() {
        val p = QuestionPacer()
        val a = q("a")
        assertNull(p.free(a, t0))
        p.shown(a, t0, day)
        // spec 11 acceptance: 10 (and 19) minutes after the first, a second is not shown; 21 (and 25) minutes after, it is
        assertEquals(Hold.GAP, p.free(q("b", now = t0 + 10 * 60_000L), t0 + 10 * 60_000L))
        assertEquals(Hold.GAP, p.free(q("b", now = t0 + 19 * 60_000L), t0 + 19 * 60_000L))
        val b = q("b", now = t0 + 21 * 60_000L)
        assertNull(p.free(b, t0 + 21 * 60_000L))
        p.shown(b, t0 + 21 * 60_000L, day)
        // a third the same day is never shown
        assertEquals(Hold.QUOTA, p.free(q("c", now = t0 + 3 * 3_600_000L), t0 + 3 * 3_600_000L))
        assertEquals(2, p.shownToday(day))
        // the next day starts again
        assertNull(p.free(q("d", now = t0 + 86_400_000L), t0 + 86_400_000L, "2026-12-19"))
    }

    @Test
    fun notWithTheSwitchOffInGuidanceOrInADescent() {
        val p = QuestionPacer()
        assertEquals(Hold.SWITCH_OFF, p.free(q("a"), t0, on = false))
        assertEquals(Hold.GUIDANCE, p.free(q("a"), t0, guidance = true))
        assertEquals(Hold.MOVING, p.free(q("a"), t0, still = false))
        // waiting in a descent does not use up the day
        assertEquals(0, p.shownToday(day))
    }

    @Test
    fun oneAnswerPerQuestionAndAClosedOneIsGone() {
        val p = QuestionPacer()
        p.finished("a", t0 + 3_600_000L)
        assertEquals(Hold.DONE, p.free(q("a"), t0))
        assertEquals(Hold.CLOSED, p.free(q("b", closesIn = -1L), t0))
        // dismissing with X does not count against the day (it was counted when shown)
        assertEquals(0, p.shownToday(day))
        val c = q("c")
        p.shown(c, t0, day)
        assertEquals(Hold.DONE, p.free(c, t0 + 30 * 60_000L))
    }

    @Test
    fun keptAcrossARestartAndForgottenADayAfterClosing() {
        val p = QuestionPacer()
        val a = q("a")
        p.shown(a, t0, day)
        p.finished("x", t0)
        val back = QuestionPacer.decode(p.encode())
        assertEquals(1, back.shownToday(day))
        assertEquals(Hold.DONE, back.free(a, t0 + 25 * 60_000L))
        assertEquals(Hold.GAP, back.free(q("b"), t0 + 5 * 60_000L))
        back.prune(t0 + 2 * 86_400_000L)
        assertNull(back.free(q("x", now = t0 + 2 * 86_400_000L), t0 + 2 * 86_400_000L, "2026-12-20"))
        assertEquals(0, QuestionPacer.decode("garbage").shownToday(day))
        assertEquals(0, QuestionPacer.decode(null).shownToday(day))
    }

    @Test
    fun shownIsNotAnsweredAcrossARestart() {
        // a notification was shown, the app's process died, and Android starts it again for the tap of an answer button:
        // the question was shown (it does not come back) but it still takes its one answer
        val p = QuestionPacer()
        val a = q("a")
        p.shown(a, t0, day)
        val back = QuestionPacer.decode(p.encode())
        assertEquals(Hold.DONE, back.free(a, t0 + 25 * 60_000L))
        assertEquals(false, back.isAnswered("a"))
        back.answered("a", a.closes)
        val again = QuestionPacer.decode(back.encode())
        assertEquals(true, again.isAnswered("a"))
        assertEquals(Hold.DONE, again.free(a, t0 + 25 * 60_000L))
        // what an older build wrote (three parts) is still read
        assertEquals(1, QuestionPacer.decode("$day|$t0|a=${a.closes}").shownToday(day))
        again.prune(a.closes + 2 * 86_400_000L)
        assertEquals(false, again.isAnswered("a"))
    }
}
