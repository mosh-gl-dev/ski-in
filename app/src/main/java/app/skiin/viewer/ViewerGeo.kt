package app.skiin.viewer

import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/**
 * Local tangent-plane projection (east / north metres) around a fixed origin. Accurate to well under
 * GPS noise over a ski resort; still usable (with growing distortion) for points far away.
 */
internal class Enu(val lat0: Double, val lon0: Double) {

    private val mPerDegLat: Double
    private val mPerDegLon: Double

    init {
        val phi = Math.toRadians(lat0.coerceIn(-89.0, 89.0))
        mPerDegLat = 111132.954 - 559.822 * cos(2 * phi) + 1.175 * cos(4 * phi)
        mPerDegLon = max(1.0, 111412.84 * cos(phi) - 93.5 * cos(3 * phi) + 0.118 * cos(5 * phi))
    }

    fun east(lon: Double): Double {
        var d = lon - lon0
        if (d > 180.0) d -= 360.0 else if (d < -180.0) d += 360.0
        return d * mPerDegLon
    }

    fun north(lat: Double): Double = (lat - lat0) * mPerDegLat

    fun lat(north: Double): Double = (lat0 + north / mPerDegLat).coerceIn(-90.0, 90.0)

    fun lon(east: Double): Double {
        var l = lon0 + east / mPerDegLon
        if (l > 180.0) l -= 360.0 else if (l < -180.0) l += 360.0
        return l
    }
}

/**
 * The finished terrain as a dense height raster (cell-centre samples), published by [TerrainBuilder].
 * Immutable, so any thread may sample it without locking.
 */
internal class TerrainSurface(
    val x0: Float,
    val y0: Float,
    val cell: Float,
    val nx: Int,
    val ny: Int,
    /** True altitude (metres) of every cell centre; defined everywhere, also outside the drawn part. */
    val z: FloatArray,
    /** 0 = not part of the drawn surface, 1..255 = drawn (255 = fully opaque, lower = fading rim). */
    val fade: ByteArray,
) {
    /**
     * Height of the DRAWN surface at (x, y); NaN where nothing is drawn. Interpolates exactly like the
     * mesh (every cell is two triangles split along the same diagonal as in [TerrainBuilder]), so feet,
     * shadows and picked points sit on the rendered snow and not a few centimetres above or below it.
     */
    fun sample(x: Float, y: Float): Float {
        val fx = (x - x0) / cell - 0.5f
        val fy = (y - y0) / cell - 0.5f
        val ix = floor(fx).toInt()
        val iy = floor(fy).toInt()
        if (ix < 0 || iy < 0 || ix >= nx - 1 || iy >= ny - 1) return Float.NaN
        val i = iy * nx + ix
        if (fade[i].toInt() == 0 || fade[i + 1].toInt() == 0 || fade[i + nx].toInt() == 0 || fade[i + nx + 1].toInt() == 0) {
            return Float.NaN
        }
        val tx = fx - ix
        val ty = fy - iy
        val za = z[i]
        val zd = z[i + nx + 1]
        return if (tx >= ty) {
            val zb = z[i + 1]
            za + (zb - za) * tx + (zd - zb) * ty
        } else {
            val zc = z[i + nx]
            za + (zc - za) * ty + (zd - zc) * tx
        }
    }

    /** Smoothly extrapolated height anywhere (coordinates are clamped to the raster). */
    fun sampleAny(x: Float, y: Float): Float {
        val fx = ((x - x0) / cell - 0.5f).coerceIn(0f, (nx - 1).toFloat())
        val fy = ((y - y0) / cell - 0.5f).coerceIn(0f, (ny - 1).toFloat())
        val ix = min(floor(fx).toInt(), max(0, nx - 2))
        val iy = min(floor(fy).toInt(), max(0, ny - 2))
        val ix1 = min(ix + 1, nx - 1)
        val iy1 = min(iy + 1, ny - 1)
        val tx = fx - ix
        val ty = fy - iy
        val a = z[iy * nx + ix] + (z[iy * nx + ix1] - z[iy * nx + ix]) * tx
        val b = z[iy1 * nx + ix] + (z[iy1 * nx + ix1] - z[iy1 * nx + ix]) * tx
        return a + (b - a) * ty
    }

    /** Slope (dz/dx, dz/dy) of the surface at (x, y), true metres per metre. */
    fun slope(x: Float, y: Float, out: FloatArray) {
        val h = cell
        out[0] = (sampleAny(x + h, y) - sampleAny(x - h, y)) / (2f * h)
        out[1] = (sampleAny(x, y + h) - sampleAny(x, y - h)) / (2f * h)
    }
}

