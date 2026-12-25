package app.skiin.ui

import app.skiin.core.Rules
import org.junit.Assert.assertEquals
import org.junit.Test

/** The figures of "היום על ההר": ruling 11 of the rules file. */
class DayTextTest {
    @Test
    fun kilometresHaveOneDigitAfterThePoint() {
        assertEquals("31.4", DayText.km(31.4))
        assertEquals("31.4", DayText.km(31.44))
        assertEquals("31.5", DayText.km(31.46))
        assertEquals("0.0", DayText.km(0.0))
        assertEquals("7.0", DayText.km(7.0))
    }

    @Test
    fun dropIsRoundedToTenMetres() {
        assertEquals(10, Rules.DROP_ROUND_M)
        assertEquals("6,120", DayText.drop(6120))
        assertEquals("6,120", DayText.drop(6124))
        assertEquals("6,130", DayText.drop(6125))
        assertEquals("0", DayText.drop(4))
        assertEquals("10", DayText.drop(5))
        assertEquals("990", DayText.drop(994))
    }

    @Test
    fun aValueThatIsNotAnAmountIsWrittenAsZero() {
        assertEquals("0.0", DayText.km(Double.NaN))
        assertEquals("0.0", DayText.km(-3.0))
        assertEquals("0.0", DayText.km(Double.POSITIVE_INFINITY))
        assertEquals("0", DayText.drop(-50))
    }
}
