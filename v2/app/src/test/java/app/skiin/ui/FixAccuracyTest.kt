package app.skiin.ui

import app.skiin.core.units.Shown
import app.skiin.core.units.UnitName
import app.skiin.core.units.UnitSystem
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** The accuracy in the last-fix line of the recording screen follows the chosen units ("יחידות", spec 11). */
class FixAccuracyTest {
    @Test
    fun metricIsWholeMetres() {
        assertEquals(Shown("8", UnitName.M), fixAccuracy(8.2f, UnitSystem.Metric))
        assertEquals(Shown("25", UnitName.M), fixAccuracy(25f, UnitSystem.Metric))
    }

    @Test
    fun imperialIsFeetRoundedToTen() {
        // 8 m is 26.2 ft; 25 m, the line of a usable fix, is 82 ft
        assertEquals(Shown("30", UnitName.Ft), fixAccuracy(8f, UnitSystem.Imperial))
        assertEquals(Shown("80", UnitName.Ft), fixAccuracy(25f, UnitSystem.Imperial))
        assertEquals(Shown("10", UnitName.Ft), fixAccuracy(3f, UnitSystem.Imperial))
    }

    @Test
    fun aVeryGoodFixIsNotWrittenAsZeroFeet() {
        // 1.2 m is 3.9 ft, which rounds to 0: it is written as one step of the rounding
        assertEquals(Shown("10", UnitName.Ft), fixAccuracy(1.2f, UnitSystem.Imperial))
        assertEquals(Shown("10", UnitName.Ft), fixAccuracy(0.3f, UnitSystem.Imperial))
        assertEquals(Shown("10", UnitName.Ft), fixAccuracy(1.6f, UnitSystem.Imperial))
        assertEquals(Shown("1", UnitName.M), fixAccuracy(1.2f, UnitSystem.Metric))
        // a fix that reports an accuracy of exactly nothing stays 0
        assertEquals(Shown("0", UnitName.Ft), fixAccuracy(0f, UnitSystem.Imperial))
        assertEquals(Shown("0", UnitName.M), fixAccuracy(0f, UnitSystem.Metric))
    }

    @Test
    fun aFixWithoutAccuracyHasNoAmount() {
        assertNull(fixAccuracy(null, UnitSystem.Metric))
        assertNull(fixAccuracy(null, UnitSystem.Imperial))
    }
}
