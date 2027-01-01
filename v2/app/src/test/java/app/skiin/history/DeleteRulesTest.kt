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
    fun deletingTheOnlyDayEndsTheHoliday() {
        assertNull(DeleteRules.tripAfter(listOf(d16), d16))
        assertNull(DeleteRules.tripAfter(emptyList(), d16))
    }
}
