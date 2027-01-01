package app.skiin.core.planner

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate

/** "'מתאריך' לא לפני היום" (spec 07, line 219) for a draft or a saved plan opened again after its dates passed. */
class TripDatesTest {
    private val d15 = LocalDate.of(2026, 12, 15)
    private val d17 = LocalDate.of(2026, 12, 17)
    private val made = LocalDate.of(2026, 12, 1)
    private val trip = Trip(site = "s").withFrom(d15, made).withTo(d17, made)

    @Test
    fun aTripAheadOrWithoutDatesOpensAsItWas() {
        assertSame(trip, trip.notBefore(made))
        // the first day itself is not "before today"
        assertSame(trip, trip.notBefore(d15))
        val empty = Trip(site = "s")
        assertSame(empty, empty.notBefore(d17))
    }

    @Test
    fun aHolidayInProgressKeepsItsEndAndShowsTheDaysLeft() {
        val t = trip.notBefore(LocalDate.of(2026, 12, 16))
        assertEquals(LocalDate.of(2026, 12, 16), t.from)
        assertEquals(d17, t.to)
        // the ski days were the whole range, so they follow it
        assertEquals(2, t.skiDays)
        assertTrue(t.ready)
    }

    @Test
    fun aTripWhollyPassedOpensOnToday() {
        val today = LocalDate.of(2027, 1, 5)
        val t = trip.notBefore(today)
        assertEquals(today, t.from)
        assertEquals(today, t.to)
        assertEquals(1, t.skiDays)
        assertEquals(listOf(today), t.skiDates())
        // who and where are not touched
        assertEquals(trip.copy(from = today, to = today, skiDays = 1), t)
    }

    @Test
    fun fewerSkiDaysThanTheRangeAreCutOnlyToWhatIsLeft() {
        val long = Trip(site = "s").withFrom(d15, made).withTo(d15.plusDays(9), made).withSkiDays(3)
        // 10 days, 3 of them skiing; opened on the 5th day: 6 days left, still 3
        assertEquals(3, long.notBefore(d15.plusDays(4)).skiDays)
        // opened on the 9th day: 2 days left
        val late = long.notBefore(d15.plusDays(8))
        assertEquals(2, late.rangeDays)
        assertEquals(2, late.skiDays)
    }

    @Test
    fun aPassedFirstDayWithoutAnEndStaysWithoutOne() {
        val t = Trip(site = "s", from = d15).notBefore(d17)
        assertEquals(d17, t.from)
        assertNull(t.to)
        assertEquals(0, t.skiDays)
    }

    @Test
    fun theMovedPlanIsAnotherSavedPlan() {
        // "תוכנית אחת לכל צירוף של אתר ו'מתאריך'": the saved one is not replaced by opening it late
        val moved = trip.notBefore(d17)
        assertTrue(moved.saveKey != trip.saveKey)
        assertEquals("s_2026-12-17", moved.saveKey)
    }
}
