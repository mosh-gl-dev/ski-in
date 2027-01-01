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
    fun savedKeysComeBack() {
        for (s in UnitSystem.entries) assertEquals(s, UnitSystem.of(s.key))
        assertEquals(Metric, UnitSystem.of(null))
        assertEquals(Metric, UnitSystem.of("cubits"))
    }
}
