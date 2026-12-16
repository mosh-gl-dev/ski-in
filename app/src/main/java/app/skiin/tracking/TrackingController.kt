package app.skiin.tracking

import android.app.ActivityManager
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import androidx.core.content.ContextCompat
import app.skiin.data.AppDatabase
import app.skiin.data.DeviceIdentity
import app.skiin.data.EventLog
import app.skiin.data.EventType
import app.skiin.data.Gaps
import app.skiin.data.Prefs
import app.skiin.health.HealthChecks
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import java.util.concurrent.ConcurrentHashMap

/** Sampling mode chosen by the adaptive rate logic. */
enum class TrackingMode(val intervalMs: Long) {
    /** Moving: 1 fix / second. */
    FAST(1_000L),

    /** Stationary for 5 minutes: 1 fix / 15 seconds (still HIGH_ACCURACY), one in ten minutes is kept. */
    SLOW(15_000L),

    /** Stationary for 20 minutes: 1 fix / 10 minutes (a minute in a ski area), the motion sensor wakes it up. */
    IDLE(600_000L),
}

/** Why tracking is not (fully) working. NONE = everything is fine. */
enum class TrackingProblem {
    NONE,

    /** Tracking is enabled but the service is not alive. */
    NOT_RUNNING,

    /** Fine-location permission missing / revoked (or background location missing for a background start). */
    NO_PERMISSION,

    /** Location services are switched off on the device. */
    LOCATION_OFF,

    /** Service runs but no fix arrived for > 90 s. */
    NO_FIX,

    /** The OS refused to start the foreground service from the background. */
    FGS_BLOCKED,

    /** Fixes arrive but cannot be written (storage full / database error); they only sit in memory. */
    STORAGE,

    /** No fix for a long time while the battery saver is on (it cuts GPS with the screen off). */
    POWER_SAVE,
}

/** Immutable snapshot published by [TrackingController.state]. */
data class TrackingState(
    /** The persisted master switch (Prefs.trackingEnabled). */
    val enabled: Boolean = false,
    /** TrackingService is alive in this process and has requested location updates. */
    val running: Boolean = false,
    val mode: TrackingMode = TrackingMode.FAST,
    /** Every fix is recorded (moving, in a ski area); false = one in ten minutes is. */
    val dense: Boolean = true,
    /** "fused" / "gps" / "". */
    val source: String = "",
    /** Wall-clock ms when the last fix was received (0 = none yet in this process; fall back to Prefs.lastFixTimeMs). */
    val lastFixTimeMs: Long = 0L,
    /** Horizontal accuracy of the last fix in metres, null if unknown. */
    val lastAccuracyM: Float? = null,
    /** Number of this device's points since local midnight (maintained incrementally by the service). */
    val pointsToday: Long = 0L,
    val problem: TrackingProblem = TrackingProblem.NONE,
)

/**
 * Single entry point for everything outside the tracking package.
 *
 * Contract:
 * - [start] = explicit user/onboarding action: persists Prefs.trackingEnabled = true, logs USER_START,
 *   starts [TrackingService] as a foreground service, arms the watchdogs (AlarmManager chain +
 *   WorkManager periodic). Returns false when the service could not be started (missing permission,
 *   ForegroundServiceStartNotAllowedException ...); the failure is logged as an event and a
 *   "tracking is NOT working - tap to fix" notification is posted. Never throws.
 * - [stop] = explicit user action (UI shows the confirmation dialog first): trackingEnabled = false,
 *   logs USER_STOP, stops the service, cancels watchdogs. Never throws.
 * - [ensureRunning] = used by every guard (boot, alarm, worker, FCM wake, app start, onTaskRemoved):
 *   if trackingEnabled and the service is not alive or its heartbeat / last fix is stale, (re)start it.
 *   No-op when tracking is disabled. Returns true when the service is (now) running. Never throws.
 * - [state] is updated through thread-safe MutableStateFlow updates.
 * - All methods may be called from any thread.
 */
object TrackingController {

    private const val TAG = "SkiIn"

    /** A second start request within this window after a successful one is a no-op. */
    private const val START_DEBOUNCE_MS = 5_000L

    /** A fix older than this makes a guard poke the (alive) service to check itself. */
    private const val STALE_FIX_MS = 3 * 60 * 1000L

    /** The same diagnostic event (same key) is logged at most this often. */
    private const val EVENT_RATE_LIMIT_MS = 15 * 60 * 1000L

    private val _state = MutableStateFlow(TrackingState())
    private val mainHandler = Handler(Looper.getMainLooper())
    private val startLock = Any()

    @Volatile
    private var lastStartRequestElapsed = 0L

    @Volatile
    private var workerArmed = false

    private val rateLimit = ConcurrentHashMap<String, Long>()

