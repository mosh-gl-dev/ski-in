package app.skiin.core.weather

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate

class WeatherTest {
    // the shape of v2/server/README.md, "Weather"; the numbers are made up
    private val body = """{"site":"aaaaaaaaaaaa","t":1000000,"source":"open-meteo","stale":false,"today":"2026-12-15",
        "now":{"temp_c":-4,"code":73,"wind_kmh":18,"snow_depth_cm":85},"new_snow_24h_cm":12.4,
        "days":[{"date":"2026-12-15","code":73,"tmin_c":-9,"tmax_c":-3,"snow_cm":10.5,"wind_kmh":25},
                {"date":"2026-12-16","code":0,"tmin_c":-11,"tmax_c":-2,"snow_cm":0.0,"wind_kmh":null},
                {"date":"not a day","code":0}]}"""

    @Test
    fun readsTheServerAnswer() {
        val f = WeatherJson.forecast(body)!!
        assertEquals("aaaaaaaaaaaa", f.site)
        assertEquals(LocalDate.of(2026, 12, 15), f.today)
        assertEquals(-4, f.now.tempC)
        assertEquals(Sky.SNOW, f.now.sky)
        assertEquals(85, f.now.snowDepthCm)
        assertEquals(12, f.freshSnowCm)
        assertEquals(2, f.days.size)            // the broken day is skipped
        assertEquals(Sky.CLEAR, f.day(LocalDate.of(2026, 12, 16))!!.sky)
        assertNull(f.day(LocalDate.of(2026, 12, 16))!!.windKmh)
    }

    @Test
    fun aBrokenAnswerIsNull() {
        assertNull(WeatherJson.forecast("not json"))
        assertNull(WeatherJson.forecast("[1,2]"))
    }

    @Test
    fun missingValuesStayMissing() {
        val f = WeatherJson.forecast("""{"site":"x","t":5,"now":{"temp_c":null,"code":null},"new_snow_24h_cm":0.4,"days":[]}""")!!
        assertNull(f.now.tempC)
        assertEquals(Sky.UNKNOWN, f.now.sky)
        assertNull(f.freshSnowCm)               // under 1 cm is not "שלג טרי"
    }

    @Test
    fun ageRules() {
        val f = WeatherJson.forecast(body)!!
        assertFalse(f.showAge(f.atMs + WeatherRules.FRESH_MS))
        assertTrue(f.showAge(f.atMs + WeatherRules.FRESH_MS + 1))
        assertTrue(f.showable(f.atMs + WeatherRules.SHOW_MAX_MS))
        assertFalse(f.showable(f.atMs + WeatherRules.SHOW_MAX_MS + 1))
    }

    @Test
    fun wmoCodes() {
        assertEquals(Sky.CLEAR, Sky.of(0))
        assertEquals(Sky.PARTLY, Sky.of(2))
        assertEquals(Sky.FOG, Sky.of(45))
        assertEquals(Sky.SNOW_SHOWERS, Sky.of(86))
        assertEquals(Sky.STORM, Sky.of(95))
        assertEquals(Sky.UNKNOWN, Sky.of(1234))
    }

    /** "יחידות" set to "רגל ומייל לשעה": snow is written in inches, one digit after the point below 10. */
    @Test
    fun snowInInches() {
        assertEquals("33", WeatherUnits.inches(85.0))           // 33.46
        assertEquals("4.7", WeatherUnits.inches(12.0))          // 4.72
        assertEquals("0.2", WeatherUnits.inches(0.5))           // the least snow a forecast day names
        assertEquals("1.0", WeatherUnits.inches(2.54))
        // 9.96 is "10", not "10.0" and not "9.9"
        assertEquals("10", WeatherUnits.inches(25.3))
        assertEquals("100", WeatherUnits.inches(254.0))
        // nothing, less than a twentieth of an inch, and values that are no amount
        assertEquals("0", WeatherUnits.inches(0.0))
        assertEquals("0", WeatherUnits.inches(0.1))
        assertEquals("0", WeatherUnits.inches(-3.0))
        assertEquals("0", WeatherUnits.inches(Double.NaN))
    }
}
