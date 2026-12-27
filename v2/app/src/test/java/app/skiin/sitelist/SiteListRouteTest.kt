package app.skiin.sitelist

import app.skiin.core.sites.Site
import app.skiin.core.sites.SiteCatalog
import app.skiin.core.sites.SiteList
import app.skiin.core.trips.SiteRef
import app.skiin.core.trips.SkiDay
import app.skiin.core.trips.Sum
import app.skiin.sites.SiteCounts
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.time.LocalDate

/** The list's first chip from my ski days, and when a counter's tag shows. Synthetic sites and days only. */
class SiteListRouteTest {
    private fun site(id: String, cc: String) = Site(id, id, "", listOf(cc), 46.0, 10.0, emptyList())
    private val catalog = SiteCatalog(listOf(site("aaaaaaaaaaaa", "AT"), site("bbbbbbbbbbbb", "FR")))

    private fun day(date: String, key: String, runs: Int) =
        SkiDay(LocalDate.parse(date), SiteRef(key, "", "", "", 0.0, 0.0, "UTC"), Sum(runs = runs), emptyList())

    @Test
    fun theLastSkiDayDecidesTheCountry() {
        val days = listOf(day("2026-01-10", "aaaaaaaaaaaa", 5), day("2026-02-10", "bbbbbbbbbbbb", 3))
        assertEquals("FR", lastHolidayCountry(days, catalog))
        // a day without a descent is no ski day
        assertEquals("AT", lastHolidayCountry(days.take(1) + day("2026-03-01", "bbbbbbbbbbbb", 0), catalog))
        // a site the catalogue does not know gives no country, and the default falls back to Austria
        assertNull(lastHolidayCountry(listOf(day("2026-01-10", "cccccccccccc", 4)), catalog))
        // ... but does not hide the holiday before it; and the date decides, not the order of the list
        assertEquals("FR", lastHolidayCountry(days + day("2026-03-01", "cccccccccccc", 4), catalog))
        assertEquals("FR", lastHolidayCountry(days.reversed(), catalog))
        assertEquals("AT", SiteList.defaultCountry(lastHolidayCountry(emptyList(), catalog), emptyList()))
    }

    @Test
    fun aTagShowsOnlyForAFreshCountOfOneOrMore() {
        val now = 10_000_000L
        // "אתר עם מונה 14 מציג '14 גולשי סקי-אין באתר עכשיו'. אתר עם מונה 0 לא מציג תג."
        assertEquals(14, SiteCounts.shown(14, now - 1_000, now))
        assertEquals(0, SiteCounts.shown(0, now - 1_000, now))
        assertEquals(0, SiteCounts.shown(null, now - 1_000, now))
        // "מונה שגילו מעל 5 דקות: התג לא מוצג"
        assertEquals(3, SiteCounts.shown(3, now - 5 * 60_000L, now))
        assertEquals(0, SiteCounts.shown(3, now - 5 * 60_000L - 1, now))
        // never asked
        assertEquals(0, SiteCounts.shown(3, 0L, now))
        assertEquals(0, SiteCounts.Now.WAITING.of("aaaaaaaaaaaa", now))
        assertEquals(2, SiteCounts.Now(mapOf("aaaaaaaaaaaa" to 2), now, offline = false).of("aaaaaaaaaaaa", now))
    }
}