    /** Consecutive failed attempts to enter the foreground state (reset when tracking begins). */
    @Volatile
    private var startFailures = 0

    /** For the tracking package only: tracking began, forget earlier start failures. */
    internal fun onServiceStarted() {
        startFailures = 0
    }

    /** For the tracking package only: delay before the next restart attempt (3 s, 30 s, 2 min, then 10 min). */
    internal fun restartDelayMs(): Long = when (startFailures) {
        0, 1 -> 3_000L
        2 -> 30_000L
        3 -> 2 * 60_000L
        else -> 10 * 60_000L
    }

    /** Live state for the UI (collect with lifecycleScope / repeatOnLifecycle). */
    @JvmStatic
    val state: StateFlow<TrackingState> get() = _state

    /** True while TrackingService is alive in this process and tracking. */
    @JvmStatic
    val isRunning: Boolean get() = TrackingService.instance?.isTracking == true

    /** See class doc. @return true if the service was started (or already running). */
    @JvmStatic
    fun start(context: Context): Boolean {
        return try {
            val app = context.applicationContext
            Prefs(app).trackingEnabled = true
            update { it.copy(enabled = true) }
            EventLog.log(app, EventType.USER_START)
            armWatchdogs(app, force = true)
            if (isRunning) {
                true
            } else {
                // An explicit user action always gets a fresh attempt.
                lastStartRequestElapsed = 0L
                startService(app, "user")
            }
        } catch (t: Throwable) {
            safeError(context, "TrackingController.start", t)
            false
        }
    }

    /** See class doc. */
    @JvmStatic
    fun stop(context: Context) {
        try {
            val app = context.applicationContext
            Prefs(app).trackingEnabled = false
            EventLog.log(app, EventType.USER_STOP)
            try {
                WatchdogReceiver.cancel(app)
            } catch (_: Throwable) {
            }
            try {
                WatchdogWorker.cancel(app)
            } catch (_: Throwable) {
            }
            workerArmed = false
            val svc = TrackingService.instance
            if (svc != null) {
                runOnMain { svc.stopByUser() }
            } else if (SystemClock.elapsedRealtime() - lastStartRequestElapsed > START_DEBOUNCE_MS) {
                // No live instance and no start in flight: stopService is a harmless no-op.
                // (While a startForegroundService is still in flight we must NOT call stopService -
                // the service stops itself in onStartCommand when it sees the flag is off.)
                try {
                    app.stopService(Intent(app, TrackingService::class.java))
                } catch (_: Throwable) {
                }
            }
            Notifications.cancelProblem(app)
            update { it.copy(enabled = false, running = false, problem = TrackingProblem.NONE) }
        } catch (t: Throwable) {
            safeError(context, "TrackingController.stop", t)
        }
    }

    /**
     * See class doc.
     * @param reason short tag stored in the WATCHDOG_RESTART / SERVICE_START event detail,
     *        e.g. "boot", "alarm", "worker", "push", "app", "task_removed".
     */
    @JvmStatic
    fun ensureRunning(context: Context, reason: String): Boolean {
        return try {
            val app = context.applicationContext
            val prefs = Prefs(app)
            if (!prefs.trackingEnabled) {
                update { it.copy(enabled = false) }
                return false
            }
            update { it.copy(enabled = true) }
            armWatchdogs(app, force = false)

            val svc = TrackingService.instance
            if (svc != null && svc.isTracking) {
                // Alive. If it looks stale, let it check itself (re-request updates etc.).
                if (svc.fixAgeMs() > svc.healthyFixAgeMs(STALE_FIX_MS)) {
                    runOnMain {
                        try {
                            svc.onGuardKick(reason)
                        } catch (t: Throwable) {
                            safeError(app, "onGuardKick", t)
                        }
                    }
                }
                return true
            }
            if (reason != "app" && reason != "boot" && reason != "user") {
                logRateLimited(app, EventType.WATCHDOG_RESTART, reason, reason, 60_000L)
            }
            startService(app, reason)
        } catch (t: Throwable) {
            safeError(context, "TrackingController.ensureRunning", t)
            false
        }
    }

