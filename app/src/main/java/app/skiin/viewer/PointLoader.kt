package app.skiin.viewer

import android.content.Context
import android.util.Log
import app.skiin.avatar.AvatarConfig
import app.skiin.data.AppDatabase
import app.skiin.data.DeviceIdentity
import app.skiin.data.GeoidCell
import app.skiin.data.PointEntity
import app.skiin.data.PointLite
import app.skiin.logic.AltitudeBias
import app.skiin.logic.FixQuality
import app.skiin.resorts.ResortMatcher
import app.skiin.resorts.Resorts
import app.skiin.sync.RemoteDevices
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/** One character to draw: latest known position of a device (ENU metres, true altitude). */
internal class AvatarInst(
    val deviceId: String,
    val x: Float,
    val y: Float,
    val z: Float,
    val headingDeg: Float,
    val config: AvatarConfig,
    val isSelf: Boolean,
    /** When this position was reported (0 = unknown / does not age, e.g. demo skiers and the replay). */
    val timeMs: Long = 0L,
)

internal class LegendEntry(
    val deviceId: String,
    val colorIndex: Int,
    val name: String,
    val count: Long,
    val isSelf: Boolean,
)

/** Snapshot of what is loaded; published to the UI after the first load and after every append. */
internal class LoadInfo(
    val generation: Int,
    /** No drawable points at all. */
    val empty: Boolean,
    /** [empty] only because of the accuracy filter (unfiltered rows exist). */
    val hiddenByFilter: Boolean,
    /** Rows in the DB that match the current filter. */
    val totalRows: Long,
    /** Valid fixes that went into the terrain grid. */
    val shown: Int,
    /** Raw-point layer: 1 = every row is drawn, n = every n-th row. */
    val stride: Int,
    val filtered: Boolean,
    /** The camera should be reset to see the whole area (new coordinate frame). */
    val refit: Boolean,
    val minX: Float,
    val maxX: Float,
    val minY: Float,
    val maxY: Float,
    /** Robust altitude range (true metres) of the current area. */
    val zLo: Float,
    val zHi: Float,
    val legend: List<LegendEntry>,
    /** Distinct far-apart areas that contain points, densest first, as lat / lon pairs. */
    val areas: List<DoubleArray>,
    val areaIndex: Int,
    /** Number of loaded points per entry of [areas]. */
    val areaCounts: List<Long> = emptyList(),
    /** The resort whose official map covers this area (null = none known here). */
    val resort: ResortScene? = null,
    /** The official layer is shown (and its elevations are part of the surface). */
    val resortOn: Boolean = false,
    /** Recorded fixes inside the area (the official layer is on by default while this is small). */
    val areaPoints: Long = 0,
)

/**
 * Reads points from the DB (cursor paging by id), converts them to local ENU metres and folds EVERY
 * valid fix into the terrain grid ([HeightField.addFix]); the surface is built from that grid, never
 * from the individual points. Only when the optional raw-point layer is on ([emitPoints]) the fixes
 * are also streamed to the renderer as float batches (x, y, z, speed, device index), thinned by an
 * integer stride above a million rows. Also maintains the bounding box / altitude range of the
 * current area, per-device counts and the avatar list.
 *
 * Every public method is BLOCKING and must run on the viewer's single loader thread; results go
 * out through [Sink] on that same thread (the activity re-posts them to the UI / GL threads).
 */
