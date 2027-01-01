package app.skiin.settings

import app.skiin.R
import app.skiin.core.units.Shown
import app.skiin.core.units.UnitName
import app.skiin.core.units.UnitSystem
import app.skiin.core.units.Units
import app.skiin.nav.TestStrings
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * "יחידות" (spec 11; spec 10, rule 15): the chosen units reach every screen that shows a distance, a height or a
 * speed. The screens themselves need a phone; what is checked here is what they are built from: the texts that take
 * a whole amount, the word of every unit, and that no such screen still formats a metric figure by itself.
 */
class UnitStringsTest {
    private val unitFile = File("src/main/res/values/strings_units.xml").readText()

    private fun s(id: Int, vararg args: Any) = TestStrings.text(id, args)

    /** A number and its unit as a line of text, without the direction marks of R.string.unit_amount. */
    private fun amount(v: Shown) = v.number + " " + s(unitRes(v.unit))

    /** A text without its direction marks. TestStrings reads the XML as written, where a mark is still "&#x2066;". */
    private fun plain(text: String) = text.replace("&#x2066;", "").replace("&#x2069;", "").replace("\u2066", "").replace("\u2069", "")

    @Test
    fun everyUnitHasAWord() {
        assertEquals(listOf("ק״מ", "מ׳", "מייל", "רגל", "קמ״ש", "מייל לשעה"), UnitName.entries.map { s(unitRes(it)) })
    }

    @Test
    fun aTextThatTakesAnAmountNamesNoUnitItself() {
        // one text serves both systems, so a unit written into it would be wrong in one of them
        val texts = Regex("<string name=\"([^\"]+)\">(.*?)</string>").findAll(unitFile).map { it.groupValues[1] to it.groupValues[2] }.toList()
        assertTrue(texts.size > 20)
        for ((name, text) in texts) {
            if (name == "st_most_mi") continue // the imperial twin of "הכי הרבה ק״מ ביום"
            for (unit in listOf("ק״מ", "מ׳", "קמ״ש", "מייל", "רגל")) assertFalse("$name names $unit", text.contains(unit))
        }
    }

    @Test
    fun aFriendsDistanceInBothSystems() {
        // spec 05 and rule 15's own test: "חבר במרחק 250 מ׳ מוצג '800 רגל ממך'"
        assertEquals("250 מ׳ ממך", s(R.string.grp_away, amount(Units.away(250.0, UnitSystem.Metric))))
        assertEquals("800 רגל ממך", s(R.string.grp_away, amount(Units.away(250.0, UnitSystem.Imperial))))
        assertEquals("1.2 ק״מ ממך", s(R.string.grp_away, amount(Units.away(1_234.0, UnitSystem.Metric))))
    }

    @Test
    fun theFiguresOfADayInBothSystems() {
        // "31.4 ק״מ גלישה · 6,120 מ׳ ירידה" and the same day in miles and feet
        val km = Units.km(31_400.0, UnitSystem.Imperial, 1)
        val drop = Units.height(6_120.0, UnitSystem.Imperial, 10)
        assertEquals("19.5", km.number)
        assertEquals("מייל גלישה", s(R.string.today_km_u, s(unitRes(km.unit))))
        assertEquals("20,080", drop.number)
        assertEquals("רגל ירידה", s(R.string.today_drop_u, s(unitRes(drop.unit))))
        assertEquals("ק״מ גלישה", s(R.string.today_km_u, s(unitRes(Units.km(31_400.0, UnitSystem.Metric, 1).unit))))
        assertEquals("ממוצע 24 מייל לשעה", s(R.string.tl_avg_u, amount(Units.speed(38.0, UnitSystem.Imperial))))
        assertEquals("ממוצע 38 קמ״ש", s(R.string.tl_avg_u, amount(Units.speed(38.0, UnitSystem.Metric))))
    }