/** A detected lift: polyline (x, y, rider altitude) from the base to the top. */
internal class LiftLine(var pts: FloatArray, var n: Int, var rides: Int)

/** Consistent copy of the occupied grid cells, handed to [TerrainBuilder] on its own thread. */
internal class GridSnapshot(
    val cell: Float,
    val n: Int,
    val ix: IntArray,
    val iy: IntArray,
    val gz: FloatArray,
    val gw: FloatArray,
    val lz: FloatArray,
    val lw: FloatArray,
    val down: ShortArray,
    val up: ShortArray,
    val slow: ShortArray,
    val grad: FloatArray,
    val lifts: List<FloatArray>,
    val version: Long,
    val epoch: Int,
)

/**
 * The ground model of the viewer. Every GPS fix is folded into a sparse horizontal grid ([cell] metres,
 * 10 m by default): any number of fixes that fall into one cell count as ONE sample. Per cell it keeps
 *  - a robust running mean of the ground altitude (accuracy-weighted, outliers rejected) and, separately,
 *    of the altitude of lift riders (who hang above the ground),
 *  - traffic: number of distinct descending passes, ascending passes and slow / standing visits,
 *  - the summed gradient of the descending passes (for the blue / red / black classification).
 *
 * Fixes are fed per device in time order ([addFix]); the track of every device is cut into short
 * segments (about 30 m or 30 s) that are classified as descending, ascending (lift-like) or slow, and
 * whole ascents are collected as [LiftLine]s.
 *
 * Nothing here is drawn directly: [TerrainBuilder] turns a [snapshot] into the surface mesh, and the
 * finished raster comes back as [surface], which [ground] / [nearest] sample (camera pivot, tap
 * picking, avatars, map-edit objects). Until the first surface exists they fall back to the raw cells.
 *
 * Thread-safe (loader thread writes, builder / UI / GL threads read). Memory is bounded: at most
 * [MAX_CAPACITY] hash slots; when full, new cells are ignored and existing ones keep refining.
 */
internal class HeightField(val cell: Float = 10f) {

    /** Latest finished surface; null until the first build after a (re)load. */
    @Volatile
    var surface: TerrainSurface? = null

    /** Bumped whenever something changed that a rebuilt surface would show differently. */
    @Volatile
    var version = 0L
        private set

    /** Bumped by [clear]; a surface built from an older epoch must be discarded. */
    @Volatile
    var epoch = 0
        private set

    private var keys = LongArray(INITIAL) { EMPTY }
    private var gz = FloatArray(INITIAL)
    private var gw = FloatArray(INITIAL)
    private var lz = FloatArray(INITIAL)
    private var lw = FloatArray(INITIAL)
    private var down = ShortArray(INITIAL)
    private var up = ShortArray(INITIAL)
    private var slow = ShortArray(INITIAL)
    private var lastDown = IntArray(INITIAL)
    private var lastUp = IntArray(INITIAL)
    private var grad = FloatArray(INITIAL)
    private var used = 0

    private class Track {
        val bx = FloatArray(CAP)
        val by = FloatArray(CAP)
        val bz = FloatArray(CAP)
        val bw = FloatArray(CAP)
        /** The fix was matched to an official lift line while going up along it. */
        val bl = BooleanArray(CAP)
        var n = 0

