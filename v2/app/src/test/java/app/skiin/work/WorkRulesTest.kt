package app.skiin.work

import app.skiin.core.packs.PackNet
import app.skiin.core.packs.PackRules
import app.skiin.core.packs.QueueItem
import app.skiin.core.transfer.TransferRules
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** When a background job is planned, which network it waits for, and what a run does. */
class WorkRulesTest {
    private val day = TransferRules.BACKUP_EVERY_MS

    private fun run(
        onboardDone: Boolean = true, hasAccount: Boolean = true, parked: Boolean = false, autoBackup: Boolean = true,
        wifi: Boolean = true, recording: Boolean = false, flowRunning: Boolean = false, deletePending: Boolean = false,
        deletedWaiting: Boolean = false, hasSkiDays: Boolean = true, sinceBackupMs: Long = day, restoreDue: Boolean = false,
    ) = WorkRules.backupRun(
        onboardDone = onboardDone, hasAccount = hasAccount, parked = parked, autoBackup = autoBackup, wifi = wifi,
        recording = recording, flowRunning = flowRunning, deletePending = deletePending, deletedWaiting = deletedWaiting,
        hasSkiDays = hasSkiDays, sinceBackupMs = sinceBackupMs, restoreDue = restoreDue,
    )

    private fun country(cc: String, cellular: Boolean = false, paused: Boolean = false, fails: Int = 0, user: Boolean = true, retryAt: Long = 0L) =
        QueueItem(QueueItem.ofCountry(cc), 1L, cellular, paused, fails, user, retryAt)

    private fun site(id: String, fails: Int = 0) = QueueItem(QueueItem.ofSite(id), 2L, cellular = true, fails = fails, user = false)

    // ------------------------------------------------------------------ backup

    @Test
    fun theDailyJobIsPlannedOnlyWithTheSwitchOnAndNeverOnAParkedPhone() {
        assertTrue(WorkRules.backupDaily(onboardDone = true, autoBackup = true, parked = false))
        assertFalse(WorkRules.backupDaily(onboardDone = false, autoBackup = true, parked = false))
        assertFalse(WorkRules.backupDaily(onboardDone = true, autoBackup = false, parked = false))
        assertFalse(WorkRules.backupDaily(onboardDone = true, autoBackup = true, parked = true))
    }

    @Test
    fun theBackupGoesOnceADayOnWifiAfterTheRecordingStopped() {
        assertEquals(BackupRun.Backup, run())
        assertEquals(BackupRun.Skip, run(sinceBackupMs = day - 1))
        assertEquals(BackupRun.Skip, run(wifi = false))
        assertEquals(BackupRun.Skip, run(autoBackup = false))
        assertEquals(BackupRun.Skip, run(recording = true))
        assertEquals(BackupRun.Skip, run(flowRunning = true))
    }

    @Test
    fun theJobNeverMakesAnAccountAndNeverRunsOnAParkedPhone() {
        assertEquals(BackupRun.Skip, run(hasAccount = false))
        assertEquals(BackupRun.Skip, run(hasAccount = false, deletePending = true, deletedWaiting = true))
        assertEquals(BackupRun.Skip, run(parked = true))
        assertEquals(BackupRun.Skip, run(parked = true, deletePending = true, deletedWaiting = true))
        assertEquals(BackupRun.Skip, run(onboardDone = false, deletedWaiting = true))
    }

    @Test
    fun aPhoneWithNothingToSendStartsNoBackup() {
        assertEquals(BackupRun.Skip, run(hasSkiDays = false))
        // deletions are something to say: the backup takes them out of the server's copy
        assertEquals(BackupRun.Backup, run(hasSkiDays = false, deletedWaiting = true))
    }

    @Test
    fun whatWaitsToBeDeletedGoesOnAnyNetworkAndWithTheSwitchOff() {
        assertEquals(BackupRun.DeleteAll, run(deletePending = true, wifi = false, autoBackup = false))
        assertEquals(BackupRun.DeleteAll, run(deletePending = true, recording = true))
        assertEquals(BackupRun.Deleted, run(deletedWaiting = true, wifi = false))
        assertEquals(BackupRun.Deleted, run(deletedWaiting = true, autoBackup = false))
        assertEquals(BackupRun.Deleted, run(deletedWaiting = true, recording = true))
        assertEquals(BackupRun.Deleted, run(deletedWaiting = true, sinceBackupMs = 1_000L))
    }

