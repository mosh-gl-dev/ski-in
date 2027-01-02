package app.skiin.community

import app.skiin.core.packs.QueueState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** "איפה על ההר" of "הוספת מידע" for a site whose map is not on the phone (spec 07). */
class WhereRulesTest {
    @Test
    fun withTheMapTheTapOpensThePoint() {
        assertEquals(WhereTap.PICK, WhereRules.tap(mapHere = true, load = null))
        assertEquals(WhereTap.PICK, WhereRules.tap(mapHere = true, load = WhereLoad.RUNNING))
    }

    @Test
    fun withoutTheMapTheTapAsksToDownloadIt() {
        assertEquals(WhereTap.ASK, WhereRules.tap(mapHere = false, load = null))
    }

    @Test
    fun aDownloadOnItsWayIsNotAskedForAgain() {
        assertEquals(WhereTap.WAIT, WhereRules.tap(mapHere = false, load = WhereLoad.RUNNING))
        for (l in listOf(WhereLoad.PAUSED, WhereLoad.STOPPED, WhereLoad.WAITING_WIFI, WhereLoad.FAILED, WhereLoad.QUEUED)) {
            assertEquals(WhereTap.PACKS, WhereRules.tap(mapHere = false, load = l))
        }
    }

    @Test
    fun theLineReadsTheQueueLikeTheDownloadsScreen() {
        assertNull(WhereRules.load(null, running = false, percent = 0))
        assertEquals(WhereLoad.RUNNING, WhereRules.load(QueueState.Ready, running = true, percent = 0))
        assertEquals(WhereLoad.RUNNING, WhereRules.load(QueueState.WaitingWifi, running = true, percent = 40))
        assertEquals(WhereLoad.PAUSED, WhereRules.load(QueueState.Paused, running = false, percent = 40))
        assertEquals(WhereLoad.FAILED, WhereRules.load(QueueState.Failed, running = false, percent = 40))
        assertEquals(WhereLoad.WAITING_WIFI, WhereRules.load(QueueState.WaitingWifi, running = false, percent = 0))
        assertEquals(WhereLoad.STOPPED, WhereRules.load(QueueState.NoSignal, running = false, percent = 0))
        assertEquals(WhereLoad.STOPPED, WhereRules.load(QueueState.Backoff, running = false, percent = 10))
        assertEquals(WhereLoad.STOPPED, WhereRules.load(QueueState.Ready, running = false, percent = 10))
        assertEquals(WhereLoad.QUEUED, WhereRules.load(QueueState.Ready, running = false, percent = 0))
    }

    @Test
    fun theFormGoesOnToThePointWhenTheMapArrives() {
        assertFalse(WhereRules.goOn(wanted = true, mapHere = false, busy = false))
        assertTrue(WhereRules.goOn(wanted = true, mapHere = true, busy = false))
        assertFalse(WhereRules.goOn(wanted = false, mapHere = true, busy = false))       // nobody asked for the point
        assertFalse(WhereRules.goOn(wanted = true, mapHere = true, busy = true))         // a send is on its way
    }
}
