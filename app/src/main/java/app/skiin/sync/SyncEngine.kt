package app.skiin.sync

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.SystemClock
import android.util.Log
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequest
import androidx.work.PeriodicWorkRequest
import androidx.work.WorkManager
import androidx.work.Worker
import androidx.work.WorkerParameters
import app.skiin.BuildConfig
import app.skiin.data.AppDatabase
import app.skiin.data.CsvFormat
import app.skiin.data.DeviceEntity
import app.skiin.data.DeviceIdentity
import app.skiin.data.EventEntity
import app.skiin.data.EventLog
import app.skiin.data.EventType
import app.skiin.data.MapEditEntity
import app.skiin.data.PointEntity
import app.skiin.data.Prefs
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.zip.GZIPOutputStream

/** Outcome of one sync pass. */
data class SyncResult(
    val ok: Boolean,
    val uploadedPoints: Long = 0,
    val uploadedEvents: Long = 0,
    val pulledPoints: Long = 0,
    /** Human-readable status / error (also stored in Prefs.lastSyncError when !ok). */
    val message: String = "",
    /** True when nothing was attempted (sync disabled, offline, metered network, another pass running). */
    val skipped: Boolean = false,
    val uploadedEdits: Long = 0,
    val pulledEdits: Long = 0,
)

/**
 * Uploads new local rows to the server; the local DB stays the source of truth.
 *
 * - Disabled (every method is a cheap no-op) while Prefs.serverUrl is blank - the default.
 * - Upload: this device's points (cursor Prefs.syncPointCursor = last uploaded points.id), events
 *   (Prefs.syncEventCursor) and map edits (Prefs.syncMapEditCursor) in gzip CSV batches of <= 5000 rows,
 *   `data.CsvFormat` lines preceded by the H header and this device's D record; HTTP(S) POST /batch; a
 *   cursor is advanced only on HTTP 2xx. The server dedupes on UNIQUE(deviceId,timeMs), so retries are harmless.
 * - Pull: map edit suggestions of everybody (GET /edits, always) and, when the user enabled it, the other
 *   devices' historical points (GET /points?sinceId=<Prefs.syncPullCursor>) -> INSERT OR IGNORE locally.
 * - Scheduling: WorkManager (network constraint, exponential backoff) + [kick] from TrackingService.
 * - A network failure of any kind must never affect tracking: nothing here throws to the caller or
 *   blocks the caller's thread; all work runs on one low-priority daemon thread or a WorkManager thread.
 */
object SyncEngine {

    private const val TAG = "SkiInSync"

    /** Maximum number of CSV rows per POST /batch. */
    const val BATCH_ROWS = 5000

    /** Upper bounds for one pass, so a huge backlog is uploaded over several passes. */
    private const val MAX_BATCHES_PER_PASS = 40
    private const val MAX_PULL_PAGES_PER_PASS = 20
    private const val PASS_BUDGET_MS = 4 * 60_000L
    private const val PULL_CHUNK = 1000

    private const val MIN_KICK_GAP_MS = 20_000L
    private const val MAX_BACKOFF_MS = 30 * 60_000L
    private const val ERROR_EVENT_GAP_MS = 30 * 60_000L
    private const val CONFIG_CHECK_GAP_MS = 60 * 60_000L

    // Role-private preference keys (generic Prefs accessors).
    const val K_WIFI_ONLY = "sync_wifi_only"

    /**
     * "Sync on Wi-Fi only". New installs default to ON (a day of 1 Hz fixes over a roaming data plan
     * is expensive). An explicit choice is never changed, and a phone that was already set up with
     * a server before this default existed keeps what it did until then (any network).
     */
    @JvmStatic
    fun wifiOnly(prefs: Prefs): Boolean {
        if (prefs.sp.contains(K_WIFI_ONLY)) return prefs.getBoolean(K_WIFI_ONLY, true)
        val v = prefs.serverUrl.isBlank()
        prefs.putBoolean(K_WIFI_ONLY, v)
        return v
    }
    const val K_PULL_HISTORY = "sync_pull_history"
    private const val K_EDIT_PULL_CURSOR = "sync_edit_pull_cursor"
    private const val K_IDENTITY_SENT = "sync_identity_sent"
    internal const val K_TOKEN_SENT = "sync_token_sent"
    private const val K_CONFIG_CHECKED_MS = "sync_config_checked_ms"
    private const val K_SERVER_INSTANCE = "sync_server_instance"

