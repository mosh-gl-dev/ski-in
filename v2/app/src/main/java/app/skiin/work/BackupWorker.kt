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
import app.skiin.transfer.RestoreRules
import app.skiin.transfer.TransferModel
import app.skiin.transfer.TransferPrefs
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * The backup without the open app (spec 11: "ימים חדשים או שהשתנו עולים פעם ביום, אחרי סוף יום הגלישה"). It runs
 * on Wi-Fi every few hours and sends at most one backup in 24 hours, by the order of the app's own check
 * (BackupCheck); the same class is the one-time job for the deletions that wait for any network. It makes no account
 * and does nothing on the old phone of a moved account; while the recording runs the backup waits.
 *
 * Each step is a call that answers how it ended (TransferModel.backupQuiet and its two companions), so the run ends
 * the moment the step does: a server that does not answer costs one request, not minutes awake. One backup runs at
 * a time in the process, whoever asked for it (this job, its twin, or the opening of the app); a run that finds
 * another one going is tried again later. The job never starts a restore.
 */
class BackupWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result = withContext(Dispatchers.IO) {
        val app = applicationContext
        try {
            if (!Prefs(app).onboardDone || Api.account(app) == null || Api.parked(app)) return@withContext Result.success()
            // as at the opening of the app: the old phone of a moved account learns it before anything goes out
            runCatching { MoveStart.run(app) }
            val prefs = TransferPrefs(app)
            // the dates of deleted days go first and the rest is looked at again after them, so a "מחק מהשרת" that
            // waits behind a running flow is not forgotten when the dates went through
            for (step in 1..STEPS) {
                var run = look(app, prefs, hasSkiDays = true)
                // the days are read only when a backup is due: a phone without ski days has nothing to send
                if (run == BackupRun.Backup) run = look(app, prefs, hasSkiDays = PhoneDays(app).ski().isNotEmpty())
                when (run) {
                    BackupRun.Skip -> return@withContext Result.success()
                    BackupRun.Wait -> return@withContext Result.retry()
                    BackupRun.Deleted -> if (!WorkRules.backupOver(TransferModel.deletedQuiet(app))) return@withContext Result.retry()
                    BackupRun.DeleteAll -> return@withContext ended(TransferModel.deleteAllQuiet(app))
                    BackupRun.Backup -> return@withContext ended(TransferModel.backupQuiet(app))
                }
            }
            // more days were deleted while the dates went: the next run takes them
            Result.retry()
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (t: Throwable) {
            // nothing of the reason is logged: a message of a reader may quote a line of a recording
            android.util.Log.w("SkiIn", "backup job: ${t.javaClass.simpleName}")
            Result.retry()
        }
    }

    private fun ended(end: StepEnd): Result = if (WorkRules.backupOver(end)) Result.success() else Result.retry()

    private fun look(app: Context, prefs: TransferPrefs, hasSkiDays: Boolean): BackupRun {
        val wifi = PackNets.now(app) == PackNet.Wifi
        // as the check of the open app does: "אין Wi-Fi כבר 3 ימים" counts from the last look on Wi-Fi
        if (wifi) prefs.lastWifiMs = System.currentTimeMillis()
        return WorkRules.backupRun(
            onboardDone = Prefs(app).onboardDone,
            hasAccount = Api.account(app) != null,
            parked = Api.parked(app),
            autoBackup = Prefs(app).autoBackup,
            wifi = wifi,
            recording = RecState.status.value.running,
            flowRunning = TransferModel.running || TransferModel.backupRunning,
            deletePending = prefs.deleteBackupPending,
            deletedWaiting = prefs.deleted.isNotEmpty(),
            hasSkiDays = hasSkiDays,
            sinceBackupMs = System.currentTimeMillis() - prefs.lastBackupMs,
            restoreDue = prefs.restoreDue && RestoreRules.identified(prefs.movedIn, Api.account(app)),
        )
    }

    private companion object {
        /** The dates of the deleted days, then what is left. */
        const val STEPS = 2
    }
}