    /**
     * Called from Application.onCreate on every process start: publish `enabled` from prefs,
     * create notification channels, arm watchdogs and call [ensureRunning] (reason "app") if enabled.
     * Fast, does not touch the network, never throws.
     */
    @JvmStatic
    fun onAppStart(context: Context) {
        try {
            val app = context.applicationContext
            val prefs = Prefs(app)
            val enabled = prefs.trackingEnabled
            val acc = prefs.lastAccuracyM
            update {
                it.copy(
                    enabled = enabled,
                    lastFixTimeMs = maxOf(it.lastFixTimeMs, prefs.lastFixTimeMs),
                    lastAccuracyM = it.lastAccuracyM ?: (if (acc >= 0f) acc else null),
                    source = if (it.source.isEmpty()) prefs.activeSource else it.source,
                )
            }
            Notifications.ensureChannels(app)

            // "Points today" for the main screen while the service is not (yet) running.
            try {
                AppDatabase.ioExecutor.execute {
                    try {
                        val n = AppDatabase.get(app).points()
                            .countForDeviceSince(DeviceIdentity.deviceId(app), Gaps.startOfTodayMs())
                        update { if (it.running) it else it.copy(pointsToday = n) }
                    } catch (t: Throwable) {
                        Log.w(TAG, "pointsToday count failed: $t")
                    }
                }
            } catch (_: Throwable) {
            }

            if (enabled) {
                // Never push an already pending alarm further away here: this runs on EVERY process
                // start, including starts caused by guards that cannot start the service themselves.
                armWatchdogs(app, force = false)
                WatchdogReceiver.scheduleIfAbsent(app)
                // Posted (not inline) so that the component which caused this process start (boot
                // receiver, alarm, activity ...) runs first with its own, more precise reason.
                mainHandler.post { ensureRunning(app, "app") }
            }
        } catch (t: Throwable) {
            Log.e(TAG, "onAppStart failed", t)
        }
    }

    /**
     * True when tracking is enabled, the service is alive and a fix arrived within the last
     * [maxFixAgeMs]. The main screen's big "TRACKING OK / PROBLEM" status uses this together with
     * [TrackingState.problem].
     */
    @JvmStatic
    @JvmOverloads
    fun isHealthy(context: Context, maxFixAgeMs: Long = 120_000L): Boolean {
        return try {
            val svc = TrackingService.instance
            if (svc == null || !svc.isTracking) return false
            if (!Prefs(context).trackingEnabled) return false
            if (TrackingService.storageFailing()) return false
            // Monotonic clock: immune to wall-clock jumps.
            // (at rest and away from the ski areas only one fix in ten minutes is asked for)
            svc.fixAgeMs() <= svc.healthyFixAgeMs(maxFixAgeMs)
        } catch (_: Throwable) {
            false
        }
    }

    /**
     * Re-evaluates what is wrong right now WITHOUT side effects (for screens that want a fresh
     * verdict in onResume). NONE = healthy or tracking disabled.
     */
    @JvmStatic
    fun currentProblem(context: Context): TrackingProblem {
        return try {
            val app = context.applicationContext
            if (!Prefs(app).trackingEnabled) return TrackingProblem.NONE
            if (!HealthChecks.hasFineLocation(app)) return TrackingProblem.NO_PERMISSION
            if (!HealthChecks.isLocationEnabled(app)) return TrackingProblem.LOCATION_OFF
            val svc = TrackingService.instance
            if (svc == null || !svc.isTracking) {
                val p = _state.value.problem
                return if (p == TrackingProblem.FGS_BLOCKED) p else TrackingProblem.NOT_RUNNING
            }
            if (svc.fixAgeMs() > svc.noFixTimeoutMs()) TrackingProblem.NO_FIX else TrackingProblem.NONE
        } catch (_: Throwable) {
            TrackingProblem.NONE
        }
    }

    /** For the tracking package only: atomically transform the published state. */
    internal fun update(transform: (TrackingState) -> TrackingState) {
        while (true) {
            val old = _state.value
            if (_state.compareAndSet(old, transform(old))) return
        }
    }

    /** For the tracking package only: log an event at most once per [windowMs] per [key]. */
    internal fun logRateLimited(
        context: Context,
        type: String,
        key: String,
        detail: String,
        windowMs: Long = EVENT_RATE_LIMIT_MS,
    ) {
        try {
            val now = SystemClock.elapsedRealtime()
            val k = "$type|$key"
            val last = rateLimit[k]
            if (last != null && now - last < windowMs) return
            rateLimit[k] = now
            EventLog.log(context, type, detail)
        } catch (_: Throwable) {
        }
    }

    /** For the tracking package only: the service could not enter the foreground state. */
    internal fun onServiceStartFailed(context: Context, t: Throwable) {
        val app = context.applicationContext
        lastStartRequestElapsed = 0L
        startFailures = (startFailures + 1).coerceAtMost(100)
        val problem = when {
            !HealthChecks.hasAnyLocation(app) -> TrackingProblem.NO_PERMISSION
            t is SecurityException && !HealthChecks.isLocationEnabled(app) -> TrackingProblem.LOCATION_OFF
            t is SecurityException -> TrackingProblem.NO_PERMISSION
            else -> TrackingProblem.FGS_BLOCKED
        }
        logRateLimited(
            app, EventType.FGS_START_BLOCKED, "svc:${t.javaClass.simpleName}",
            "startForeground: ${t.javaClass.simpleName}: ${t.message ?: ""}",
        )
        update { it.copy(running = false, problem = problem) }
        Notifications.showProblem(app, problem)
    }

