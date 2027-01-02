package app.skiin.work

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
 * the queue would drop them.
 */
class QueueWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result = withContext(Dispatchers.IO) {
        val app = applicationContext
        try {
            if (!WorkRules.queueJob(Prefs(app).onboardDone, Api.parked(app), ItemQueue.any(app))) return@withContext Result.success()
            ItemQueue.flush(app)
            when (WorkRules.queueEnd(left = ItemQueue.any(app), waitsName = ItemQueue.waitsName)) {
                QueueEnd.Done -> Result.success()
                QueueEnd.Retry -> Result.retry()
            }
        } catch (t: Throwable) {
            android.util.Log.w("SkiIn", "queue job: ${t.javaClass.simpleName}")
            Result.retry()
        }
    }
}