        /** Leading fixes of the buffer whose altitude is already in the grid (0 or 1). */
        var committed = 0
        var t0 = 0L
        var lastT = 0L
        var state = NONE
        var pass = 0
        var lift = FloatArray(0)
        var liftN = 0
        var liftLen = 0f
        var liftMs = 0L
    }

    private val tracks = ArrayList<Track?>()
    private var passCounter = 0
    private val lifts = ArrayList<LiftLine>()

    @Synchronized
    fun clear() {
        keys = LongArray(INITIAL) { EMPTY }
        gz = FloatArray(INITIAL)
        gw = FloatArray(INITIAL)
        lz = FloatArray(INITIAL)
        lw = FloatArray(INITIAL)
        down = ShortArray(INITIAL)
        up = ShortArray(INITIAL)
        slow = ShortArray(INITIAL)
        lastDown = IntArray(INITIAL)
        lastUp = IntArray(INITIAL)
        grad = FloatArray(INITIAL)
        used = 0
        tracks.clear()
        lifts.clear()
        passCounter = 0
        surface = null
        epoch++
        version++
    }

    @Synchronized
    fun cellCount(): Int = used

    /**
     * One fix of device number [dev] (fixes of one device must arrive in time order).
     * [z] = true altitude, [hAcc] = horizontal accuracy in metres (NaN = unknown).
     */
    @Synchronized
    fun addFix(dev: Int, x: Float, y: Float, z: Float, tMs: Long, hAcc: Float, quality: Float = Float.NaN, liftHint: Boolean = false) {
        if (hAcc > MAX_ACC || dev < 0 || dev > 4096) return
        // [quality] = the weight the fix-quality logic gave this fix (logic.FixQuality); without it: from the accuracy alone.
        // [liftHint] = riding an official lift: the altitude is the rider's, not the snow's.
        val w = if (!quality.isNaN()) quality.coerceIn(0.05f, 1f) else if (hAcc.isNaN()) 0.4f else (8f / max(hAcc, 1f)).coerceIn(0.25f, 1f)
        while (tracks.size <= dev) tracks.add(null)
        var tr = tracks[dev]
        if (tr == null) {
            tr = Track()
            tracks[dev] = tr
        }
        if (tr.n > 0) {
            val dt = tMs - tr.lastT
            val dx = x - tr.bx[tr.n - 1]
            val dy = y - tr.by[tr.n - 1]
            if (dt == 0L) return
            if (dt < 0L || dt > GAP_MS || dx * dx + dy * dy > GAP_M * GAP_M) closeSegment(tr, true)
        }
        if (tr.n == 0) tr.t0 = tMs
        val i = tr.n
        tr.bx[i] = x; tr.by[i] = y; tr.bz[i] = z; tr.bw[i] = w; tr.bl[i] = liftHint
        tr.n = i + 1
        tr.lastT = tMs
        if (tr.n >= 2) {
            val dx = x - tr.bx[0]
            val dy = y - tr.by[0]
            if (dx * dx + dy * dy >= SEG_M * SEG_M || tMs - tr.t0 >= SEG_MS || tr.n == CAP) closeSegment(tr, false)
        }
    }

    /** Folds the still-open segment of every device into the grid (end of a full load). */
    @Synchronized
    fun flushTracks() {
        for (tr in tracks) if (tr != null && tr.n > 0) closeSegment(tr, true)
    }

