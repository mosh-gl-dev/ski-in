package app.skiin.work

import android.content.Context
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import app.skiin.Prefs
import app.skiin.core.packs.PackNet
import app.skiin.handover.MoveStart
import app.skiin.net.Api
import app.skiin.packs.PackNets
import app.skiin.rec.RecState
import app.skiin.transfer.PhoneDays
import app.skiin.transfer.TransferModel
import app.skiin.transfer.TransferPrefs
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/**
 * The backup without the open app (spec 11: "ימים חדשים או שהשתנו עולים פעם ביום, אחרי סוף יום הגלישה"). It runs
 * on Wi-Fi every few hours and asks the app's own check (TransferModel.maybeBackup), which sends at most one backup
 * in 24 hours; the same class is the one-time job for the deletions that wait for any network. It makes no account
 * and does nothing on the old phone of a moved account; while the recording runs the backup waits.
 */
class BackupWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result = withContext(Dispatchers.IO) {
        val app = applicationContext
        try {
            if (!Prefs(app).onboardDone || Api.account(app) == null || Api.parked(app)) return@withContext Result.success()
            // as at the opening of the app: the old phone of a moved account learns it before anything goes out
            runCatching { MoveStart.run(app) }
            val prefs = TransferPrefs(app)
            var run = look(app, prefs, hasSkiDays = true)
            // the days are read only when a backup is due: a phone without ski days has nothing to send
            if (run == BackupRun.Backup) run = look(app, prefs, hasSkiDays = PhoneDays(app).ski().isNotEmpty())
            val done = when (run) {
                BackupRun.Skip -> true
                BackupRun.Deleted -> {
                    TransferModel.sendDeleted(app)
                    waitFor(WorkRules.SMALL_WAIT_MS) { prefs.deleted.isEmpty() }
                }
                BackupRun.DeleteAll -> {
                    TransferModel.maybeBackup(app)
                    waitFor(WorkRules.SMALL_WAIT_MS) { !prefs.deleteBackupPending }
                }
                BackupRun.Backup -> {
                    val from = System.currentTimeMillis()
                    TransferModel.maybeBackup(app)
                    // the backup ends by writing its time; the count of the days on the server follows it
                    waitFor(WorkRules.BACKUP_WAIT_MS) { prefs.lastBackupMs >= from }.also { if (it) delay(AFTER_MS) }
                }
            }
            if (done) Result.success() else Result.retry()
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (t: Throwable) {
            // nothing of the reason is logged: a message of a reader may quote a line of a recording
            android.util.Log.w("SkiIn", "backup job: ${t.javaClass.simpleName}")
            Result.retry()
        }
    }

    private fun look(app: Context, prefs: TransferPrefs, hasSkiDays: Boolean): BackupRun = WorkRules.backupRun(
        onboardDone = Prefs(app).onboardDone,
        hasAccount = Api.account(app) != null,
        parked = Api.parked(app),
        autoBackup = Prefs(app).autoBackup,
        wifi = PackNets.now(app) == PackNet.Wifi,
        recording = RecState.status.value.running,
        flowRunning = TransferModel.running,
        deletePending = prefs.deleteBackupPending,
        deletedWaiting = prefs.deleted.isNotEmpty(),
        hasSkiDays = hasSkiDays,
        sinceBackupMs = System.currentTimeMillis() - prefs.lastBackupMs,
    )

    /** Waits until [done] says so; false when [maxMs] passed first. */
    private suspend fun waitFor(maxMs: Long, done: () -> Boolean): Boolean =
        withTimeoutOrNull(maxMs) {
            while (!done()) delay(LOOK_MS)
            true
        } ?: false

    private companion object {
        const val LOOK_MS = 1_000L
        const val AFTER_MS = 3_000L
    }
}
