package app.skiin.home

import app.skiin.core.sites.RecMode
import org.junit.Assert.assertEquals
import org.junit.Test

/** The status strip of the home screens, spec 03 ("מצבים ותנאים"). */
class RecLineTest {
    private fun line(rec: Boolean = false, mode: RecMode = RecMode.Sleeping, pretend: Boolean = false, locOn: Boolean = true, missing: Int = 0) =
        RecLine.of(rec, mode, pretend, locOn, missing)

    @Test
    fun farFromTheResortsIsCalmEvenWithMissingPermissions() {
        assertEquals(RecLine.Far, line())
        assertEquals(RecLine.Far, line(missing = 3, locOn = false))
    }

    @Test
    fun insideTheRangeBeforeArrivingItOnlyChecks() {
        assertEquals(RecLine.Checking, line(mode = RecMode.Checking))
        // arrived, and the opening that starts the recording is this very moment
        assertEquals(RecLine.Checking, line(mode = RecMode.Waiting))
    }

    @Test
    fun recordingWinsOverEverythingButAMissingPermission() {
        assertEquals(RecLine.Recording, line(rec = true, mode = RecMode.Recording))
        assertEquals(RecLine.PermissionMissing, line(rec = true, mode = RecMode.Recording, missing = 1))
        // recording by hand far from the resorts (development) shows as recording too
        assertEquals(RecLine.Recording, line(rec = true))
    }

    @Test
    fun warningsOnlyInsideTheRange() {
        assertEquals(RecLine.LocationOff, line(mode = RecMode.Blocked, locOn = false, missing = 2))
        assertEquals(RecLine.PermissionMissing, line(mode = RecMode.Blocked, missing = 1))
        assertEquals(RecLine.PermissionMissing, line(mode = RecMode.Checking, missing = 1))
        assertEquals(RecLine.LocationOff, line(mode = RecMode.Waiting, locOn = false))
    }

    @Test
    fun stoppedByHandShowsOnBothHomes() {
        assertEquals(RecLine.Stopped, line(mode = RecMode.Stopped))
        assertEquals(RecLine.Stopped, line(mode = RecMode.Stopped, missing = 2, locOn = false))
    }

    @Test
    fun pretendingToBeAtAResortOffersToRecordByHand() {
        assertEquals(RecLine.Stopped, line(pretend = true))
        assertEquals(RecLine.Stopped, line(mode = RecMode.Checking, pretend = true))
        assertEquals(RecLine.PermissionMissing, line(pretend = true, missing = 1))
    }
}