    @Test
    fun thePendingJobIsPlannedOnlyWhenSomethingWaits() {
        assertFalse(WorkRules.backupPending(true, true, false, deletePending = false, deletedWaiting = false))
        assertTrue(WorkRules.backupPending(true, true, false, deletePending = true, deletedWaiting = false))
        assertTrue(WorkRules.backupPending(true, true, false, deletePending = false, deletedWaiting = true))
        assertFalse(WorkRules.backupPending(true, hasAccount = false, parked = false, deletePending = true, deletedWaiting = true))
        assertFalse(WorkRules.backupPending(true, hasAccount = true, parked = true, deletePending = true, deletedWaiting = true))
        assertFalse(WorkRules.backupPending(false, true, false, deletePending = true, deletedWaiting = true))
    }

    @Test
    fun aDeleteFromTheServerThatWaitsBehindARunningFlowKeepsTheJob() {
        // Skip would end the one-time job, and nothing would plan it again while the process lives
        assertEquals(BackupRun.Wait, run(deletePending = true, flowRunning = true))
        assertEquals(BackupRun.Wait, run(deletePending = true, flowRunning = true, autoBackup = false, wifi = false))
        // the dates of deleted days go first; the look after them finds the request still waiting
        assertEquals(BackupRun.Deleted, run(deletePending = true, flowRunning = true, deletedWaiting = true))
        // nothing waits: a running flow is no reason to try again
        assertEquals(BackupRun.Skip, run(flowRunning = true))
        assertEquals(BackupRun.DeleteAll, run(deletePending = true, flowRunning = false))
        // never on a phone that may not talk to the server
        assertEquals(BackupRun.Skip, run(deletePending = true, flowRunning = true, hasAccount = false))
        assertEquals(BackupRun.Skip, run(deletePending = true, flowRunning = true, parked = true))
    }

    @Test
    fun theBackupWaitsForTheDaysOfAMovedAccountToComeDown() {
        assertEquals(BackupRun.Skip, run(restoreDue = true))
        assertEquals(BackupRun.Deleted, run(restoreDue = true, deletedWaiting = true))
        assertEquals(BackupRun.DeleteAll, run(restoreDue = true, deletePending = true))
    }

    @Test
    fun aRunEndsOnlyWhenItsStepWentThrough() {
        assertTrue(WorkRules.backupOver(StepEnd.Done))
        // another backup or a flow of the screen runs: tried again, with no waiting inside the run
        assertFalse(WorkRules.backupOver(StepEnd.Busy))
        assertFalse(WorkRules.backupOver(StepEnd.Failed))
    }

    @Test
    fun thePlansAreLookedAtAgainWhenTheFirstRunEndsOrTheAccountChanges() {
        assertTrue(WorkRules.replans(WorkRules.PREFS_APP, "onboardDone"))
        assertTrue(WorkRules.replans(WorkRules.PREFS_APP, "autoBackup"))
        assertTrue(WorkRules.replans(WorkRules.PREFS_NET, "account"))
        // "התחל חשבון חדש בטלפון הזה" takes the mark away; a move away sets it
        assertTrue(WorkRules.replans(WorkRules.PREFS_NET, "parked"))
        // a cleared file ("מחק הכול")
        assertTrue(WorkRules.replans(WorkRules.PREFS_APP, null))
        assertTrue(WorkRules.replans(WorkRules.PREFS_NET, null))
        assertFalse(WorkRules.replans(WorkRules.PREFS_APP, "mapFirst"))
        assertFalse(WorkRules.replans(WorkRules.PREFS_NET, "base"))
        assertFalse(WorkRules.replans("skiin.transfer", "account"))
    }

    // ------------------------------------------------------------------ queue

    @Test
    fun theQueueJobIsPlannedOnlyWhenItemsWait() {
        assertTrue(WorkRules.queueJob(onboardDone = true, hasAccount = true, parked = false, waiting = true))
        assertFalse(WorkRules.queueJob(onboardDone = true, hasAccount = true, parked = false, waiting = false))
        assertFalse(WorkRules.queueJob(onboardDone = true, hasAccount = true, parked = true, waiting = true))
        assertFalse(WorkRules.queueJob(onboardDone = false, hasAccount = true, parked = false, waiting = true))
    }

    @Test
    fun theQueueJobNeverMakesAnAccount() {
        // a flush would make the account at its first call: the items of such a phone wait for a screen
        assertFalse(WorkRules.queueJob(onboardDone = true, hasAccount = false, parked = false, waiting = true))
    }

    @Test
    fun whatIsLeftInTheQueueIsTriedAgainButNotWhenOnlyANameIsMissing() {
        assertEquals(QueueEnd.Done, WorkRules.queueEnd(left = false, waitsName = false))
        assertEquals(QueueEnd.Retry, WorkRules.queueEnd(left = true, waitsName = false))
        assertEquals(QueueEnd.Done, WorkRules.queueEnd(left = true, waitsName = true))
    }

    // ------------------------------------------------------------------ packs

