package app.skiin.work

import app.skiin.planner.PlanSync
import android.content.Context
import android.content.SharedPreferences
import android.util.Log
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequest
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import app.skiin.Prefs
import app.skiin.community.ItemQueue
import app.skiin.core.packs.QueueItem
import app.skiin.net.Api
import app.skiin.packs.PackDownloads
import app.skiin.packs.PackLocal
import app.skiin.transfer.TransferModel
import app.skiin.transfer.TransferPrefs
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/**
 * The background jobs of the app (WorkManager, decision: jobs with constraints and no new foreground service):
 * the daily backup, the queue of added items, and the map downloads. Each job has one name, so it is planned once
 * however often it is asked for, and none is planned when it has nothing to do. The jobs only call what the open
 * app calls (TransferModel, ItemQueue, PackDownloads); the rules are in [WorkRules].
 *
 * Every function here returns at once and never throws: the work is done off the calling thread. None of it touches
 * the recording service.
 */
object WorkPlan {
    const val BACKUP_DAILY = "skiin.backup.daily"
    const val BACKUP_PENDING = "skiin.backup.pending"
    const val QUEUE = "skiin.queue"
    const val PACKS = "skiin.packs"

    /** The jobs that work with the account: "מחק הכול" cancels them ([cancelAll]). */
    private val ACCOUNT_JOBS = listOf(BACKUP_DAILY, BACKUP_PENDING, QUEUE)

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val watching = AtomicBoolean(false)

    /**
     * The plans are looked at again when a value they read changes: the end of the first run, the backup switch,
     * the account (made, moved to this phone, deleted) and the mark of a moved account ("התחל חשבון חדש בטלפון
     * הזה"). So no screen has to remember to call here. Kept in fields: the system holds such listeners weakly.
     */
    private val listeners = ArrayList<SharedPreferences.OnSharedPreferenceChangeListener>()

