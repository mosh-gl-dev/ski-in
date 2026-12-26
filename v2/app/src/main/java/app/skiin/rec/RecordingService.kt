package app.skiin.rec

import android.annotation.SuppressLint
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ServiceInfo
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.location.GnssStatus
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.os.BatteryManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import android.util.Log
import app.skiin.BuildConfig
import app.skiin.Prefs
import app.skiin.core.Rules
import app.skiin.core.rec.Fix
import app.skiin.core.rec.MinuteLog
import app.skiin.core.rec.RecFormat
import app.skiin.core.sites.Site
import app.skiin.group.LiveSender
import app.skiin.sites.Sites
import java.io.File

/**
 * The recording. Asks the satellite receiver directly for a position every second, keeps the
 * processor awake, writes the barometer every 5 seconds whether or not there is a position, and
 * writes down every change in what the phone is doing (screen, doze, battery saver), so a day's
 * file shows why positions were missing and not only that they were.
 *
 * It saves every position it gets. Deciding what is good enough happens later, when the day is read.
 *
 * It does not decide when to run: [RecPlace] starts and ends it. It tells [RecPlace] where it is, and while
 * the phone is outside the range of its anchor site it holds its lines back; they are written if the phone
 * comes back inside and thrown away if the recording ends out there, so no position outside the range is kept.
 */
class RecordingService : Service() {

