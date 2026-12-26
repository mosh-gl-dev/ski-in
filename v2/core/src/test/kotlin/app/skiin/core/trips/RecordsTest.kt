package app.skiin.core.trips

import app.skiin.core.day.Estimated
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Spec 06, "השיאים" and "שיאים אישיים". The only speed is the average over a whole continuous descent; which
 * descents have one (800 m or 90 s, no stop over 20 s, wholly measured) is decided by the day reader and tested there.
 */
class RecordsTest {
    private fun dayOf(d: String, vararg legs: DayLeg) = Days.day(d, legs = legs.toList())
    private fun t(d: String, h: Int, m: Int = 0) = Days.at(Days.date(d), h, m)

    @Test
    fun theFastestDescentIsTheHighestAverageAndNeverAnInstantSpeed() {
        val d1 = dayOf("2026-12-15", Days.run(t("2026-12-15", 10), 5, 2000.0, kmh = 41), Days.run(t("2026-12-15", 11), 5, 2500.0, kmh = 38))
        val d2 = dayOf("2026-12-16", Days.run(t("2026-12-16", 10), 4, 2200.0, kmh = 52), Days.run(t("2026-12-16", 11), 9, 3000.0, kmh = null))
        val r = Records.fastest(listOf(d2, d1))!!
        assertEquals(52, r.leg.avgKmh)
        assertEquals("2026-12-16", r.day.date.toString())
    }

    @Test
    fun aDescentWithoutAQualifyingStretchCannotBeTheFastest() {
        // a 600 m descent of 60 s has no average at all, so it is not a candidate whatever its real pace
        val d = dayOf("2026-12-15", Days.run(t("2026-12-15", 10), 1, 600.0, kmh = null), Days.run(t("2026-12-15", 11), 5, 2000.0, kmh = 30))
        assertEquals(30, Records.fastest(listOf(d))!!.leg.avgKmh)
        val none = dayOf("2026-12-15", Days.run(t("2026-12-15", 10), 1, 600.0, kmh = null))
        assertNull(Records.fastest(listOf(none)))
        assertNull(TripRecords.of(listOf(none)).fastest)
    }

    @Test
    fun aDescentWhoseWayIsNotKnownHoldsNoSpeedAndNoLength() {
        val d = dayOf("2026-12-15", Days.run(t("2026-12-15", 10), 5, 250.0, kmh = 70, unknown = true), Days.run(t("2026-12-15", 11), 5, 900.0, kmh = 25))
        assertEquals(25, Records.fastest(listOf(d))!!.leg.avgKmh)
        assertEquals(900.0, Records.longest(listOf(d))!!.leg.lengthM, 0.0)
        val only = dayOf("2026-12-15", Days.run(t("2026-12-15", 10), 5, 0.0, unknown = true))
        assertNull(Records.longest(listOf(only)))
    }

    @Test
    fun theLongestDescentCountsEstimatedPartsAndSaysSo() {
        val d = dayOf(
            "2026-12-15",
            Days.run(t("2026-12-15", 10), 5, 2400.0, kmh = 40),
            Days.run(t("2026-12-15", 11), 9, 3200.0, est = Estimated.PART),
        )
        val r = Records.longest(listOf(d))!!
        assertEquals(3200.0, r.leg.lengthM, 0.0)
        assertTrue(Records.partEstimated(r))
        assertFalse(Records.partEstimated(Records.fastest(listOf(d))!!))
    }

    @Test
    fun aTieGoesToTheEarlierDescent() {
        val d1 = dayOf("2026-12-15", Days.run(t("2026-12-15", 10), 5, 2000.0, kmh = 45), Days.run(t("2026-12-15", 12), 5, 2000.0, kmh = 45))
        val d2 = dayOf("2026-12-16", Days.run(t("2026-12-16", 10), 5, 2000.0, kmh = 45))
        assertEquals(t("2026-12-15", 10), Records.fastest(listOf(d2, d1))!!.leg.startMs)
        assertEquals(t("2026-12-15", 10), Records.longest(listOf(d2, d1))!!.leg.startMs)
    }

    @Test
    fun theBigDayHasTheMostKilometresThenTheMostDescentThenIsTheEarlier() {
        val a = Days.day("2026-12-15", km = 38.0, descent = 7000.0)
        val b = Days.day("2026-12-16", km = 45.0, descent = 6000.0)
        val c = Days.day("2026-12-17", km = 45.0, descent = 8000.0)
        val d = Days.day("2026-12-18", km = 45.0, descent = 8000.0)
        assertEquals("2026-12-16", Records.mostKm(listOf(a, b))!!.date.toString())
        assertEquals("2026-12-17", Records.mostKm(listOf(a, b, c))!!.date.toString())
        assertEquals("2026-12-17", Records.mostKm(listOf(d, c, b, a))!!.date.toString())
    }

    @Test
    fun theDayOfMostDescentBreaksATieByKilometresThenByDate() {
        val a = Days.day("2026-12-15", km = 30.0, descent = 8000.0)
        val b = Days.day("2026-12-16", km = 35.0, descent = 8000.0)
        val c = Days.day("2026-12-17", km = 35.0, descent = 8000.0)
        assertEquals("2026-12-16", Records.mostDescent(listOf(c, b, a))!!.date.toString())
    }

    @Test
    fun aHolidayOfOneDayHasNoBigDay() {
        assertNull(TripRecords.of(listOf(Days.day("2026-12-15"))).bigDay)
        assertEquals("2026-12-16", TripRecords.of(listOf(Days.day("2026-12-15", km = 20.0), Days.day("2026-12-16", km = 21.0))).bigDay!!.date.toString())
    }

    @Test
    fun thePersonalFastestIsTheBestOfTheHolidays() {
        val days = listOf(
            dayOf("2026-01-10", Days.run(t("2026-01-10", 10), 5, 2000.0, kmh = 47)),
            dayOf("2026-12-15", Days.run(t("2026-12-15", 10), 5, 2000.0, kmh = 44)),
            dayOf("2026-12-16", Days.run(t("2026-12-16", 10), 5, 2000.0, kmh = 46)),
        )
        val trips = Trips.group(days)
        assertEquals(2, trips.size)
        assertEquals(trips.maxOf { it.records.fastest!!.leg.avgKmh!! }, PersonalRecords.of(days).fastest!!.leg.avgKmh)
    }

    @Test
    fun aDayWithoutADescentHoldsNoRecord() {
        val idle = Days.day("2026-12-14", runs = 0)
        val p = PersonalRecords.of(listOf(idle))
        assertNull(p.mostKm)
        assertNull(p.mostDescent)
        assertNull(p.longest)
        assertNull(p.fastest)
    }
}