    @Test
    fun aDownloadWaitsForWifiUnlessMobileDataWasAllowed() {
        assertNull(WorkRules.packNet(emptyList(), autoUpdates = true))
        assertEquals(JobNet.Unmetered, WorkRules.packNet(listOf(country("AT")), autoUpdates = true))
        assertEquals(JobNet.Connected, WorkRules.packNet(listOf(country("AT", cellular = true)), autoUpdates = true))
        assertEquals(JobNet.Connected, WorkRules.packNet(listOf(country("AT"), country("FR", cellular = true)), autoUpdates = true))
        // a small published change goes on any network (spec 10, rule 11)
        assertEquals(JobNet.Connected, WorkRules.packNet(listOf(site("3e67d6a45d39")), autoUpdates = false))
    }

    @Test
    fun noJobForWhatCannotGoOnByItself() {
        assertNull(WorkRules.packNet(listOf(country("AT", paused = true)), autoUpdates = true))
        assertNull(WorkRules.packNet(listOf(country("AT", fails = PackRules.MAX_FAILS)), autoUpdates = true))
        // an automatic country update with "עדכון מפות אוטומטי" off
        assertNull(WorkRules.packNet(listOf(country("AT", user = false)), autoUpdates = false))
        assertEquals(JobNet.Unmetered, WorkRules.packNet(listOf(country("AT", user = false)), autoUpdates = true))
        // a paused item that was allowed mobile data does not open the job to mobile data
        assertEquals(
            JobNet.Unmetered,
            WorkRules.packNet(listOf(country("AT"), country("FR", cellular = true, paused = true)), autoUpdates = true),
        )
    }

    @Test
    fun aPlannedJobForTheSameNetworkStays() {
        assertEquals(Enqueue.Keep, WorkRules.packEnqueue(JobNet.Unmetered, JobNet.Unmetered))
        assertEquals(Enqueue.Replace, WorkRules.packEnqueue(JobNet.Unmetered, JobNet.Connected))
        assertEquals(Enqueue.Replace, WorkRules.packEnqueue(JobNet.Connected, JobNet.Unmetered))
        assertEquals(Enqueue.Replace, WorkRules.packEnqueue(null, JobNet.Unmetered))
    }

    @Test
    fun theJobHoldsTheProcessWhileSomethingRunsOrMayStart() {
        val q = listOf(country("AT"))
        fun holds(queue: List<QueueItem> = q, running: Set<String> = emptySet(), net: PackNet = PackNet.Wifi, guidance: Boolean = false, auto: Boolean = true) =
            WorkRules.packHolds(queue, running, net, nowMs = 1_000L, autoUpdates = auto, guidance = guidance)
        assertTrue(holds())
        assertTrue(holds(running = setOf(q[0].target), net = PackNet.Cellular))
        // waiting for Wi-Fi, without reception, or between two tries: nothing to hold the process for
        assertFalse(holds(net = PackNet.Cellular))
        assertFalse(holds(net = PackNet.None))
        assertFalse(holds(queue = listOf(country("AT", retryAt = 2_000L))))
        assertFalse(holds(queue = listOf(country("AT", paused = true))))
        assertFalse(holds(queue = emptyList()))
        // something that runs for a target no longer in the queue (deleted) is not waited for
        assertFalse(holds(queue = emptyList(), running = setOf("c:AT")))
        // an automatic country update waits for the end of guidance; what the user pressed does not
        assertFalse(holds(queue = listOf(country("AT", user = false)), guidance = true))
        assertTrue(holds(queue = listOf(country("AT", user = false))))
        assertTrue(holds(guidance = true))
        assertFalse(holds(queue = listOf(country("AT", user = false)), auto = false))
    }

    @Test
    fun howARunOfTheDownloadJobEnds() {
        assertEquals(PackEnd.Done, WorkRules.packEnd(need = null, mine = JobNet.Unmetered, timeUp = false))
        assertEquals(PackEnd.Done, WorkRules.packEnd(need = null, mine = JobNet.Unmetered, timeUp = true))
        assertEquals(PackEnd.Continue, WorkRules.packEnd(need = JobNet.Unmetered, mine = JobNet.Unmetered, timeUp = true))
        assertEquals(PackEnd.Retry, WorkRules.packEnd(need = JobNet.Unmetered, mine = JobNet.Unmetered, timeUp = false))
        // the item allowed for mobile data ended, the rest waits for Wi-Fi
        assertEquals(PackEnd.Replan, WorkRules.packEnd(need = JobNet.Unmetered, mine = JobNet.Connected, timeUp = false))
        assertEquals(PackEnd.Replan, WorkRules.packEnd(need = JobNet.Connected, mine = null, timeUp = true))
    }

    @Test
    fun theIdleWaitCoversOneLookOfTheDownloader() {
        assertTrue(WorkRules.PACK_IDLE_MS > PackRules.NET_POLL_MS)
        assertTrue(WorkRules.PACK_RUN_MS < 10 * 60_000L)
    }
}
