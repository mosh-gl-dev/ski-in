package app.skiin.core.trips

import app.skiin.core.Rules
import app.skiin.core.day.Estimated
import app.skiin.core.sitedoc.Grade
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate
import java.time.ZoneId

/** Made-up days for the tests of this package. */
object Days {
    val ischgl = SiteRef("isc", "אישגל", "Ischgl", "אוסטריה", 46.97, 10.29, "Europe/Vienna", 8.0)
    /** About 30 km from Ischgl. */
    val stAnton = SiteRef("sta", "סנט אנטון", "St. Anton", "אוסטריה", 47.13, 10.27 - 0.35, "Europe/Vienna", 8.0)
    /** About 330 km from Ischgl. */
    val valThorens = SiteRef("vt", "ואל טורנס", "Val Thorens", "צרפת", 45.30, 6.58, "Europe/Paris", 8.0)

    fun date(s: String): LocalDate = LocalDate.parse(s)

    fun at(date: LocalDate, hour: Int, minute: Int = 0, zone: String = "Europe/Vienna"): Long =
        date.atTime(hour, minute).atZone(ZoneId.of(zone)).toInstant().toEpochMilli()

    fun run(start: Long, minutes: Int, m: Double, kmh: Int? = null, est: Estimated = Estimated.NONE, unknown: Boolean = false, drop: Double = 300.0) =
        DayLeg(LegType.DESCENT, start, start + minutes * 60_000L, sign = "1", grade = Grade.RED, lengthM = m, verticalM = drop,
            estimatedM = if (est == Estimated.NONE) 0.0 else m / 4, avgKmh = kmh, estimated = est, routeUnknown = unknown, movingMs = minutes * 60_000L)

    fun lift(start: Long, minutes: Int) = DayLeg(LegType.LIFT, start, start + minutes * 60_000L, sign = "A1", name = "Silvrettabahn", lengthM = 2000.0, verticalM = 500.0)

    fun rest(start: Long, minutes: Int) = DayLeg(LegType.REST, start, start + minutes * 60_000L)

    /** A ski day with [runs] descents of [km] kilometres together; no descent makes it a day that is no ski day. */
    fun day(d: String, site: SiteRef = ischgl, runs: Int = 10, km: Double = 30.0, descent: Double = 6000.0, legs: List<DayLeg>? = null): SkiDay {
        val date = date(d)
        val made = legs ?: (0 until runs).flatMap { i ->
            listOf(lift(at(date, 9) + i * 30 * 60_000L, 10), run(at(date, 9, 12) + i * 30 * 60_000L, 12, km * 1000 / runs, drop = descent / runs))
        }
        val down = made.filter { it.type == LegType.DESCENT }
        return SkiDay(
            date, site,
            Sum(
                days = if (down.isEmpty()) 0 else 1, runs = down.size, lifts = made.count { it.type == LegType.LIFT },
                skiM = down.sumOf { it.lengthM }, descentM = down.sumOf { it.verticalM }, liftM = made.filter { it.type == LegType.LIFT }.sumOf { it.lengthM },
                estimatedM = made.sumOf { it.estimatedM }, netSkiMs = down.sumOf { it.movingMs }, redM = down.sumOf { it.lengthM },
            ),
            made,
        )
    }
}

/** Spec 06, "החופשות שלי", and ruling 7 of the rules file: how ski days become holidays. */
class TripsTest {
    private fun day(d: String, site: SiteRef = Days.ischgl, runs: Int = 10, km: Double = 30.0) = Days.day(d, site, runs, km)

    @Test
    fun theConstantsAreThoseOfTheSpec() {
        assertEquals(3, Rules.TRIP_MAX_IDLE_DAYS)
        assertEquals(4, Rules.TRIP_CLOSE_AFTER_DAYS)
        assertEquals(100.0, Rules.TRIP_MAX_SITE_KM, 0.0)
        assertEquals(7, Rules.SEASON_START_MONTH)
    }

    @Test
    fun threeDaysWithoutADescentKeepOneHolidayAndFourMakeTwo() {
        // 15 and 19: the 16th, 17th and 18th are three days without a descent
        assertEquals(1, Trips.group(listOf(day("2026-12-15"), day("2026-12-19"))).size)
        // 15 and 20: four days without a descent
        val two = Trips.group(listOf(day("2026-12-15"), day("2026-12-20")))
        assertEquals(2, two.size)
        assertEquals("2026-12-15", two[0].id)
        assertEquals("2026-12-20", two[1].id)
    }

    @Test
    fun aDayAtASiteThirtyKilometresAwayJoinsAndOneFarAwayOpensANewHoliday() {
        assertTrue(Trips.km(Days.ischgl, Days.stAnton) in 20.0..40.0)
        assertTrue(Trips.km(Days.ischgl, Days.valThorens) > 100.0)
        assertEquals(1, Trips.group(listOf(day("2026-12-15"), day("2026-12-16", Days.stAnton))).size)
        val far = Trips.group(listOf(day("2026-12-15"), day("2026-12-16", Days.valThorens), day("2026-12-17", Days.valThorens)))
        assertEquals(listOf(1, 2), far.map { it.days.size })
    }