    private fun closeSegment(tr: Track, final: Boolean) {
        val n = tr.n
        if (n >= 2) {
            val dx = tr.bx[n - 1] - tr.bx[0]
            val dy = tr.by[n - 1] - tr.by[0]
            val d = sqrt(dx * dx + dy * dy)
            val dtMs = tr.lastT - tr.t0
            val speed = d / max(0.5f, dtMs / 1000f)
            // altitude change between the mean of the first and of the last few fixes (GPS altitude is noisy)
            val k = if (n >= 6) 3 else if (n >= 4) 2 else 1
            var za = 0f; var xa = 0f; var ya = 0f
            var zb = 0f; var xb = 0f; var yb = 0f
            for (i in 0 until k) {
                za += tr.bz[i]; xa += tr.bx[i]; ya += tr.by[i]
                zb += tr.bz[n - 1 - i]; xb += tr.bx[n - 1 - i]; yb += tr.by[n - 1 - i]
            }
            val ex = (xb - xa) / k
            val ey = (yb - ya) / k
            val grade = (zb - za) / k / max(8f, sqrt(ex * ex + ey * ey))
            val liftSpeed = speed >= 1.2f && speed <= 9.5f
            var hinted = 0
            for (i in 0 until n) if (tr.bl[i]) hinted++
            val cls = when {
                // most of the piece was matched to an official lift, going up along it (also where a
                // gondola runs nearly level and the grade alone would not say "lift")
                hinted * 2 > n && speed >= 0.9f && d >= 12f && speed <= 13f -> UP
                speed < 0.9f || d < 12f -> SLOW
                grade > 0.035f && liftSpeed -> UP
                grade < -0.035f -> DOWN
                tr.state == UP && liftSpeed -> UP
                speed < 2.5f -> SLOW
                else -> DOWN
            }
            if (cls != tr.state || tr.pass == 0) {
                if (tr.state == UP) finishLift(tr)
                tr.pass = ++passCounter
                if (cls == UP) {
                    tr.liftN = 0
                    tr.liftLen = 0f
                    tr.liftMs = 0L
                    liftPoint(tr, tr.bx[0], tr.by[0], tr.bz[0])
                }
            }
            tr.state = cls
            if (cls == UP) {
                liftPoint(tr, tr.bx[n - 1], tr.by[n - 1], tr.bz[n - 1])
                tr.liftLen += d
                tr.liftMs += dtMs
            }
            for (i in tr.committed until n) {
                val c = slot(tr.bx[i], tr.by[i])
                if (c >= 0) accZ(c, tr.bz[i], tr.bw[i], cls == UP || tr.bl[i])
            }
            if (cls == SLOW) {
                var last = -1
                for (i in 0 until n) {
                    val c = slot(tr.bx[i], tr.by[i])
                    if (c < 0 || c == last) continue
                    last = c
                    if (slow[c] < COUNT_CAP) {
                        if (slow[c] < 6) version++
                        slow[c]++
                    }
                }
            } else {
                val g = if (cls == DOWN) max(0f, -grade) else 0f
                for (i in 1 until n) markLine(tr.bx[i - 1], tr.by[i - 1], tr.bx[i], tr.by[i], cls == UP, tr.pass, g)
            }
        } else if (n == 1 && tr.committed == 0) {
            val c = slot(tr.bx[0], tr.by[0])
            if (c >= 0) accZ(c, tr.bz[0], tr.bw[0], tr.state == UP)
        }
        if (final || n < 2) {
            if (tr.state == UP) finishLift(tr)
            tr.n = 0
            tr.committed = 0
            tr.state = NONE
            tr.pass = 0
        } else {
            // the last fix starts the next segment, so the marked traffic stays one unbroken line
            tr.bx[0] = tr.bx[n - 1]; tr.by[0] = tr.by[n - 1]; tr.bz[0] = tr.bz[n - 1]; tr.bw[0] = tr.bw[n - 1]
            tr.bl[0] = tr.bl[n - 1]
            tr.n = 1
            tr.committed = 1
            tr.t0 = tr.lastT
        }
    }