    private val running = AtomicBoolean(false)

    @Volatile
    private var lastKickMs = 0L

    @Volatile
    private var failures = 0

    @Volatile
    private var nextAllowedKickMs = 0L

    @Volatile
    private var lastErrorEventMs = 0L

    /** One low-priority daemon thread shared by everything in the sync package that is not a Worker. */
    internal val executor: ExecutorService by lazy {
        Executors.newSingleThreadExecutor { r ->
            Thread(r, "skiin-sync").apply {
                isDaemon = true
                priority = Thread.MIN_PRIORITY + 1
            }
        }
    }

    /** True while a sync pass is running in this process. */
    @JvmStatic
    val isSyncing: Boolean get() = running.get()

    /**
     * Opportunistic trigger (TrackingService calls it at most every ~2 minutes, UI after export etc.).
     * Returns immediately; runs at most one sync pass at a time on a background thread; no-op when sync
     * is disabled or the device is offline. Never throws.
     */
    @JvmStatic
    fun kick(context: Context) {
        try {
            val app = context.applicationContext
            if (!Prefs(app).syncEnabled) return
            if (running.get()) return
            val now = SystemClock.elapsedRealtime()
            if (now - lastKickMs < MIN_KICK_GAP_MS || now < nextAllowedKickMs) return
            lastKickMs = now
            executor.execute {
                try {
                    val r = syncNow(app)
                    if (!r.ok && !r.skipped) scheduleRetry(app)
                } catch (t: Throwable) {
                    Log.w(TAG, "kick failed", t)
                }
            }
        } catch (t: Throwable) {
            Log.w(TAG, "kick rejected", t)
        }
    }

    /** Runs one full sync pass on the CALLING thread (blocking; use from workers / background only). Never throws. */
    @JvmStatic
    fun syncNow(context: Context): SyncResult {
        val app = try {
            context.applicationContext
        } catch (t: Throwable) {
            return SyncResult(ok = false, message = "no context")
        }
        if (!running.compareAndSet(false, true)) {
            return SyncResult(ok = true, skipped = true, message = "busy")
        }
        try {
            val result = try {
                doSync(app)
            } catch (t: Throwable) {
                Log.w(TAG, "sync pass crashed", t)
                SyncResult(ok = false, message = "${t.javaClass.simpleName}: ${t.message ?: ""}")
            }
            recordOutcome(app, result)
            return result
        } finally {
            running.set(false)
        }
    }

    /**
     * (Re)schedules or cancels the periodic SyncWorker according to Prefs.syncEnabled. Call after the
     * settings change and from app start. Never throws.
     */
    @JvmStatic
    fun reschedule(context: Context) {
        reschedule(context, false)
    }

