package app.skiin.core.trips

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Spec 06, "סטטיסטיקות": the three ranges, the Everest strip and the bars by season. */
class StatsTest {
    private val days = listOf(
        Days.day("2025-03-10", Days.valThorens, runs = 12, km = 40.0),
        Days.day("2025-03-11", Days.valThorens, runs = 11, km = 36.0),
        Days.day("2026-01-10", Days.stAnton, runs = 9, km = 30.0),
        Days.day("2026-01-11", Days.ischgl, runs = 9, km = 10.0),
        Days.day("2026-12-15", runs = 13, km = 38.0),
        Days.day("2026-12-16", runs = 15, km = 45.0),
        Days.day("2026-12-17", runs = 13, km = 39.0),
    )
    private val today = Days.date("2026-12-25")

    @Test
    fun allTimeSumsEveryDayAndEqualsTheBarsAndTheHolidays() {
        val s = Stats.of(days, StatsRange.ALL, today)
        assertEquals(7, s.sum.days)
        assertEquals(3, s.trips)
        assertEquals(238_000.0, s.sum.skiM, 1e-6)
        assertEquals(s.sum.skiM, s.seasons.sumOf { it.skiM }, 1e-6)
        assertEquals(s.sum.skiM, Trips.group(days).sumOf { it.sum.skiM }, 1e-6)
        assertFalse(s.empty)
    }

    @Test
    fun theSeasonAndTheLastHolidayChangeTheNumbersAndNotTheRecords() {
        val all = Stats.of(days, StatsRange.ALL, today)
        val season = Stats.of(days, StatsRange.SEASON, today)
        val trip = Stats.of(days, StatsRange.LAST_TRIP, today)
        assertEquals("2026/27", season.season.label)
        assertEquals(3, season.sum.days)
        assertEquals(1, season.trips)
        assertEquals(122_000.0, season.sum.skiM, 1e-6)
        assertEquals(trip.lastTrip!!.sum.skiM, trip.sum.skiM, 1e-6)
        assertEquals(41, trip.sum.runs)
        assertEquals(all.records.mostKm!!.date, season.records.mostKm!!.date)
        assertEquals(all.seasons.size, trip.seasons.size)
    }

    @Test
    fun aSeasonWithoutSkiDaysIsZeroButTheRecordsStay() {
        val s = Stats.of(days, StatsRange.SEASON, Days.date("2027-12-01"))
        assertEquals(0, s.sum.days)
        assertEquals(0.0, s.sum.skiM, 0.0)
        assertFalse(s.empty)
        assertEquals("2026-12-16", s.records.mostKm!!.date.toString())
        assertTrue(s.seasons.none { it.current })
    }

    @Test
    fun withNoSkiDayEverythingIsEmpty() {
        val s = Stats.of(listOf(Days.day("2026-12-15", runs = 0)), StatsRange.ALL, today)
        assertTrue(s.empty)
        assertNull(s.lastTrip)
        assertEquals(0, s.sum.days)
        assertTrue(s.seasons.isEmpty())
    }

    @Test
    fun everestIsCountedDownwards() {
        fun of(m: Double) = Stats.of(listOf(Days.day("2026-12-15", descent = m)), StatsRange.ALL, today).everests
        assertEquals(10, of(91_400.0))
        assertEquals(0, of(8_000.0))
        assertEquals(1, of(8_850.0))
        assertEquals(1, of(17_690.0))
    }

    @Test
    fun theBarsRunFromTheOldestSeasonAndNameTheSiteWithTheMostKilometres() {
        val s = Stats.of(days, StatsRange.ALL, today)
        assertEquals(listOf("2024/25", "2025/26", "2026/27"), s.seasons.map { it.season.label })
        assertEquals(listOf("vt", "sta", "isc"), s.seasons.map { it.site.key })
        assertEquals(listOf(0, 1, 0), s.seasons.map { it.otherSites })
        assertEquals(listOf(false, false, true), s.seasons.map { it.current })
    }
}
