package app.skiin.tracking

import android.app.Service
import android.content.BroadcastReceiver
import android.content.ComponentCallbacks2
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ServiceInfo
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.hardware.TriggerEvent
import android.hardware.TriggerEventListener
import android.location.Location
import android.location.LocationManager
import android.os.BatteryManager
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import android.util.Log
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import app.skiin.data.AppDatabase
import app.skiin.data.CsvFormat
import app.skiin.data.DeviceIdentity
import app.skiin.data.EventLog
import app.skiin.data.EventType
import app.skiin.data.Gaps
import app.skiin.data.PointEntity
import app.skiin.data.Prefs
import app.skiin.health.HealthChecks
import app.skiin.logic.LocationLogic
import app.skiin.logic.SamplingPolicy
import app.skiin.sync.SyncEngine
import java.io.File
import java.io.FileOutputStream
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicLong

/**
 * THE foreground location service (P0).
 *
 * Declared in the manifest with foregroundServiceType="location", stopWithTask="false", not exported.
 * - onStartCommand: startForeground(...) immediately, then make sure location updates are requested;
 *   START_STICKY. A null intent (sticky restart) is normal.
 * - What is recorded: a fix a second while the phone moves in a ski area, one in ten minutes at rest and
 *   everywhere else ([AdaptiveRate], logic.SamplingPolicy, [PointFilter]).
 * - Fused provider (HIGH_ACCURACY, no batching) with automatic fallback to
 *   LocationManager.GPS_PROVIDER (and a parallel GPS backup when fused stays silent); a fix is
 *   written as it came, on one dedicated DB thread; DB errors are logged and the fix is kept in memory
 *   for a retry, nothing is thrown.
 * - PARTIAL_WAKE_LOCK while tracking; adaptive rate FAST(1 s) / SLOW(15 s) / IDLE(1 or 10 min) with MODE_CHANGE
 *   events; at IDLE the significant-motion sensor brings back SLOW.
 * - Self check every 10 s: no fix for 90 s -> remove + re-request updates (NO_FIX_TIMEOUT, with
 *   back-off), permission / location-switch state, heartbeats, notification text, sync kick.
 * - onTaskRemoved / onDestroy -> restart alarm when tracking is still enabled.
 *
 * All state below is touched on the main thread only, except what is explicitly marked.
 * Do not start this service directly from other packages; use [TrackingController].
 */
class TrackingService : Service() {

    private val main = Handler(Looper.getMainLooper())
    private lateinit var prefs: Prefs
    private var deviceId: String = ""

    /** beginTracking() ran and endTracking() did not. Read from other threads through [isTracking]. */
    @Volatile
    private var tracking = false
    private var foreground = false
    private var stoppedByUser = false
    private var lastFgError: Throwable? = null

    /** startForeground was refused: the retry alarm (with back-off) is already armed, onDestroy must not override it. */
    private var fgFailed = false

    private var wakeLock: PowerManager.WakeLock? = null
    private var primary: LocationSource? = null
    private var backup: LocationSource? = null
    private val adaptive = AdaptiveRate()
    private val filter = PointFilter<PointEntity>()

    /** Every fix is recorded now (moving, in a ski area). */
    private var dense = true

    /** A lone fix of the sparse recording waits to be sent. */
    private var sparseToSend = false

    // ---- the motion sensor that ends TrackingMode.IDLE
    private var motionSensor: Sensor? = null
    private var motionArmed = false

    /** There is such a sensor and it can be asked. */
    @Volatile
    private var motionWorks = false
    private val motionListener = object : TriggerEventListener() {
        override fun onTrigger(event: TriggerEvent?) {
            motionArmed = false // (it fires once)
            try {
                if (tracking) adaptive.onMotion(SystemClock.elapsedRealtime())?.let { applyMode(it) }
            } catch (t: Throwable) {
                logError("motion", t)
            }
        }
    }

    // ---- the interval that was asked for before the present one, and since when the present one holds
    private var askedMs = 0L

    @Volatile
    private var askedBeforeMs = 0L

    @Volatile
    private var askedSinceElapsed = 0L

    @Volatile
    private var mode = TrackingMode.FAST
    private var activeSource = ""

    /**
     * Resort-aware sampling (logic package): only ever a FLOOR under the interval of [mode]
     * (0 in a resort / unknown, a minute near one, ten minutes far from any). null or any failure = no floor,
     * i.e. exactly the behaviour without it.
     */
    private var policy: SamplingPolicy? = null

    @Volatile
    private var zoneFloorMs = 0L

    // ---- monotonic clock (SystemClock.elapsedRealtime, ms): immune to wall-clock jumps
    @Volatile
    private var trackingStartElapsed = 0L

    @Volatile
    private var lastFreshFixElapsed = 0L
    private var lastTimeoutElapsed = 0L
    private var consecutiveTimeouts = 0
    private var lastFusedFixElapsed = 0L
    private var fusedStreakStartElapsed = 0L
    private var lastBatteryElapsed = 0L
    private var lastSyncKickElapsed = 0L
    private var lastAlarmArmElapsed = 0L
    private var lastPendingFlushElapsed = 0L

    // ---- last fix
    private var lastFixWallMs = 0L
    private var lastAccuracy: Float? = null
    private var lastStoredTimeMs = 0L
    private var lastStoredElapsedNs = 0L
    private var persistedFixWallMs = 0L

    // ---- environment
    private var battery: Int? = null
    private var pressureHpa = Float.NaN
    private var pressureAtElapsed = 0L
    private var pressureListener: SensorEventListener? = null
    private var envReceiver: BroadcastReceiver? = null
    private var locationEnabled = true
    private var permissionOk = true
    private var problem = TrackingProblem.NONE
    private var alertShown = false
    private var lastNotifText = ""
    private var lastNotifProblem = TrackingProblem.NONE
    private var lastNotifDense = true
    private var lastNotifHadFix = false
    private var lastNotifElapsed = 0L
    private var lastHeartbeatElapsed = 0L

    private val tick = object : Runnable {
        override fun run() {
            if (!tracking) return
            try {
                selfCheck("tick")
            } catch (t: Throwable) {
                logError("tick", t)
            } finally {
                if (tracking) main.postDelayed(this, TICK_MS)
            }
        }
    }

