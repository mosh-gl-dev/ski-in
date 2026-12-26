package app.skiin.site

import app.skiin.site.Ischgl.NOW
import app.skiin.site.Ischgl.doc
import app.skiin.site.Ischgl.heights
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.hypot

/**
 * Rule 18 and spec 12 ("איך שוקלים תשובות") on the phone: whether a question of the server concerns this skier and
 * with what weight, from made-up positions on the Ischgl map.
 */
class QuestionCheckTest {
    private val run = doc.runs.first { it.id == "run:1" }
    private val lift = doc.lifts.first { it.id == "lift:a1" }
    private val runLine = Ischgl.chain(run.lines)
    private val entry = Geometry.ofRun(run, heights)!!.point!!
    private val bottom = Geometry.ofLift(lift, heights)!!.point!!

    private fun closedRun(leads: List<String> = emptyList()) = Question(
        "q1", "closed", "piste:run:1", emptyList(), "‏היית במסלול 1. הוא סגור?",
        listOf(Answer("yes", "כן"), Answer("no", "לא"), Answer("unknown", "לא יודע")), NOW + 3_600_000L,
        Condition(30, false, 300.0, 50.0, leads, "entry_50", "near_300"),
    )

    private fun closedLift() = Question(
        "q2", "closed", "lift:lift:a1", emptyList(), "היית ליד רכבל Silvrettabahn. הוא סגור?",
        listOf(Answer("yes", "כן"), Answer("no", "לא"), Answer("unknown", "לא יודע")), NOW + 3_600_000L,
        Condition(30, false, 300.0, 50.0, emptyList(), "station_50", "near_300"),
    )

    private fun color() = Question(
        "q3", "color", "piste:run:1", emptyList(), "באיזה צבע מסומן מסלול 1 בשילוט?",
        listOf(Answer("blue", "כחול"), Answer("red", "אדום"), Answer("black", "שחור"), Answer("unknown", "לא יודע")), NOW + 3_600_000L,
        Condition(30, true, 300.0, 50.0, emptyList(), "ran_on", null),
    )

    /** A way that is not on the map: 600 m straight, 1.5 km east of run 1's entry. */
    private val wayXy = doubleArrayOf(entry[0] + 1500, entry[1], entry[0] + 1500, entry[1] - 600)

    private fun newRun(): Question {
        val line = (0 until 2).map { i ->
            val p = Ischgl.pos(0, wayXy[i * 2], wayXy[i * 2 + 1])
            doubleArrayOf(p.lat, p.lon)
        }
        return Question(
            "q4", "new_run", "off", line, "גלשת עכשיו בדרך שלא מופיעה במפה. זה מסלול מסומן ומטופח?",
            listOf(Answer("yes", "כן, מסלול מסומן"), Answer("no", "לא, מחוץ למסלולים"), Answer("unknown", "לא יודע")), NOW + 3_600_000L,
            Condition(30, true, 300.0, 50.0, emptyList(), "ran_on", null),
        )
    }

    private fun w(q: Question, fixes: List<Pos>, now: Long = NOW) = QuestionCheck.weight(q, doc, heights, fixes, now)

    @Test
    fun theRefsOfTheServerFindTheirRunAndLift() {
        assertEquals("run:1", SiteRefs.run(doc, "piste:run:1")?.id)
        assertEquals("run:1", SiteRefs.run(doc, "piste:1")?.id)           // the short spelling
        assertEquals("lift:a1", SiteRefs.lift(doc, "lift:lift:a1")?.id)
        assertEquals("lift:a1", SiteRefs.lift(doc, "lift:a1")?.id)
        assertEquals(null, SiteRefs.run(doc, "lift:lift:a1"))
        assertEquals(null, SiteRefs.run(doc, "piste:run:nope"))
    }

    @Test
    fun skiingTheRunTenMinutesAgoGivesWeightTwo() {
        val fixes = Ischgl.along(runLine, NOW - 10 * 60_000L, stepM = 30.0, dtMs = 1_000L)
        assertEquals(2, w(closedRun(), fixes))
        assertEquals(2, w(color(), fixes))
    }

