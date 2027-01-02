package app.skiin.work

import app.skiin.core.packs.PackNet
import app.skiin.core.packs.PackQueue
import app.skiin.core.packs.PackRules
import app.skiin.core.packs.QueueItem
import app.skiin.core.packs.QueueState
import app.skiin.core.transfer.BackupCheck
import app.skiin.core.transfer.BackupStep

/** The network a background job waits for. [tag] marks the job, so the plan can tell what an enqueued one waits for. */
enum class JobNet(val tag: String) {
    /** Any network with reception. */
    Connected("net:any"),

    /** Wi-Fi, or any network Android says is not metered (the same test as PackNets.now). */
    Unmetered("net:unmetered"),
}

/** What one run of the backup job does. */
enum class BackupRun {
    /** Nothing is due, or the phone may not talk to the server with an account. */
    Skip,

    /** Only the dates of the days deleted on this phone go to the server. */
    Deleted,

    /** A "מחק מהשרת" that waits is sent. */
    DeleteAll,

    /** The daily backup. */
    Backup,

    /**
     * A "מחק מהשרת" waits and cannot go now, because a flow of the open app runs: the job is tried again, so the
     * one-time job does not end before the request has really gone.
     */
    Wait,
}

/** How a step of the backup job ended (what TransferModel's quiet functions answer). */
enum class StepEnd {
    /** It went through, or there was nothing to send. */
    Done,

    /** A flow of the open app or another backup runs right now: nothing was started. */
    Busy,

    /** No answer, a refusal of the server, or "מחק הכול" in the middle. */
    Failed,
}

/** How a run of the queue job ends. */
enum class QueueEnd { Done, Retry }

/** How a run of the map download job ends. */
enum class PackEnd {
    /** Nothing is left that a job can help with. */
    Done,

    /** The time of one run is over and the download still goes: the next run follows at once. */
    Continue,

    /** Nothing can run now (a failed try waits, guidance runs): tried again with the backoff. */
    Retry,

    /** What is left waits for another network than this job does: it is planned again. */
    Replan,
}

/** Whether a job that is asked for leaves the one already planned alone or takes its place. */
enum class Enqueue { Keep, Replace }

/**
 * The rules of the background jobs (WorkManager): when a job is planned, which network it waits for and what a run
 * does. Plain values in, so tests hold them. The jobs add no rule of their own to the backup, the queue or the
 * downloads: those stay in BackupCheck, ItemQueue and PackQueue.
 */
object WorkRules {
    /**
     * How often the backup job looks whether a backup is due. The backup itself stays once in 24 hours
     * (TransferRules.BACKUP_EVERY_MS); looking more often is what brings it "אחרי סוף יום הגלישה": the first look
     * on Wi-Fi after the recording stopped. Not in the spec.
     */
    const val BACKUP_LOOK_HOURS = 3L

    /** Not in the spec: the first wait after a run that has to be tried again; doubled each time by WorkManager. */
    const val BACKUP_BACKOFF_MIN = 10L
    const val QUEUE_BACKOFF_S = 30L
    const val PACK_BACKOFF_S = 30L

    /** One run of a job may last 10 minutes (Android); the download job ends its run a little before. */
    const val PACK_RUN_MS = 9 * 60_000L

    /** How often the download job looks at the downloader. */
    const val PACK_LOOK_MS = 5_000L

    /**
     * The download job ends when nothing ran and nothing could run for this long: longer than the downloader's own
     * look at the network (PackRules.NET_POLL_MS), so it had its chance to start what waits.
     */
    const val PACK_IDLE_MS = PackRules.NET_POLL_MS + 15_000L

    // ------------------------------------------------------------------ the daily backup

    /**
     * Is the periodic backup job planned. Not before the first run is done, not with the switch off, and never on
     * the old phone of a moved account ([parked]). The account is asked only when the job runs ([backupRun]), so a
     * phone whose first backup makes its account in the open app has the job from then on.
     */
    fun backupDaily(onboardDone: Boolean, autoBackup: Boolean, parked: Boolean): Boolean = onboardDone && autoBackup && !parked

    /**
     * Is the one-time job for what waits for the server on any network planned: a "מחק מהשרת" that did not arrive,
     * or days deleted on the phone that the server was not told of. Whatever the backup switch says, as in BackupCheck.
     */
    fun backupPending(onboardDone: Boolean, hasAccount: Boolean, parked: Boolean, deletePending: Boolean, deletedWaiting: Boolean): Boolean =
        onboardDone && hasAccount && !parked && (deletePending || deletedWaiting)

