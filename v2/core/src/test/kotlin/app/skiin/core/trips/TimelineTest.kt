package app.skiin.core.trips

import app.skiin.core.day.Estimated
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.ZoneId

/** Spec 06, "ציר זמן של יום": what is shown, what folds, how a rest is called and what the strip looks like. */
class TimelineTest {
    private val d = Days.date("2026-12-16")
    private fun t(h: Int, m: Int = 0) = Days.at(d, h, m)

    /** [n] rounds of a lift and a descent, 20 minutes each, from [h]:[m]. */
    private fun rounds(n: Int, h: Int, m: Int = 0): List<DayLeg> =
        (0 until n).flatMap { i -> listOf(Days.lift(t(h, m) + i * 20 * 60_000L, 8), Days.run(t(h, m) + i * 20 * 60_000L + 8 * 60_000L, 10, 2000.0)) }

    @Test
    fun aDayOfFourDescentsFoldsNothing() {
        val tl = Timeline(Days.day("2026-12-16", legs = rounds(4, 9)))
        assertEquals(8, tl.rows().size)
        assertTrue(tl.rows().all { it is TimeRow.Of })
    }

    @Test
    fun theMiddleOfALongDayFoldsAndNothingIsLost() {
        // 9 rounds, lunch, 7 rounds
        val legs = rounds(9, 9) + Days.rest(t(12, 20), 45) + rounds(7, 13, 10)
        val day = Days.day("2026-12-16", legs = legs)
        val rows = Timeline(day).rows()
        // two rounds, a fold of 7 rounds, lunch, one round, a fold (5 rounds and a lift), the last descent
        assertEquals(listOf("L", "R", "L", "R", "F14", "P", "L", "R", "F11", "R"), rows.map { r ->
            when (r) {
                is TimeRow.Folded -> "F" + r.rows.size
                is TimeRow.Of -> when (r.leg.type) {
                    LegType.LIFT -> "L"
                    LegType.DESCENT -> "R"
                    else -> "P"
                }
            }
        })
        val fold = rows[4] as TimeRow.Folded
        assertEquals(7, fold.runs)
        assertEquals(7, fold.lifts)
        assertEquals(t(9, 40), fold.startMs)
        // shown and folded together are every descent and every lift ride of the day
        fun count(type: LegType) = rows.sumOf { r -> if (r is TimeRow.Folded) r.rows.count { it.type == type } else if ((r as TimeRow.Of).leg.type == type) 1 else 0 }
        assertEquals(day.sum.runs, count(LegType.DESCENT))
        assertEquals(day.sum.lifts, count(LegType.LIFT))
    }

    @Test
    fun theRecordDescentIsAlwaysShown() {
        val legs = rounds(12, 9)
        val record = legs[11]
        val rows = Timeline(Days.day("2026-12-16", legs = legs)).rows(record)
        assertTrue(rows.any { it is TimeRow.Of && it.leg === record })
        assertEquals(2, rows.count { it is TimeRow.Folded })
    }

    @Test
    fun aShortRowOfOthersStaysOpen() {
        // five rounds: two open, then lift, run, lift, run, lift and the last run: three rows are not enough to fold... five are
        val rows5 = Timeline(Days.day("2026-12-16", legs = rounds(5, 9))).rows()
        assertEquals(1, rows5.count { it is TimeRow.Folded })
        // four rounds and a rest after the third: nothing between is four rows long
        val legs = rounds(3, 9) + Days.rest(t(10, 5), 10) + rounds(1, 10, 20)
        assertTrue(Timeline(Days.day("2026-12-16", legs = legs)).rows().all { it is TimeRow.Of })
    }

    @Test
    fun theLineRunsFromTheFirstRideToTheLastAndLeavesTheRestOut() {
        val legs = listOf(Days.rest(t(7), 30)) + rounds(2, 9) + listOf(Days.rest(t(16), 60), DayLeg(LegType.NO_POSITION, t(18), t(19)))
        val tl = Timeline(Days.day("2026-12-16", legs = legs))
        assertEquals(t(9), tl.startMs)
        assertEquals(t(9, 38), tl.endMs)
        assertEquals(38 * 60_000L, tl.durationMs)
        assertEquals(4, tl.legs.size)
    }

