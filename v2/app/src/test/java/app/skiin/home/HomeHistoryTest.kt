package app.skiin.home

import app.skiin.core.trips.DayLeg
import app.skiin.core.trips.LegType
import app.skiin.core.trips.SiteRef
import app.skiin.core.trips.SkiDay
import app.skiin.core.trips.Sum
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.time.LocalDate
import java.time.ZoneId

/** "היום על ההר" and "החופשה האחרונה" (spec 03) from made-up days at a made-up site. */
class HomeHistoryTest {
    private val zone = ZoneId.of("Europe/Vienna")
    private val site = SiteRef("t", "הר הבדיקה", "Test Mountain", "אוסטריה", 46.9, 10.3, zone.id, 5.0)
    private val far = SiteRef("f", "", "Far Hill", "", 40.0, 20.0, zone.id, 5.0)

    private fun at(d: LocalDate, h: Int, m: Int = 0) = d.atTime(h, m).atZone(zone).toInstant().toEpochMilli()

    private fun day(d: LocalDate, runs: Int, s: SiteRef = site, legs: List<DayLeg> = emptyList(), last: Long = 0L) =
        SkiDay(d, s, Sum(days = if (runs > 0) 1 else 0, runs = runs, skiM = runs * 2_000.0, descentM = runs * 480.0), legs, last)

    private val d1 = LocalDate.of(2027, 1, 12)

    @Test
    fun todayIsTheSkiDayOfTheSitesCalendarDay() {
        val days = listOf(day(d1, 3), day(d1.plusDays(1), 0))
        assertEquals(d1, HomeHistory.today(days, at(d1, 15))?.date)
        // a day without a descent is no "today" card; the next morning neither
        assertNull(HomeHistory.today(days, at(d1.plusDays(1), 10)))
        assertNull(HomeHistory.today(emptyList(), at(d1, 15)))
    }

    @Test
    fun theLineIsAsLongAsTheDayAndGapsAreRest() {
        val legs = listOf(
            DayLeg(LegType.LIFT, at(d1, 9), at(d1, 9, 10)),
            DayLeg(LegType.DESCENT, at(d1, 9, 10), at(d1, 9, 20)),
            // ten minutes the reader names nothing, then a gap without positions, then a rest
            DayLeg(LegType.NO_POSITION, at(d1, 9, 30), at(d1, 9, 40)),
            DayLeg(LegType.REST, at(d1, 9, 40), at(d1, 10)),
            DayLeg(LegType.LIFT, at(d1, 10), at(d1, 10, 30)),
        )
        val f = HomeHistory.figures(day(d1, 1, legs = legs, last = at(d1, 10, 30)))
        assertEquals(listOf(SegKind.Lift, SegKind.Run, SegKind.Rest, SegKind.Lift), f.line.map { it.kind })
        assertEquals(listOf(10, 10, 40, 30), f.line.map { Math.round(it.weight / 60_000f) })
        // 09:00 to 10:30 in three marks, then "עכשיו"
        assertEquals(listOf("09:00", "09:30", "10:00"), f.hours)
        assertEquals(1, f.runs)
        assertEquals(2.0, f.km, 1e-9)
        assertEquals(480, f.dropM)
    }

    @Test
    fun theLastHolidayIsTheOneThatEndedLast() {
        val days = listOf(day(d1, 3), day(d1.plusDays(1), 2), day(d1.plusDays(30), 4, far))
        val (id, h) = HomeHistory.lastHoliday(days, { a, b -> "$a..$b" }, { Math.round(it / 1000.0) })!!
        assertEquals(d1.plusDays(30).toString(), id)
        assertEquals("Far Hill", h.resort)
        assertEquals(1, h.days)
        assertEquals(8, h.km)
        // the metres behind the figure, for a screen in miles ("יחידות", spec 11)
        assertEquals(8_000.0, h.skiM, 1e-6)
        assertEquals(4, h.runs)
        val first = HomeHistory.lastHoliday(days.take(2), { a, b -> "$a..$b" }, { Math.round(it / 1000.0) })!!.second
        assertEquals(LastHoliday("הר הבדיקה", "$d1..${d1.plusDays(1)}", 2, 10, 5), first)
        // built by hand, as the preview data is, the metres are the whole kilometres
        assertEquals(122_000.0, LastHoliday("x", "", 3, 122, 41).skiM, 1e-6)
        assertNull(HomeHistory.lastHoliday(listOf(day(d1, 0)), { _, _ -> "" }, { 0L }))
    }
}
