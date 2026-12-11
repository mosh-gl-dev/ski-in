package app.skiin.tracking

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.SystemClock
import android.util.Log
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.PeriodicWorkRequest
import androidx.work.WorkManager
import androidx.work.Worker
import androidx.work.WorkerParameters
import app.skiin.data.EventLog
import app.skiin.data.EventType
import app.skiin.data.Prefs
import app.skiin.health.HealthChecks
import java.util.concurrent.TimeUnit

/*
 * The external guards that bring TrackingService back: boot receiver, AlarmManager chain,
 * WorkManager periodic worker. Each of them only calls TrackingController.ensureRunning, which is a
 * no-op while tracking is disabled or healthy.
 */

/**
 * Receives BOOT_COMPLETED, QUICKBOOT_POWERON (also the HTC variant) and MY_PACKAGE_REPLACED.
 * Logs a BOOT event and calls `TrackingController.ensureRunning(context, "boot")`.
 * Never throws; finishes quickly.
 */
class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent?) {
        try {
            val action = intent?.action ?: return
            val known = action == Intent.ACTION_BOOT_COMPLETED ||
                action == Intent.ACTION_MY_PACKAGE_REPLACED ||
                action == "android.intent.action.QUICKBOOT_POWERON" ||
                action == "com.htc.intent.action.QUICKBOOT_POWERON"
            if (!known) return
            val app = context.applicationContext
            val enabled = Prefs(app).trackingEnabled
            EventLog.log(app, EventType.BOOT, "${action.substringAfterLast('.')} enabled=$enabled")
            if (!enabled) return
            // Alarms do not survive a reboot / app update: re-arm the chain first.
            WatchdogReceiver.schedule(app)
            WatchdogWorker.schedule(app)
            val reason = if (action == Intent.ACTION_MY_PACKAGE_REPLACED) "update" else "boot"
            TrackingController.ensureRunning(app, reason)
        } catch (t: Throwable) {
            Log.e("SkiIn", "BootReceiver failed", t)
        }
    }
}

/**
 * Target of the AlarmManager watchdog chain (allow-while-idle, ~10 min; each run re-arms the next).
 * While the service is alive it keeps pushing the alarm into the future (dead-man's switch), so in
 * practice this fires only when the process was killed or frozen.
 * onReceive: tracking enabled -> `TrackingController.ensureRunning(context, "alarm")` and re-arm;
 * disabled -> do not re-arm.
 */
class WatchdogReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent?) {
        try {
            val app = context.applicationContext
            if (!Prefs(app).trackingEnabled) return
            // Re-arm FIRST so the chain survives whatever happens below.
            schedule(app)
            TrackingController.ensureRunning(app, "alarm")
        } catch (t: Throwable) {
            Log.e("SkiIn", "WatchdogReceiver failed", t)
        }
    }

    companion object {
        const val ACTION_WATCHDOG = "app.skiin.tracking.WATCHDOG"
        private const val REQUEST_CODE = 7001

        private fun pendingIntent(context: Context, flags: Int): PendingIntent? {
            val intent = Intent(context, WatchdogReceiver::class.java).setAction(ACTION_WATCHDOG)
            return PendingIntent.getBroadcast(context, REQUEST_CODE, intent, flags or PendingIntent.FLAG_IMMUTABLE)
        }

        /** Arms (or re-arms, replacing the pending one) the next alarm [delayMs] from now. Idempotent. Never throws. */
        @JvmStatic
        @JvmOverloads
        fun schedule(context: Context, delayMs: Long = 10 * 60 * 1000L) {
            try {
                val app = context.applicationContext
                val am = app.getSystemService(Context.ALARM_SERVICE) as? AlarmManager ?: return
                val pi = pendingIntent(app, PendingIntent.FLAG_UPDATE_CURRENT) ?: return
                val at = SystemClock.elapsedRealtime() + delayMs.coerceAtLeast(1_000L)
                // Exact when we are allowed to (always below API 31; on 31+ only with the exact-alarm
                // permission): exact alarms fire on time and grant a background FGS-start exemption.
                val exactAllowed = try {
                    Build.VERSION.SDK_INT < 31 || am.canScheduleExactAlarms()
                } catch (_: Throwable) {
                    false
                }
                if (exactAllowed) {
                    try {
                        am.setExactAndAllowWhileIdle(AlarmManager.ELAPSED_REALTIME_WAKEUP, at, pi)
                        return
                    } catch (_: Throwable) {
                        // SecurityException if the permission was revoked in between: fall through.
                    }
                }
                am.setAndAllowWhileIdle(AlarmManager.ELAPSED_REALTIME_WAKEUP, at, pi)
            } catch (t: Throwable) {
                Log.e("SkiIn", "watchdog alarm schedule failed", t)
            }
        }

        /**
         * Arms the default alarm only when none seems to be pending, so a guard that merely wants the
         * chain to exist never pushes an imminent alarm further away. Never throws.
         */
        @JvmStatic
        fun scheduleIfAbsent(context: Context) {
            try {
                val app = context.applicationContext
                if (pendingIntent(app, PendingIntent.FLAG_NO_CREATE) == null) schedule(app)
            } catch (t: Throwable) {
                schedule(context)
            }
        }

        /** Cancels the alarm chain. Never throws. */
        @JvmStatic
        fun cancel(context: Context) {
            try {
                val app = context.applicationContext
                val am = app.getSystemService(Context.ALARM_SERVICE) as? AlarmManager ?: return
                val pi = pendingIntent(app, PendingIntent.FLAG_NO_CREATE) ?: return
                am.cancel(pi)
                pi.cancel()
            } catch (t: Throwable) {
                Log.e("SkiIn", "watchdog alarm cancel failed", t)
            }
        }
    }
}

/**
 * WorkManager periodic (15 min) guard: `TrackingController.ensureRunning(applicationContext, "worker")`.
 * Always returns Result.success().
 */
class WatchdogWorker(context: Context, params: WorkerParameters) : Worker(context, params) {

    override fun doWork(): Result {
        try {
            val app = applicationContext
            if (Prefs(app).trackingEnabled) {
                if (TrackingController.isRunning) {
                    TrackingController.ensureRunning(app, "worker")
                } else if (Build.VERSION.SDK_INT >= 31 && !HealthChecks.isIgnoringBatteryOptimizations(app)) {
                    // A worker has no background FGS-start exemption on Android 12+; an (exact) alarm
                    // has. Hand over to the alarm right away instead of failing here and waiting.
                    WatchdogReceiver.schedule(app, 2_000L)
                } else {
                    // On failure ensureRunning arms a near-term alarm retry itself; otherwise only
                    // heal the chain (force-stop, OEM cleaner) without delaying a pending alarm.
                    if (!TrackingController.ensureRunning(app, "worker")) WatchdogReceiver.scheduleIfAbsent(app)
                }
            }
        } catch (t: Throwable) {
            Log.e("SkiIn", "WatchdogWorker failed", t)
        }
        return Result.success()
    }

    companion object {
        const val UNIQUE_NAME = "skiin_tracking_watchdog"

        /** Enqueues the unique periodic work (KEEP policy). Never throws. */
        @JvmStatic
        fun schedule(context: Context) {
            try {
                val request = PeriodicWorkRequest.Builder(WatchdogWorker::class.java, 15, TimeUnit.MINUTES).build()
                WorkManager.getInstance(context.applicationContext)
                    .enqueueUniquePeriodicWork(UNIQUE_NAME, ExistingPeriodicWorkPolicy.KEEP, request)
            } catch (t: Throwable) {
                Log.e("SkiIn", "watchdog worker schedule failed", t)
            }
        }

        /** Cancels the unique periodic work. Never throws. */
        @JvmStatic
        fun cancel(context: Context) {
            try {
                WorkManager.getInstance(context.applicationContext).cancelUniqueWork(UNIQUE_NAME)
            } catch (t: Throwable) {
                Log.e("SkiIn", "watchdog worker cancel failed", t)
            }
        }
    }
}
