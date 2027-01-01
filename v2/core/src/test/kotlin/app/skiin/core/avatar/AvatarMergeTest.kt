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

    @Test fun retriesWaitLongerUpToFifteenMinutes() {
        assertEquals(30_000L, AvatarMerge.retryMs(1))
        assertEquals(60_000L, AvatarMerge.retryMs(2))
        assertEquals(120_000L, AvatarMerge.retryMs(3))
        assertEquals(15 * 60_000L, AvatarMerge.retryMs(10))
        assertEquals(15 * 60_000L, AvatarMerge.retryMs(1_000))
        assertEquals(30_000L, AvatarMerge.retryMs(0))
    }
}
