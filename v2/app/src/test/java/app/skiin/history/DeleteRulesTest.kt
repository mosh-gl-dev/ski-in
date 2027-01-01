package app.skiin.history

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.time.LocalDate

/** After a day is deleted the holiday page that is shown is the one of the days that are left. Made-up dates. */
class DeleteRulesTest {
    private val d15 = LocalDate.of(2030, 1, 15)
    private val d16 = LocalDate.of(2030, 1, 16)
    private val d17 = LocalDate.of(2030, 1, 17)

    @Test
    fun deletingALaterDayKeepsTheHoliday() {
        assertEquals("2030-01-15", DeleteRules.tripAfter(listOf(d15, d16, d17), d16))
        assertEquals("2030-01-15", DeleteRules.tripAfter(listOf(d15, d16, d17), d17))
    }

    @Test
    fun deletingTheFirstDayNamesTheHolidayByTheNextOne() {
        assertEquals("2030-01-16", DeleteRules.tripAfter(listOf(d15, d16, d17), d15))
    }

    @Test
    fun aDeletedHolidayTakesTheRecordingsOfItsDaysWithoutADescent() {
        val d10 = LocalDate.of(2030, 1, 10)
        val d11 = LocalDate.of(2030, 1, 11)
        val d12 = LocalDate.of(2030, 1, 12)
        val d13 = LocalDate.of(2030, 1, 13)
        val d14 = LocalDate.of(2030, 1, 14)
        // skied on the 11th and the 13th; the 12th is a rest day with a recording of a walk in the village, the
        // 10th and the 14th are the travel there and back
        val dates = DeleteRules.tripDates(listOf(d11, d13), listOf(d10, d11, d12, d13, d14))
        assertEquals(listOf(d11, d12, d13), dates)
    }

    @Test
    fun theTravelDaysAroundAHolidayStay() {
        val d14 = LocalDate.of(2030, 1, 14)
        val d18 = LocalDate.of(2030, 1, 18)
        assertEquals(listOf(d15, d16, d17), DeleteRules.tripDates(listOf(d15, d16, d17), listOf(d14, d15, d16, d17, d18)))
        // a holiday of one day takes that day only
        assertEquals(listOf(d16), DeleteRules.tripDates(listOf(d16), listOf(d15, d16, d17)))
    }

    @Test
    fun aSkiDayGoesAlsoWhenNoFileIsListedForIt() {
        // the day is dated by the site's clock and the files by the phone's: its date is asked for all the same
        assertEquals(listOf(d15, d17), DeleteRules.tripDates(listOf(d17, d15), emptyList()))
        assertEquals(emptyList<LocalDate>(), DeleteRules.tripDates(emptyList(), listOf(d15, d16)))
    }

    @Test
    fun theSpanOfAHolidayHoldsEveryDayFromItsFirstToItsLast() {
        assertEquals(listOf(d15, d16, d17), DeleteRules.tripSpan(listOf(d15, d17)))
        assertEquals(listOf(d16), DeleteRules.tripSpan(listOf(d16)))
        assertEquals(emptyList<LocalDate>(), DeleteRules.tripSpan(emptyList()))
    }

    @Test
    fun deletingTheOnlyDayEndsTheHoliday() {
        assertNull(DeleteRules.tripAfter(listOf(d16), d16))
        assertNull(DeleteRules.tripAfter(emptyList(), d16))
    }
}