    // ================================================================== lifecycle

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        instance = this
        prefs = Prefs(this)
        try {
            deviceId = DeviceIdentity.deviceId(this)
        } catch (t: Throwable) {
            logError("deviceId", t)
        }
        Notifications.ensureChannels(this)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        // FIRST: satisfy the startForegroundService() promise, whatever the command is.
        val fgOk = enterForeground()
        try {
            val reason = intent?.getStringExtra(EXTRA_REASON) ?: if (intent == null) "sticky" else "unknown"

            if (intent?.action == ACTION_STOP || !prefs.trackingEnabled) {
                // Explicit stop, or a stale (sticky / in-flight) start after the user pressed Stop.
                stoppedByUser = true
                endTracking("disabled")
                stopSelfSafely()
                return START_NOT_STICKY
            }
            if (!fgOk && !foreground) {
                // The OS refused the foreground state (background start without exemption, missing
                // permission on API 34+). A background service would be killed within a minute and
                // gets throttled location anyway: report, stop, let the guards / the user retry.
                TrackingController.onServiceStartFailed(this, lastFgError ?: IllegalStateException("startForeground failed"))
                if (tracking) endTracking("fgs_blocked")
                // Back-off (3 s, 30 s, 2 min, then every 10 min) so a persistent refusal cannot turn
                // into a wake-up loop that drains the battery.
                fgFailed = true
                WatchdogReceiver.schedule(this, TrackingController.restartDelayMs())
                stopSelfSafely()
                return START_NOT_STICKY
            }
            if (!tracking) {
                beginTracking(reason)
            } else {
                selfCheck(reason)
            }
        } catch (t: Throwable) {
            logError("onStartCommand", t)
        }
        return START_STICKY
    }

    override fun onTaskRemoved(rootIntent: Intent?) {
        try {
            EventLog.log(this, EventType.TASK_REMOVED)
            if (prefs.trackingEnabled) {
                // stopWithTask=false keeps us alive on stock Android; some OEM skins kill the process
                // right after the swipe, so arm a near-term restart alarm (harmless when we survive).
                WatchdogReceiver.schedule(this, TASK_REMOVED_RESTART_MS)
                lastAlarmArmElapsed = SystemClock.elapsedRealtime()
                persistHeartbeat(force = true)
            }
        } catch (t: Throwable) {
            logError("onTaskRemoved", t)
        }
        super.onTaskRemoved(rootIntent)
    }

    override fun onDestroy() {
        try {
            val wasTracking = tracking
            endTracking("destroy")
            val enabled = try {
                prefs.trackingEnabled
            } catch (_: Throwable) {
                false
            }
            if (enabled && !stoppedByUser && !fgFailed) {
                // Destroyed although tracking should be on (system / OEM stop): come back.
                if (wasTracking) EventLog.log(this, EventType.WATCHDOG_RESTART, "service destroyed while enabled")
                WatchdogReceiver.schedule(this, DESTROY_RESTART_MS)
            }
        } catch (t: Throwable) {
            logError("onDestroy", t)
        }
        if (instance === this) instance = null
        super.onDestroy()
    }

    override fun onLowMemory() {
        super.onLowMemory()
        TrackingController.logRateLimited(this, EventType.LOW_MEMORY, "low", "onLowMemory", LOW_MEMORY_LOG_MS)
    }

    @Suppress("DEPRECATION")
    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        if (level == ComponentCallbacks2.TRIM_MEMORY_RUNNING_CRITICAL || level >= ComponentCallbacks2.TRIM_MEMORY_COMPLETE) {
            TrackingController.logRateLimited(this, EventType.LOW_MEMORY, "trim", "onTrimMemory($level)", LOW_MEMORY_LOG_MS)
        }
    }

    // ================================================================== API for TrackingController

    /** True between beginTracking and endTracking. Any thread. */
    val isTracking: Boolean get() = tracking

    /**
     * Milliseconds since the last fresh fix (monotonic clock); Long.MAX_VALUE when no fix arrived yet
     * since the service started. Any thread.
     */
    fun fixAgeMs(): Long {
        val last = lastFreshFixElapsed
        if (last == 0L) return Long.MAX_VALUE
        return (SystemClock.elapsedRealtime() - last).coerceAtLeast(0L)
    }

    /** A guard (alarm / worker / push / app) found us alive but stale: check everything now. Main thread. */
    fun onGuardKick(reason: String) {
        if (!tracking) return
        selfCheck(reason)
        // Make sure the periodic self check is (still) scheduled.
        main.removeCallbacks(tick)
        main.postDelayed(tick, TICK_MS)
    }

    /** Explicit user stop (TrackingController.stop). Main thread. */
    fun stopByUser() {
        stoppedByUser = true
        endTracking("user")
        stopSelfSafely()
    }

    /** The interval really requested: the adaptive mode, but never shorter than the zone's floor. Any thread. */
    fun intervalMs(): Long {
        // In a ski area (or without a motion sensor) a long rest is still looked at every minute: should the
        // sensor sleep through the end of lunch, that costs a minute of the run and not ten. Recorded is one
        // in ten minutes all the same.
        val look = mode == TrackingMode.IDLE && (zoneFloorMs == 0L || !motionWorks)
        return maxOf(if (look) SPARSE_INTERVAL_MS else mode.intervalMs, zoneFloorMs)
    }

    /**
     * How far apart fixes may be right now. Just after the rate went up the last fix is still one of the
     * slower rate: that is no sign of trouble until the new rate has had the time to bring one.
     */
    private fun expectedMs(): Long {
        val now = intervalMs()
        return if (SystemClock.elapsedRealtime() - askedSinceElapsed < RATE_GRACE_MS) maxOf(now, askedBeforeMs) else now
    }

    /** No fresh fix for this long = NO_FIX. 90 s normally; at the sparse rates a single late one is normal. */
    fun noFixTimeoutMs(): Long {
        val e = expectedMs()
        return if (e >= SPARSE_INTERVAL_MS) maxOf(3 * SPARSE_INTERVAL_MS + 30_000L, 2 * e + 60_000L) else NO_FIX_TIMEOUT_MS
    }

    /** Up to which fix age the recording counts as healthy for the given default. Any thread. */
    fun healthyFixAgeMs(defaultMs: Long): Long = maxOf(defaultMs, 2 * expectedMs() + 30_000L)

    // ================================================================== start / stop

    private fun enterForeground(): Boolean {
        return try {
            val n = Notifications.buildOngoing(this, pointsToday.get(), lastFixWallMs, dense, problem)
            val type = if (Build.VERSION.SDK_INT >= 29) ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION else 0
            ServiceCompat.startForeground(this, Notifications.ID_ONGOING, n, type)
            foreground = true
            lastFgError = null
            true
        } catch (t: Throwable) {
            // ForegroundServiceStartNotAllowedException (31+), SecurityException (34+: location
            // permission state does not allow a location FGS), anything OEM-specific.
            Log.e(TAG, "startForeground failed", t)
            lastFgError = t
            false
        }
    }

    private fun beginTracking(reason: String) {
        val now = SystemClock.elapsedRealtime()
        tracking = true
        stoppedByUser = false
        fgFailed = false
        TrackingController.onServiceStarted()
        trackingStartElapsed = now
        lastFreshFixElapsed = 0L
        lastTimeoutElapsed = 0L
        consecutiveTimeouts = 0
        adaptive.reset()
        filter.reset()
        mode = TrackingMode.FAST
        dense = true
        sparseToSend = false
        askedMs = 0L
        askedBeforeMs = 0L
        askedSinceElapsed = now
        problem = TrackingProblem.NONE
        alertShown = false
        zoneFloorMs = 0L
        policy = try {
            // (never blocks: the resort index loads on its own thread; until then there is no floor)
            LocationLogic.newPolicy(applicationContext).also { it.fullRateEverywhere = LocationLogic.fullRateEverywhere(this) }
        } catch (t: Throwable) {
            logError("policy", t)
            null
        }

        acquireWakeLock()
        registerEnvironment()
        readBattery(now)
        resetDayCounter()

        permissionOk = HealthChecks.hasAnyLocation(this)
        locationEnabled = HealthChecks.isLocationEnabled(this)

        EventLog.log(
            this, EventType.SERVICE_START,
            "reason=$reason sdk=${Build.VERSION.SDK_INT} model=${Build.MANUFACTURER} ${Build.MODEL}" +
                " fine=${HealthChecks.hasFineLocation(this)} bg=${HealthChecks.hasBackgroundLocation(this)}" +
                " battOpt=${HealthChecks.isIgnoringBatteryOptimizations(this)} locOn=$locationEnabled" +
                " powerSave=${isPowerSave()} notif=${HealthChecks.hasNotificationPermission(this)}",
        )

        try {
            prefs.currentIntervalMs = intervalMs()
        } catch (_: Throwable) {
        }
        TrackingController.update {
            it.copy(enabled = true, running = true, mode = mode, dense = true, problem = TrackingProblem.NONE)
        }
        // A stale "not running / blocked" alert from before this start is no longer true.
        Notifications.cancelProblem(this)

        startUpdates()
        persistHeartbeat(force = true)
        WatchdogReceiver.schedule(this)
        lastAlarmArmElapsed = now

        main.removeCallbacks(tick)
        main.postDelayed(tick, TICK_MS)
        // Evaluate permission / location-switch problems right away (not only after the first tick).
        applyProblem(evaluateProblem(now))
    }

    private fun endTracking(why: String) {
        if (!tracking) {
            leaveForeground()
            return
        }
        tracking = false
        main.removeCallbacks(tick)
        stopUpdates()
        disarmMotion()
        unregisterEnvironment()
        try {
            persistHeartbeat(force = true)
        } catch (_: Throwable) {
        }
        EventLog.log(this, EventType.SERVICE_STOP, "why=$why pointsToday=${pointsToday.get()}")
        TrackingController.update { it.copy(running = false) }
        leaveForeground()
        releaseWakeLock()
    }

    private fun leaveForeground() {
        if (!foreground) return
        foreground = false
        try {
            ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
        } catch (t: Throwable) {
            Log.w(TAG, "stopForeground failed: $t")
        }
    }

    private fun stopSelfSafely() {
        try {
            stopSelf()
        } catch (t: Throwable) {
            Log.w(TAG, "stopSelf failed: $t")
        }
    }

    // ================================================================== location updates

    /** Removes everything and requests updates again with the current mode's interval. */
    private fun startUpdates() {
        stopUpdates()
        if (!tracking) return
        if (!HealthChecks.hasAnyLocation(this)) {
            permissionOk = false
            return
        }
        permissionOk = true
        val interval = intervalMs()
        if (interval != askedMs) {
            askedBeforeMs = askedMs
            askedMs = interval
            askedSinceElapsed = SystemClock.elapsedRealtime()
        }
        if (FusedSource.isAvailable(this)) {
            val f = FusedSource(this)
            primary = f
            f.start(interval, ::onLocation) { e ->
                main.post {
                    if (tracking && primary === f) {
                        startGpsAsPrimary("fused request failed: ${e.javaClass.simpleName}: ${e.message ?: ""}")
                    }
                }
            }
        } else {
            startGpsAsPrimary("play services unavailable")
        }
    }

    private fun startGpsAsPrimary(why: String) {
        try {
            primary?.stop()
        } catch (_: Throwable) {
        }
        TrackingController.logRateLimited(this, EventType.SOURCE_FALLBACK, "primary", "gps primary: $why")
        val g = GpsSource(this)
        primary = g
        g.start(intervalMs(), ::onLocation) { e ->
            TrackingController.logRateLimited(
                this, EventType.ERROR, "gps_request",
                "gps request failed: ${e.javaClass.simpleName}: ${e.message ?: ""}",
            )
            if (primary === g) primary = null
        }
    }

    /** Fused has been silent for a while although it is registered: run raw GPS next to it. */
    private fun startGpsBackup() {
        if (backup != null || primary !is FusedSource) return
        EventLog.log(this, EventType.SOURCE_FALLBACK, "gps backup on (fused silent)")
        val g = GpsSource(this)
        backup = g
        g.start(intervalMs(), ::onLocation) { e ->
            TrackingController.logRateLimited(
                this, EventType.ERROR, "gps_backup",
                "gps backup failed: ${e.javaClass.simpleName}: ${e.message ?: ""}",
            )
            if (backup === g) backup = null
        }
    }

    private fun stopGpsBackup(log: Boolean) {
        val b = backup ?: return
        backup = null
        try {
            b.stop()
        } catch (_: Throwable) {
        }
        if (log) EventLog.log(this, EventType.SOURCE_FALLBACK, "gps backup off (fused is back)")
    }

    private fun stopUpdates() {
        try {
            primary?.stop()
        } catch (_: Throwable) {
        }
        primary = null
        val b = backup
        if (b != null) {
            // Keep the backup concept alive across re-requests: restart it with the current interval.
            try {
                b.stop()
            } catch (_: Throwable) {
            }
            if (tracking) {
                b.start(intervalMs(), ::onLocation) { if (backup === b) backup = null }
            } else {
                backup = null
            }
        }
    }

    /** Every fix of every source lands here (main thread). */
    private fun onLocation(loc: Location, src: LocationSource) {
        if (!tracking) return
        try {
            val lat = loc.latitude
            val lon = loc.longitude
            // Only physically impossible coordinates are dropped; nothing is corrected here.
            if (lat.isNaN() || lon.isNaN() || lat < -90.0 || lat > 90.0 || lon < -180.0 || lon > 180.0) return

            val nowEl = SystemClock.elapsedRealtime()
            val nowWall = System.currentTimeMillis()
            val elNs = loc.elapsedRealtimeNanos
            val timeMs = if (loc.time > 0L) loc.time else nowWall
            // Exact re-delivery of the same fix (fused does that after a re-request): skip early.
            // (Other duplicates are ignored by UNIQUE(deviceId,timeMs).)
            if (timeMs == lastStoredTimeMs && elNs == lastStoredElapsedNs) return
            lastStoredTimeMs = timeMs
            lastStoredElapsedNs = elNs

            val acc = if (loc.hasAccuracy() && !loc.accuracy.isNaN()) loc.accuracy else null
            val speed = if (loc.hasSpeed() && !loc.speed.isNaN()) loc.speed else null
            val pressure =
                if (pressureAtElapsed != 0L && nowEl - pressureAtElapsed <= PRESSURE_MAX_AGE_MS && !pressureHpa.isNaN()) {
                    pressureHpa.toDouble()
                } else {
                    null
                }

            val point = PointEntity(
                deviceId = deviceId,
                timeMs = timeMs,
                elapsedRealtimeNs = elNs,
                lat = lat,
                lon = lon,
                alt = if (loc.hasAltitude() && !loc.altitude.isNaN()) loc.altitude else null,
                mslAlt = mslAltitude(loc),
                hAcc = acc?.toDouble(),
                vAcc = if (loc.hasVerticalAccuracy()) finite(loc.verticalAccuracyMeters) else null,
                speed = speed?.toDouble(),
                speedAcc = if (loc.hasSpeedAccuracy()) finite(loc.speedAccuracyMetersPerSecond) else null,
                bearing = if (loc.hasBearing()) finite(loc.bearing) else null,
                provider = loc.provider ?: src.name,
                pressureHpa = pressure,
                battery = battery,
                isMock = isMock(loc),
            )

            // A cached / replayed old location is no sign of life, and says nothing about moving.
            val ageMs = if (elNs > 0L) nowEl - elNs / 1_000_000L else 0L
            if (ageMs > STALE_LOCATION_MS) {
                if (dense) store(point)
                return
            }

            // Moving or not is decided first, so that the fix that ends a rest is already recorded. (The new
            // interval is asked for below, after everything else knows about this fix.)
            val newMode = try {
                adaptive.onFix(lat, lon, speed, acc, nowEl)
            } catch (t: Throwable) {
                logError("adaptive", t)
                null
            }
            val wasDense = dense
            dense = adaptive.moving && zoneFloorMs == 0L
            for (p in filter.offer(point, dense, nowEl)) {
                store(p)
                if (!dense) sparseToSend = true
            }

            lastFreshFixElapsed = nowEl
            lastFixWallMs = nowWall
            lastAccuracy = acc
            consecutiveTimeouts = 0

            if (src is FusedSource) {
                if (lastFusedFixElapsed == 0L || nowEl - lastFusedFixElapsed > 2 * intervalMs() + 5_000L) {
                    fusedStreakStartElapsed = nowEl
                }
                lastFusedFixElapsed = nowEl
                if (backup != null && nowEl - fusedStreakStartElapsed >= BACKUP_OFF_AFTER_MS) stopGpsBackup(log = true)
            }
            // While both run, "fused" stays the reported source; the backup only shows when it is alone.
            val srcName = if (src === backup && nowEl - lastFusedFixElapsed < 30_000L && lastFusedFixElapsed != 0L) {
                FusedSource.NAME
            } else {
                src.name
            }
            if (srcName != activeSource) {
                activeSource = srcName
                try {
                    prefs.activeSource = srcName
                } catch (_: Throwable) {
                }
            }

            val hadNoFix = problem == TrackingProblem.NO_FIX || problem == TrackingProblem.POWER_SAVE
            TrackingController.update {
                it.copy(
                    running = true,
                    mode = mode,
                    dense = dense,
                    source = srcName,
                    lastFixTimeMs = nowWall,
                    lastAccuracyM = acc,
                )
            }
            if (hadNoFix || alertShown) applyProblem(evaluateProblem(nowEl))

            if (newMode != null && newMode != mode) applyMode(newMode) else if (dense != wasDense) updateNotification()
        } catch (t: Throwable) {
            logError("onLocation", t)
        }
        // Resort-aware floor. The fix is already dealt with; whatever goes wrong here ends at full rate.
        try {
            val p = policy
            if (p != null) {
                val alt = if (loc.hasAltitude() && !loc.altitude.isNaN()) loc.altitude else null
                val acc = if (loc.hasAccuracy() && !loc.accuracy.isNaN()) loc.accuracy else null
                val nowEl = SystemClock.elapsedRealtime()
                val ageMs = if (loc.elapsedRealtimeNanos > 0L) nowEl - loc.elapsedRealtimeNanos / 1_000_000L else 0L
                if (ageMs <= STALE_LOCATION_MS) {
                    val c = p.onFix(loc.latitude, loc.longitude, alt, acc, nowEl)
                    if (c != null) applyZone(p, c) else LocationLogic.publish(applicationContext, p, intervalMs())
                }
            }
        } catch (t: Throwable) {
            zoneFailOpen("zone", t)
        }
    }

    /** The sampling logic moved to another zone (or another resort names the current one). Main thread. */
    private fun applyZone(p: SamplingPolicy, c: SamplingPolicy.Change) {
        val before = intervalMs()
        zoneFloorMs = p.floorIntervalMs
        val now = intervalMs()
        val dist = if (c.distanceM == Double.MAX_VALUE) "-" else "${c.distanceM.toInt()}m"
        EventLog.log(
            this, EventType.MODE_CHANGE,
            "zone ${c.from}->${c.to} resort=${c.resortName.ifEmpty { "-" }} dist=$dist reason=${c.reason} interval=${now}ms",
        )
        if (now != before) {
            try {
                prefs.currentIntervalMs = now
            } catch (_: Throwable) {
            }
            // Re-register with the new interval. Sampling never stops: on any failure the fallback /
            // watchdog paths re-request.
            startUpdates()
        }
        armMotion()
        LocationLogic.publish(applicationContext, p, now)
        updateNotification()
    }

    /** The zone logic failed: forget it for this run of the service and sample as if it did not exist. */
    private fun zoneFailOpen(where: String, t: Throwable) {
        logError(where, t)
        policy = null
        if (zoneFloorMs != 0L) {
            zoneFloorMs = 0L
            try {
                prefs.currentIntervalMs = intervalMs()
            } catch (_: Throwable) {
            }
            EventLog.log(this, EventType.MODE_CHANGE, "zone logic failed, full rate interval=${intervalMs()}ms")
            startUpdates()
        }
    }

    private fun applyMode(newMode: TrackingMode) {
        val old = mode
        val before = intervalMs()
        mode = newMode
        EventLog.log(this, EventType.MODE_CHANGE, "$old->$newMode interval=${intervalMs()}ms")
        try {
            prefs.currentIntervalMs = intervalMs()
        } catch (_: Throwable) {
        }
        TrackingController.update { it.copy(mode = newMode, dense = dense) }
        armMotion()
        // Re-register with the new interval. Sampling never stops: on any failure the fallback /
        // watchdog paths re-request. (Far from any resort the zone's floor already decides the
        // interval, and there is nothing to re-register.)
        if (intervalMs() != before) startUpdates()
        policy?.let { LocationLogic.publish(applicationContext, it, intervalMs()) }
    }

    /** At [TrackingMode.IDLE] the phone itself says when it is carried away; otherwise the sensor is off. */
    private fun armMotion() {
        // (far from the ski areas there is nothing to wake up for)
        if (mode != TrackingMode.IDLE || zoneFloorMs >= TrackingMode.IDLE.intervalMs) {
            disarmMotion()
            return
        }
        val s = motionSensor
        if (motionArmed || s == null) return
        motionArmed = try {
            (getSystemService(Context.SENSOR_SERVICE) as? SensorManager)?.requestTriggerSensor(motionListener, s) == true
        } catch (t: Throwable) {
            logError("motionSensor", t)
            false
        }
        if (!motionArmed && motionWorks) {
            motionWorks = false
            startUpdates()
        }
    }

    private fun disarmMotion() {
        if (!motionArmed) return
        motionArmed = false
        try {
            motionSensor?.let { (getSystemService(Context.SENSOR_SERVICE) as? SensorManager)?.cancelTriggerSensor(motionListener, it) }
        } catch (_: Throwable) {
        }
    }

    // ================================================================== self check (every 10 s + guards)

    private fun selfCheck(reason: String) {
        if (!tracking) return
        val now = SystemClock.elapsedRealtime()

        acquireWakeLock()

        // --- permission (normally a revoke kills the process; "ask every time" / auto-reset can differ)
        val perm = HealthChecks.hasAnyLocation(this)
        if (!perm && permissionOk) {
            permissionOk = false
            EventLog.log(this, EventType.PERMISSION_LOST, "location permission revoked while tracking")
        } else if (perm && !permissionOk) {
            permissionOk = true
            EventLog.log(this, EventType.PERMISSION_LOST, "location permission is back")
            startUpdates()
        }

        // --- location master switch
        checkLocationSwitch(now)

        // --- resort-aware floor: the switch "full rate everywhere", and "no position for a while = full rate"
        try {
            val p = policy
            if (p != null) {
                p.fullRateEverywhere = LocationLogic.fullRateEverywhere(this)
                val c = p.onTick(now)
                if (c != null) applyZone(p, c)
            }
        } catch (t: Throwable) {
            zoneFailOpen("zoneTick", t)
        }

        // --- no fix for 90 s: remove + re-request (with back-off while it keeps failing)
        val sinceFix = now - maxOf(lastFreshFixElapsed, trackingStartElapsed)
        if (permissionOk && sinceFix >= noFixTimeoutMs()) {
            val shift = (consecutiveTimeouts - 1).coerceIn(0, 4)
            val backoff = (NO_FIX_TIMEOUT_MS shl shift).coerceAtMost(NO_FIX_BACKOFF_MAX_MS)
            if (lastTimeoutElapsed == 0L || now - lastTimeoutElapsed >= backoff) {
                consecutiveTimeouts++
                lastTimeoutElapsed = now
                EventLog.log(
                    this, EventType.NO_FIX_TIMEOUT,
                    "n=$consecutiveTimeouts silent=${sinceFix / 1000}s src=${primary?.name ?: "none"}" +
                        " locOn=$locationEnabled mode=$mode by=$reason",
                )
                startUpdates()
                if (consecutiveTimeouts >= 1 && locationEnabled) startGpsBackup()
            }
        }

        applyProblem(evaluateProblem(now))
        persistHeartbeat(force = false)

        // --- midnight / time-zone change
        try {
            if (Gaps.startOfTodayMs() != dayStartMs) resetDayCounter()
        } catch (_: Throwable) {
        }

        if (now - lastBatteryElapsed >= BATTERY_READ_MS) readBattery(now)

        updateNotification()

        // --- dead-man's switch: while we are alive the alarm keeps being pushed into the future,
        //     so it only fires when this process is gone (or frozen).
        if (now - lastAlarmArmElapsed >= ALARM_REARM_MS) {
            lastAlarmArmElapsed = now
            WatchdogReceiver.schedule(this)
        }

        // --- retry fixes that could not be written
        if (now - lastPendingFlushElapsed >= PENDING_FLUSH_MS) {
            lastPendingFlushElapsed = now
            val app = applicationContext
            try {
                dbExecutor.execute { flushPending(app) }
            } catch (_: Throwable) {
            }
        }

        // --- opportunistic sync; may never affect tracking
        // (a lone fix in ten minutes goes out right away: it is where the others see this phone)
        if (sparseToSend || now - lastSyncKickElapsed >= (if (dense) SYNC_KICK_MS else SYNC_KICK_SLOW_MS)) {
            lastSyncKickElapsed = now
            sparseToSend = false
            try {
                SyncEngine.kick(applicationContext)
            } catch (t: Throwable) {
                Log.w(TAG, "sync kick failed: $t")
            }
        }
    }

    private fun checkLocationSwitch(now: Long) {
        val enabled = HealthChecks.isLocationEnabled(this)
        if (enabled == locationEnabled) return
        locationEnabled = enabled
        if (enabled) {
            EventLog.log(this, EventType.PROVIDER_ENABLED)
            // Give the provider a fresh 90 s before the next NO_FIX_TIMEOUT and re-register right away.
            trackingStartElapsed = now
            lastTimeoutElapsed = 0L
            consecutiveTimeouts = 0
            startUpdates()
        } else {
            EventLog.log(this, EventType.PROVIDER_DISABLED)
        }
    }

    private fun evaluateProblem(now: Long): TrackingProblem {
        if (!permissionOk || !HealthChecks.hasFineLocation(this)) return TrackingProblem.NO_PERMISSION
        if (!locationEnabled) return TrackingProblem.LOCATION_OFF
        // Fixes arrive but cannot be written: the most dangerous silent failure there is.
        if (storageFailing()) return TrackingProblem.STORAGE
        val sinceFix = now - maxOf(lastFreshFixElapsed, trackingStartElapsed)
        if (sinceFix >= noFixTimeoutMs()) {
            // No fixes and no "all the time" permission: on API 29+ that is the most likely cause
            // (service started from the background only gets location with background permission).
            if (Build.VERSION.SDK_INT >= 29 && !HealthChecks.hasBackgroundLocation(this)) {
                return TrackingProblem.NO_PERMISSION
            }
            // The battery saver cuts GPS with the screen off on many devices: the user can fix that.
            if (sinceFix >= POWER_SAVE_ALERT_MS && isPowerSave()) return TrackingProblem.POWER_SAVE
            return TrackingProblem.NO_FIX
        }
        return TrackingProblem.NONE
    }

    private fun applyProblem(p: TrackingProblem) {
        val changed = p != problem
        problem = p
        if (changed) TrackingController.update { it.copy(problem = p) }
        // Only actionable problems raise the loud alert; "no GPS reception" just changes the ongoing
        // notification (indoors at night that is normal).
        if (p == TrackingProblem.NO_PERMISSION || p == TrackingProblem.LOCATION_OFF ||
            p == TrackingProblem.STORAGE || p == TrackingProblem.POWER_SAVE
        ) {
            Notifications.showProblem(this, p) // internally rate limited
            alertShown = true
        } else if (alertShown) {
            alertShown = false
            Notifications.cancelProblem(this)
        }
        if (changed) updateNotification()
    }

    private fun updateNotification() {
        if (!foreground) return
        try {
            val text = Notifications.ongoingText(this, pointsToday.get(), lastFixWallMs, dense)
            if (text == lastNotifText && problem == lastNotifProblem) return
            // Battery: the counter changes every tick, but re-posting costs a binder call + SystemUI
            // work each time. Refresh at most once a minute unless something important changed.
            val nowEl = SystemClock.elapsedRealtime()
            val hasFix = lastFixWallMs != 0L
            val urgent = problem != lastNotifProblem || dense != lastNotifDense || hasFix != lastNotifHadFix
            if (!urgent && lastNotifElapsed != 0L && nowEl - lastNotifElapsed < NOTIF_MIN_MS) return
            lastNotifElapsed = nowEl
            lastNotifDense = dense
            lastNotifHadFix = hasFix
            lastNotifText = text
            lastNotifProblem = problem
            // Re-posting also brings the notification back if the user swiped it away (API 34+).
            Notifications.updateOngoing(
                this, Notifications.buildOngoing(this, pointsToday.get(), lastFixWallMs, dense, problem),
            )
        } catch (t: Throwable) {
            Log.w(TAG, "updateNotification failed: $t")
        }
    }

    /** Heartbeats for the external guards and the UI: one batched prefs write, at most once a minute. */
    private fun persistHeartbeat(force: Boolean) {
        try {
            val nowEl = SystemClock.elapsedRealtime()
            if (!force && lastHeartbeatElapsed != 0L && nowEl - lastHeartbeatElapsed < HEARTBEAT_MS) return
            lastHeartbeatElapsed = nowEl
            val e = prefs.sp.edit().putLong(Prefs.K_SERVICE_HEARTBEAT, System.currentTimeMillis())
            if (lastFixWallMs != 0L && (force || lastFixWallMs != persistedFixWallMs)) {
                persistedFixWallMs = lastFixWallMs
                e.putLong(Prefs.K_LAST_FIX, lastFixWallMs)
                e.putFloat(Prefs.K_LAST_ACC, lastAccuracy ?: -1f)
            }
            e.apply()
        } catch (t: Throwable) {
            Log.w(TAG, "heartbeat failed: $t")
        }
    }

    // ================================================================== storage (single DB thread)

    private fun store(p: PointEntity) {
        val app = applicationContext
        try {
            dbExecutor.execute { writePoint(app, p) }
        } catch (t: Throwable) {
            logError("store", t)
        }
    }

    private fun resetDayCounter() {
        val start = try {
            Gaps.startOfTodayMs()
        } catch (_: Throwable) {
            System.currentTimeMillis() - 12 * 60 * 60 * 1000L
        }
        dayStartMs = start
        val app = applicationContext
        val id = deviceId
        try {
            // Runs on the same thread as the inserts, so the count and the increments cannot race.
            dbExecutor.execute {
                try {
                    val n = AppDatabase.get(app).points().countForDeviceSince(id, start)
                    pointsToday.set(n)
                    TrackingController.update { it.copy(pointsToday = n) }
                } catch (t: Throwable) {
                    pointsToday.set(0L)
                    TrackingController.logRateLimited(app, EventType.DB_ERROR, "count", "count: $t")
                }
            }
        } catch (t: Throwable) {
            logError("resetDayCounter", t)
        }
    }

    // ================================================================== environment

    private fun acquireWakeLock() {
        try {
            var wl = wakeLock
            if (wl == null) {
                val pm = getSystemService(Context.POWER_SERVICE) as? PowerManager ?: return
                // Huawei's power manager kills apps holding "unknown" long wake locks; this tag is on
                // its allow list (well-known workaround).
                val tag = if (Build.MANUFACTURER.equals("huawei", ignoreCase = true)) "LocationManagerService" else "SkiIn:tracking"
                wl = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, tag)
                wl.setReferenceCounted(false)
                wakeLock = wl
            }
            if (wl != null && !wl.isHeld) wl.acquire()
        } catch (t: Throwable) {
            TrackingController.logRateLimited(this, EventType.ERROR, "wakelock", "wakelock: $t")
        }
    }

    private fun releaseWakeLock() {
        try {
            val wl = wakeLock
            if (wl != null && wl.isHeld) wl.release()
        } catch (t: Throwable) {
            Log.w(TAG, "wakelock release failed: $t")
        }
        wakeLock = null
    }

    private fun registerEnvironment() {
        unregisterEnvironment()
        // Barometer (optional hardware): the latest sample is attached to every fix.
        try {
            val sm = getSystemService(Context.SENSOR_SERVICE) as? SensorManager
            val sensor = sm?.getDefaultSensor(Sensor.TYPE_PRESSURE)
            if (sm != null && sensor != null) {
                val l = object : SensorEventListener {
                    override fun onSensorChanged(event: SensorEvent?) {
                        val v = event?.values ?: return
                        if (v.isEmpty()) return
                        val hpa = v[0]
                        if (hpa.isNaN() || hpa < 100f || hpa > 1200f) return
                        pressureHpa = hpa
                        pressureAtElapsed = SystemClock.elapsedRealtime()
                    }

                    override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) {
                    }
                }
                if (sm.registerListener(l, sensor, PRESSURE_PERIOD_US, main)) pressureListener = l
            }
        } catch (t: Throwable) {
            logError("barometer", t)
        }
        // The motion sensor that ends a long rest (no permission, next to no power).
        motionSensor = try {
            (getSystemService(Context.SENSOR_SERVICE) as? SensorManager)?.getDefaultSensor(Sensor.TYPE_SIGNIFICANT_MOTION)
        } catch (_: Throwable) {
            null
        }
        motionWorks = motionSensor != null
        // Location switch, power saver, Doze, clock changes.
        try {
            val r = object : BroadcastReceiver() {
                override fun onReceive(context: Context?, intent: Intent?) {
                    try {
                        onEnvironmentBroadcast(intent?.action ?: return)
                    } catch (t: Throwable) {
                        logError("envReceiver", t)
                    }
                }
            }
            val f = IntentFilter().apply {
                addAction(LocationManager.PROVIDERS_CHANGED_ACTION)
                addAction(LocationManager.MODE_CHANGED_ACTION)
                addAction(PowerManager.ACTION_POWER_SAVE_MODE_CHANGED)
                addAction(PowerManager.ACTION_DEVICE_IDLE_MODE_CHANGED)
                addAction(Intent.ACTION_TIME_CHANGED)
                addAction(Intent.ACTION_TIMEZONE_CHANGED)
            }
            ContextCompat.registerReceiver(this, r, f, ContextCompat.RECEIVER_NOT_EXPORTED)
            envReceiver = r
        } catch (t: Throwable) {
            logError("registerReceiver", t)
        }
    }

    private fun unregisterEnvironment() {
        val l = pressureListener
        pressureListener = null
        if (l != null) {
            try {
                (getSystemService(Context.SENSOR_SERVICE) as? SensorManager)?.unregisterListener(l)
            } catch (_: Throwable) {
            }
        }
        val r = envReceiver
        envReceiver = null
        if (r != null) {
            try {
                unregisterReceiver(r)
            } catch (_: Throwable) {
            }
        }
    }

    private fun onEnvironmentBroadcast(action: String) {
        if (!tracking) return
        val now = SystemClock.elapsedRealtime()
        when (action) {
            LocationManager.PROVIDERS_CHANGED_ACTION, LocationManager.MODE_CHANGED_ACTION -> {
                checkLocationSwitch(now)
                applyProblem(evaluateProblem(now))
            }

            PowerManager.ACTION_POWER_SAVE_MODE_CHANGED ->
                TrackingController.logRateLimited(
                    this, "POWER_SAVE", "ps${isPowerSave()}", "powerSave=${isPowerSave()}", 10_000L,
                )

            PowerManager.ACTION_DEVICE_IDLE_MODE_CHANGED -> {
                val idle = try {
                    (getSystemService(Context.POWER_SERVICE) as? PowerManager)?.isDeviceIdleMode == true
                } catch (_: Throwable) {
                    false
                }
                TrackingController.logRateLimited(this, "DOZE", "doze$idle", "deviceIdle=$idle", 10_000L)
            }

            Intent.ACTION_TIME_CHANGED, Intent.ACTION_TIMEZONE_CHANGED -> {
                TrackingController.logRateLimited(this, "TIME_CHANGED", action, action.substringAfterLast('.'), 10_000L)
                resetDayCounter()
            }
        }
    }

    private fun readBattery(now: Long) {
        lastBatteryElapsed = now
        try {
            val bm = getSystemService(Context.BATTERY_SERVICE) as? BatteryManager
            var pct = bm?.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY) ?: -1
            if (pct !in 1..100) {
                val i = registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
                val level = i?.getIntExtra(BatteryManager.EXTRA_LEVEL, -1) ?: -1
                val scale = i?.getIntExtra(BatteryManager.EXTRA_SCALE, -1) ?: -1
                pct = if (level >= 0 && scale > 0) level * 100 / scale else -1
            }
            battery = if (pct in 0..100) pct else null
        } catch (t: Throwable) {
            Log.w(TAG, "battery read failed: $t")
        }
    }

    private fun isPowerSave(): Boolean = try {
        (getSystemService(Context.POWER_SERVICE) as? PowerManager)?.isPowerSaveMode == true
    } catch (_: Throwable) {
        false
    }

    private fun logError(where: String, t: Throwable) {
        try {
            Log.e(TAG, where, t)
            TrackingController.logRateLimited(
                this, EventType.ERROR, where,
                "$where: ${t.javaClass.simpleName}: ${t.message ?: ""}", 60_000L,
            )
        } catch (_: Throwable) {
        }
    }

    companion object {
        private const val TAG = "SkiIn"

        /** Explicit "start / keep running" command. */
        const val ACTION_START = "app.skiin.tracking.START"

        /** Explicit "stop and remove the notification" command (sent only by TrackingController.stop). */
        const val ACTION_STOP = "app.skiin.tracking.STOP"

        /** String extra: why the service is being (re)started ("user", "boot", "alarm", "worker", "push", "app", "task_removed"). */
        const val EXTRA_REASON = "reason"

        /** No fresh fix for this long -> NO_FIX_TIMEOUT + re-request. */
        const val NO_FIX_TIMEOUT_MS = 90_000L

        /** From this interval on the sampling counts as sparse (near a resort; a long rest in one). */
        const val SPARSE_INTERVAL_MS = 60_000L

        /** A higher rate has this long to bring its first fix. */
        private const val RATE_GRACE_MS = 2 * 60_000L

        private const val NO_FIX_BACKOFF_MAX_MS = 10 * 60 * 1000L
        private const val TICK_MS = 10_000L
        private const val STALE_LOCATION_MS = 30_000L
        private const val BACKUP_OFF_AFTER_MS = 60_000L
        private const val BATTERY_READ_MS = 60_000L
        private const val SYNC_KICK_MS = 2 * 60 * 1000L
        private const val SYNC_KICK_SLOW_MS = 10 * 60 * 1000L
        private const val NOTIF_MIN_MS = 60_000L
        private const val HEARTBEAT_MS = 60_000L
        private const val POWER_SAVE_ALERT_MS = 10 * 60 * 1000L
        private const val STORAGE_ALERT_MS = 60_000L
        private const val SPILL_FILE = "pending_points.csv"
        private const val SPILL_RETRY_MS = 60_000L
        private const val ALARM_REARM_MS = 5 * 60 * 1000L
        private const val PENDING_FLUSH_MS = 60_000L
        private const val PRESSURE_MAX_AGE_MS = 10_000L
        private const val PRESSURE_PERIOD_US = 1_000_000
        private const val TASK_REMOVED_RESTART_MS = 5_000L
        private const val DESTROY_RESTART_MS = 3_000L
        private const val LOW_MEMORY_LOG_MS = 10 * 60 * 1000L
        private const val MAX_PENDING = 50_000

        /** The live instance in this process (null = service not created). */
        @Volatile
        @JvmStatic
        var instance: TrackingService? = null
            private set

        // ---- process-wide storage machinery: survives service re-creation, so nothing queued is lost.

        /** The ONE thread that writes fixes. */
        private val dbExecutor: ExecutorService by lazy {
            Executors.newSingleThreadExecutor { r -> Thread(r, "skiin-track-db") }
        }

        /** Fixes whose insert failed, waiting for a retry. DB thread only. */
        private val pending = ArrayDeque<PointEntity>()

        private val pointsToday = AtomicLong(0L)

        @Volatile
        private var dayStartMs = 0L

        /** elapsedRealtime when the first still-unwritten fix failed; 0 = nothing is waiting. */
        @Volatile
        private var pendingSinceElapsed = 0L

        /** DB thread only. */
        private var spillRecovered = false
        private var lastSpillTryElapsed = 0L

        /** True when fixes have been failing to reach the database for more than a minute. Any thread. */
        @JvmStatic
        fun storageFailing(): Boolean {
            val since = pendingSinceElapsed
            return since != 0L && SystemClock.elapsedRealtime() - since > STORAGE_ALERT_MS
        }

        private fun spillFile(app: Context): File = File(app.filesDir, SPILL_FILE)

        /** DB thread. Best effort: also keep the unwritten fix in a plain file so a process death cannot lose it. */
        private fun spill(app: Context, p: PointEntity) {
            try {
                val sb = StringBuilder(160)
                CsvFormat.encodePoint(sb, p)
                sb.append('\n')
                FileOutputStream(spillFile(app), true).use { it.write(sb.toString().toByteArray(Charsets.UTF_8)) }
            } catch (_: Throwable) {
                // storage full: the fix stays in memory only
            }
        }

        /** DB thread. Imports a spill file left by an earlier process (at most one attempt a minute). Never throws. */
        private fun recoverSpill(app: Context, dao: app.skiin.data.PointDao) {
            if (spillRecovered) return
            val now = SystemClock.elapsedRealtime()
            if (lastSpillTryElapsed != 0L && now - lastSpillTryElapsed < SPILL_RETRY_MS) return
            lastSpillTryElapsed = now
            try {
                val f = spillFile(app)
                if (!f.exists()) {
                    spillRecovered = true
                    return
                }
                var read = 0
                var inserted = 0
                val batch = ArrayList<PointEntity>(1000)
                f.forEachLine(Charsets.UTF_8) { line ->
                    val rec = try {
                        CsvFormat.decode(line)
                    } catch (_: Throwable) {
                        null
                    }
                    if (rec is CsvFormat.Record.Point) {
                        read++
                        batch.add(rec.point.copy(id = 0))
                        if (batch.size >= 1000) {
                            inserted += dao.insertAll(batch).count { it > 0L }
                            batch.clear()
                        }
                    }
                }
                if (batch.isNotEmpty()) inserted += dao.insertAll(batch).count { it > 0L }
                f.delete()
                spillRecovered = true
                EventLog.log(app, "SPILL_RECOVERED", "read=$read inserted=$inserted")
            } catch (t: Throwable) {
                Log.w(TAG, "spill recovery failed: $t")
            }
        }

        /** DB thread. Never throws. */
        private fun writePoint(app: Context, p: PointEntity) {
            try {
                val dao = AppDatabase.get(app).points()
                recoverSpill(app, dao)
                if (pending.isNotEmpty()) flushPendingInto(dao)
                val id = dao.insert(p)
                if (id > 0L) onStored(1, p.timeMs)
                if (pendingSinceElapsed != 0L) {
                    pendingSinceElapsed = 0L
                    if (spillRecovered) spillFile(app).delete()
                    EventLog.log(app, EventType.DB_ERROR, "database writes work again")
                }
            } catch (t: Throwable) {
                if (pending.size >= MAX_PENDING) pending.removeFirst()
                pending.addLast(p)
                if (pendingSinceElapsed == 0L) pendingSinceElapsed = SystemClock.elapsedRealtime()
                spill(app, p)
                TrackingController.logRateLimited(
                    app, EventType.DB_ERROR, "insert",
                    "insert failed (${pending.size} waiting): ${t.javaClass.simpleName}: ${t.message ?: ""}",
                    60_000L,
                )
            }
        }

        /** DB thread. Never throws. */
        private fun flushPending(app: Context) {
            if (pending.isEmpty()) return
            try {
                flushPendingInto(AppDatabase.get(app).points())
                if (pendingSinceElapsed != 0L) {
                    pendingSinceElapsed = 0L
                    if (spillRecovered) spillFile(app).delete()
                    EventLog.log(app, EventType.DB_ERROR, "database writes work again")
                }
            } catch (t: Throwable) {
                TrackingController.logRateLimited(
                    app, EventType.DB_ERROR, "flush",
                    "retry failed (${pending.size} waiting): ${t.javaClass.simpleName}: ${t.message ?: ""}",
                    60_000L,
                )
            }
        }

        /** DB thread. Throws when the DB is still failing (pending is kept). */
        private fun flushPendingInto(dao: app.skiin.data.PointDao) {
            val batch = ArrayList(pending)
            val ids = dao.insertAll(batch)
            pending.clear()
            var today = 0
            for (i in batch.indices) {
                if (i < ids.size && ids[i] > 0L && batch[i].timeMs >= dayStartMs) today++
            }
            if (today > 0) onStored(today, Long.MAX_VALUE)
        }

        private fun onStored(count: Int, timeMs: Long) {
            if (timeMs < dayStartMs) return
            val n = pointsToday.addAndGet(count.toLong())
            TrackingController.update { it.copy(pointsToday = n) }
        }

        private fun finite(v: Float): Double? = if (v.isNaN() || v.isInfinite()) null else v.toDouble()

        private fun mslAltitude(loc: Location): Double? = try {
            if (Build.VERSION.SDK_INT >= 34 && loc.hasMslAltitude()) {
                val m = loc.mslAltitudeMeters
                if (m.isNaN()) null else m
            } else {
                null
            }
        } catch (_: Throwable) {
            null
        }

        @Suppress("DEPRECATION")
        private fun isMock(loc: Location): Boolean = try {
            if (Build.VERSION.SDK_INT >= 31) loc.isMock else loc.isFromMockProvider
        } catch (_: Throwable) {
            false
        }
    }
}