    @Test
    fun standingAtTheEntryGivesTwoAndTwoHundredMetresAwayOne() {
        assertEquals(2, w(closedRun(), Ischgl.stand(entry[0] + 30, entry[1], NOW, 90)))
        // 200 m from the run: near, weight 1 (spec 12: "עבר במרחק של עד 300 מ׳ מהמסלול")
        val o = DoubleArray(2)
        var e = entry[0]; var n = entry[1]
        for (d in 0..4000 step 10) {
            val x = entry[0] + d; val y = entry[1] + d
            Lines.nearest(runLine, x, y, o)
            if (o[0] in 190.0..220.0) { e = x; n = y; break }
        }
        assertEquals(1, w(closedRun(), Ischgl.stand(e, n, NOW, 90)))
        // near is not enough for a colour question: only who skied the run itself
        assertEquals(0, w(color(), Ischgl.stand(e, n, NOW, 90)))
    }

    @Test
    fun farAwayOrLongAgoTheQuestionIsNotShown() {
        assertEquals(0, w(closedRun(), Ischgl.stand(entry[0] + 3000, entry[1] + 3000, NOW, 90)))
        // skied 40 minutes ago: outside the 30-minute window
        assertEquals(0, w(closedRun(), Ischgl.along(runLine, NOW - 40 * 60_000L, stepM = 30.0, dtMs = 1_000L)))
        assertEquals(0, w(closedRun(), emptyList()))
    }

    @Test
    fun ridingALiftThatLeadsToTheRunGivesOne() {
        // a lift far from run 1, named as leading to it in the condition: riding it alone gives weight 1
        val far = doc.lifts.first { l ->
            val g = Geometry.ofLift(l, heights)!!
            g.lines.all { xy -> (0 until xy.size / 2).all { hypot(xy[it * 2] - entry[0], xy[it * 2 + 1] - entry[1]) > 1500 } } &&
                Lines.minDist(Geometry.ofRun(run, null)!!.lines, g.lines.flatMap { xy -> (0 until xy.size / 2).map { doubleArrayOf(xy[it * 2], xy[it * 2 + 1]) } }) > 1000
        }
        val ride = Ischgl.along(Ischgl.chain(far.lines), NOW - 5 * 60_000L, climb = 3.0)
        assertEquals(0, w(closedRun(), ride))
        assertEquals(1, w(closedRun(leads = listOf("lift:" + far.id)), ride))
    }

    @Test
    fun aLiftQuestionWeighsFromTheBottomStation() {
        assertEquals(2, w(closedLift(), Ischgl.stand(bottom[0] + 20, bottom[1], NOW, 90)))
        assertEquals(1, w(closedLift(), Ischgl.stand(bottom[0] + 200, bottom[1], NOW, 90)))
        assertEquals(0, w(closedLift(), Ischgl.stand(bottom[0] + 600, bottom[1], NOW, 90)))
    }

    @Test
    fun aNewRunIsAskedOnlyOfWhoSkiedTheWay() {
        assertEquals(2, w(newRun(), Ischgl.along(wayXy, NOW - 5 * 60_000L)))
        // 100 m beside the way, the whole way: not shown (spec 12 acceptance)
        assertEquals(0, w(newRun(), Ischgl.along(wayXy, NOW - 5 * 60_000L, offsetE = 100.0)))
        // a short crossing of the way does not count as skiing it
        assertEquals(0, w(newRun(), Ischgl.along(doubleArrayOf(wayXy[0] - 200, wayXy[1] - 300, wayXy[0] + 200, wayXy[1] - 300), NOW - 60_000L)))
    }

    @Test
    fun theFocusOfAQuestionIsOnItsElement() {
        val f = SiteRefs.focus(doc, closedRun())
        assertNotNull(f)
        assertTrue(Lines.minDist(listOf(runLine), listOf(f!!)) < 500)
    }

    @Test
    fun standingAndRiding() {
        val still = Ischgl.stand(entry[0], entry[1], NOW, 70)
        assertTrue(Motion.standing(still, NOW))
        assertFalse(Motion.standing(Ischgl.stand(entry[0], entry[1], NOW, 45), NOW))
        // a position more than 30 s old does not tell what the skier does now
        assertFalse(Motion.standing(still, NOW + 40_000L))
        val skiing = Ischgl.along(runLine, NOW)
        assertFalse(Motion.standing(skiing, NOW))
        assertFalse(Motion.onLift(skiing, NOW, doc))
        val riding = Ischgl.along(Ischgl.chain(lift.lines), NOW, stepM = 8.0, dtMs = 2_000L, climb = 1.5)
        assertTrue(Motion.onLift(riding, NOW, doc))
        // beside the lift but not climbing: not riding it
        assertFalse(Motion.onLift(Ischgl.along(Ischgl.chain(lift.lines), NOW, stepM = 8.0, dtMs = 2_000L), NOW, doc))
    }
}
