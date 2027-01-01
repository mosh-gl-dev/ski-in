package app.skiin.core.units

import app.skiin.core.units.UnitSystem.Imperial
import app.skiin.core.units.UnitSystem.Metric
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class UnitsTest {
    @Test
    fun theSampleRowOfSpec11() {
        // "122 ק״מ · 23,000 מ׳" and, after "רגל ומייל לשעה", "76 מייל · 75,460 רגל"
        assertEquals(Shown("122", UnitName.Km), Units.km(UnitRules.SAMPLE_KM * 1000, Metric))
        assertEquals(Shown("23,000", UnitName.M), Units.height(UnitRules.SAMPLE_DROP_M, Metric))
        assertEquals(Shown("76", UnitName.Mi), Units.km(UnitRules.SAMPLE_KM * 1000, Imperial))
        assertEquals(Shown("75,460", UnitName.Ft), Units.height(UnitRules.SAMPLE_DROP_M, Imperial))
    }

    @Test
    fun backToMetricIsExact() {
        // spec 11: "חזרה ל'מטרים וקמ״ש' מחזירה 122 ק״מ ו-23,000 מ׳ בדיוק": the stored value is never converted
        Units.km(122_000.0, Imperial)
        assertEquals("122", Units.km(122_000.0, Metric).number)
        assertEquals("23,000", Units.height(23_000.0, Metric).number)
    }

    @Test
    fun aFriendAt250MetresIs800Feet() {
        // rule 15's test: "חבר במרחק 250 מ׳ מוצג '800 רגל ממך'"
        assertEquals(Shown("800", UnitName.Ft), Units.meters(250.0, Imperial))
        assertEquals(Shown("250", UnitName.M), Units.meters(250.0, Metric))
        assertEquals(Shown("300", UnitName.M), Units.meters(287.0, Metric, stepM = 50))
    }

    @Test
    fun milesFromAFifthOfAMileWithTheDigitsOfTheKmFigure() {
        // 0.2 mile = 321.9 m: below it feet, from it miles
        assertEquals(UnitName.Ft, Units.km(321.0, Imperial, 1).unit)
        assertEquals(Shown("0.2", UnitName.Mi), Units.km(322.0, Imperial, 1))
        assertEquals(Shown("2.7", UnitName.Mi), Units.km(4_300.0, Imperial, 1))
        assertEquals(Shown("4.3", UnitName.Km), Units.km(4_300.0, Metric, 1))
        assertEquals(Shown("1,050", UnitName.Ft), Units.km(321.0, Imperial, 1))
    }

    @Test
    fun heightsRoundToTenFeet() {
        assertEquals("29,030", Units.height(8_849.0, Imperial).number)
        assertEquals("950", Units.height(951.0, Metric, stepM = 10).number)
    }

    @Test
    fun theFastestDescentInWholeMilesAnHour() {
        assertEquals(Shown("62", UnitName.Kmh), Units.speed(62.0, Metric))
        assertEquals(Shown("39", UnitName.Mph), Units.speed(62.0, Imperial))
    }

    @Test
    fun aPromiseInKmShowsBoth() {
        // "62 מייל (100 ק״מ)"
        assertEquals("62", Units.promiseMiles(100.0, Imperial))
        assertNull(Units.promiseMiles(100.0, Metric))
    }

    @Test
    fun aFriendsDistanceIsMetresThenKm() {
        // spec 05: "350 מ׳ ממך" rounded to 10, "1.2 ק״מ ממך" from a kilometre up
        assertEquals(Shown("350", UnitName.M), Units.away(348.0, Metric))
        assertEquals(Shown("1,000", UnitName.M), Units.away(996.0, Metric))
        assertEquals(Shown("1.2", UnitName.Km), Units.away(1_234.0, Metric))
        // rule 15: feet rounded to 50 below 0.2 mile, miles with the same one decimal above it
        assertEquals(Shown("800", UnitName.Ft), Units.away(250.0, Imperial))
        assertEquals(Shown("0.8", UnitName.Mi), Units.away(1_234.0, Imperial))
        assertEquals(Shown("0", UnitName.M), Units.away(Double.NaN, Metric))
    }

    @Test
    fun badValuesShowAsZero() {
        assertEquals("0", Units.km(Double.NaN, Metric).number)
        assertEquals("0", Units.height(-5.0, Imperial).number)
        assertEquals("0.0", Units.km(-1.0, Metric, 1).number)
    }

    @Test
    fun nothingIsZeroMilesAndNotZeroFeet() {
        // a colour of the grade split with no distance stood as "0 רגל" beside "19 מייל" and "9 מייל"
        assertEquals(Shown("0", UnitName.Mi), Units.km(0.0, Imperial))
        assertEquals(Shown("0.0", UnitName.Mi), Units.km(0.0, Imperial, 1))
        assertEquals(Shown("0", UnitName.Mi), Units.km(Double.NaN, Imperial))
        assertEquals(Shown("0", UnitName.Km), Units.km(0.0, Metric))
        // a friend who stands beside you is still a short distance: metric says "0 מ׳ ממך"
        assertEquals(Shown("0", UnitName.Ft), Units.away(0.0, Imperial))
        assertEquals(Shown("0", UnitName.Ft), Units.meters(0.0, Imperial))
    }

    @Test
    fun wholeMilesNeverWriteARealDistanceAsZero() {
        // 300 m was "1,000 רגל" and 600 m (0.37 mile) was "0 מייל": more skied, less shown
        assertEquals(Shown("1,000", UnitName.Ft), Units.km(300.0, Imperial))
        assertEquals(Shown("1,950", UnitName.Ft), Units.km(600.0, Imperial))
        assertEquals(Shown("2,300", UnitName.Ft), Units.km(700.0, Imperial))
        // from half a mile the whole-mile figure is 1
        assertEquals(Shown("1", UnitName.Mi), Units.km(805.0, Imperial))
        // with a digit after the point nothing changes
        assertEquals(Shown("0.4", UnitName.Mi), Units.km(600.0, Imperial, 1))
        assertEquals(Shown("0.4", UnitName.Mi), Units.away(600.0, Imperial))
    }

    @Test
    fun aTotalKeepsTheUnitOfItsTile() {
        // metric is the km figure exactly
        for (m in listOf(0.0, 300.0, 600.0, 31_400.0, 122_000.0)) {
            assertEquals(Units.km(m, Metric), Units.total(m, Metric))
            assertEquals(Units.km(m, Metric, 1), Units.total(m, Metric, 1))
        }
        // imperial: always miles, whatever the size
        assertEquals(Shown("76", UnitName.Mi), Units.total(122_000.0, Imperial))
        assertEquals(Shown("19.5", UnitName.Mi), Units.total(31_400.0, Imperial, 1))
        assertEquals(Shown("0", UnitName.Mi), Units.total(0.0, Imperial))
        assertEquals(Shown("0.0", UnitName.Mi), Units.total(0.0, Imperial, 1))
        assertEquals(Shown("0", UnitName.Mi), Units.total(Double.NaN, Imperial))
        // a real distance that whole miles would write as 0 gets digits, not feet and not a bare 0
        assertEquals(Shown("0.2", UnitName.Mi), Units.total(300.0, Imperial))
        assertEquals(Shown("0.4", UnitName.Mi), Units.total(600.0, Imperial))
        assertEquals(Shown("0.4", UnitName.Mi), Units.total(700.0, Imperial))
        assertEquals(Shown("1", UnitName.Mi), Units.total(1_000.0, Imperial))
        assertEquals(Shown("0.03", UnitName.Mi), Units.total(50.0, Imperial))
        assertEquals(Shown("0.1", UnitName.Mi), Units.total(161.0, Imperial, 1))
        assertEquals(Shown("0.03", UnitName.Mi), Units.total(50.0, Imperial, 1))
        // under the finest digit there is nothing to show
        assertEquals(Shown("0", UnitName.Mi), Units.total(5.0, Imperial))
        assertEquals(Shown("0.0", UnitName.Mi), Units.total(5.0, Imperial, 1))
    }

    @Test
    fun aTotalIsOnlyWrittenZeroWhenItIsNextToNothing() {
        // the grade split draws a piece of the bar for a colour whose figure is not "0"
        var m = 10.0
        while (m < 5_000.0) {
            val s = Units.total(m, Imperial)
            assertEquals(UnitName.Mi, s.unit)
            assertEquals("$m m", false, s.number == "0")
            m += 10.0
        }
    }

    @Test
    fun savedKeysComeBack() {
        for (s in UnitSystem.entries) assertEquals(s, UnitSystem.of(s.key))
        assertEquals(Metric, UnitSystem.of(null))
        assertEquals(Metric, UnitSystem.of("cubits"))
    }
}