    @Test
    fun aGapUnderFiveMinutesHasNoRowAndALongerOneHas() {
        val legs = rounds(1, 9) + DayLeg(LegType.NO_POSITION, t(9, 20), t(9, 24)) + DayLeg(LegType.NO_POSITION, t(9, 30), t(9, 38), hasPoints = true) + rounds(1, 10)
        val tl = Timeline(Days.day("2026-12-16", legs = legs))
        assertEquals(1, tl.legs.count { it.type == LegType.NO_POSITION })
        assertTrue(tl.legs.single { it.type == LegType.NO_POSITION }.hasPoints)
    }

    @Test
    fun restsAreNamedByLengthAndHour() {
        val zone = ZoneId.of("Europe/Vienna")
        assertEquals(RestName.LUNCH, Timeline.restName(Days.rest(t(12, 20), 45), zone))
        assertEquals(RestName.COFFEE, Timeline.restName(Days.rest(t(12, 20), 15), zone))
        assertEquals(RestName.COFFEE, Timeline.restName(Days.rest(t(15, 10), 29), zone))
        assertEquals(RestName.BREAK, Timeline.restName(Days.rest(t(15, 10), 45), zone))
        assertEquals(RestName.LUNCH, Timeline.restName(Days.rest(t(11, 30), 30), zone))
        assertEquals(RestName.BREAK, Timeline.restName(Days.rest(t(11, 29), 30), zone))
        assertEquals(RestName.LUNCH, Timeline.restName(Days.rest(t(14, 30), 30), zone))
        assertEquals(RestName.BREAK, Timeline.restName(Days.rest(t(14, 31), 30), zone))
    }

    @Test
    fun theStripIsAsWideAsTheTimeWithStripesForEstimatesAndHolesForGaps() {
        val legs = listOf(
            Days.lift(t(9), 10),
            Days.run(t(9, 10), 10, 1000.0, est = Estimated.PART),
            DayLeg(LegType.NO_POSITION, t(9, 20), t(9, 32)),
            Days.run(t(9, 40), 10, 1000.0, est = Estimated.ALL),
            Days.rest(t(9, 50), 20),
            Days.run(t(10, 10), 10, 1000.0),
        )
        val tl = Timeline(Days.day("2026-12-16", legs = legs))
        val strip = tl.strip()
        assertEquals(tl.durationMs.toFloat(), strip.sumOf { it.weight.toDouble() }.toFloat(), 1f)
        assertEquals(listOf(StripKind.LIFT, StripKind.RUN, StripKind.RUN, StripKind.GAP, StripKind.GAP, StripKind.RUN, StripKind.REST, StripKind.RUN), strip.map { it.kind })
        assertEquals(listOf(false, false, true, false, false, true, false, false), strip.map { it.striped })
        // a quarter of the first descent is estimated
        assertEquals(2.5f * 60_000f, strip[2].weight, 1f)
        assertTrue(tl.hasEstimated)
        assertFalse(Timeline(Days.day("2026-12-16", legs = rounds(2, 9))).hasEstimated)
    }

    @Test
    fun theWrittenDurationIsTheDifferenceOfTheTwoClocksShown() {
        // 08:50:50 to 16:10:10 is 7 h 19 min 20 s, but the clocks say 08:50 and 16:10: the words must say 7 h 20 min
        val legs = listOf(Days.lift(t(8, 50) + 50_000L, 10), Days.run(t(16) + 10_000L, 10, 2000.0))
        val tl = Timeline(Days.day("2026-12-16", legs = legs))
        assertEquals((7 * 60 + 19) * 60_000L + 20_000L, tl.durationMs)
        assertEquals((7 * 60 + 20) * 60_000L, tl.clockDurationMs)
        assertEquals(0L, Timeline(Days.day("2026-12-16", runs = 0)).clockDurationMs)
    }

    @Test
    fun theHoursUnderTheStripAreTheEndsAndTwoRoundedThirds() {
        // 08:50 to 16:10, as in the design: 11:15 and 13:45 (the design's 13:40 is not two thirds of the way)
        val legs = listOf(Days.lift(t(8, 50), 10), Days.run(t(16), 10, 2000.0))
        val h = Timeline(Days.day("2026-12-16", legs = legs)).hours()
        assertEquals(listOf(t(8, 50), t(11, 15), t(13, 45), t(16, 10)), h.toList())
    }
}
