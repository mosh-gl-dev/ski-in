package app.skiin.core.globe

import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The globe opening on the country chosen in "איפה אתה גולש בעיקר" (spec 11), made-up places. */
class GlobeCountryTest {
    private val sites = listOf(
        site("w", "West", 47.0, 10.0),
        site("e", "East", 47.6, 15.8),
        site("s", "South", 46.8, 13.8),
        site("fr", "France", 45.3, 6.6, country = "FR"),
    )
    private val aspect = 2280.0 / 1080.0

    @Test
    fun everySiteOfTheCountryIsOnTheScreen() {
        val o = GlobeOpen.country(sites, "AT", aspect)!!
        val cam = phoneCam(o[0], o[1], o[2])
        val p = FloatArray(2)
        for (s in sites.filter { it.countries[0] == "AT" }) {
            assertTrue(s.en, cam.project(s.lat, s.lon, p) && p[0] in 0f..1080f && p[1] in 0f..2280f)
        }
        // centred between them, not on one of them
        assertTrue(o[1] in 10.5..15.5)
    }

    @Test
    fun aCountryWithoutSitesGivesNothing() {
        assertNull(GlobeOpen.country(sites, "JP", aspect))
    }
}
