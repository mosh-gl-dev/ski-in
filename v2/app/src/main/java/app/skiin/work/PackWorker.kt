package app.skiin.work

import android.content.Context
import android.os.SystemClock
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import app.skiin.Prefs
import app.skiin.nav.NavGuidance
import app.skiin.packs.PackDownloads
import app.skiin.packs.PackLocal
import app.skiin.packs.PackNets
import kotlinx.coroutines.delay

/**
 * Keeps a map download going when the app is not open (spec 11: "ההורדה ממשיכה כשהאפליקציה ברקע", "אחרי חיבור
 * ל-Wi-Fi ההורדה מתחילה ... בלי פעולה נוספת"). The job downloads nothing itself: the one downloader of the process
 * (PackDownloads) does, with its own rules for the network, the two downloads at a time and the kept bytes. The
 * job starts it when the system brings the process up on the right network, and holds the process for as long as
 * something runs or may start. So the open app and the job can never fetch the same file twice.
 */
class PackWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        val app = applicationContext
        val mine = JobNet.entries.firstOrNull { it.tag in tags }
        return try {
            // starts the downloader when a download was left in the saved queue; it is started once per process
            PackDownloads.resumeSaved(app)
            PackDownloads.poke()
            val start = SystemClock.elapsedRealtime()
            var busyAt = start
            var timeUp = false
            while (true) {
                delay(WorkRules.PACK_LOOK_MS)
                val now = SystemClock.elapsedRealtime()
                val holds = WorkRules.packHolds(
                    queue = PackLocal.queue(app),
                    running = PackDownloads.now.value.running,
                    net = PackNets.now(app),
                    nowMs = System.currentTimeMillis(),
                    autoUpdates = Prefs(app).autoMapUpdates,
                    guidance = NavGuidance.active,
                )
                if (holds) busyAt = now
                if (now - start >= WorkRules.PACK_RUN_MS) {
                    timeUp = holds
                    break
                }
                if (now - busyAt >= WorkRules.PACK_IDLE_MS) break
            }
            val need = WorkRules.packNet(PackLocal.queue(app), Prefs(app).autoMapUpdates)
            when (WorkRules.packEnd(need, mine, timeUp)) {
                PackEnd.Done -> Result.success()
                PackEnd.Continue -> {
                    if (need != null) WorkPlan.packsNext(app, need)
                    Result.success()
                }
                PackEnd.Retry -> Result.retry()
                PackEnd.Replan -> {
                    if (need != null) WorkPlan.packsReplace(app, need)
                    Result.success()
                }
            }
        } catch (e: kotlinx.coroutines.CancellationException) {
            // the network the job waits for went, or the system ended the run: WorkManager runs it again
            throw e
        } catch (t: Throwable) {
            android.util.Log.w("SkiIn", "packs job: ${t.javaClass.simpleName}")
            Result.retry()
        }
    }
}