    @Test
    fun thePrivacyRangeIsAPromise() {
        // spec 11: "טקסט שהוא התחייבות, כמו '100 ק״מ' במסך הפרטיות, מוצג '62 מייל (100 ק״מ)'"
        assertEquals("62", Units.promiseMiles(100.0, UnitSystem.Imperial))
        // the promise is built from the texts promiseKm fills, with its arguments in its order: the miles as text
        // first, the km as a whole number second. A swapped pair or a changed %d fails here and not on a phone.
        val imperial = plain(s(R.string.unit_promise_imperial, Units.promiseMiles(100.0, UnitSystem.Imperial)!!, 100))
        assertEquals("62 מייל (100 ק״מ)", imperial)
        val metric = plain(s(R.string.unit_promise_metric, 100))
        assertEquals("100 ק״מ", metric)
        assertEquals("יותר מ-62 מייל (100 ק״מ) מכל אתר", s(R.string.privacy_s1_u, imperial))
        assertEquals("יותר מ-100 ק״מ מכל אתר", s(R.string.privacy_s1_u, metric))
    }

    @Test
    fun thePromiseIsFilledAsItsTextsExpect() {
        // promiseKm is a composable, so no test calls it: its call is checked as text against the two strings
        val code = File("src/main/java/app/skiin/settings/AppUnits.kt").readText()
        assertTrue(code.contains("stringResource(R.string.unit_promise_metric, km)"))
        assertTrue(code.contains("stringResource(R.string.unit_promise_imperial, miles, km)"))
        val strings = File("src/main/res/values/strings_settings2.xml").readText()
        val imperial = Regex("<string name=\"unit_promise_imperial\">(.*?)</string>").find(strings)!!.groupValues[1]
        assertTrue(imperial.indexOf("%1\$s") in 0 until imperial.indexOf("מייל"))
        assertTrue(imperial.indexOf("%2\$d") in imperial.indexOf("מייל") until imperial.indexOf("ק״מ"))
    }

    @Test
    fun theLastFixLineTakesItsAccuracyWhole() {
        // the recording screen: the text names no unit, so one text serves both systems
        val text = File("src/main/res/values/strings_w5_units2.xml").readText()
        for (unit in listOf("ק״מ", "מ׳", "קמ״ש", "מייל", "רגל")) assertFalse("strings_w5_units2 names $unit", Regex(">[^<]*$unit[^<]*</string>").containsMatchIn(text))
        assertEquals("מיקום אחרון: לפני 3 שנ׳, דיוק 8 מ׳", s(R.string.rec_last_fix_u, "3 שנ׳", amount(Units.height(8.0, UnitSystem.Metric))))
        assertEquals("מיקום אחרון: לפני 3 שנ׳, דיוק 30 רגל", s(R.string.rec_last_fix_u, "3 שנ׳", amount(Units.height(8.0, UnitSystem.Imperial))))
    }

    @Test
    fun noScreenOfTheseFoldersWritesAMetricFigureByItself() {
        // the texts with a unit written into them, which these screens used before the units reached them
        val old = listOf(
            "R.string.hs_km", "R.string.tl_km", "R.string.tl_drop", "R.string.tl_avg,", "R.string.tl_up,", "R.string.tl_down,", "R.string.tl_lift_up,",
            "R.string.tl_lift_down,", "R.string.est_line,", "R.string.grades_says,", "R.string.trip_day_sub,", "R.string.travel_flight_km",
            "R.string.today_km)", "R.string.today_drop)", "R.string.holiday_km", "R.string.day_km", "R.string.day_up,", "R.string.day_down,",
            "R.string.day_times,", "R.string.nav_unit_km", "R.string.nav_run_detail,", "R.string.nav_run_detail_then,", "R.string.nav_lift_detail_up,",
            "R.string.nav_lift_detail_down,", "R.string.nav_profile_peak,", "R.string.nav_profile_end,", "R.string.nav_waiting_at,",
            "R.string.grp_m_away", "R.string.grp_km_away", "R.string.sites_km,", "R.string.sites_top,", "R.string.privacy_s1,", "R.string.privacy_s2,",
            "R.string.privacy_s3_text,", "R.string.privacy_s4,", "R.string.privacy_ring_says,", "R.string.unit_kmh", "DayText.",
            "R.string.globe_km,", "R.string.globe_top,", "R.string.rec_last_fix,",
        )
        val root = File("src/main/java/app/skiin")
        for (dir in listOf("history", "stats", "nav", "home", "sitelist", "dev", "group", "onboard", "globe", "ui")) {
            for (f in File(root, dir).walkTopDown().filter { it.isFile && it.name.endsWith(".kt") }) {
                val code = f.readText()
                for (o in old) assertFalse("${f.name} still uses $o", code.contains(o))
            }
        }
    }
}
