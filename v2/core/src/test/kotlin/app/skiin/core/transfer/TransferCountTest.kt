package app.skiin.core.transfer

import org.junit.Assert.assertEquals
import org.junit.Test
import java.time.LocalDate

class TransferCountTest {
    private fun d(day: Int, site: String = "a") = ExportDay(LocalDate.of(2030, 1, 1).plusDays(day.toLong()), site, 1)

    @Test
    fun holidaysSplitOnALongBreakOrAnotherSite() {
        assertEquals(0, TransferCount.holidays(emptyList()))
        // four days without skiing (more than three) start a new holiday; three do not
        assertEquals(1, TransferCount.holidays(listOf(d(0), d(1), d(5))))
        assertEquals(2, TransferCount.holidays(listOf(d(0), d(1), d(6))))
        assertEquals(2, TransferCount.holidays(listOf(d(0), d(1, "b"))))
        // an unknown site breaks nothing
        assertEquals(1, TransferCount.holidays(listOf(d(2), d(0), d(1, ""))))
    }

    @Test
    fun megabytesRoundUp() {
        assertEquals(0, TransferCount.mb(0))
        assertEquals(1, TransferCount.mb(1))
        assertEquals(5, TransferCount.mb(5L * 1024 * 1024))
        assertEquals(6, TransferCount.mb(5L * 1024 * 1024 + 1))
    }
}
