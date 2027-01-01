package app.skiin.core.avatar

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AvatarMergeTest {
    @Test fun theLaterSaveWins() {
        assertTrue(AvatarMerge.serverWins(localMs = 1_000, serverHas = true, serverMs = 2_000))
        assertFalse(AvatarMerge.serverWins(localMs = 2_000, serverHas = true, serverMs = 1_000))
        assertFalse(AvatarMerge.serverWins(localMs = 2_000, serverHas = true, serverMs = 2_000))   // the same save
    }

    @Test fun aNewPhoneTakesWhatTheServerHas() {
        assertTrue(AvatarMerge.serverWins(localMs = 0, serverHas = true, serverMs = null))
        assertTrue(AvatarMerge.serverWins(localMs = 0, serverHas = true, serverMs = 5))
        assertFalse(AvatarMerge.serverWins(localMs = 0, serverHas = false, serverMs = null))
    }

    @Test fun aServerFigureWithoutATimeNeverBeatsASave() {
        assertFalse(AvatarMerge.serverWins(localMs = 10, serverHas = true, serverMs = null))
    }

    @Test fun anImportedFigureWinsOnlyWhenItIsLaterOrThePhoneHasNone() {
        assertTrue(AvatarMerge.fileWins(localMs = 0, fileMs = 0))          // a phone that never saved one
        assertTrue(AvatarMerge.fileWins(localMs = 0, fileMs = 5))
        assertTrue(AvatarMerge.fileWins(localMs = 1_000, fileMs = 2_000))
        assertFalse(AvatarMerge.fileWins(localMs = 2_000, fileMs = 1_000))
        assertFalse(AvatarMerge.fileWins(localMs = 2_000, fileMs = 2_000))  // the same save: nothing to do
        assertFalse(AvatarMerge.fileWins(localMs = 10, fileMs = 0))        // a file that does not say when
    }

    @Test fun retriesWaitLongerUpToFifteenMinutes() {
        assertEquals(30_000L, AvatarMerge.retryMs(1))
        assertEquals(60_000L, AvatarMerge.retryMs(2))
        assertEquals(120_000L, AvatarMerge.retryMs(3))
        assertEquals(15 * 60_000L, AvatarMerge.retryMs(10))
        assertEquals(15 * 60_000L, AvatarMerge.retryMs(1_000))
        assertEquals(30_000L, AvatarMerge.retryMs(0))
    }

    @Test fun onlyARefusalThatCannotChangeEndsASave() {
        for (status in listOf(400, 401, 403, 404, 409, 413)) assertTrue("$status", AvatarMerge.givesUp(status))
        // no answer, a server that is down or restarting, a timeout, too many calls: the save waits and is sent again
        for (status in listOf(0, 408, 429, 500, 502, 503, 504)) assertFalse("$status", AvatarMerge.givesUp(status))
    }
}