    /**
     * Called once by the Application at every start of the process: plans what is due and drops what is not, and
     * from then on follows the download queue, so a download that is started, paused or ended is planned again.
     */
    fun schedule(context: Context) {
        val app = context.applicationContext
        scope.launch {
            quiet("backup") { planBackup(app) }
            quiet("queue") { planQueue(app, ExistingWorkPolicy.KEEP) }
            // the downloads are planned by the watch below, at its first look and at every change
        }
        if (!watching.compareAndSet(false, true)) return
        quiet("watch") {
            for (file in listOf(WorkRules.PREFS_APP, WorkRules.PREFS_NET)) {
                val l = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
                    if (WorkRules.replans(file, key)) account(app)
                }
                listeners.add(l)
                app.getSharedPreferences(file, Context.MODE_PRIVATE).registerOnSharedPreferenceChangeListener(l)
            }
        }
        scope.launch {
            PackDownloads.now
                // before the downloader's first look its list is empty: the saved queue is the truth then
                .map { WorkRules.packNet(if (it.tick == 0L) PackLocal.queue(app) else it.queue, Prefs(app).autoMapUpdates) }
                .distinctUntilChanged()
                .collect { quiet("packs") { planPacks(app, PackLocal.queue(app)) } }
        }
    }

    /**
     * The phone may talk to the server with an account from now on, or may no longer: the first run ended, an
     * account was made or moved to this phone, a parked phone started a new account, or everything was deleted.
     * The backup jobs and the queue job are planned again (or dropped). A queue job that waits keeps its place.
     */
    fun account(context: Context) {
        val app = context.applicationContext
        // the account is gone ("מחק הכול", a move away): a quiet backup in the middle must not go on without its key
        quiet("stop") { if (Api.account(app) == null) TransferModel.stopQuiet() }
        scope.launch {
            quiet("backup") { planBackup(app) }
            quiet("queue") { planQueue(app, ExistingWorkPolicy.KEEP) }
        }
    }

    /**
     * "מחק הכול", called before the account is detached: the backup jobs and the queue job are cancelled, and a
     * quiet backup that runs in the process (of a job or of the open app) stops at its next day. Else a job in the
     * middle would go on without a key, and its next call would make a new account and write the backup's
     * bookkeeping back into the emptied phone. The map downloads stay: the packs are nobody's. Returns at once.
     */
    fun cancelAll(context: Context) {
        val app = context.applicationContext
        quiet("stop") { TransferModel.stopQuiet() }
        quiet("cancel") {
            val wm = WorkManager.getInstance(app)
            for (name in ACCOUNT_JOBS) wm.cancelUniqueWork(name)
        }
    }

    /** The backup switch changed, a day was deleted, or "מחק מהשרת" was asked: the backup jobs are planned again. */
    fun backup(context: Context) {
        val app = context.applicationContext
        scope.launch { quiet("backup") { planBackup(app) } }
    }

    /**
     * An item was put in the queue: it goes by itself when reception returns, also with the app closed (spec 07).
     * A job that already waits is replaced, so the new item is tried at the first reception and not after the
     * backoff an older failure left.
     */
    fun queue(context: Context) {
        val app = context.applicationContext
        scope.launch { quiet("queue") { planQueue(app, ExistingWorkPolicy.REPLACE) } }
    }

    /** The download queue changed outside the downloader's own publishing (a switch): planned again. */
    fun packs(context: Context) {
        val app = context.applicationContext
        scope.launch { quiet("packs") { planPacks(app, PackLocal.queue(app)) } }
    }

    // ------------------------------------------------------------------ the plans

    private fun planBackup(app: Context) {
        val wm = WorkManager.getInstance(app)
        val prefs = Prefs(app)
        val parked = Api.parked(app)
        if (WorkRules.backupDaily(prefs.onboardDone, prefs.autoBackup, parked)) {
            val request = PeriodicWorkRequestBuilder<BackupWorker>(WorkRules.BACKUP_LOOK_HOURS, TimeUnit.HOURS)
                .setConstraints(constraints(JobNet.Unmetered))
                .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, WorkRules.BACKUP_BACKOFF_MIN, TimeUnit.MINUTES)
                .build()
            // KEEP: the job that is there keeps its clock, so opening the app does not push the next look away
            wm.enqueueUniquePeriodicWork(BACKUP_DAILY, ExistingPeriodicWorkPolicy.KEEP, request)
        } else {
            wm.cancelUniqueWork(BACKUP_DAILY)
        }
        val t = TransferPrefs(app)
        if (WorkRules.backupPending(prefs.onboardDone, Api.account(app) != null, parked, t.deleteBackupPending, t.deleted.isNotEmpty())) {
            val request = OneTimeWorkRequestBuilder<BackupWorker>()
                .setConstraints(constraints(JobNet.Connected))
                .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, WorkRules.BACKUP_BACKOFF_MIN, TimeUnit.MINUTES)
                .build()
            wm.enqueueUniqueWork(BACKUP_PENDING, ExistingWorkPolicy.KEEP, request)
        } else {
            wm.cancelUniqueWork(BACKUP_PENDING)
        }
    }

    private fun planQueue(app: Context, policy: ExistingWorkPolicy) {
        val wm = WorkManager.getInstance(app)
        val due = WorkRules.queueJob(
            onboardDone = Prefs(app).onboardDone, hasAccount = Api.account(app) != null, parked = Api.parked(app),
            waiting = ItemQueue.any(app) || PlanSync.any(app),
        )
        if (!due) {
            wm.cancelUniqueWork(QUEUE)
            return
        }
        val request = OneTimeWorkRequestBuilder<QueueWorker>()
            .setConstraints(constraints(JobNet.Connected))
            .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, WorkRules.QUEUE_BACKOFF_S, TimeUnit.SECONDS)
            .build()
        wm.enqueueUniqueWork(QUEUE, policy, request)
    }

    private suspend fun planPacks(app: Context, queue: List<QueueItem>) {
        val wm = WorkManager.getInstance(app)
        val want = WorkRules.packNet(queue, Prefs(app).autoMapUpdates)
        if (want == null) {
            wm.cancelUniqueWork(PACKS)
            return
        }
        val policy = when (WorkRules.packEnqueue(planned(wm), want)) {
            Enqueue.Keep -> ExistingWorkPolicy.KEEP
            Enqueue.Replace -> ExistingWorkPolicy.REPLACE
        }
        wm.enqueueUniqueWork(PACKS, policy, packRequest(want))
    }

    /** The network the download job that is planned or running waits for; null when there is none. */
    private suspend fun planned(wm: WorkManager): JobNet? =
        wm.getWorkInfosForUniqueWorkFlow(PACKS).first()
            .filter { !it.state.isFinished }
            .firstNotNullOfOrNull { info -> JobNet.entries.firstOrNull { it.tag in info.tags } }

    /** The next run of the download job, right after the one that calls this ends (its 9 minutes are over). */
    internal fun packsNext(app: Context, net: JobNet) {
        quiet("packs") {
            WorkManager.getInstance(app).enqueueUniqueWork(PACKS, ExistingWorkPolicy.APPEND_OR_REPLACE, packRequest(net))
        }
    }

    /** The download job for another network, in place of the one that calls this. */
    internal fun packsReplace(app: Context, net: JobNet) {
        quiet("packs") {
            WorkManager.getInstance(app).enqueueUniqueWork(PACKS, ExistingWorkPolicy.REPLACE, packRequest(net))
        }
    }

    private fun packRequest(net: JobNet): OneTimeWorkRequest =
        OneTimeWorkRequestBuilder<PackWorker>()
            .setConstraints(constraints(net))
            .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, WorkRules.PACK_BACKOFF_S, TimeUnit.SECONDS)
            .addTag(net.tag)
            .build()

    private fun constraints(net: JobNet): Constraints =
        Constraints.Builder()
            .setRequiredNetworkType(if (net == JobNet.Unmetered) NetworkType.UNMETERED else NetworkType.CONNECTED)
            .build()

    /** A plan that fails (WorkManager not ready, a full disk) must never take the app down with it. */
    private inline fun quiet(what: String, block: () -> Unit) {
        try {
            block()
        } catch (t: Throwable) {
            Log.w("SkiIn", "work plan $what: ${t.javaClass.simpleName}")
        }
    }
}