    /**
     * What a run of the backup job does. Without an account it does nothing, so the job never makes one; a parked
     * phone does nothing. The order is that of [BackupCheck]. The backup waits while the recording runs (spec 11:
     * "פעם ביום, אחרי סוף יום הגלישה"), and is not started on a phone with nothing to send ([hasSkiDays], or
     * deletions). The deleted dates are small and go in any case.
     *
     * [flowRunning]: a flow of the open app or another backup runs. A "מחק מהשרת" that waits behind it is [BackupRun.Wait]
     * and not Skip, so the job stays until the request went. [restoreDue]: the ski days of an account that moved to
     * this phone did not come down yet; the backup waits for them as in the open app (the restore goes first), and
     * the job itself never starts a restore.
     */
    fun backupRun(
        onboardDone: Boolean, hasAccount: Boolean, parked: Boolean, autoBackup: Boolean, wifi: Boolean, recording: Boolean,
        flowRunning: Boolean, deletePending: Boolean, deletedWaiting: Boolean, hasSkiDays: Boolean, sinceBackupMs: Long,
        restoreDue: Boolean = false,
    ): BackupRun {
        if (!onboardDone || !hasAccount || parked) return BackupRun.Skip
        val small = if (deletedWaiting) BackupRun.Deleted else BackupRun.Skip
        return when (BackupCheck.next(onboardDone, autoBackup, wifi, flowRunning, deletePending, sinceBackupMs)) {
            BackupStep.DeleteOnServer -> BackupRun.DeleteAll
            BackupStep.Backup -> if (recording || restoreDue || !(hasSkiDays || deletedWaiting)) small else BackupRun.Backup
            BackupStep.Nothing -> when {
                deletedWaiting -> BackupRun.Deleted
                flowRunning && deletePending -> BackupRun.Wait
                else -> BackupRun.Skip
            }
        }
    }

    /**
     * Is the run over, or is the job tried again with its backoff. Only a step that went through ends it: one that
     * failed or found another flow running is tried again at once by the answer, with no waiting inside the run.
     */
    fun backupOver(end: StepEnd): Boolean = end == StepEnd.Done

    /**
     * Does a change of a stored value ask for the plans to be looked at again. [file] is the preferences file and
     * [key] the value that changed; null is a clearing of the whole file. The values are those the plans read: the
     * end of the first run and the backup switch (Prefs), the account and the mark of a moved account (Api).
     */
    fun replans(file: String, key: String?): Boolean = when (file) {
        PREFS_APP -> key == null || key == "onboardDone" || key == "autoBackup"
        PREFS_NET -> key == null || key == "account" || key == "parked"
        else -> false
    }

    /** The preferences files of Prefs and of net/Api.kt. */
    const val PREFS_APP = "skiin"
    const val PREFS_NET = "skiin.net"

    // ------------------------------------------------------------------ the community queue

    /**
     * Is the queue job planned, and does a run of it send: only when items wait, never on a parked phone (its items
     * would be refused), and never on a phone without an account: the first call of a flush would make one, and no
     * job makes an account (decision 162). Such items wait for a flush of a screen.
     */
    fun queueJob(onboardDone: Boolean, hasAccount: Boolean, parked: Boolean, waiting: Boolean): Boolean =
        onboardDone && hasAccount && !parked && waiting

    /**
     * After a flush. Items that wait only for a display name are not tried again by the job: only a screen can ask
     * the name, and it flushes when the name is given. Anything else that is left (no answer, a server failure, a
     * full day) is tried again later.
     */
    fun queueEnd(left: Boolean, waitsName: Boolean): QueueEnd = if (!left || waitsName) QueueEnd.Done else QueueEnd.Retry

    // ------------------------------------------------------------------ the map downloads

    /**
     * The items a job can help: not paused, not given up ("ההורדה לא הצליחה" waits for "נסה שוב"), and an automatic
     * country update only while "עדכון מפות אוטומטי" is on (as the downloader's own loop).
     */
    fun packWanted(queue: List<QueueItem>, autoUpdates: Boolean): List<QueueItem> =
        queue.filter { !it.paused && it.fails < PackRules.MAX_FAILS && (it.user || it.country == null || autoUpdates) }

    /**
     * The network the download job waits for, or null when no job is needed. Wi-Fi, unless an item was approved
     * for mobile data ("ברשת שאושרה לה"): then any network, and the downloader itself still holds each item to its
     * own network.
     */
    fun packNet(queue: List<QueueItem>, autoUpdates: Boolean): JobNet? {
        val wanted = packWanted(queue, autoUpdates)
        return when {
            wanted.isEmpty() -> null
            wanted.any { it.cellular } -> JobNet.Connected
            else -> JobNet.Unmetered
        }
    }

    /** A job that waits for the wanted network already stays (with its backoff); another one is replaced. */
    fun packEnqueue(planned: JobNet?, want: JobNet): Enqueue = if (planned == want) Enqueue.Keep else Enqueue.Replace

    /**
     * Does the download job keep the process alive now: something runs, or something may start on this network.
     * An automatic country update does not count while guidance runs (the downloader does not start it then).
     */
    fun packHolds(
        queue: List<QueueItem>, running: Set<String>, net: PackNet, nowMs: Long, autoUpdates: Boolean, guidance: Boolean,
    ): Boolean {
        if (queue.any { it.target in running }) return true
        return packWanted(queue, autoUpdates).any {
            (it.user || it.country == null || !guidance) && PackQueue.state(it, net, nowMs) == QueueState.Ready
        }
    }

    /** How a run ends: [need] is what the queue asks for now, [mine] what this job waited for. */
    fun packEnd(need: JobNet?, mine: JobNet?, timeUp: Boolean): PackEnd = when {
        need == null -> PackEnd.Done
        need != mine -> PackEnd.Replan
        timeUp -> PackEnd.Continue
        else -> PackEnd.Retry
    }
}
