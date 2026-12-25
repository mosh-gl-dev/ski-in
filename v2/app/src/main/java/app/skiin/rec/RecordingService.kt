package app.skiin.rec

import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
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
import app.skiin.R
import app.skiin.core.Rules
import app.skiin.core.rec.Fix
import app.skiin.core.rec.MinuteLog
import app.skiin.core.rec.RecFormat
import app.skiin.ui.MainActivity
import java.io.File

/**
 * The recording. Asks the satellite receiver directly for a position every second, keeps the
 * processor awake, writes the barometer every 5 seconds whether or not there is a position, and
 * writes down every change in what the phone is doing (screen, doze, battery saver), so a day's
 * file shows why positions were missing and not only that they were.
 *
 * It saves every position it gets. Deciding what is good enough happens later, when the day is read.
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

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            end("USER")
            stopSelf()
            return START_NOT_STICKY
        }
        begin()
        return START_STICKY
    }

    override fun onDestroy() {
        end("DESTROY")
        super.onDestroy()
    }

    // ------------------------------------------------------------------ start / stop

    @SuppressLint("MissingPermission", "WakelockTimeout")
    private fun begin() {
        if (running) return
        try {
            val type = if (Build.VERSION.SDK_INT >= 29) ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION else 0
            if (Build.VERSION.SDK_INT >= 29) startForeground(NOTIF_ID, notification(), type)
            else startForeground(NOTIF_ID, notification())
        } catch (t: Throwable) {
            // no location permission, or started from the background: there is nothing to record with
            Log.e("SkiIn", "cannot start recording", t)
            stopSelf()
            return
        }
        running = true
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
        // the phone's clock at arrival orders the file; the fix keeps its own time inside the line
        writer?.line(System.currentTimeMillis(), RecFormat.point(deviceId, f))
        minutes.onFix(f.copy(timeMs = System.currentTimeMillis()))
        if (f.provider == LocationManager.GPS_PROVIDER || lastFix == null) lastFix = f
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
        if (old.screenOn != s.screenOn) event(if (s.screenOn) "SCREEN_ON" else "SCREEN_OFF", "")
        if (old.doze != s.doze) event("DOZE", "deviceIdle=${s.doze}")
        if (old.lightDoze != s.lightDoze) event("LIGHT_DOZE", "lightIdle=${s.lightDoze}")
        if (old.powerSave != s.powerSave || old.locationSaveMode != s.locationSaveMode) {
            event("POWER_SAVE", "on=${s.powerSave} locMode=${s.locationSaveMode}")
        }
        if (old.batteryExempt != s.batteryExempt) event("BATTERY_EXEMPT", s.batteryExempt.toString())
        if (old.locationOn != s.locationOn) event("LOCATION_SWITCH", "on=${s.locationOn}")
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

    private fun notification(): Notification {
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        nm.createNotificationChannel(
            NotificationChannel(CHANNEL, getString(R.string.notif_channel), NotificationManager.IMPORTANCE_LOW),
        )
        val open = PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val stop = PendingIntent.getService(
            this, 1, Intent(this, RecordingService::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        return Notification.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_stat_rec)
            .setContentTitle(getString(R.string.notif_title))
            .setContentText(getString(R.string.notif_text))
            .setContentIntent(open)
            .setOngoing(true)
            .addAction(Notification.Action.Builder(null, getString(R.string.rec_stop), stop).build())
            .build()
    }

    companion object {
        private const val CHANNEL = "recording"
        private const val NOTIF_ID = 1
        const val ACTION_STOP = "app.skiin.rec.STOP"

        /** Where the day files are written: one text file per local day. */
        fun recDir(context: Context): File = File(context.getExternalFilesDir(null) ?: context.filesDir, "rec")

        fun start(context: Context) {
            context.startForegroundService(Intent(context, RecordingService::class.java))
        }

        fun stop(context: Context) {
            context.startService(Intent(context, RecordingService::class.java).setAction(ACTION_STOP))
        }
    }
}