internal class PointLoader(
    context: Context,
    private val height: HeightField,
    private val sink: Sink,
) {
    interface Sink {
        /**
         * A new load started: drop everything shown so far. [z0] = reference altitude;
         * [newFrame] = the coordinate frame changed (the origin is the new place of interest).
         */
        fun onReset(generation: Int, z0: Float, newFrame: Boolean)
        fun onPoints(generation: Int, data: FloatArray, count: Int)
        /** The terrain grid received new fixes (called once per DB page). */
        fun onGrid(generation: Int)
        fun onProgress(generation: Int, loaded: Long, total: Long)
        fun onLoaded(info: LoadInfo)
        fun onAvatars(avatars: List<AvatarInst>, legend: List<LegendEntry>)
    }

    private class Dev(val deviceId: String, val index: Int) {
        var count = 0L
        var lastZ = Float.NaN
        /** Gates and smoothing for what this device adds to the map (the stored fixes are never touched). */
        val quality = FixQuality()
        val demo = DeviceIdentity.isDemo(deviceId)
        var lastX = Float.NaN
        var lastY = Float.NaN
    }

    private val qOut = FixQuality.Out()
    private val near = ResortMatcher.Near()

    /** Official runs and lifts of the current frame's resort (lift snapping), null = none. */
    private var matcher: ResortMatcher? = null

    /** Per device: ellipsoid altitude minus official elevation, measured on the runs of this resort. */
    private val altBias = HashMap<String, Float>()

    /** Fixes kept out of the terrain by the quality gates in this load (diagnostics). */
    @Volatile
    var rejectedFixes = 0L
        private set

    private class AreaAcc {
        var n = 0L
        var sLat = 0.0
        var sLon = 0.0
    }

    private val app = context.applicationContext
    private val ownId: String = try {
        DeviceIdentity.deviceId(app)
    } catch (_: Throwable) {
        ""
    }

    /** Bumped by every (re)load; batches of older generations are ignored downstream. */
    val generation = AtomicInteger(0)

    /** Coordinate frame of what is currently shown; null while nothing is loaded. */
    @Volatile
    var enu: Enu? = null
        private set

    /** Reference altitude: render z = (altitude - z0) * exaggeration. */
    @Volatile
    var z0 = 0f
        private set

    /** Raw-point layer wanted? Read at the start of every full load. */
    @Volatile
    var emitPoints = false

    /** Finds the official map for a frame (blocking, loader thread; null = none). [resortId] = the one asked for. */
    fun interface ResortProvider {
        fun sceneFor(frame: Enu, resortId: String?): ResortScene?
    }

    @Volatile
    var resortProvider: ResortProvider? = null

    /** A resort opened by name (the browser): the frame is centred on it and its map is shown. */
    @Volatile
    var resortId: String? = null

    /** [RESORT_AUTO] = on while there is little recorded data here, [RESORT_ON], [RESORT_OFF]. */
    @Volatile
    var resortMode = RESORT_AUTO

    /** The official map of the current frame (loader thread writes). */
    @Volatile
    var scene: ResortScene? = null
        private set
    private var sceneFrame: Enu? = null

    // ---- loader-thread state ----
    private var emitting = false
    private var valid = 0
    private var filtered = true
    private var cursor = 0L
    private var seq = 0L
    private var stride = 1
    private var shown = 0
    private val devices = LinkedHashMap<String, Dev>()
    private var lastDev: Dev? = null
    private val names = HashMap<String, String>()
    private var minX = 0f
    private var maxX = 0f
    private var minY = 0f
    private var maxY = 0f
    private var areaPoints = 0L
    private val zHist = IntArray(Z_BINS)
    private val areaCells = HashMap<Long, AreaAcc>()
    private var lastAreaKey = Long.MIN_VALUE
    private var lastArea: AreaAcc? = null

    /** Geoid offsets (lat cell, lon cell, ellipsoid - MSL metres) measured from fixes that carry both altitudes. */
    private var geoid: List<GeoidCell> = emptyList()
    private var geoidLatCell = Double.NaN
    private var geoidLonCell = Double.NaN
    private var geoidCached = 0.0
    private val headings = HashMap<String, Float>()

    /**
     * ONE altitude datum for every device: MSL when the fix has it; otherwise the ellipsoid altitude
     * minus the locally measured geoid offset (about 50 m in the Alps). Without that, phones below
     * Android 14 would draw the same piste as a second layer tens of metres above the others.
     * When no fix anywhere has both values the offset is 0 for everybody, which is consistent too.
     */
    private fun altOf(lat: Double, lon: Double, alt: Double?, mslAlt: Double?, deviceId: String? = null): Double? {
        if (mslAlt != null) return mslAlt
        if (alt == null) return null
        // measured against the official elevations of the runs this device skied here: better than any geoid model
        if (deviceId != null && altBias.isNotEmpty()) {
            val b = altBias[deviceId]
            if (b != null) return alt - b
        }
        if (geoid.isEmpty()) return alt
        val la = Math.rint(lat)
        val lo = Math.rint(lon)
        if (la != geoidLatCell || lo != geoidLonCell) {
            geoidLatCell = la
            geoidLonCell = lo
            var best = Double.MAX_VALUE
            var off = 0.0
            for (c in geoid) {
                var dLon = Math.abs(c.lonCell - lon)
                if (dLon > 180.0) dLon = 360.0 - dLon
                val dLat = c.latCell - lat
                val dist = dLat * dLat + dLon * dLon
                if (dist < best) {
                    best = dist
                    off = c.offsetM
                }
            }
            // farther than ~5 degrees from any measurement: leave the raw value
            geoidCached = if (best <= 25.0) off else 0.0
        }
        return alt - geoidCached
    }

    private fun loadGeoid() {
        geoid = try {
            AppDatabase.get(app).points().geoidOffsets().filter { it.n >= 5 && Math.abs(it.offsetM) < 150.0 }
        } catch (t: Throwable) {
            Log.w(GlUtil.TAG, "geoid offsets failed: $t")
            emptyList()
        }
        geoidLatCell = Double.NaN
        geoidLonCell = Double.NaN
    }

    /** Full (re)load. [origin] = lat/lon to centre the frame on (area switch); [keepFrame] keeps the current frame. */
    fun load(filtered: Boolean, origin: DoubleArray?, keepFrame: Boolean) {
        val gen = generation.incrementAndGet()
        try {
            doLoad(gen, filtered, origin, keepFrame)
        } catch (t: Throwable) {
            Log.e(GlUtil.TAG, "load failed", t)
            if (generation.get() == gen) {
                try {
                    sink.onLoaded(buildInfo(gen, valid == 0 && !resortShown(), false, false))
                } catch (_: Throwable) {
                }
            }
        }
    }

    /** Periodic refresh: append new rows, refresh avatars. Cheap when nothing changed. */
    fun tick() {
        try {
            val dao = AppDatabase.get(app).points()
            if (enu == null) {
                if (dao.count() > 0) load(filtered, null, false)
                return
            }
            val gen = generation.get()
            if (dao.maxId() < cursor) {
                load(filtered, null, true)
                return
            }
            val before = seq
            if (!appendPages(gen, false)) return
            if (shown > HARD_MAX_POINTS) {
                load(filtered, null, true)
                return
            }
            val avatars = collectAvatars()
            if (generation.get() != gen) return
            if (seq != before) sink.onLoaded(buildInfo(gen, valid == 0 && !resortShown(), false, false))
            sink.onAvatars(avatars, legend())
        } catch (t: Throwable) {
            Log.e(GlUtil.TAG, "tick failed", t)
        }
    }

    /** Rows were deleted behind our back (e.g. demo data removed)? Then reload in the same frame. */
    fun reloadIfShrunk() {
        try {
            if (enu == null) return
            val dao = AppDatabase.get(app).points()
            val now = if (filtered) dao.countFiltered(MAX_HACC) else dao.count()
            if (now < seq) load(filtered, null, true)
        } catch (t: Throwable) {
            Log.e(GlUtil.TAG, "shrink check failed", t)
        }
    }

    private fun doLoad(gen: Int, wantFiltered: Boolean, origin: DoubleArray?, keepFrame: Boolean) {
        val dao = AppDatabase.get(app).points()
        filtered = wantFiltered
        loadGeoid()
        var frame: Enu? = if (keepFrame) enu else null
        val reuse = frame != null
        var newZ0 = z0
        if (frame == null) {
            if (origin != null) {
                frame = Enu(origin[0], origin[1])
                newZ0 = Float.NaN
            } else {
                val p: PointEntity? = (if (ownId.isNotEmpty()) dao.lastPointForDevice(ownId) else null) ?: dao.lastPoint()
                if (p == null) {
                    clearState()
                    scene = null
                    sceneFrame = null
                    enu = null
                    sink.onReset(gen, 0f, true)
                    sink.onLoaded(buildInfo(gen, true, false, false))
                    return
                }
                frame = Enu(p.lat, p.lon)
                val a = altOf(p.lat, p.lon, p.alt, p.mslAlt)
                newZ0 = if (a != null && a > -1000.0 && a < 10000.0) a.toFloat() else Float.NaN
            }
        }
        // the official map of this place, if the shipped data knows one (kept across reloads of the frame)
        if (sceneFrame !== frame) {
            sceneFrame = frame
            scene = try {
                resortProvider?.sceneFor(frame!!, resortId)
            } catch (t: Throwable) {
                Log.w(GlUtil.TAG, "resort scene failed: $t")
                null
            }
        }
        val sc = scene
        if (sc != null && origin != null && newZ0.isNaN() && !sc.zLo.isNaN() && resortId != null) newZ0 = sc.zLo
        measureAltitudeDatum(sc)
        clearState()
        emitting = emitPoints
        val total = if (filtered) dao.countFiltered(MAX_HACC) else dao.count()
        stride = max(1L, (total + MAX_POINTS - 1) / MAX_POINTS).toInt()
        if (newZ0.isNaN()) {
            newZ0 = 0f
            val peek = if (filtered) dao.litePageAfterFiltered(0, 200, MAX_HACC) else dao.litePageAfter(0, 200)
            for (p in peek) {
                val a = altOf(p.lat, p.lon, p.alt, p.mslAlt)
                if (a != null && a > -1000.0 && a < 10000.0) {
                    newZ0 = a.toFloat()
                    break
                }
            }
        }
        z0 = newZ0
        enu = frame
        sink.onReset(gen, newZ0, !reuse)
        if (total == 0L) {
            val hidden = filtered && dao.count() > 0
            val avatars = collectAvatars()
            if (generation.get() != gen) return
            sink.onLoaded(buildInfo(gen, !resortShown(), hidden, !reuse))
            sink.onAvatars(avatars, legend())
            return
        }
        sink.onProgress(gen, 0, total)
        if (!appendPages(gen, true, total)) return
        // a finished data set: also fold the last, still open track segments into the grid
        height.flushTracks()
        val avatars = collectAvatars()
        if (generation.get() != gen) return
        sink.onLoaded(buildInfo(gen, valid == 0 && !resortShown(), false, !reuse))
        sink.onAvatars(avatars, legend())
    }

    /** The official layer takes part in what is shown now (see [resortMode]). */
    private fun resortShown(): Boolean {
        val sc = scene ?: return false
        if (!sc.hasSeeds) return false
        return when (resortMode) {
            RESORT_ON -> true
            RESORT_OFF -> false
            else -> areaPoints < RESORT_LITTLE_POINTS
        }
    }

    /**
     * With the official map of the resort at hand: its lift lines (lift rides are snapped to them) and,
     * for every device that reports only ellipsoid heights, the constant between those and the official
     * run elevations where it skied. Blocking, loader thread; any failure simply leaves both out.
     */
    private fun measureAltitudeDatum(sc: ResortScene?) {
        altBias.clear()
        matcher = null
        if (sc == null) return
        try {
            val m = Resorts.matcher(app, sc.resort.id) ?: return
            matcher = m
            val dao = AppDatabase.get(app).points()
            val r = sc.resort
            val diffs = FloatArray(BIAS_SAMPLES)
            val nr = ResortMatcher.Near()
            for (d in dao.deviceSummaries()) {
                if (DeviceIdentity.isDemo(d.deviceId)) continue
                val rows = dao.ellipsoidSample(d.deviceId, r.south - 0.02, r.north + 0.02, r.west - 0.03, r.east + 0.03, BIAS_SAMPLES)
                var n = 0
                for (p in rows) {
                    val alt = p.alt ?: continue
                    if (m.nearest(p.lat, p.lon, 15f, false, nr) && !nr.ele.isNaN()) diffs[n++] = (alt - nr.ele).toFloat()
                }
                val b = AltitudeBias.estimate(diffs, n)
                if (b != null) {
                    altBias[d.deviceId] = b
                    Log.i(GlUtil.TAG, "altitude datum of ${DeviceIdentity.shortOf(d.deviceId)}: ellipsoid - official = ${b.toInt()} m ($n fixes on official runs)")
                }
            }
        } catch (t: Throwable) {
            Log.w(GlUtil.TAG, "altitude datum failed: $t")
        }
    }

    private fun clearState() {
        rejectedFixes = 0L
        cursor = 0
        seq = 0
        shown = 0
        valid = 0
        stride = 1
        devices.clear()
        lastDev = null
        minX = 0f; maxX = 0f; minY = 0f; maxY = 0f
        areaPoints = 0
        zHist.fill(0)
        areaCells.clear()
        lastAreaKey = Long.MIN_VALUE
        lastArea = null
        height.clear()
    }

    /** @return false when a newer load superseded this one. */
    private fun appendPages(gen: Int, initial: Boolean, total: Long = 0): Boolean {
        val dao = AppDatabase.get(app).points()
        val frame = enu ?: return false
        while (true) {
            if (generation.get() != gen) return false
            val rows: List<PointLite> =
                if (filtered) dao.litePageAfterFiltered(cursor, PAGE, MAX_HACC) else dao.litePageAfter(cursor, PAGE)
            if (rows.isEmpty()) break
            val emit = emitting
            val out = if (emit) FloatArray((rows.size / stride + 2) * PointStore.FLOATS) else EMPTY_FLOATS
            var n = 0
            for (p in rows) {
                val dev = deviceFor(p.deviceId)
                dev.count++
                val idx = seq++
                val lat = p.lat
                val lon = p.lon
                if (!(lat >= -90.0 && lat <= 90.0 && lon >= -180.0 && lon <= 180.0)) continue
                if (lat == 0.0 && lon == 0.0) continue
                val a = altOf(lat, lon, p.alt, p.mslAlt, p.deviceId)
                val z: Float
                if (a != null && a > -1000.0 && a < 10000.0) {
                    z = a.toFloat()
                    dev.lastZ = z
                } else {
                    z = dev.lastZ
                }
                if (z.isNaN()) continue
                val x = frame.east(lon).toFloat()
                val y = frame.north(lat).toFloat()
                valid++
                // every fix shapes the ground and the pistes; nearby fixes simply land in the same cell
                if (stats(x, y, z, lat, lon)) {
                    val acc = p.hAcc
                    val accF = if (acc != null) acc.toFloat() else Float.NaN
                    val spd = p.speed
                    val spF = if (spd != null && spd >= 0.0 && spd < 200.0) spd.toFloat() else Float.NaN
                    val brg = p.bearing
                    val brF = if (brg != null) brg.toFloat() else Float.NaN
                    // quality gates + light smoothing (the raw fix stays in the database and in the point layer)
                    dev.quality.feed(p.timeMs, x, y, accF, spF, brF, p.isMock && !dev.demo, qOut)
                    if (qOut.accept) {
                        var gx = qOut.x
                        var gy = qOut.y
                        var onLift = false
                        val m = matcher
                        if (m != null && !spF.isNaN() && spF in 0.8f..13f && m.nearest(lat, lon, LIFT_SNAP_M, true, near)) {
                            // going UP along the official line = riding it (skiing down under a lift is not)
                            var tx = Float.NaN
                            var ty = 0f
                            if (!brF.isNaN()) {
                                val b = Math.toRadians(brF.toDouble())
                                tx = Math.sin(b).toFloat(); ty = Math.cos(b).toFloat()
                            } else if (!dev.lastX.isNaN()) {
                                val dx = x - dev.lastX
                                val dy = y - dev.lastY
                                val l = sqrt(dx * dx + dy * dy)
                                if (l > 2f) { tx = dx / l; ty = dy / l }
                            }
                            if (!tx.isNaN() && near.rise != 0f) {
                                val along = (tx * near.dirX + ty * near.dirY) * (if (near.rise > 0f) 1f else -1f)
                                if (along > 0.85f) {
                                    onLift = true
                                    gx = frame.east(near.lon).toFloat()
                                    gy = frame.north(near.lat).toFloat()
                                }
                            }
                        }
                        height.addFix(dev.index, gx, gy, z, p.timeMs, accF, qOut.weight, onLift)
                    } else {
                        rejectedFixes++
                    }
                    dev.lastX = x
                    dev.lastY = y
                }
                if (!emit || (stride > 1 && idx % stride != 0L)) continue
                val sp = p.speed
                val o = n * PointStore.FLOATS
                out[o] = x
                out[o + 1] = y
                out[o + 2] = z
                out[o + 3] = if (sp != null && sp >= 0.0 && sp < 200.0) sp.toFloat() else 0f
                out[o + 4] = (dev.index % 12).toFloat()
                n++
            }
            cursor = rows[rows.size - 1].id
            if (generation.get() != gen) return false
            if (n > 0) {
                shown += n
                sink.onPoints(gen, out, n)
            }
            sink.onGrid(gen)
            if (initial) sink.onProgress(gen, seq, max(total, seq))
            if (rows.size < PAGE) break
        }
        return true
    }

    private fun deviceFor(id: String): Dev {
        val last = lastDev
        if (last != null && last.deviceId == id) return last
        var d = devices[id]
        if (d == null) {
            d = Dev(id, devices.size)
            devices[id] = d
        }
        lastDev = d
        return d
    }

    /** @return true when the fix lies inside "the area" (and therefore belongs in the terrain grid). */
    private fun stats(x: Float, y: Float, z: Float, lat: Double, lon: Double): Boolean {
        val inArea = x * x + y * y <= AREA_RADIUS_M * AREA_RADIUS_M
        if (inArea) {
            if (areaPoints == 0L) {
                minX = x; maxX = x; minY = y; maxY = y
            } else {
                if (x < minX) minX = x else if (x > maxX) maxX = x
                if (y < minY) minY = y else if (y > maxY) maxY = y
            }
            areaPoints++
            val bin = (z + Z_BIN_OFFSET).toInt()
            zHist[if (bin < 0) 0 else if (bin >= Z_BINS) Z_BINS - 1 else bin]++
        }
        val key = (floor(lat * 2.0).toLong() shl 20) xor (floor(lon * 2.0).toLong() and 0xFFFFFL)
        var acc = lastArea
        if (acc == null || key != lastAreaKey) {
            acc = areaCells[key]
            if (acc == null) {
                acc = AreaAcc()
                areaCells[key] = acc
            }
            lastAreaKey = key
            lastArea = acc
        }
        acc.n++
        acc.sLat += lat
        acc.sLon += lon
        return inArea
    }

    private fun buildInfo(gen: Int, empty: Boolean, hiddenByFilter: Boolean, refit: Boolean): LoadInfo {
        var lo = z0 - 20f
        var hi = z0 + 20f
        if (areaPoints > 0) {
            lo = percentile(0.004) - Z_BIN_OFFSET
            hi = percentile(0.996) - Z_BIN_OFFSET + 1f
            if (hi - lo < 20f) {
                val mid = (hi + lo) / 2f
                lo = mid - 10f
                hi = mid + 10f
            }
        }
        // a resort that was hardly recorded: its official map is the area on screen
        val sc = scene
        val on = resortShown()
        var bx0 = minX; var bx1 = maxX; var by0 = minY; var by1 = maxY
        if (sc != null && on && areaPoints < RESORT_LITTLE_POINTS) {
            if (areaPoints == 0L) {
                bx0 = sc.minX; bx1 = sc.maxX; by0 = sc.minY; by1 = sc.maxY
                if (!sc.zLo.isNaN()) { lo = sc.zLo; hi = sc.zHi }
            } else {
                bx0 = min(bx0, sc.minX); bx1 = max(bx1, sc.maxX); by0 = min(by0, sc.minY); by1 = max(by1, sc.maxY)
                if (!sc.zLo.isNaN()) { lo = min(lo, sc.zLo); hi = max(hi, sc.zHi) }
            }
        }
        // merge the coarse cells into areas: densest first, anything within 45 km joins a denser one
        val cells = areaCells.values.filter { it.n > 0 }.sortedByDescending { it.n }
        val areas = ArrayList<DoubleArray>()
        val counts = ArrayList<Long>()
        for (c in cells) {
            val lat = c.sLat / c.n
            val lon = c.sLon / c.n
            var merged = false
            for (i in areas.indices) {
                if (roughDistanceM(lat, lon, areas[i][0], areas[i][1]) < 45_000.0) {
                    counts[i] = counts[i] + c.n
                    merged = true
                    break
                }
            }
            if (!merged && areas.size < 12) {
                areas.add(doubleArrayOf(lat, lon))
                counts.add(c.n)
            }
        }
        var areaIndex = 0
        val frame = enu
        if (frame != null) {
            var best = Double.MAX_VALUE
            for (i in areas.indices) {
                val d = roughDistanceM(frame.lat0, frame.lon0, areas[i][0], areas[i][1])
                if (d < best) {
                    best = d
                    areaIndex = i
                }
            }
        }
        return LoadInfo(
            generation = gen,
            empty = empty,
            hiddenByFilter = hiddenByFilter,
            totalRows = seq,
            shown = valid,
            stride = if (emitting) stride else 1,
            filtered = filtered,
            refit = refit,
            minX = bx0, maxX = bx1, minY = by0, maxY = by1,
            zLo = lo, zHi = hi,
            legend = legend(),
            areas = areas,
            areaIndex = areaIndex,
            areaCounts = counts,
            resort = sc,
            resortOn = on,
            areaPoints = areaPoints,
        )
    }

    private fun percentile(q: Double): Float {
        val target = (areaPoints * q).toLong()
        var acc = 0L
        for (i in 0 until Z_BINS) {
            acc += zHist[i]
            if (acc > target) return i.toFloat()
        }
        return (Z_BINS - 1).toFloat()
    }

    private fun legend(): List<LegendEntry> {
        val out = ArrayList<LegendEntry>(devices.size)
        for (d in devices.values) {
            out.add(LegendEntry(d.deviceId, d.index % 12, displayName(d.deviceId), d.count, d.deviceId == ownId))
        }
        return out
    }

    private fun displayName(id: String): String {
        val n = names[id]
        if (!n.isNullOrBlank()) return n
        return DeviceIdentity.shortOf(id)
    }

    /** Latest position + heading + look of every device we know (local points, then newer remote reports). */
    private fun collectAvatars(): List<AvatarInst> {
        val frame = enu ?: return emptyList()
        val out = ArrayList<AvatarInst>()
        try {
            val db = AppDatabase.get(app)
            val dao = db.points()
            val cards = HashMap<String, String>()
            for (c in db.devices().all()) {
                if (c.nickname.isNotBlank()) names[c.deviceId] = c.nickname
                if (c.avatarJson.isNotBlank()) cards[c.deviceId] = c.avatarJson
            }
            if (ownId.isNotEmpty()) names[ownId] = DeviceIdentity.nickname(app)

            class Cand(
                val lat: Double, val lon: Double, val alt: Double?, val heading: Float, val timeMs: Long,
                val remote: Boolean = false,
            )

            val cands = LinkedHashMap<String, Cand>()
            val ids = LinkedHashSet<String>(devices.keys)
            if (ownId.isNotEmpty()) ids.add(ownId)
            for (id in ids) {
                val pts = dao.lastPointsForDevice(id, 8)
                if (pts.isEmpty()) continue
                // Same accuracy filter as the cloud: one wild fix must not throw the character off the piste.
                val p = (if (filtered) pts.firstOrNull { val h = it.hAcc; h != null && h <= MAX_HACC } else null) ?: pts[0]
                cands[id] = Cand(p.lat, p.lon, altOf(p.lat, p.lon, p.alt, p.mslAlt), headingOf(frame, id, pts), p.timeMs)
            }
            val remote = try {
                RemoteDevices.latest.value
            } catch (_: Throwable) {
                emptyList()
            }
            for (r in remote) {
                if (r.deviceId.isBlank() || r.deviceId == ownId) continue
                if (r.nickname.isNotBlank()) names[r.deviceId] = r.nickname
                if (r.avatarJson.isNotBlank()) cards[r.deviceId] = r.avatarJson
                val old = cands[r.deviceId]
                if (old == null || r.timeMs > old.timeMs) {
                    val b = r.bearing
                    cands[r.deviceId] = Cand(r.lat, r.lon, r.alt, b?.toFloat() ?: old?.heading ?: 0f, r.timeMs, true)
                }
            }
            for ((id, c) in cands) {
                if (!(c.lat >= -90.0 && c.lat <= 90.0 && c.lon >= -180.0 && c.lon <= 180.0)) continue
                val x = frame.east(c.lon).toFloat()
                val y = frame.north(c.lat).toFloat()
                // A remote report mixes altitude datums (the server keeps one column): prefer the ground
                // the cloud shows at that spot when it is known.
                val a = if (c.remote) (height.ground(x, y, 3).takeIf { !it.isNaN() }?.toDouble() ?: c.alt) else c.alt
                var z = if (a != null && a > -1000.0 && a < 10000.0) a.toFloat() else height.nearest(x, y)
                if (z.isNaN()) z = z0
                val self = id == ownId
                val config = try {
                    if (self) AvatarConfig.load(app) else AvatarConfig.forDevice(id, cards[id])
                } catch (_: Throwable) {
                    AvatarConfig.DEFAULT
                }
                out.add(AvatarInst(id, x, y, z, c.heading, config, self, if (DeviceIdentity.isDemo(id)) 0L else c.timeMs))
            }
        } catch (t: Throwable) {
            Log.e(GlUtil.TAG, "avatars failed", t)
        }
        return out
    }

    /** Compass heading from the newest fixes (newest first): GPS bearing while moving, else direction of travel. */
    private fun headingOf(frame: Enu, id: String, pts: List<PointEntity>): Float {
        val p = pts[0]
        val b = p.bearing
        val sp = p.speed
        if (b != null && sp != null && sp > 0.7) {
            headings[id] = b.toFloat()
            return b.toFloat()
        }
        val x0 = frame.east(p.lon)
        val y0 = frame.north(p.lat)
        val acc0 = p.hAcc ?: 10.0
        for (i in 1 until pts.size) {
            val q = pts[i]
            val dx = x0 - frame.east(q.lon)
            val dy = y0 - frame.north(q.lat)
            // the step must clearly exceed the GPS noise of both fixes, or a resting phone would spin
            val need = max(4.0, 1.5 * max(acc0, q.hAcc ?: 10.0))
            if (sqrt(dx * dx + dy * dy) > need) {
                var deg = Math.toDegrees(atan2(dx, dy)).toFloat()
                if (deg < 0f) deg += 360f
                headings[id] = deg
                return deg
            }
        }
        // standing still: keep facing the way we last moved
        return headings[id] ?: b?.toFloat() ?: 0f
    }

    private fun roughDistanceM(lat1: Double, lon1: Double, lat2: Double, lon2: Double): Double {
        val dy = (lat2 - lat1) * 111_000.0
        var dLon = lon2 - lon1
        if (dLon > 180.0) dLon -= 360.0 else if (dLon < -180.0) dLon += 360.0
        val dx = dLon * 111_000.0 * cos(Math.toRadians((lat1 + lat2) / 2.0))
        return sqrt(dx * dx + dy * dy)
    }

    companion object {
        /** Display filter: fixes with a worse horizontal accuracy are hidden unless "show all" is on. */
        const val MAX_HACC = 30.0
        const val RESORT_AUTO = 0
        const val RESORT_ON = 1
        const val RESORT_OFF = 2
        /** Fewer recorded fixes than this in the area: the official map is shown without being asked. */
        const val RESORT_LITTLE_POINTS = 3000L
        /** A fix this close to an official lift line, going up along it, is a ride on that lift. */
        private const val LIFT_SNAP_M = 22f
        private const val BIAS_SAMPLES = 1500
        /** Above this many rows the cloud is thinned by an integer stride. */
        const val MAX_POINTS = 1_000_000L
        /** Appends may grow the cloud up to this before a re-thinning reload. */
        const val HARD_MAX_POINTS = 1_250_000
        const val PAGE = 20_000
        /** Points within this distance of the frame origin form "the area" (bounds, height field). */
        const val AREA_RADIUS_M = 35_000f
        private val EMPTY_FLOATS = FloatArray(0)
        private const val Z_BINS = 9600
        private const val Z_BIN_OFFSET = 500f
    }
}
