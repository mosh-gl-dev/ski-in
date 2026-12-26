package app.skiin.rec

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.PowerManager
import android.util.Log
import app.skiin.core.Rules

/**
 * The clock of the recording: the light check, the reminder after a stop by hand, a notification kept for
 * the end of the quiet hours, and one more try after a start of the phone. Plain alarms that Android may
 * shift by a few minutes and that also fire while the phone dozes; no exact-alarm permission is asked for.
 */
object RecAlarms {
    const val CHECK = "app.skiin.rec.CHECK"
    const val REMIND = "app.skiin.rec.REMIND"
    const val NOTE = "app.skiin.rec.NOTE"
    const val RETRY = "app.skiin.rec.RETRY"

    /** When each alarm of this process is set for; a new process sets them again, which changes nothing. */
    private val setFor = HashMap<String, Long>()

    private fun intent(c: Context, action: String): PendingIntent = PendingIntent.getBroadcast(
        c, 0, Intent(c, RecReceiver::class.java).setAction(action), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
    )

    /**
     * Sets the alarm [action] for [atMs]. An alarm that is already set and would fire up to one check earlier
     * is left alone, so a recording that reports its place every few seconds does not set an alarm each time.
     */
    fun set(c: Context, action: String, atMs: Long, nowMs: Long = System.currentTimeMillis()) {
        val old = setFor[action] ?: 0L
        if (old > nowMs && atMs >= old && atMs - old < Rules.CHECK_IN_RANGE_MS) return
        try {
            (c.getSystemService(Context.ALARM_SERVICE) as AlarmManager).setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, atMs, intent(c, action))
            setFor[action] = atMs
        } catch (t: Throwable) {
            Log.e("SkiIn", "cannot set alarm $action", t)
        }
    }

    fun cancel(c: Context, action: String) {
        if (setFor.remove(action) == null) return
        try { (c.getSystemService(Context.ALARM_SERVICE) as AlarmManager).cancel(intent(c, action)) } catch (_: Throwable) {}
    }

    internal fun fired(action: String) {
        setFor.remove(action)
    }
}

/** Receives the alarms of [RecAlarms]. The check keeps the phone awake until its one position came or the wait ran out. */
class RecReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val c = context.applicationContext
        val action = intent.action ?: return
        RecAlarms.fired(action)
        when (action) {
            RecAlarms.CHECK -> {
                val pending = goAsync()
                val lock = (c.getSystemService(Context.POWER_SERVICE) as PowerManager).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "skiin:check")
                try { lock.acquire(Rules.CHECK_FIX_TIMEOUT_MS + 5_000) } catch (_: Throwable) {}
                RecPlace.check(c) {
                    try { if (lock.isHeld) lock.release() } catch (_: Throwable) {}
                    try { pending.finish() } catch (_: Throwable) {}
                }
            }
            RecAlarms.REMIND -> RecPlace.remind(c)
            RecAlarms.NOTE -> RecPlace.dueNote(c)
            RecAlarms.RETRY -> RecPlace.tick(c, "RETRY")
        }
    }
}

/**
 * The start of the phone and an update of the app: both lose the alarms and the service. The recording goes
 * back to the state it was in ([Rules.BOOT_RESTART_MS]); Android sends this only after the first unlock.
 */
class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != Intent.ACTION_BOOT_COMPLETED && intent.action != Intent.ACTION_MY_PACKAGE_REPLACED) return
        RecPlace.boot(context.applicationContext, if (intent.action == Intent.ACTION_BOOT_COMPLETED) "BOOT" else "UPDATE")
    }
}