    // ------------------------------------------------------------------ internals

    /**
     * Starts the foreground service. Every way this can fail (no permission, background-start
     * restriction, OEM weirdness) ends in an event + problem notification instead of a crash.
     */
    private fun startService(app: Context, reason: String): Boolean {
        synchronized(startLock) {
            // 1. A location-type FGS cannot be started without a location permission (API 34+ throws).
            if (!HealthChecks.hasAnyLocation(app)) {
                logRateLimited(app, EventType.PERMISSION_LOST, "start", "start($reason): no location permission")
                update { it.copy(running = false, problem = TrackingProblem.NO_PERMISSION) }
                Notifications.showProblem(app, TrackingProblem.NO_PERMISSION)
                return false
            }
            // 2. API 34+: starting a location FGS while the app is NOT visible requires
            //    ACCESS_BACKGROUND_LOCATION, otherwise startForeground throws SecurityException.
            if (Build.VERSION.SDK_INT >= 34 && !HealthChecks.hasBackgroundLocation(app) && !isAppForeground(app)) {
                logRateLimited(
                    app, EventType.FGS_START_BLOCKED, "nobg",
                    "start($reason): background start without ACCESS_BACKGROUND_LOCATION",
                )
                update { it.copy(running = false, problem = TrackingProblem.NO_PERMISSION) }
                Notifications.showProblem(app, TrackingProblem.NO_PERMISSION)
                return false
            }
            // 3. Debounce bursts (boot receiver + app start + alarm within the same second).
            val now = SystemClock.elapsedRealtime()
            val last = lastStartRequestElapsed
            if (last != 0L && now - last in 0 until START_DEBOUNCE_MS) return true

            return try {
                val intent = Intent(app, TrackingService::class.java)
                    .setAction(TrackingService.ACTION_START)
                    .putExtra(TrackingService.EXTRA_REASON, reason)
                ContextCompat.startForegroundService(app, intent)
                lastStartRequestElapsed = now
                true
            } catch (t: Throwable) {
                // ForegroundServiceStartNotAllowedException (API 31+, background start without an
                // exemption), IllegalStateException (API 26-30), SecurityException ...
                lastStartRequestElapsed = 0L
                logRateLimited(
                    app, EventType.FGS_START_BLOCKED, "ctl:${t.javaClass.simpleName}",
                    "start($reason): ${t.javaClass.simpleName}: ${t.message ?: ""}",
                )
                if (t !is SecurityException && reason != "alarm" && reason != "user") {
                    // This caller had no background FGS-start exemption (worker, plain process start,
                    // normal-priority push ...). An exact alarm has one: retry through it in a moment
                    // and only alert the user when that attempt fails too.
                    WatchdogReceiver.schedule(app, 3_000L)
                    update { it.copy(running = false) }
                    return false
                }
                val problem =
                    if (t is SecurityException) TrackingProblem.NO_PERMISSION else TrackingProblem.FGS_BLOCKED
                update { it.copy(running = false, problem = problem) }
                Notifications.showProblem(app, problem)
                false
            }
        }
    }

    /** Arms the AlarmManager chain (always) and the WorkManager periodic guard (once per process unless forced). */
    private fun armWatchdogs(app: Context, force: Boolean) {
        try {
            // Do not push an already pending alarm further away on every guard call: only (re)arm
            // here when forced; the receiver and the service keep the chain alive otherwise.
            if (force) WatchdogReceiver.schedule(app)
        } catch (_: Throwable) {
        }
        if (force || !workerArmed) {
            try {
                WatchdogWorker.schedule(app)
                workerArmed = true
            } catch (_: Throwable) {
            }
        }
    }

    /** True when this process currently hosts a visible / foreground component. Never throws. */
    internal fun isAppForeground(context: Context): Boolean = try {
        val info = ActivityManager.RunningAppProcessInfo()
        ActivityManager.getMyMemoryState(info)
        info.importance <= ActivityManager.RunningAppProcessInfo.IMPORTANCE_VISIBLE
    } catch (_: Throwable) {
        false
    }

    private fun runOnMain(block: () -> Unit) {
        if (Looper.myLooper() == Looper.getMainLooper()) {
            try {
                block()
            } catch (t: Throwable) {
                Log.e(TAG, "main block failed", t)
            }
        } else {
            mainHandler.post {
                try {
                    block()
                } catch (t: Throwable) {
                    Log.e(TAG, "main block failed", t)
                }
            }
        }
    }

    private fun safeError(context: Context, where: String, t: Throwable) {
        try {
            Log.e(TAG, where, t)
            EventLog.error(context.applicationContext, where, t)
        } catch (_: Throwable) {
        }
    }
}