    private fun accZ(c: Int, z: Float, w: Float, lift: Boolean) {
        if (lift) {
            val ow = lw[c]
            if (ow >= 3f && abs(z - lz[c]) > OUTLIER_M) return
            val nz = if (ow <= 0f) z else lz[c] + (z - lz[c]) * w / (ow + w)
            if (ow <= 0f && gw[c] <= 0f) version++
            lz[c] = nz
            lw[c] = min(ow + w, W_CAP)
        } else {
            val ow = gw[c]
            if (ow >= 3f && abs(z - gz[c]) > OUTLIER_M) return
            val nz = if (ow <= 0f) z else gz[c] + (z - gz[c]) * w / (ow + w)
            if (ow <= 0f || abs(nz - gz[c]) > 0.15f) version++
            gz[c] = nz
            gw[c] = min(ow + w, W_CAP)
        }
    }

    private fun markLine(x0: Float, y0: Float, x1: Float, y1: Float, isUp: Boolean, pass: Int, g: Float) {
        val dx = x1 - x0
        val dy = y1 - y0
        val steps = max(1, ceil(sqrt(dx * dx + dy * dy) / (cell * 0.5f)).toInt())
        var last = -1
        for (s in 1..steps) {
            val t = s.toFloat() / steps
            val c = slot(x0 + dx * t, y0 + dy * t)
            if (c < 0 || c == last) continue
            last = c
            if (isUp) {
                if (lastUp[c] != pass) {
                    lastUp[c] = pass
                    if (up[c] < COUNT_CAP) {
                        if (up[c] < 6) version++
                        up[c]++
                    }
                }
            } else if (lastDown[c] != pass) {
                lastDown[c] = pass
                if (down[c] < COUNT_CAP) {
                    if (down[c] < 6) version++
                    down[c]++
                    grad[c] += g
                }
            }
        }
    }

    private fun liftPoint(tr: Track, x: Float, y: Float, z: Float) {
        if (tr.liftN >= LIFT_MAX_POINTS) {
            // keep the end point moving instead of growing without bound
            val o = (tr.liftN - 1) * 3
            tr.lift[o] = x; tr.lift[o + 1] = y; tr.lift[o + 2] = z
            return
        }
        val o = tr.liftN * 3
        if (o + 3 > tr.lift.size) tr.lift = tr.lift.copyOf(max(48, tr.lift.size * 2))
        tr.lift[o] = x; tr.lift[o + 1] = y; tr.lift[o + 2] = z
        tr.liftN++
    }

    /** An ascent just ended: keep it as a lift when it is long, climbs enough and moves like a lift. */
    private fun finishLift(tr: Track) {
        val n = tr.liftN
        tr.liftN = 0
        if (n < 3) return
        val p = tr.lift
        val gain = p[(n - 1) * 3 + 2] - p[2]
        val speed = tr.liftLen / max(1f, tr.liftMs / 1000f)
        if (tr.liftLen < LIFT_MIN_LEN || gain < LIFT_MIN_GAIN || speed < 1.5f) return
        val ax = p[0]; val ay = p[1]
        val bx = p[(n - 1) * 3]; val by = p[(n - 1) * 3 + 1]
        for (l in lifts) {
            // the same lift again (also a ride that started late or ended early)
            if (distToLine(l.pts, l.n, ax, ay) < LIFT_MERGE_M && distToLine(l.pts, l.n, bx, by) < LIFT_MERGE_M) {
                if (l.rides < 30000) l.rides++
                return
            }
            // a longer ride along a lift we only knew a part of
            val lo = (l.n - 1) * 3
            if (distToLine(p, n, l.pts[0], l.pts[1]) < LIFT_MERGE_M && distToLine(p, n, l.pts[lo], l.pts[lo + 1]) < LIFT_MERGE_M) {
                l.pts = p.copyOf(n * 3)
                l.n = n
                l.rides++
                version++
                return
            }
        }
        if (lifts.size >= MAX_LIFTS) return
        lifts.add(LiftLine(p.copyOf(n * 3), n, 1))
        version++
    }