    /** @param replace true after a settings change (new constraints); false keeps an already scheduled worker */
    @JvmStatic
    fun reschedule(context: Context, replace: Boolean) {
        try {
            val app = context.applicationContext
            val wm = WorkManager.getInstance(app)
            val prefs = Prefs(app)
            if (!prefs.syncEnabled) {
                wm.cancelUniqueWork(SyncWorker.UNIQUE_PERIODIC)
                wm.cancelUniqueWork(SyncWorker.UNIQUE_ONESHOT)
                return
            }
            val request = PeriodicWorkRequest.Builder(SyncWorker::class.java, 15, TimeUnit.MINUTES)
                .setConstraints(constraints(prefs))
                .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 30, TimeUnit.SECONDS)
                .build()
            wm.enqueueUniquePeriodicWork(
                SyncWorker.UNIQUE_PERIODIC,
                if (replace) ExistingPeriodicWorkPolicy.UPDATE else ExistingPeriodicWorkPolicy.KEEP,
                request,
            )
            if (replace) wm.cancelUniqueWork(SyncWorker.UNIQUE_ONESHOT)
        } catch (t: Throwable) {
            Log.w(TAG, "reschedule failed", t)
        }
    }

    /** Forgets what was uploaded / pulled so the next passes send everything again (the server dedupes). */
    @JvmStatic
    fun resetCursors(context: Context) {
        try {
            val prefs = Prefs(context.applicationContext)
            prefs.syncPointCursor = 0L
            prefs.syncEventCursor = 0L
            prefs.syncMapEditCursor = 0L
            prefs.syncPullCursor = 0L
            prefs.putLong(K_EDIT_PULL_CURSOR, 0L)
            prefs.putString(K_IDENTITY_SENT, "")
            prefs.putString(K_TOKEN_SENT, "")
            prefs.putLong(K_CONFIG_CHECKED_MS, 0L)
            prefs.putString(K_SERVER_INSTANCE, "")
            failures = 0
            nextAllowedKickMs = 0L
            lastKickMs = 0L
        } catch (t: Throwable) {
            Log.w(TAG, "resetCursors failed", t)
        }
    }

    /** Number of this device's points not uploaded yet, capped at [BATCH_ROWS] (blocking; background only). */
    @JvmStatic
    fun pendingPoints(context: Context): Int = try {
        val app = context.applicationContext
        AppDatabase.get(app).points()
            .pageAfterForDevice(DeviceIdentity.deviceId(app), Prefs(app).syncPointCursor, BATCH_ROWS).size
    } catch (_: Throwable) {
        0
    }

    // ------------------------------------------------------------------ the pass

    private fun doSync(app: Context): SyncResult {
        val prefs = Prefs(app)
        if (!prefs.syncEnabled) return SyncResult(ok = true, skipped = true, message = "disabled")
        if (!isOnline(app)) return SyncResult(ok = false, skipped = true, message = "offline")
        if (wifiOnly(prefs) && !isUnmetered(app)) {
            return SyncResult(ok = false, skipped = true, message = "waiting for Wi-Fi")
        }

        val url = prefs.serverUrl
        val self = DeviceIdentity.self(app)
        val db = AppDatabase.get(app)
        val backend = HttpBackend(url, prefs.apiKey, self.deviceId)
        val deadline = SystemClock.elapsedRealtime() + PASS_BUDGET_MS

        var upPoints = 0L
        var upEvents = 0L
        var upEdits = 0L
        var backlog = false
        var serverResets = 0

        // ---- upload: points first, then events and map edits in the remaining room of the batch
        var batches = 0
        while (true) {
            val pointCursor = prefs.syncPointCursor
            val eventCursor = prefs.syncEventCursor
            val editCursor = prefs.syncMapEditCursor
            val points = db.points().pageAfterForDevice(self.deviceId, pointCursor, BATCH_ROWS)
            var room = BATCH_ROWS - points.size
            val events = if (room > 0) db.events().pageAfterForDevice(self.deviceId, eventCursor, room) else emptyList()
            room -= events.size
            // map edits of made-up test devices ("demo", "demo-friend1" ...) stay on this phone: the page
            // moves the cursor past them, but they are not part of what is sent
            val editPage = if (room > 0) db.mapEdits().pageAfter(editCursor, room) else emptyList()
            val edits = editPage.filter { !DeviceIdentity.isDemo(it.deviceId) }
            val rows = points.size + events.size + editPage.size

            val identityMark = "$url|${self.updatedMs}|${self.nickname}|${self.avatarJson.hashCode()}"
            val identityDirty = prefs.getString(K_IDENTITY_SENT, "") != identityMark
            if (rows == 0 && !identityDirty) break

            val body = encodeBatch(self, points, events, edits)
            val r = backend.postGzip("/batch", body)
            if (!r.ok) {
                return SyncResult(
                    ok = false, uploadedPoints = upPoints, uploadedEvents = upEvents, uploadedEdits = upEdits,
                    message = "upload: ${r.describe()}",
                )
            }
            // 2xx alone is not proof (captive portal, proxy login page ...): the answer must be the
            // SkiIn server's own JSON acknowledgement before any cursor moves.
            val ack = try {
                JSONObject(r.body.trim())
            } catch (_: Throwable) {
                null
            }
            if (ack == null || !ack.optBoolean("ok", false)) {
                return SyncResult(
                    ok = false, uploadedPoints = upPoints, uploadedEvents = upEvents, uploadedEdits = upEdits,
                    message = "upload: unexpected answer (not a SkiIn server?) HTTP ${r.code} ${r.body.take(60)}",
                )
            }
            // The server database was recreated behind the same address: upload everything again
            // (harmless, the server dedupes).
            val instance = ack.optString("instance", "")
            if (instance.isNotEmpty()) {
                val known = prefs.getString(K_SERVER_INSTANCE, "")
                if (known.isNotEmpty() && known != instance && serverResets < 2) {
                    serverResets++
                    resetCursors(app)
                    prefs.putString(K_SERVER_INSTANCE, instance)
                    EventLog.log(app, "SYNC_SERVER_RESET", "new server database: uploading everything again")
                    continue
                }
                if (known != instance) prefs.putString(K_SERVER_INSTANCE, instance)
            }
            // The server stored (or already had) every row -> advance the cursors.
            if (points.isNotEmpty()) prefs.syncPointCursor = points.last().id
            if (events.isNotEmpty()) prefs.syncEventCursor = events.last().id
            if (editPage.isNotEmpty()) prefs.syncMapEditCursor = editPage.last().id
            prefs.putString(K_IDENTITY_SENT, identityMark)
            upPoints += points.size
            upEvents += events.size
            upEdits += edits.size

            if (rows < BATCH_ROWS) break
            batches++
            if (batches >= MAX_BATCHES_PER_PASS || SystemClock.elapsedRealtime() > deadline) {
                backlog = true
                break
            }
        }

        // ---- everything below is best effort: a failure is reported but the uploads above stay done
        var softError = ""

        // FCM token (wake push) - tiny request, only when it changed
        try {
            PushWake.uploadTokenIfNeeded(app, backend)
        } catch (t: Throwable) {
            Log.w(TAG, "token upload failed", t)
        }

        // Firebase client config from the server, when this phone has none yet (at most once per hour)
        try {
            if (!prefs.fcmConfigured) {
                val nowWall = System.currentTimeMillis()
                val last = prefs.getLong(K_CONFIG_CHECKED_MS, 0L)
                if (nowWall - last > CONFIG_CHECK_GAP_MS || nowWall < last) {
                    prefs.putLong(K_CONFIG_CHECKED_MS, nowWall)
                    if (PushWake.fetchConfigBlocking(app, backend)) PushWake.initIfConfigured(app)
                }
            }
        } catch (t: Throwable) {
            Log.w(TAG, "config fetch failed", t)
        }

        // map edit suggestions of all devices (small)
        var pulledEdits = 0L
        try {
            var cursor = prefs.getLong(K_EDIT_PULL_CURSOR, 0L)
            var pages = 0
            while (true) {
                val batch = ArrayList<MapEditEntity>()
                val r = backend.getLines("/edits?sinceId=$cursor&limit=2000") { line ->
                    val rec = CsvFormat.decode(line)
                    if (rec is CsvFormat.Record.MapEdit) batch.add(rec.edit)
                }
                if (!r.ok) {
                    softError = "edits: ${r.describe()}"
                    break
                }
                for (e in batch) {
                    if (db.upsertMapEditIfNewer(e)) pulledEdits++
                }
                if (r.nextId > cursor) {
                    cursor = r.nextId
                    prefs.putLong(K_EDIT_PULL_CURSOR, cursor)
                }
                pages++
                if (!r.more || pages >= MAX_PULL_PAGES_PER_PASS || SystemClock.elapsedRealtime() > deadline) break
            }
        } catch (t: Throwable) {
            softError = "edits: ${t.javaClass.simpleName}"
        }

        // other devices' historical points (optional, off by default: costs mobile data)
        var pulledPoints = 0L
        if (prefs.getBoolean(K_PULL_HISTORY, false) && softError.isEmpty()) {
            try {
                var cursor = prefs.syncPullCursor
                var pages = 0
                while (true) {
                    val chunk = ArrayList<PointEntity>(PULL_CHUNK)
                    var inserted = 0L
                    val r = backend.getLines(
                        "/points?sinceId=$cursor&limit=$BATCH_ROWS&exclude=${HttpBackend.enc(self.deviceId)}"
                    ) { line ->
                        val rec = CsvFormat.decode(line)
                        if (rec is CsvFormat.Record.Point && rec.point.deviceId != self.deviceId) {
                            chunk.add(rec.point.copy(id = 0))
                            if (chunk.size >= PULL_CHUNK) {
                                inserted += insertPulled(db, chunk)
                                chunk.clear()
                            }
                        }
                    }
                    if (chunk.isNotEmpty()) inserted += insertPulled(db, chunk)
                    pulledPoints += inserted
                    if (!r.ok) {
                        // rows stored so far are harmless (INSERT OR IGNORE); the cursor stays where it was
                        softError = "pull: ${r.describe()}"
                        break
                    }
                    if (r.nextId > cursor) {
                        cursor = r.nextId
                        prefs.syncPullCursor = cursor
                    }
                    pages++
                    if (!r.more) break
                    if (pages >= MAX_PULL_PAGES_PER_PASS || SystemClock.elapsedRealtime() > deadline) {
                        backlog = true
                        break
                    }
                }
            } catch (t: Throwable) {
                softError = "pull: ${t.javaClass.simpleName}"
            }
        }

        val message = when {
            softError.isNotEmpty() -> softError
            backlog -> "partial (more next time)"
            else -> "ok"
        }
        return SyncResult(
            ok = softError.isEmpty(),
            uploadedPoints = upPoints, uploadedEvents = upEvents, pulledPoints = pulledPoints,
            message = message, uploadedEdits = upEdits, pulledEdits = pulledEdits,
        )
    }

    private fun insertPulled(db: AppDatabase, chunk: List<PointEntity>): Long = try {
        db.points().insertAll(chunk).count { it != -1L }.toLong()
    } catch (t: Throwable) {
        Log.w(TAG, "insert of pulled points failed", t)
        0L
    }

    /** H + D + P/E/M lines, gzip compressed in memory (5000 points are roughly 150 kB). */
    private fun encodeBatch(
        self: DeviceEntity,
        points: List<PointEntity>,
        events: List<EventEntity>,
        edits: List<MapEditEntity>,
    ): ByteArray {
        val bytes = ByteArrayOutputStream(64 * 1024)
        GZIPOutputStream(bytes, 16 * 1024).use { gz ->
            val sb = StringBuilder(64 * 1024)
            fun flushIfBig(force: Boolean) {
                if (force || sb.length >= 48 * 1024) {
                    gz.write(sb.toString().toByteArray(Charsets.UTF_8))
                    sb.setLength(0)
                }
            }
            CsvFormat.encodeHeader(sb, self.deviceId, self.nickname, System.currentTimeMillis(), BuildConfig.VERSION_NAME)
            sb.append('\n')
            CsvFormat.encodeDevice(sb, self)
            sb.append('\n')
            for (p in points) {
                CsvFormat.encodePoint(sb, p); sb.append('\n'); flushIfBig(false)
            }
            for (e in events) {
                CsvFormat.encodeEvent(sb, e); sb.append('\n'); flushIfBig(false)
            }
            for (m in edits) {
                CsvFormat.encodeMapEdit(sb, m); sb.append('\n'); flushIfBig(false)
            }
            flushIfBig(true)
        }
        return bytes.toByteArray()
    }

    // ------------------------------------------------------------------ bookkeeping

    private fun recordOutcome(app: Context, result: SyncResult) {
        try {
            val prefs = Prefs(app)
            if (result.skipped) return
            if (result.ok) {
                failures = 0
                nextAllowedKickMs = 0L
                prefs.lastSyncOkMs = System.currentTimeMillis()
                if (prefs.lastSyncError.isNotEmpty()) prefs.lastSyncError = ""
            } else {
                failures = (failures + 1).coerceAtMost(20)
                // in-process exponential backoff for the opportunistic kicks: 1, 2, 4 ... 30 minutes
                val backoff = (60_000L shl (failures - 1).coerceAtMost(5)).coerceAtMost(MAX_BACKOFF_MS)
                nextAllowedKickMs = SystemClock.elapsedRealtime() + backoff
                prefs.lastSyncError = result.message.take(300)
                val now = SystemClock.elapsedRealtime()
                if (lastErrorEventMs == 0L || now - lastErrorEventMs > ERROR_EVENT_GAP_MS) {
                    lastErrorEventMs = now
                    EventLog.log(app, EventType.SYNC_ERROR, result.message.take(300))
                }
            }
        } catch (t: Throwable) {
            Log.w(TAG, "recordOutcome failed", t)
        }
    }

    /** After a failed kick: let WorkManager retry with exponential backoff once the network is back. */
    private fun scheduleRetry(app: Context) {
        try {
            val prefs = Prefs(app)
            if (!prefs.syncEnabled) return
            val request = OneTimeWorkRequest.Builder(SyncWorker::class.java)
                .setConstraints(constraints(prefs))
                .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 30, TimeUnit.SECONDS)
                .setInitialDelay(30, TimeUnit.SECONDS)
                .build()
            WorkManager.getInstance(app).enqueueUniqueWork(SyncWorker.UNIQUE_ONESHOT, ExistingWorkPolicy.KEEP, request)
        } catch (t: Throwable) {
            Log.w(TAG, "scheduleRetry failed", t)
        }
    }

    private fun constraints(prefs: Prefs): Constraints =
        Constraints.Builder()
            .setRequiredNetworkType(if (wifiOnly(prefs)) NetworkType.UNMETERED else NetworkType.CONNECTED)
            .build()

    /** Best-effort connectivity check; when in doubt answers true (the request itself has short timeouts). */
    internal fun isOnline(context: Context): Boolean = try {
        val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
        if (cm == null) {
            true
        } else {
            val net = cm.activeNetwork
            val caps = if (net != null) cm.getNetworkCapabilities(net) else null
            caps != null && caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
        }
    } catch (_: Throwable) {
        true
    }

    private fun isUnmetered(context: Context): Boolean = try {
        val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
        val net = cm?.activeNetwork
        val caps = if (cm != null && net != null) cm.getNetworkCapabilities(net) else null
        caps != null && caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED)
    } catch (_: Throwable) {
        false
    }
}

/** WorkManager worker running [SyncEngine.syncNow]; Result.retry() on failure (exponential backoff). */
class SyncWorker(context: Context, params: WorkerParameters) : Worker(context, params) {

    override fun doWork(): Result {
        return try {
            val r = SyncEngine.syncNow(applicationContext)
            when {
                r.ok || r.skipped -> Result.success()
                runAttemptCount >= MAX_ATTEMPTS -> Result.failure() // the periodic work tries again next period
                else -> Result.retry()
            }
        } catch (t: Throwable) {
            Result.success()
        }
    }

    companion object {
        const val UNIQUE_PERIODIC = "skiin_sync_periodic"
        const val UNIQUE_ONESHOT = "skiin_sync_oneshot"
        private const val MAX_ATTEMPTS = 8
    }
}
