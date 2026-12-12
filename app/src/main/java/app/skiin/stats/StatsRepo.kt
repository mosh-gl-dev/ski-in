package app.skiin.stats

import android.content.Context
import android.os.SystemClock
import android.util.Log
import androidx.sqlite.db.SimpleSQLiteQuery
import app.skiin.data.AppDatabase
import app.skiin.data.DeviceIdentity
import app.skiin.data.GeoidCell
import app.skiin.viewer.ViewerShaders
import java.util.TimeZone
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors

/** One device as the statistics show it. */
class StatsDevice(
    val deviceId: String,
    val name: String,
    /** The colour of this device on the map (ARGB). */
    val color: Int,
    val isSelf: Boolean,
    val avatarJson: String,
)

/** A day on which a device recorded something. */
class StatsDay(val deviceId: String, val dayStartMs: Long, val fixes: Int, val lastMs: Long)

/** What exists: devices (this phone first) and the recorded days of each, newest first. */
class StatsIndex(val devices: List<StatsDevice>, val days: Map<String, List<StatsDay>>, val ownId: String) {
    fun device(id: String): StatsDevice? = devices.firstOrNull { it.deviceId == id }
}

/**
 * Reads the recorded fixes of a device and a day from the database and turns them into statistics
 * ([SkiStats]). Nothing new is stored in the database (schema version 1 stays as it is):
 *  - the analysed days are kept in memory (the last few);
 *  - the small [DaySummary] of each day is cached in the SharedPreferences file "skiin_stats", keyed
 *    by device and day and tagged with the number of fixes and the time of the last one, so a past
 *    day is computed once and the all-time totals of a whole trip cost nothing after that.
 *
 * Every method is BLOCKING: call them on [exec] (or any background thread). A day of 1 Hz fixes
 * (about 30,000 rows) is streamed through a cursor and analysed in well under a second.
 */
internal object StatsRepo {
    private const val TAG = "SkiInStats"
    private const val DAY_MS = 86_400_000L
    private const val PREFS = "skiin_stats"

    /** One background thread for all statistics work. */
    val exec: ExecutorService = Executors.newSingleThreadExecutor { r ->
        Thread(r, "skiin-stats").apply { isDaemon = true; priority = Thread.NORM_PRIORITY - 1 }
    }

    private class Cached(val fixes: Int, val lastMs: Long, val day: DayStats)