    private fun distToLine(p: FloatArray, n: Int, x: Float, y: Float): Float {
        var best = Float.MAX_VALUE
        for (i in 0 until n - 1) {
            val ax = p[i * 3]; val ay = p[i * 3 + 1]
            val dx = p[i * 3 + 3] - ax
            val dy = p[i * 3 + 4] - ay
            val len2 = dx * dx + dy * dy
            val t = if (len2 > 1e-6f) (((x - ax) * dx + (y - ay) * dy) / len2).coerceIn(0f, 1f) else 0f
            val ex = ax + dx * t - x
            val ey = ay + dy * t - y
            val d = ex * ex + ey * ey
            if (d < best) best = d
        }
        return sqrt(best)
    }

    /** Copies the occupied cells and the lifts. O(table size), a few milliseconds. */
    @Synchronized
    fun snapshot(): GridSnapshot {
        val n = used
        val ix = IntArray(n); val iy = IntArray(n)
        val sgz = FloatArray(n); val sgw = FloatArray(n); val slz = FloatArray(n); val slw = FloatArray(n)
        val sd = ShortArray(n); val su = ShortArray(n); val ss = ShortArray(n); val sg = FloatArray(n)
        var j = 0
        for (i in keys.indices) {
            val k = keys[i]
            if (k == EMPTY) continue
            ix[j] = (k shr 32).toInt(); iy[j] = k.toInt()
            sgz[j] = gz[i]; sgw[j] = gw[i]; slz[j] = lz[i]; slw[j] = lw[i]
            sd[j] = down[i]; su[j] = up[i]; ss[j] = slow[i]; sg[j] = grad[i]
            j++
        }
        val ls = ArrayList<FloatArray>(lifts.size)
        for (l in lifts) ls.add(l.pts.copyOf(l.n * 3))
        return GridSnapshot(cell, n, ix, iy, sgz, sgw, slz, slw, sd, su, ss, sg, ls, version, epoch)
    }

    /**
     * Ground altitude at (x, y): the drawn surface when it covers the spot; otherwise (before the first
     * surface exists, or for a generous [maxRing]) the raw cell or the closest ring of cells with data.
     * NaN when nothing is known that close.
     */
    fun ground(x: Float, y: Float, maxRing: Int): Float {
        val s = surface
        if (s != null) {
            val z = s.sample(x, y)
            if (!z.isNaN()) return z
            if (maxRing <= 2) return Float.NaN
        }
        return rawGround(x, y, maxRing * 2)
    }

    /** Like [ground] but never gives up while anything is known. NaN only when empty. */
    fun nearest(x: Float, y: Float): Float {
        val s = surface
        if (s != null) return s.sampleAny(x, y)
        val g = rawGround(x, y, 20)
        if (!g.isNaN()) return g
        return rawNearest(x, y)
    }

    @Synchronized
    private fun rawGround(x: Float, y: Float, maxRing: Int): Float {
        if (used == 0) return Float.NaN
        val ix = floor(x / cell).toInt()
        val iy = floor(y / cell).toInt()
        for (ring in 0..maxRing) {
            var sum = 0f
            var n = 0
            if (ring == 0) {
                val z = cellZ(ix, iy)
                if (!z.isNaN()) return z
            } else {
                for (dx in -ring..ring) {
                    val edgeX = abs(dx) == ring
                    var dy = -ring
                    while (dy <= ring) {
                        val z = cellZ(ix + dx, iy + dy)
                        if (!z.isNaN()) {
                            sum += z
                            n++
                        }
                        // on the left/right edges walk every cell, otherwise only top and bottom
                        dy += if (edgeX || dy == ring) 1 else 2 * ring
                    }
                }
                if (n > 0) return sum / n
            }
        }
        return Float.NaN
    }

    @Synchronized
    private fun rawNearest(x: Float, y: Float): Float {
        val fx = x / cell - 0.5f
        val fy = y / cell - 0.5f
        var best = Float.MAX_VALUE
        var bestZ = Float.NaN
        for (i in keys.indices) {
            val k = keys[i]
            if (k == EMPTY) continue
            val z = slotZ(i)
            if (z.isNaN()) continue
            val dx = (k shr 32).toInt() - fx
            val dy = k.toInt() - fy
            val d = dx * dx + dy * dy
            if (d < best) {
                best = d
                bestZ = z
            }
        }
        return bestZ
    }