    private val main = Handler(Looper.getMainLooper())
    private lateinit var deviceId: String
    private var writer: RecWriter? = null
    private val minutes = MinuteLog()
    private var wakeLock: PowerManager.WakeLock? = null
    private var running = false
    private var startedMs = 0L
    private var lastFix: Fix? = null
    private var satsUsed = 0
    private var satsSeen = 0
    private var pressure: Float? = null
    private var pressureAtNs = 0L
    private var hasBarometer = false
    private var lastState: PhoneState? = null
    private var ticks = 0L
    /** "אתר העוגן" of the stay, null outside a stay (recording everywhere, or by hand). */
    private var anchorSite: Site? = null
    /** Its id, empty outside a stay. An id the catalogue no longer knows has no range, so every place is outside it. */
    private var anchorId = ""
    /** The last position was outside the anchor's range. */
    private var outside = false
    private var holding = false
    private var placedAtMs = 0L

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        live = this
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_USER_STOP -> {
                // "עצור" of the notification: the state machine hears it and ends this service
                RecPlace.stop(this, fromNote = true)
                if (!running) stopSelf()
                return START_NOT_STICKY
            }
            ACTION_RESUME -> RecPlace.resume(this, fromNote = true)
        }
        if (!RecPlace.shouldRun(this)) {
            // restarted by Android after the state changed, or "המשך" outside a stay: there is nothing to record
            leave()
            return START_NOT_STICKY
        }
        begin(intent?.getStringExtra(EXTRA_CAUSE) ?: "RESTART")
        return START_STICKY
    }

    override fun onDestroy() {
        app.skiin.group.GroupLine.recording(this, false)
        end("DESTROY")
        app.skiin.segments.AnonSegments.onStop(this)
        if (live === this) live = null
        super.onDestroy()
    }

    /** Android demands a notification from a service it was asked to start in the foreground, even one that leaves at once. */
    private fun leave() {
        if (!running) brief()
        end("NOT_WANTED")
        stopSelf()
    }

    /**
     * Shows the notification for a moment and takes it away. A service that was started "in the foreground" and
     * ends without having shown one makes Android end the whole app. From Android 14 it is shown as a short
     * service, which needs no location permission: this runs exactly when the location one could not be had.
     */
    private fun brief() {
        try {
            val n = RecNotes.recording(this, "", false)
            if (Build.VERSION.SDK_INT >= 34) startForeground(RecNotes.ID_RECORDING, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_SHORT_SERVICE)
            else startForeground(RecNotes.ID_RECORDING, n)
            stopForeground(STOP_FOREGROUND_REMOVE)
        } catch (t: Throwable) {
            Log.e("SkiIn", "cannot show the notification of a service that leaves", t)
        }
    }

    // ------------------------------------------------------------------ start / stop

    @SuppressLint("MissingPermission", "WakelockTimeout")
    private fun begin(cause: String) {
        if (running) return
        val mem = RecStore(this).mem
        anchorId = mem.anchor
        anchorSite = Sites.catalog(this).site(mem.anchor)
        try {
            val type = if (Build.VERSION.SDK_INT >= 29) ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION else 0
            if (Build.VERSION.SDK_INT >= 29) startForeground(RecNotes.ID_RECORDING, notification(), type)
            else startForeground(RecNotes.ID_RECORDING, notification())
        } catch (t: Throwable) {
            // no location permission, or started from the background: there is nothing to record with
            Log.e("SkiIn", "cannot start recording", t)
            brief()
            stopSelf()
            return
        }
        running = true
        outside = false
        holding = false
        placedAtMs = 0
        startedMs = System.currentTimeMillis()
        deviceId = Prefs(this).deviceId
        val dir = recDir(this)
        writer = RecWriter(dir) { t -> RecFormat.header(deviceId, t, BuildConfig.VERSION_NAME + " " + BuildConfig.BUILD_TIME) }

        val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
        wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "skiin:recording").apply {
            setReferenceCounted(false)
            acquire()
        }

        val state = PhoneState.read(this)
        lastState = state
        event("SERVICE_START", "${Build.MANUFACTURER} ${Build.MODEL} api=${Build.VERSION.SDK_INT} " + state.detail())
        // why it runs: the cause, the state, and the anchor site by its id (never a position)
        event("STAY", "cause=$cause mode=${mem.mode} anchor=${mem.anchor} byHand=${RecStore(this).byHand}")

        val lm = getSystemService(Context.LOCATION_SERVICE) as LocationManager
        try {
            lm.requestLocationUpdates(LocationManager.GPS_PROVIDER, Rules.SAMPLE_MOVING_MS, 0f, gpsListener, Looper.getMainLooper())
        } catch (t: Throwable) {
            event("GPS_REQUEST_FAILED", t.toString())
        }
        try {
            // coarse positions are kept too; they are never "usable" but they tell where the phone roughly was
            lm.requestLocationUpdates(LocationManager.NETWORK_PROVIDER, Rules.NETWORK_FIX_MS, 0f, netListener, Looper.getMainLooper())
        } catch (t: Throwable) {
            event("NETWORK_REQUEST_FAILED", t.toString())
        }
        try {
            lm.registerGnssStatusCallback(gnssCallback, main)
        } catch (t: Throwable) {
            event("GNSS_STATUS_FAILED", t.toString())
        }

        val sm = getSystemService(Context.SENSOR_SERVICE) as SensorManager
        val baro = sm.getDefaultSensor(Sensor.TYPE_PRESSURE)
        hasBarometer = baro != null
        if (baro != null) sm.registerListener(baroListener, baro, 1_000_000, main) else event("NO_BAROMETER", "")

        val filter = IntentFilter().apply {
            addAction(Intent.ACTION_SCREEN_ON)
            addAction(Intent.ACTION_SCREEN_OFF)
            addAction(PowerManager.ACTION_DEVICE_IDLE_MODE_CHANGED)
            addAction(PowerManager.ACTION_POWER_SAVE_MODE_CHANGED)
            addAction("android.os.action.LIGHT_DEVICE_IDLE_MODE_CHANGED")
            addAction(LocationManager.PROVIDERS_CHANGED_ACTION)
        }
        registerReceiver(stateReceiver, filter)

        main.postDelayed(ticker, 1000)
        publish()
    }

    private fun end(reason: String) {
        if (!running) return
        running = false
        main.removeCallbacks(ticker)
        try { unregisterReceiver(stateReceiver) } catch (_: Throwable) {}
        val lm = getSystemService(Context.LOCATION_SERVICE) as LocationManager
        try { lm.removeUpdates(gpsListener) } catch (_: Throwable) {}
        try { lm.removeUpdates(netListener) } catch (_: Throwable) {}
        try { lm.unregisterGnssStatusCallback(gnssCallback) } catch (_: Throwable) {}
        try { (getSystemService(Context.SENSOR_SERVICE) as SensorManager).unregisterListener(baroListener) } catch (_: Throwable) {}
        // lines held back are positions outside the range of the anchor: they are not kept
        if (holding) writer?.drop()
        holding = false
        event("SERVICE_STOP", reason)
        writer?.close()
        writer = null
        try { wakeLock?.release() } catch (_: Throwable) {}
        wakeLock = null
        publish()
    }

    // ------------------------------------------------------------------ inputs

    private inner class Listener : LocationListener {
        override fun onLocationChanged(location: Location) = onFix(location)

        override fun onLocationChanged(locations: List<Location>) {
            for (l in locations) onFix(l)
        }

        // abstract before API 30: a missing override crashes there
        @Deprecated("Deprecated in Java")
        override fun onStatusChanged(provider: String?, status: Int, extras: Bundle?) {
        }

        override fun onProviderEnabled(provider: String) {
            event("PROVIDER_ON", provider)
        }

        override fun onProviderDisabled(provider: String) {
            event("PROVIDER_OFF", provider)
        }
    }

    private val gpsListener = Listener()
    private val netListener = Listener()

    private fun onFix(l: Location) {
        if (!running) return
        val freshPressure = pressure?.takeIf { SystemClock.elapsedRealtimeNanos() - pressureAtNs < 10_000_000_000L }
        val f = Fix(
            timeMs = l.time,
            elapsedNs = l.elapsedRealtimeNanos,
            lat = l.latitude,
            lon = l.longitude,
            alt = if (l.hasAltitude()) l.altitude else null,
            hAcc = if (l.hasAccuracy()) l.accuracy else null,
            vAcc = if (Build.VERSION.SDK_INT >= 26 && l.hasVerticalAccuracy()) l.verticalAccuracyMeters else null,
            speed = if (l.hasSpeed()) l.speed else null,
            speedAcc = if (Build.VERSION.SDK_INT >= 26 && l.hasSpeedAccuracy()) l.speedAccuracyMetersPerSecond else null,
            bearing = if (l.hasBearing()) l.bearing else null,
            provider = l.provider ?: "",
            pressureHpa = freshPressure,
            battery = battery(),
            mock = if (Build.VERSION.SDK_INT >= 31) l.isMock else @Suppress("DEPRECATION") l.isFromMockProvider,
        )
        place(f)
        // it ended on this position, which is outside the range: it is not written
        if (!running) return
        // the privacy promise: a position outside the range of the anchor is never written, not even when the
        // phone comes back inside within the ten minutes. Only "record everywhere" keeps it.
        if (outOfRange(f) && !RecPlace.everywhere(this)) return
        // the phone's clock at arrival orders the file; the fix keeps its own time inside the line
        writer?.line(System.currentTimeMillis(), RecFormat.point(deviceId, f))
        minutes.onFix(f.copy(timeMs = System.currentTimeMillis()))
        // my position to my group and the anonymous presence beacon, each by its own rules (group/LiveSender.kt)
        LiveSender.onFix(this, f)
        app.skiin.segments.AnonSegments.onFix(this, f)
        if (f.provider == LocationManager.GPS_PROVIDER || lastFix == null) lastFix = f
    }

    /**
     * Tells [RecPlace] where the recording is: at once when a position crosses the edge of the anchor's range,
     * otherwise every [Rules.REC_PLACE_EVERY_MS] from a usable position (and from any position while outside).
     * It may end the recording, and it switches the holding back of lines on and off.
     */
    private fun outOfRange(f: Fix): Boolean = anchorId.isNotEmpty() && anchorSite?.inRange(f.lat, f.lon) != true

    private fun place(f: Fix) {
        val acc = f.hAcc ?: return
        val out = outOfRange(f)
        val now = SystemClock.elapsedRealtime()
        if (out == outside && (now - placedAtMs < Rules.REC_PLACE_EVERY_MS || !(f.usable || out))) return
        placedAtMs = now
        val hold = RecPlace.recorded(this, f.lat, f.lon, acc, f.speed, f.usable)
        if (!running) return
        // the step may have moved the anchor
        outside = outOfRange(f)
        if (hold != holding) {
            holding = hold
            if (hold) writer?.hold() else writer?.release()
        }
    }

    /** The anchor moved, or the notification was swiped away: the permanent notification is put back. */
    private fun renotify() {
        if (!running) return
        anchorId = RecStore(this).mem.anchor
        anchorSite = Sites.catalog(this).site(anchorId)
        try {
            (getSystemService(Context.NOTIFICATION_SERVICE) as android.app.NotificationManager).notify(RecNotes.ID_RECORDING, notification())
        } catch (_: Throwable) {
        }
    }

    private val gnssCallback = object : GnssStatus.Callback() {
        override fun onSatelliteStatusChanged(status: GnssStatus) {
            var used = 0
            for (i in 0 until status.satelliteCount) if (status.usedInFix(i)) used++
            satsUsed = used
            satsSeen = status.satelliteCount
        }

        override fun onStarted() = event("GNSS_STARTED", "")
        override fun onStopped() {
            satsUsed = 0
            satsSeen = 0
            event("GNSS_STOPPED", PhoneState.read(this@RecordingService).detail())
        }
    }

    private val baroListener = object : SensorEventListener {
        override fun onSensorChanged(e: SensorEvent) {
            pressure = e.values[0]
            pressureAtNs = e.timestamp
        }

        override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) {
        }
    }

    private val stateReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) = checkState()
    }

    /** Writes an event when what the phone is doing changed. */
    private fun checkState() {
        if (!running) return
        val s = PhoneState.read(this)
        val old = lastState
        lastState = s
        if (old == null || old == s) return
        if (old.screenOn != s.screenOn) {
            event(if (s.screenOn) "SCREEN_ON" else "SCREEN_OFF", "")
            // a notification the user swiped away comes back the next time the screen lights
            if (s.screenOn) renotify()
        }
        if (old.doze != s.doze) event("DOZE", "deviceIdle=${s.doze}")
        if (old.lightDoze != s.lightDoze) event("LIGHT_DOZE", "lightIdle=${s.lightDoze}")
        if (old.powerSave != s.powerSave || old.locationSaveMode != s.locationSaveMode) {
            event("POWER_SAVE", "on=${s.powerSave} locMode=${s.locationSaveMode}")
        }
        if (old.batteryExempt != s.batteryExempt) event("BATTERY_EXEMPT", s.batteryExempt.toString())
        if (old.locationOn != s.locationOn) {
            event("LOCATION_SWITCH", "on=${s.locationOn}")
            // without the phone's location the recording is "חסומה", and this may end it
            RecPlace.tick(this, "LOCATION_SWITCH")
        }
    }

    private val ticker = object : Runnable {
        override fun run() {
            if (!running) return
            val now = System.currentTimeMillis()
            ticks++
            checkState()
            val s = lastState
            if (s != null) minutes.onSecond(now, !s.screenOn, s.doze, s.powerSave)
            if (ticks % (Rules.BARO_RECORD_MS / 1000) == 0L) {
                val p = pressure
                if (p != null && SystemClock.elapsedRealtimeNanos() - pressureAtNs < 10_000_000_000L) {
                    writer?.line(now, RecFormat.baro(deviceId, now, pressureAtNs, p))
                    minutes.onBaro(now)
                }
            }
            if (ticks % (Rules.HEARTBEAT_MS / 1000) == 0L) {
                event("HEARTBEAT", "sats=$satsUsed/$satsSeen batt=${battery()} " + (s?.detail() ?: ""))
            }
            publish()
            main.postDelayed(this, 1000)
        }
    }

    // ------------------------------------------------------------------ outputs

    private fun event(type: String, detail: String) {
        val now = System.currentTimeMillis()
        writer?.line(now, RecFormat.event(deviceId, now, type, detail))
    }

    private fun publish() {
        RecState.set(
            RecStatus(
                running = running,
                startedMs = startedMs,
                lastFix = lastFix,
                satsUsed = satsUsed,
                satsSeen = satsSeen,
                pressureHpa = pressure,
                hasBarometer = hasBarometer || !running,
                minutes = minutes.snapshot(),
                file = writer?.fileName ?: "",
            ),
        )
    }

    private fun battery(): Int? = try {
        (getSystemService(Context.BATTERY_SERVICE) as BatteryManager)
            .getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY).takeIf { it in 0..100 }
    } catch (_: Throwable) {
        null
    }

    private fun notification() = RecNotes.recording(this, anchorSite?.let { Sites.name(this, it.id) } ?: "", Prefs(this).fullSampling)

    companion object {
        /** "עצור" of the permanent notification, and "המשך" of the notifications that follow a stop. */
        const val ACTION_USER_STOP = "app.skiin.rec.STOP"
        const val ACTION_RESUME = "app.skiin.rec.RESUME"
        private const val EXTRA_CAUSE = "cause"

        /** The reason written when the recording stopped itself outside the range. */
        const val OUT_OF_RANGE = "OUT_OF_RANGE"

        /** The running service, on the main thread only. */
        private var live: RecordingService? = null

        /** Where the day files are written: one text file per local day. */
        fun recDir(context: Context): File = File(context.getExternalFilesDir(null) ?: context.filesDir, "rec")

        /** Development only, the screen "בדיקת הקלטה": record now, wherever the phone is. */
        fun start(context: Context) = RecPlace.startByHand(context)

        /** "עצור", from any screen. */
        fun stop(context: Context) = RecPlace.stop(context)

        /** Starts the service; only [RecPlace] decides that. Android may refuse from the background, and then the next opening starts it. */
        internal fun run(context: Context, cause: String) {
            try {
                context.startForegroundService(Intent(context, RecordingService::class.java).putExtra(EXTRA_CAUSE, cause))
            } catch (t: Throwable) {
                Log.e("SkiIn", "cannot start the recording service ($cause)", t)
            }
        }

        /** Ends the running service; only [RecPlace] decides that. */
        internal fun end(reason: String) {
            live?.let {
                it.end(reason)
                it.stopSelf()
            }
        }

        /** Writes an event of the stay (an arrival, a new anchor) into the day's file, when a recording is running. */
        internal fun note(type: String, detail: String) {
            live?.takeIf { it.running }?.event(type, detail)
        }

        /** Puts the permanent notification back with the current anchor. */
        internal fun refresh() {
            live?.renotify()
        }
    }
}
