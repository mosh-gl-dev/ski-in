package app.skiin.sync

import android.content.Context
import android.util.Log
import app.skiin.data.AppDatabase
import app.skiin.data.DeviceIdentity
import app.skiin.data.Prefs
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.TimeUnit

/** Latest known state of another device, as reported by the server's GET /latest. */
data class RemoteDevice(
    val deviceId: String,
    val nickname: String,
    /** avatar.AvatarConfig JSON ("" = unknown; render with AvatarConfig.forDevice(deviceId, avatarJson)). */
    val avatarJson: String,
    val lat: Double,
    val lon: Double,
    /** Altitude in metres (MSL when the device had it, else WGS84), null if unknown. */
    val alt: Double?,
    /** Compass bearing in degrees, null if unknown. */
    val bearing: Double?,
    /** UTC epoch ms of that fix. */
    val timeMs: Long,
)

/**
 * Live positions of the other devices for the 3D viewer.
 *
 * - [start] begins polling GET /latest every 10 s on a background thread (no-op when sync is disabled);
 *   calls are reference counted - the viewer calls start(context) in onStart and stop() in onStop.
 * - [latest] always holds the last successful answer (this device included - the viewer filters by
 *   deviceId itself); it is an empty list until the first answer and when sync is disabled.
 * - Each answer is also written to the local `devices` table through AppDatabase.upsertDeviceIfNewer
 *   (only when a nickname / avatar actually changed).
 * - Never throws; network errors just keep the previous list.
 */
object RemoteDevices {

    private const val TAG = "SkiInRemote"
    private const val POLL_SECONDS = 10L

    private val _latest = MutableStateFlow<List<RemoteDevice>>(emptyList())

    @JvmStatic
    val latest: StateFlow<List<RemoteDevice>> get() = _latest

    private val lock = Any()
    private var users = 0
    private var scheduler: ScheduledExecutorService? = null
    private var task: ScheduledFuture<*>? = null

    /** deviceId -> "updatedMs|nickname|avatarHash" already written to the devices table. */
    private val persisted = HashMap<String, String>()

    @JvmStatic
    fun start(context: Context) {
        try {
            val app = context.applicationContext
            synchronized(lock) {
                users++
                if (task != null) return
                val exec = scheduler ?: Executors.newSingleThreadScheduledExecutor { r ->
                    Thread(r, "skiin-remote").apply { isDaemon = true }
                }.also { scheduler = it }
                task = exec.scheduleWithFixedDelay({ pollOnce(app) }, 0L, POLL_SECONDS, TimeUnit.SECONDS)
            }
        } catch (t: Throwable) {
            Log.w(TAG, "start failed", t)
        }
    }

    @JvmStatic
    fun stop() {
        try {
            synchronized(lock) {
                if (users > 0) users--
                if (users == 0) {
                    task?.cancel(false)
                    task = null
                }
            }
        } catch (t: Throwable) {
            Log.w(TAG, "stop failed", t)
        }
    }

    /** One blocking poll (background thread). Must never throw: an exception would end the schedule. */
    private fun pollOnce(app: Context) {
        try {
            val prefs = Prefs(app)
            if (!prefs.syncEnabled) {
                if (_latest.value.isNotEmpty()) _latest.value = emptyList()
                return
            }
            if (!SyncEngine.isOnline(app)) return
            val backend = HttpBackend(prefs.serverUrl, prefs.apiKey, DeviceIdentity.deviceId(app))
            val r = backend.get("/latest")
            if (!r.ok) return
            val body = r.body.trim()
            val array = if (body.startsWith("[")) JSONArray(body) else JSONObject(body).optJSONArray("devices") ?: JSONArray()
            val list = ArrayList<RemoteDevice>(array.length())
            val identities = ArrayList<Pair<RemoteDevice, Long>>()
            for (i in 0 until array.length()) {
                val o = array.optJSONObject(i) ?: continue
                val id = o.optString("deviceId", "")
                val lat = o.optDouble("lat", Double.NaN)
                val lon = o.optDouble("lon", Double.NaN)
                if (id.isEmpty() || lat.isNaN() || lon.isNaN() || lat < -90.0 || lat > 90.0 || lon < -180.0 || lon > 180.0) continue
                val device = RemoteDevice(
                    deviceId = id,
                    nickname = o.optString("nickname", ""),
                    avatarJson = o.optString("avatarJson", ""),
                    lat = lat,
                    lon = lon,
                    alt = finiteOrNull(o, "alt"),
                    bearing = finiteOrNull(o, "bearing"),
                    timeMs = o.optLong("timeMs", 0L),
                )
                list.add(device)
                identities.add(device to o.optLong("updatedMs", 0L))
            }
            _latest.value = list
            persistIdentities(app, identities)
        } catch (t: Throwable) {
            Log.w(TAG, "poll failed: ${t.javaClass.simpleName}: ${t.message}")
        }
    }

    private fun finiteOrNull(o: JSONObject, key: String): Double? {
        if (o.isNull(key)) return null
        val v = o.optDouble(key, Double.NaN)
        return if (v.isNaN() || v.isInfinite()) null else v
    }

    /** Keeps nicknames / avatars of the other devices in the local devices table (legend, offline use). */
    private fun persistIdentities(app: Context, identities: List<Pair<RemoteDevice, Long>>) {
        try {
            val selfId = DeviceIdentity.deviceId(app)
            var db: AppDatabase? = null
            for ((d, updatedMs) in identities) {
                if (d.deviceId == selfId) continue
                if (d.nickname.isEmpty() && d.avatarJson.isEmpty()) continue
                val mark = "$updatedMs|${d.nickname}|${d.avatarJson.hashCode()}"
                if (persisted[d.deviceId] == mark) continue
                val database = db ?: AppDatabase.get(app).also { db = it }
                database.upsertDeviceIfNewer(d.deviceId, d.nickname, d.avatarJson, updatedMs)
                persisted[d.deviceId] = mark
            }
        } catch (t: Throwable) {
            Log.w(TAG, "persist identities failed", t)
        }
    }
}