    private fun slotZ(i: Int): Float =
        if (gw[i] > 0f) gz[i] else if (lw[i] > 0f) lz[i] - LIFT_CLEARANCE_M else Float.NaN

    private fun cellZ(ix: Int, iy: Int): Float {
        val i = find(keys, key(ix, iy))
        return if (keys[i] == EMPTY) Float.NaN else slotZ(i)
    }

    /** Hash slot of the cell that contains (x, y), created when missing; -1 when the table is full. */
    private fun slot(x: Float, y: Float): Int {
        val k = key(floor(x / cell).toInt(), floor(y / cell).toInt())
        var i = find(keys, k)
        if (keys[i] == EMPTY) {
            if (used * 2 >= keys.size) {
                if (keys.size >= MAX_CAPACITY) return -1 // full: keep refining existing cells only
                grow()
                i = find(keys, k)
            }
            keys[i] = k
            used++
            version++
        }
        return i
    }

    private fun grow() {
        val size = keys.size * 2
        val nk = LongArray(size) { EMPTY }
        val ngz = FloatArray(size); val ngw = FloatArray(size); val nlz = FloatArray(size); val nlw = FloatArray(size)
        val nd = ShortArray(size); val nu = ShortArray(size); val ns = ShortArray(size)
        val nld = IntArray(size); val nlu = IntArray(size); val ng = FloatArray(size)
        for (i in keys.indices) {
            val k = keys[i]
            if (k == EMPTY) continue
            val j = find(nk, k)
            nk[j] = k
            ngz[j] = gz[i]; ngw[j] = gw[i]; nlz[j] = lz[i]; nlw[j] = lw[i]
            nd[j] = down[i]; nu[j] = up[i]; ns[j] = slow[i]
            nld[j] = lastDown[i]; nlu[j] = lastUp[i]; ng[j] = grad[i]
        }
        keys = nk
        gz = ngz; gw = ngw; lz = nlz; lw = nlw
        down = nd; up = nu; slow = ns
        lastDown = nld; lastUp = nlu; grad = ng
    }

    private fun find(table: LongArray, k: Long): Int {
        val mask = table.size - 1
        var h = k * -0x61c8864680b583ebL
        h = h xor (h ushr 32)
        var i = h.toInt() and mask
        while (table[i] != EMPTY && table[i] != k) i = (i + 1) and mask
        return i
    }

    private fun key(ix: Int, iy: Int): Long = (ix.toLong() shl 32) or (iy.toLong() and 0xFFFFFFFFL)

    companion object {
        /** Riders of a lift hang about this far above the snow (used only where nobody skied below). */
        const val LIFT_CLEARANCE_M = 6f
        private const val EMPTY = Long.MIN_VALUE
        private const val INITIAL = 1 shl 12
        private const val MAX_CAPACITY = 1 shl 20
        private const val CAP = 48
        private const val NONE = 0
        private const val DOWN = 1
        private const val UP = 2
        private const val SLOW = 3

        /** Fixes with a worse horizontal accuracy never shape the ground. */
        private const val MAX_ACC = 30f
        private const val SEG_M = 30f
        private const val SEG_MS = 30_000L
        private const val GAP_MS = 90_000L
        private const val GAP_M = 500f
        private const val OUTLIER_M = 25f
        private const val W_CAP = 64f
        private const val COUNT_CAP: Short = 30000
        private const val LIFT_MIN_LEN = 200f
        private const val LIFT_MIN_GAIN = 40f
        private const val LIFT_MERGE_M = 70f
        private const val LIFT_MAX_POINTS = 400
        private const val MAX_LIFTS = 300
    }
}
