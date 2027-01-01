package app.skiin.history

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The sites of a recording file that this phone did not record (a restore, a transfer, an import): its day must be
 * read with the map of its site. Made-up lines in the format of a recording file.
 */
class RecSitesTest {
    private val t0 = 1_766_052_000_000L

    /** A P line as the recording service writes it: the time is field 2, the place fields 4 and 5. */
    private fun p(second: Int, lat: Double, lon: Double) =
        "P,1,${t0 + second * 1000L},0,$lat,$lon,1800.0,,12.0,,3.5,,180.0,gps,,,0"

    /** Two made-up sites: "a" around 47.0, 10.0 and "b" around 47.2, 10.5. */
    private val siteAt: (Double, Double) -> String? = { lat, lon ->
        when {
            Math.abs(lat - 47.0) < 0.05 && Math.abs(lon - 10.0) < 0.05 -> "a"
            Math.abs(lat - 47.2) < 0.05 && Math.abs(lon - 10.5) < 0.05 -> "b"
            else -> null
        }
    }

    @Test
    fun theSitesOfARestoredDayAreFound() {
        val lines = (0..120).map { p(it * 60, 47.0 + it * 0.0002, 10.0) } +
            // the drive to the other site, and an afternoon there
            (121..180).map { p(it * 60, 47.1, 10.25) } +
            (181..300).map { p(it * 60, 47.2, 10.5 + (it - 181) * 0.0002) }
        assertEquals(setOf("a", "b"), RecSites.of(lines.asSequence(), siteAt))
    }

    @Test
    fun aDayFarFromEverySiteAndLinesThatAreNoPositionGiveNothing() {
        val lines = listOf(
            "E,1,$t0,doze,on", "B,1,$t0,0,812.5", "", "P,1", "P,1,notatime,0,47.0,10.0", "P,1,$t0,0,x,y",
            // no place on earth
            "P,1,$t0,0,147.0,10.0,1800.0,,12.0,,3.5,,180.0,gps,,,0",
        ) + (0..60).map { p(it * 60, 32.08, 34.78) }
        assertTrue(RecSites.of(lines.asSequence(), siteAt).isEmpty())
    }

    @Test
    fun onePositionInTwoMinutesIsAsked() {
        var asked = 0
        val count: (Double, Double) -> String? = { _, _ -> asked++; null }
        // a fix every second for ten minutes, moving all the time
        RecSites.of((0..600).map { p(it, 47.0 + it * 0.0001, 10.0) }.asSequence(), count)
        assertEquals(6, asked)
        // and a phone that lies still all night is asked about once
        asked = 0
        RecSites.of((0..600).map { p(it * 60, 47.0, 10.0) }.asSequence(), count)
        assertEquals(1, asked)
    }

    @Test
    fun aFileThatIsNotInTimeOrderIsStillRead() {
        val lines = listOf(p(30_000, 32.08, 34.78), p(600, 47.0, 10.0))
        assertEquals(setOf("a"), RecSites.of(lines.asSequence(), siteAt))
    }
}