    @Test
    fun theDistanceIsMeasuredFromTheSiteOfTheFirstDay() {
        // a chain of sites each 60 km from the one before: the third is 120 km from the first and opens a new holiday
        val a = Days.ischgl
        val b = a.copy(key = "b", lat = a.lat + 0.54)
        val c = a.copy(key = "c", lat = a.lat + 1.08)
        assertTrue(Trips.km(a, b) < 100 && Trips.km(b, c) < 100 && Trips.km(a, c) > 100)
        assertEquals(listOf(2, 1), Trips.group(listOf(day("2026-12-15", a), day("2026-12-16", b), day("2026-12-17", c))).map { it.days.size })
    }

    @Test
    fun aDayWithoutADescentIsNoSkiDayAndBelongsToNoHoliday() {
        val trips = Trips.group(listOf(day("2026-12-15"), day("2026-12-16", runs = 0), day("2026-12-17")))
        assertEquals(1, trips.size)
        assertEquals(2, trips[0].days.size)
        assertEquals(2, trips[0].sum.days)
        assertTrue(Trips.group(listOf(day("2026-12-16", runs = 0))).isEmpty())
    }

    @Test
    fun theDaysMayComeInAnyOrder() {
        val trips = Trips.group(listOf(day("2026-12-17"), day("2026-01-10"), day("2026-12-15"), day("2026-12-16")))
        assertEquals(listOf("2026-01-10", "2026-12-15"), trips.map { it.id })
        assertEquals(listOf("2026-12-15", "2026-12-16", "2026-12-17"), trips[1].days.map { it.date.toString() })
        assertEquals(2, trips[1].dayNumber(Days.date("2026-12-16")))
    }

    @Test
    fun aHolidayIsInProgressUntilFourWholeDaysHavePassed() {
        // ruling 7: after a ski day on 15 December the tag stays until the end of the 19th and is gone on the 20th
        val trips = Trips.group(listOf(day("2026-01-10"), day("2026-12-15")))
        val last = trips.last()
        assertTrue(Trips.inProgress(last, trips, Days.date("2026-12-15")))
        assertTrue(Trips.inProgress(last, trips, Days.date("2026-12-19")))
        assertFalse(Trips.inProgress(last, trips, Days.date("2026-12-20")))
        assertFalse("only the last holiday can be in progress", Trips.inProgress(trips.first(), trips, Days.date("2026-01-11")))
    }

    @Test
    fun theHolidayIsNamedAfterTheSiteWithTheMostKilometres() {
        val t = Trips.group(listOf(day("2026-12-15", Days.ischgl, km = 20.0), day("2026-12-16", Days.stAnton, km = 25.0), day("2026-12-17", Days.stAnton, km = 5.0))).single()
        assertEquals("sta", t.site.key)
        // a tie goes to the site that was skied first
        val tie = Trips.group(listOf(day("2026-12-15", Days.ischgl, km = 20.0), day("2026-12-16", Days.stAnton, km = 20.0))).single()
        assertEquals("isc", tie.site.key)
    }

    @Test
    fun theTotalsOfAHolidayAreTheSumsOfItsDays() {
        val days = listOf(day("2026-12-15", runs = 13, km = 38.0), day("2026-12-16", runs = 15, km = 45.0), day("2026-12-17", runs = 13, km = 39.0))
        val t = Trips.group(days).single()
        assertEquals(3, t.sum.days)
        assertEquals(41, t.sum.runs)
        assertEquals(41, t.sum.lifts)
        assertEquals(122_000.0, t.sum.skiM, 1e-6)
        assertEquals(days.sumOf { it.sum.descentM }, t.sum.descentM, 1e-6)
        assertEquals(days.sumOf { it.sum.netSkiMs }, t.sum.netSkiMs)
        assertNull(t.sum.topAltM)
    }

    @Test
    fun aSeasonRunsFromJulyToJune() {
        assertEquals("2026/27", Season.of(Days.date("2026-12-15")).label)
        assertEquals("2026/27", Season.of(Days.date("2027-06-30")).label)
        assertEquals("2026/27", Season.of(Days.date("2026-07-01")).label)
        assertEquals("2025/26", Season.of(Days.date("2026-06-30")).label)
        assertEquals("1999/00", Season.of(Days.date("2000-01-01")).label)
        val t = Trips.group(listOf(day("2026-06-29"), day("2026-07-01"))).single()
        assertEquals("the season of a holiday is that of its last ski day", "2026/27", t.season.label)
    }

    @Test
    fun theTopAltitudeOfASumIsTheHighestKnown() {
        assertEquals(2872.0, (Sum(topAltM = 2100.0) + Sum() + Sum(topAltM = 2872.0)).topAltM!!, 0.0)
        assertSame(null, (Sum() + Sum()).topAltM)
    }
}
