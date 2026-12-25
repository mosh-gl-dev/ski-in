package app.skiin.home

import org.junit.Assert.assertEquals
import org.junit.Test

/** The status strip of the home screens, spec 03 ("מצבים ותנאים"). */
class RecLineTest {
    private fun line(rec: Boolean = false, stopped: Boolean = false, inResort: Boolean = false, locOn: Boolean = true, missing: Int = 0) =
        RecLine.of(rec, stopped, inResort, locOn, missing)

    @Test
    fun farFromTheResortsIsCalmEvenWithMissingPermissions() {
        assertEquals(RecLine.Far, line())
        assertEquals(RecLine.Far, line(missing = 3, locOn = false))
    }

    @Test
    fun recordingWinsOverEverything() {
        assertEquals(RecLine.Recording, line(rec = true))
        assertEquals(RecLine.Recording, line(rec = true, inResort = true, missing = 1))
    }

    @Test
    fun warningsOnlyInAResort() {
        assertEquals(RecLine.LocationOff, line(inResort = true, locOn = false, missing = 2))
        assertEquals(RecLine.PermissionMissing, line(inResort = true, missing = 1))
    }

    @Test
    fun stoppedByHandShowsOnBothHomes() {
        assertEquals(RecLine.Stopped, line(stopped = true))
        assertEquals(RecLine.Stopped, line(stopped = true, inResort = true))
        assertEquals(RecLine.Stopped, line(inResort = true))
    }
}
