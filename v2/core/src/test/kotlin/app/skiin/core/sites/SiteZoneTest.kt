package app.skiin.core.sites

import org.junit.Assert.assertEquals
import org.junit.Test
import java.time.Instant
import java.time.ZoneId

/**
 * The site's clock against the server's (v2/server/skiin/sites.py `utc_offset_min`, decision 71). Every expected
 * offset below was printed by the server's own function for the same country, longitude and moment.
 */
class SiteZoneTest {
    private fun offsetMin(cc: String, lon: Double, utc: String): Int =
        SiteZone.of(cc, lon).rules.getOffset(Instant.parse(utc + "Z")).totalSeconds / 60

    private fun check(cc: String, lon: Double, utc: String, server: Int) =
        assertEquals("$cc $lon $utc", server, offsetMin(cc, lon, utc))

    @Test
    fun europeWithTheSummerChangeAtTheServersMinute() {
        check("AT", 10.29, "2026-12-27T12:00:00", 60)
        check("AT", 10.29, "2026-07-01T12:00:00", 120)
        check("AT", 10.29, "2026-03-29T00:59:00", 60)
        check("AT", 10.29, "2026-03-29T01:00:00", 120)
        check("AT", 10.29, "2026-10-25T00:59:00", 120)
        check("AT", 10.29, "2026-10-25T01:00:00", 60)
        check("CH", 7.75, "2027-01-15T08:00:00", 60)
        check("FI", 24.0, "2027-02-01T08:00:00", 120)
        check("BG", 23.5, "2027-01-15T08:00:00", 120)
        check("BG", 23.5, "2027-07-15T08:00:00", 180)
        check("GB", -3.0, "2027-07-01T08:00:00", 60)
    }

    @Test
    fun northAmericaByTheLongitude() {
        // Colorado, Mountain time, both changes of 2027 at the server's minute
        check("US", -106.8, "2027-01-15T08:00:00", -420)
        check("US", -106.8, "2027-03-14T08:59:00", -420)
        check("US", -106.8, "2027-03-14T09:00:00", -360)
        check("US", -106.8, "2027-11-07T07:59:00", -360)
        check("US", -106.8, "2027-11-07T08:00:00", -420)
        check("US", -72.8, "2027-01-15T08:00:00", -300)
        check("CA", -123.0, "2027-01-15T08:00:00", -480)
        check("CA", -123.0, "2027-07-01T08:00:00", -420)
    }

    @Test
    fun fixedRowsAndTheLongitudeElsewhere() {
        check("JP", 138.0, "2027-01-15T08:00:00", 540)
        check("AU", 148.3, "2027-07-15T08:00:00", 600)
        check("NZ", 168.7, "2027-08-01T08:00:00", 720)
        check("CL", -70.3, "2027-07-15T08:00:00", -240)
        check("KZ", 77.0, "2027-01-15T08:00:00", 300)
        check("IN", 74.0, "2027-01-15T08:00:00", 330)
        check("TR", 29.0, "2027-01-15T08:00:00", 180)
        check("IR", 51.4, "2027-01-15T08:00:00", 210)
        check("RU", 41.0, "2027-01-15T08:00:00", 180)
        check("RU", 87.0, "2027-01-15T08:00:00", 360)
        check("XX", -68.0, "2027-01-15T08:00:00", -300)
        check("", 10.0, "2027-01-15T08:00:00", 60)
    }

    @Test
    fun europeanCountriesAreTheirOwnZones() {
        assertEquals(ZoneId.of("Europe/Vienna"), SiteZone.of("at", 10.29))
        assertEquals(ZoneId.of("Europe/Paris"), SiteZone.of("FR", 6.6))
    }

    @Test
    fun aHalfHourOfLongitudeRoundsToTheEvenHourAsPythonDoes() {
        assertEquals(240, SiteZone.baseMin(67.5))
        assertEquals(360, SiteZone.baseMin(82.5))
        assertEquals(-240, SiteZone.baseMin(-67.5))
        assertEquals(0, SiteZone.baseMin(Double.NaN))
    }
}
