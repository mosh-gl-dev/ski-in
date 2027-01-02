package app.skiin.work

import app.skiin.planner.PlanSync
import app.skiin.core.planner.PlanPass
import android.content.Context
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import app.skiin.Prefs
import app.skiin.community.ItemQueue
import app.skiin.net.Api
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Sends the items that wait in the queue when reception returns, also with the app closed (spec 07: "פריט בתור
 * השליחה נשלח מעצמו כשיש קליטה"). It calls the same flush as the screens; what could not go is tried again with a
 * growing wait. It does nothing on the old phone of a moved account: there the server would refuse every item and
 * the queue would drop them. Nor on a phone without an account: the flush would make one, and no job does
 * (decision 162); those items go with a flush of a screen, and the job is planned again once the account is there.
 */
class QueueWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result = withContext(Dispatchers.IO) {
        val app = applicationContext
        try {
            if (!sends(app)) return@withContext Result.success()
            ItemQueue.flush(app)
            PlanSync.quiet(app)
            // "מחק הכול" or a move away while the flush ran: what is left is not this job's any more
            if (isStopped || !sends(app)) return@withContext Result.success()
            val items = WorkRules.queueEnd(left = ItemQueue.any(app), waitsName = ItemQueue.waitsName)
            // a plan that did not go is tried again whatever the items wait for: only an item can wait for a name
            if (PlanPass.jobRetries(plansLeft = PlanSync.any(app), itemsRetry = items == QueueEnd.Retry)) Result.retry() else Result.success()
        } catch (t: Throwable) {
            android.util.Log.w("SkiIn", "queue job: ${t.javaClass.simpleName}")
            Result.retry()
        }
    }

    private fun sends(app: Context): Boolean = WorkRules.queueJob(
        onboardDone = Prefs(app).onboardDone, hasAccount = Api.account(app) != null, parked = Api.parked(app),
        waiting = ItemQueue.any(app) || PlanSync.any(app),
    )
}
