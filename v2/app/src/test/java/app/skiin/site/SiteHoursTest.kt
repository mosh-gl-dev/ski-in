package app.skiin.site

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId

/** The lifts' closing times of the site state (README "Lift closing times") and how the phone keeps them. */
class SiteHoursTest {
    private val zone = ZoneId.of("Europe/Vienna")

    @Test
    fun theStateCarriesTheHours() {
        val s = SiteState.parse("""{"site":"x","version":1,"status":{},"questions":[],"t":1,"hours":{"*":"16:30","lift:lift:a1":"16:00","lift:lift:b":7}}""")
        assertEquals(mapOf("*" to "16:30", "lift:lift:a1" to "16:00"), s.hours)
        // none known: the key is left out
        assertTrue(SiteState.parse("""{"site":"x","version":1,"status":{},"questions":[],"t":1}""").hours.isEmpty())
    }

    @Test
    fun keptAsLinesAndReadBack() {
        val h = mapOf("*" to "16:30", "lift:lift:a1" to "16:00")
        assertEquals(h, SiteHours.decode(SiteHours.encode(h)))
        assertEquals(emptyMap<String, String>(), SiteHours.decode(null))
        assertEquals(mapOf("*" to "16:30"), SiteHours.decode("*\n*  \n* 16:30\n"))
    }

    @Test
    fun theyCountOnlyOnTheSitesDayTheyCameOn() {
        val today = LocalDate.of(2027, 1, 12)
        assertTrue(SiteHours.current("2027-01-12", today))
        assertFalse(SiteHours.current("2027-01-11", today))
        assertFalse(SiteHours.current("2027-01-13", today))
        assertFalse(SiteHours.current(null, today))
        assertFalse(SiteHours.current("yesterday", today))
    }

    @Test
    fun ofGivesThePlannersForm() {
        val c = SiteHours.of(mapOf("*" to "16:30", "lift:lift:a1" to "16:00", "piste:run:1" to "15:00"), zone)!!
        assertEquals(LocalTime.of(16, 0), c.timeOf("lift:a1"))
        assertEquals(LocalTime.of(16, 30), c.timeOf("lift:b2"))
        assertNull(SiteHours.of(emptyMap(), zone))
        assertNull(SiteHours.of(mapOf("*" to "late"), zone))
    }

    /** The site sends the same times every day: the answer must change when only the saved day does. */
    @Test
    fun theMemoSeesTodaysHoursArriveWithTheSameText() {
        val memo = SiteHours.Memo()
        val today = LocalDate.of(2027, 1, 12)
        val text = SiteHours.encode(mapOf("*" to "16:30"))
        // asked before the site line brought today's state: yesterday's saved hours do not count
        assertNull(memo.hours("x", today, text, "2027-01-11", zone))
        // the line brings the same times, saved with today
        val c = memo.hours("x", today, text, "2027-01-12", zone)
        assertEquals(LocalTime.of(16, 30), c!!.timeOf("lift:b2"))
        // nothing changed: the same object, so a screen can key on it
        assertTrue(c === memo.hours("x", today, text, "2027-01-12", zone))
        // past the site's midnight the kept answer is not given again
        assertNull(memo.hours("x", today.plusDays(1), text, "2027-01-12", zone))
        assertNull(memo.hours("y", today, null, null, zone))
    }
}