    private val lock = Any()
    private val memory = object : LinkedHashMap<String, Cached>(8, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Cached>?): Boolean = size > 6
    }
    private var geoid: List<GeoidCell> = emptyList()
    private var geoidAt = 0L

    private fun tzOffset(): Long = TimeZone.getDefault().getOffset(System.currentTimeMillis()).toLong()

    /** Start of the local day that contains [timeMs]. */
    fun dayStartOf(timeMs: Long): Long {
        val off = tzOffset()
        return Math.floorDiv(timeMs + off, DAY_MS) * DAY_MS - off
    }

    /** Devices and their recorded days. */
    fun index(context: Context): StatsIndex {
        val app = context.applicationContext
        val db = AppDatabase.get(app)
        val ownId = try {
            DeviceIdentity.deviceId(app)
        } catch (_: Throwable) {
            ""
        }
        val off = tzOffset()
        val days = LinkedHashMap<String, ArrayList<StatsDay>>()
        val order = ArrayList<Pair<String, Long>>()
        try {
            db.query(
                SimpleSQLiteQuery(
                    "SELECT deviceId, (timeMs + ?) / $DAY_MS AS d, COUNT(*), MAX(timeMs), MIN(id) FROM points " +
                        "GROUP BY deviceId, d ORDER BY d DESC",
                    arrayOf<Any>(off),
                ),
            ).use { c ->
                val firstId = HashMap<String, Long>()
                while (c.moveToNext()) {
                    val id = c.getString(0)
                    days.getOrPut(id) { ArrayList() }.add(StatsDay(id, c.getLong(1) * DAY_MS - off, c.getInt(2), c.getLong(3)))
                    val f = c.getLong(4)
                    val old = firstId[id]
                    if (old == null || f < old) firstId[id] = f
                }
                for ((id, f) in firstId) order.add(id to f)
            }
        } catch (t: Throwable) {
            Log.e(TAG, "index failed", t)
        }
        // the colour of a device is the one the map gives it: by the order in which the devices first appear
        order.sortBy { it.second }
        val cards = try {
            db.devices().all().associateBy { it.deviceId }
        } catch (_: Throwable) {
            emptyMap()
        }
        val list = ArrayList<StatsDevice>()
        for ((k, p) in order.withIndex()) {
            val id = p.first
            val self = id == ownId
            val card = cards[id]
            val name = if (self) {
                try {
                    DeviceIdentity.nickname(app)
                } catch (_: Throwable) {
                    ""
                }
            } else {
                card?.nickname ?: ""
            }
            list.add(StatsDevice(id, name.ifBlank { DeviceIdentity.shortOf(id) }, ViewerShaders.DEVICE_COLORS[k % ViewerShaders.DEVICE_COLORS.size], self, card?.avatarJson ?: ""))
        }
        list.sortByDescending { it.isSelf }
        return StatsIndex(list, days, ownId)
    }

    /** The current (fixes, last time) of a day - cheap, the index (deviceId, timeMs) answers it. */
    fun signature(context: Context, deviceId: String, dayStartMs: Long): StatsDay {
        var n = 0
        var last = 0L
        try {
            AppDatabase.get(context.applicationContext).query(
                SimpleSQLiteQuery(
                    "SELECT COUNT(*), COALESCE(MAX(timeMs), 0) FROM points WHERE deviceId = ? AND timeMs >= ? AND timeMs < ?",
                    arrayOf<Any>(deviceId, dayStartMs, dayStartMs + DAY_MS),
                ),
            ).use { c ->
                if (c.moveToFirst()) {
                    n = c.getInt(0)
                    last = c.getLong(1)
                }
            }
        } catch (t: Throwable) {
            Log.e(TAG, "signature failed", t)
        }
        return StatsDay(deviceId, dayStartMs, n, last)
    }

    /** The analysed day (from memory when nothing was recorded since). */
    fun day(context: Context, deviceId: String, dayStartMs: Long, known: StatsDay? = null): DayStats {
        val app = context.applicationContext
        val sig = known ?: signature(app, deviceId, dayStartMs)
        val key = "$deviceId|$dayStartMs"
        synchronized(lock) {
            val c = memory[key]
            if (c != null && c.fixes == sig.fixes && c.lastMs == sig.lastMs) return c.day
        }
        val t0 = SystemClock.elapsedRealtime()
        val buf = TrackBuffer(maxOf(64, sig.fixes + 16))
        try {
            val offsets = geoidOffsets(app)
            AppDatabase.get(app).query(
                SimpleSQLiteQuery(
                    "SELECT timeMs, lat, lon, alt, mslAlt, hAcc, speed FROM points " +
                        "WHERE deviceId = ? AND timeMs >= ? AND timeMs < ? ORDER BY timeMs ASC",
                    arrayOf<Any>(deviceId, dayStartMs, dayStartMs + DAY_MS),
                ),
            ).use { c ->
                var geoidOff = Double.NaN
                while (c.moveToNext()) {
                    val lat = c.getDouble(1)
                    val lon = c.getDouble(2)
                    // one altitude datum, like the map: MSL, or the ellipsoid height minus the local geoid offset
                    val alt: Double? = if (!c.isNull(4)) {
                        c.getDouble(4)
                    } else if (!c.isNull(3)) {
                        if (geoidOff.isNaN()) geoidOff = offsetFor(offsets, lat, lon)
                        c.getDouble(3) - geoidOff
                    } else {
                        null
                    }
                    buf.add(
                        c.getLong(0), lat, lon, alt,
                        if (c.isNull(5)) null else c.getDouble(5),
                        if (c.isNull(6)) null else c.getDouble(6),
                    )
                }
            }
        } catch (t: Throwable) {
            Log.e(TAG, "day load failed", t)
        }
        val day = SkiStats.analyze(deviceId, dayStartMs, buf)
        val s = day.summary
        Log.i(
            TAG,
            "day $deviceId ${dayStartMs / 1000}: ${sig.fixes} rows -> ${buf.n} fixes (${buf.dropped} dropped), " +
                "${s.runs} runs, ${s.lifts} lifts, top ${"%.1f".format(SkiStats.kmh(s.topMs))} km/h, " +
                "vert ${s.vertM.toInt()} m, dist ${s.distM.toInt()} m in ${SystemClock.elapsedRealtime() - t0} ms",
        )
        synchronized(lock) { memory[key] = Cached(sig.fixes, sig.lastMs, day) }
        store(app, sig, s)
        return day
    }

    /** The numbers of a day: from the cache when the day did not change, else computed now. */
    fun summary(context: Context, d: StatsDay): DaySummary {
        val app = context.applicationContext
        try {
            val raw = app.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(prefKey(d.deviceId, d.dayStartMs), null)
            if (raw != null) {
                val cut = raw.indexOf('#')
                if (cut > 0 && raw.substring(0, cut) == "${d.fixes}|${d.lastMs}") {
                    val s = DaySummary.decode(raw.substring(cut + 1))
                    if (s != null) return s
                }
            }
        } catch (_: Throwable) {
        }
        return day(app, d.deviceId, d.dayStartMs, d).summary
    }

    /** All the days of a device, newest first. */
    fun summaries(context: Context, index: StatsIndex, deviceId: String): List<DaySummary> =
        (index.days[deviceId] ?: emptyList()).map { summary(context, it) }

    private fun store(app: Context, sig: StatsDay, s: DaySummary) {
        try {
            app.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
                .putString(prefKey(sig.deviceId, sig.dayStartMs), "${sig.fixes}|${sig.lastMs}#${s.encode()}")
                .apply()
        } catch (_: Throwable) {
        }
    }

    /** The altitude of a fix on the datum of the statistics and the map (MSL where it can be known). */
    fun altitudeOf(context: Context, lat: Double, lon: Double, alt: Double?, mslAlt: Double?): Double? {
        if (mslAlt != null) return mslAlt
        if (alt == null) return null
        return alt - offsetFor(geoidOffsets(context.applicationContext), lat, lon)
    }

    private fun prefKey(deviceId: String, dayStartMs: Long) = "s|$deviceId|$dayStartMs"

    private fun geoidOffsets(app: Context): List<GeoidCell> {
        val now = SystemClock.elapsedRealtime()
        synchronized(lock) {
            if (geoidAt != 0L && now - geoidAt < 600_000L) return geoid
        }
        val g = try {
            AppDatabase.get(app).points().geoidOffsets().filter { it.n >= 5 && Math.abs(it.offsetM) < 150.0 }
        } catch (_: Throwable) {
            emptyList()
        }
        synchronized(lock) {
            geoid = g
            geoidAt = now
        }
        return g
    }

    private fun offsetFor(cells: List<GeoidCell>, lat: Double, lon: Double): Double {
        var best = Double.MAX_VALUE
        var off = 0.0
        for (c in cells) {
            var dLon = Math.abs(c.lonCell - lon)
            if (dLon > 180.0) dLon = 360.0 - dLon
            val dLat = c.latCell - lat
            val dist = dLat * dLat + dLon * dLon
            if (dist < best) {
                best = dist
                off = c.offsetM
            }
        }
        return if (best <= 25.0) off else 0.0
    }
}
