package app.skiin.stats

import kotlin.math.atan
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min

/**
 * Skier statistics: pure functions, no Android (JVM tests: app/src/test/java/app/skiin/stats).
 *
 * One device, one day of raw fixes -> [TrackBuffer] (cleaning) -> [SkiStats.analyze] -> [DayStats]:
 * the day cut into RUNS (descents), LIFT rides (steady ascents) and rests, with the numbers a skier
 * wants to see. Nothing here is stored: the database keeps only the raw fixes.
 *
 * Robustness, in the order the data flows:
 *  - fixes with a horizontal accuracy worse than [SkiStats.MAX_HACC] are dropped, and so are fixes out
 *    of order and "impossible jumps" (faster than [SkiStats.MAX_JUMP_MS] from the last good fix);
 *  - speed is the receiver's own (Doppler) speed when the fix has one, else the net displacement over
 *    a few seconds; then a median of 5 and a mean of 3, so "top speed" is a speed that was held for a
 *    few seconds and never a single wild fix;
 *  - altitude is median-filtered and averaged over +-5 s;
 *  - the day is cut at the turning points of the altitude with hysteresis (a climb counts after
 *    [SkiStats.UP_H] metres, a descent after [SkiStats.DOWN_H]): a counter-slope inside a run or a
 *    lift that stops for a minute does not cut anything;
 *  - a descent that was driven (too fast for its gradient) or ridden down on a lift (straight and at a
 *    constant speed) is not a run, and a climb faster than a lift is not a lift;
 *  - each leg is trimmed to where the skier actually moved (the queue at the bottom is rest), a run
 *    is cut at a stop of [SkiStats.SPLIT_STOP_MS] or more, and distance is only counted while moving
 *    (a standing phone does not collect metres of GPS jitter).
 * Works the same at 1 Hz and in the 15 s stationary mode (windows are in seconds, not in samples).
 */
class TrackBuffer(capacity: Int = 4096) {
    var n = 0
        private set
    var t = LongArray(capacity); private set
    var lat = DoubleArray(capacity); private set
    var lon = DoubleArray(capacity); private set
    /** Metres, NaN = unknown. */
    var alt = FloatArray(capacity); private set
    /** Receiver speed in m/s, NaN = unknown. */
    var spd = FloatArray(capacity); private set

    /** Fixes refused by the cleaning. */
    var dropped = 0
        private set
    private var rejects = 0

    /** @return true when the fix was kept. Fixes must come in ascending time. */
    fun add(timeMs: Long, latDeg: Double, lonDeg: Double, altM: Double?, hAcc: Double?, speed: Double?): Boolean {
        if (!(latDeg >= -90.0 && latDeg <= 90.0 && lonDeg >= -180.0 && lonDeg <= 180.0) || (latDeg == 0.0 && lonDeg == 0.0)) {
            dropped++
            return false
        }
        if (hAcc != null && !(hAcc <= SkiStats.MAX_HACC)) {
            dropped++
            return false
        }
        if (n > 0) {
            val dtMs = timeMs - t[n - 1]
            if (dtMs <= 0L) {
                dropped++
                return false
            }
            // an impossible jump: refuse it - unless the fixes keep coming from the new place, then
            // it was the old one that was wrong (or the phone really was carried away in a gap)
            if (dtMs < 120_000L) {
                val d = SkiStats.metres(lat[n - 1], lon[n - 1], latDeg, lonDeg)
                if (d / (dtMs / 1000.0) > SkiStats.MAX_JUMP_MS && rejects < 5) {
                    rejects++
                    dropped++
                    return false
                }
            }
        }
        rejects = 0
        if (n == t.size) {
            val c = n * 2
            t = t.copyOf(c); lat = lat.copyOf(c); lon = lon.copyOf(c); alt = alt.copyOf(c); spd = spd.copyOf(c)
        }
        t[n] = timeMs
        lat[n] = latDeg
        lon[n] = lonDeg
        alt[n] = if (altM != null && altM > -1000.0 && altM < 10000.0) altM.toFloat() else Float.NaN
        spd[n] = if (speed != null && speed >= 0.0 && speed < 70.0) speed.toFloat() else Float.NaN
        n++
        return true
    }
}

/** One run, lift ride or rest. Indices point into the arrays of the [DayStats] it belongs to. */
class Segment(
    val type: Int,
    val i0: Int,
    val i1: Int,
    val startMs: Long,
    val endMs: Long,
    /** Horizontal path, metres (counted only while moving). */
    val distM: Float,
    /** Vertical metres: the drop of a run, the gain of a lift. */
    val vertM: Float,
    /** Highest sustained speed, m/s. */
    val maxMs: Float,
    val movingMs: Long,
    val topAlt: Float,
    val bottomAlt: Float,
    /** Steepest pitch as a gradient (0.4 = 40 %), over about 50 m. Runs only. */
    val steepest: Float,
    /** [SkiStats.DIFF_BLUE] .. for a run, by the gradient of its harder parts; -1 otherwise. */
    val difficulty: Int,
) {
    val durationMs: Long get() = endMs - startMs
    /** Mean speed while moving, m/s. */
    val avgMs: Float get() = if (movingMs > 0L) distM / (movingMs / 1000f) else 0f
}

/** The numbers of one device on one day. Small and flat: this is what is cached and compared. */
data class DaySummary(
    val dayStartMs: Long,
    val fixes: Int,
    val lastFixMs: Long,
    val runs: Int,
    val lifts: Int,
    val topMs: Float,
    val avgMs: Float,
    val distM: Float,
    val vertM: Float,
    val skiMs: Long,
    val liftMs: Long,
    val restMs: Long,
    val maxAlt: Float,
    val minAlt: Float,
    val longestRunM: Float,
    val steepest: Float,
    val firstLiftMs: Long,
    val lastRunMs: Long,
) {
    val active: Boolean get() = runs > 0 || lifts > 0

    fun encode(): String = listOf(
        VERSION, dayStartMs, fixes, lastFixMs, runs, lifts, topMs, avgMs, distM, vertM, skiMs, liftMs, restMs,
        maxAlt, minAlt, longestRunM, steepest, firstLiftMs, lastRunMs,
    ).joinToString(";")

    companion object {
        /** Bump when the algorithm changes: cached summaries of older versions are recomputed. */
        const val VERSION = 4

        fun decode(s: String?): DaySummary? {
            if (s.isNullOrEmpty()) return null
            return try {
                val p = s.split(';')
                if (p.size != 19 || p[0].toInt() != VERSION) return null
                DaySummary(
                    p[1].toLong(), p[2].toInt(), p[3].toLong(), p[4].toInt(), p[5].toInt(), p[6].toFloat(), p[7].toFloat(),
                    p[8].toFloat(), p[9].toFloat(), p[10].toLong(), p[11].toLong(), p[12].toLong(), p[13].toFloat(),
                    p[14].toFloat(), p[15].toFloat(), p[16].toFloat(), p[17].toLong(), p[18].toLong(),
                )
            } catch (_: Throwable) {
                null
            }
        }
    }
}

/** A day, analysed: cleaned and smoothed samples (for the charts and the replay) and its segments. */
class DayStats(
    val deviceId: String,
    val n: Int,
    val t: LongArray,
    val lat: DoubleArray,
    val lon: DoubleArray,
    /** Smoothed altitude, metres. */
    val alt: FloatArray,
    /** Smoothed speed, m/s. */
    val speed: FloatArray,
    /** [SkiStats.RUN] / [SkiStats.LIFT] / [SkiStats.REST] per sample. */
    val type: ByteArray,
    /** Runs, lifts and the rests between them, in time order. */
    val segments: List<Segment>,
    val summary: DaySummary,
) {
    val runs: List<Segment> get() = segments.filter { it.type == SkiStats.RUN }
}

/** Totals and personal records over many days. */
class AllTime(
    val days: Int,
    val runs: Int,
    val lifts: Int,
    val distM: Double,
    val vertM: Double,
    val skiMs: Long,
    val top: DaySummary?,
    val mostVert: DaySummary?,
    val longestRun: DaySummary?,
    val mostRuns: DaySummary?,
    val mostDist: DaySummary?,
    val highest: DaySummary?,
    val steepest: DaySummary?,
)

object SkiStats {
    const val REST = 0
    const val RUN = 1
    const val LIFT = 2

    const val DIFF_BLUE = 0
    const val DIFF_RED = 1
    const val DIFF_BLACK = 2

    /** Same limit as the map: worse fixes are not used. */
    const val MAX_HACC = 30.0
    /** 180 km/h: nothing on skis moves faster between two fixes. */
    const val MAX_JUMP_MS = 50.0
    /** Hysteresis of the altitude turning points, metres. */
    const val UP_H = 25f
    const val DOWN_H = 15f
    /** Moving / standing limits, m/s. */
    const val MOVE_V = 1.5f
    const val STOP_V = 1.0f
    const val LIFT_MOVE_V = 0.8f
    /** A stop this long ends a run (lunch on the piste). */
    const val SPLIT_STOP_MS = 180_000L
    const val MIN_RUN_DROP = 10f
    const val MIN_RUN_DIST = 80f
    const val MIN_LIFT_GAIN = 20f
    const val MIN_LIFT_SPAN = 50f
    /** A "lift" faster than this on average is a car. */
    const val MAX_LIFT_AVG_MS = 12f
    /** A "run" faster on average than BASE + PER_GRADE * gradient (m/s) was driven, not skied. */
    const val VEHICLE_BASE_MS = 7f
    const val VEHICLE_PER_GRADE_MS = 60f
    /** A descent this long, this straight (chord / path) and this steady (sd / mean of the speed) is a lift ride down. */
    const val RIDE_MIN_DIST = 300f
    const val RIDE_STRAIGHT = 0.97f
    const val RIDE_STEADY = 0.10f
    /** Gradient limits of the piste colours - the same as the map (viewer/Terrain.kt). */
    const val GRADE_RED = 0.25f
    const val GRADE_BLACK = 0.40f
    private const val PITCH_WINDOW_M = 50f

    fun kmh(ms: Float): Float = ms * 3.6f

    /** Gradient -> degrees. */
    fun degrees(grade: Float): Float = Math.toDegrees(atan(grade.toDouble())).toFloat()

    fun metres(lat1: Double, lon1: Double, lat2: Double, lon2: Double): Double {
        val dy = (lat2 - lat1) * 111_132.0
        var dLon = lon2 - lon1
        if (dLon > 180.0) dLon -= 360.0 else if (dLon < -180.0) dLon += 360.0
        val dx = dLon * 111_320.0 * cos(Math.toRadians((lat1 + lat2) / 2.0))
        return hypot(dx, dy)
    }

    fun difficultyOf(grade: Float): Int = if (grade > GRADE_BLACK) DIFF_BLACK else if (grade > GRADE_RED) DIFF_RED else DIFF_BLUE

    /**
     * The speed "right now" from the newest fixes (any order): the median receiver speed of the fixes of
     * the last [windowMs] before the newest one. NaN when there is none.
     */
    fun liveSpeed(times: LongArray, speeds: FloatArray, windowMs: Long = 6000L): Float {
        var newest = Long.MIN_VALUE
        for (x in times) if (x > newest) newest = x
        val vals = ArrayList<Float>()
        for (i in times.indices) {
            if (i < speeds.size && newest - times[i] <= windowMs && !speeds[i].isNaN()) vals.add(speeds[i])
        }
        if (vals.isEmpty()) return Float.NaN
        vals.sort()
        return vals[vals.size / 2]
    }

    fun analyze(deviceId: String, dayStartMs: Long, b: TrackBuffer): DayStats {
        val n = b.n
        val t = b.t.copyOf(n)
        val lat = b.lat.copyOf(n)
        val lon = b.lon.copyOf(n)
        val type = ByteArray(n)
        if (n < 3) {
            return DayStats(deviceId, n, t, lat, lon, FloatArray(n), FloatArray(n), type, emptyList(), emptySummary(dayStartMs, n, if (n > 0) t[n - 1] else 0L))
        }
        // ---- local metres
        val x = FloatArray(n)
        val y = FloatArray(n)
        val kLon = 111_320.0 * cos(Math.toRadians(lat[0]))
        for (i in 0 until n) {
            var dLon = lon[i] - lon[0]
            if (dLon > 180.0) dLon -= 360.0 else if (dLon < -180.0) dLon += 360.0
            x[i] = (dLon * kLon).toFloat()
            y[i] = ((lat[i] - lat[0]) * 111_132.0).toFloat()
        }
        // ---- speed: the receiver's, else net displacement over a few seconds
        val raw = FloatArray(n)
        for (i in 0 until n) {
            val s = b.spd[i]
            raw[i] = if (!s.isNaN()) s else derivedSpeed(t, x, y, i, n)
        }
        val v = mean3(t, median5(t, raw, n), n)
        // ---- altitude
        var hasAlt = false
        val a0 = FloatArray(n)
        var last = Float.NaN
        for (i in 0 until n) {
            val z = b.alt[i]
            if (!z.isNaN()) {
                last = z
                hasAlt = true
            }
            a0[i] = last
        }
        if (hasAlt) {
            var first = 0
            while (first < n && a0[first].isNaN()) first++
            for (i in 0 until first) a0[i] = a0[first]
        } else {
            a0.fill(0f)
        }
        val a = windowMean(t, median5(t, a0, n), n, 5000L)

        val segs = ArrayList<Segment>()
        if (hasAlt) {
            for (leg in legs(a, n)) {
                if (leg[0] == RUN) addRuns(segs, t, x, y, a, v, leg[1], leg[2]) else addLift(segs, t, x, y, a, v, leg[1], leg[2])
            }
        }
        // ---- rests between the segments, and the type of every sample
        val all = ArrayList<Segment>(segs.size * 2)
        for (k in segs.indices) {
            val s = segs[k]
            if (k > 0) {
                val p = segs[k - 1]
                if (s.i0 > p.i1 && t[s.i0] - t[p.i1] >= 1000L) {
                    all.add(Segment(REST, p.i1, s.i0, t[p.i1], t[s.i0], 0f, 0f, 0f, 0L, max(a[p.i1], a[s.i0]), min(a[p.i1], a[s.i0]), 0f, -1))
                }
            }
            all.add(s)
            for (i in s.i0..s.i1) type[i] = s.type.toByte()
        }
        return DayStats(deviceId, n, t, lat, lon, a, v, type, all, summarize(dayStartMs, n, t, a, segs, hasAlt))
    }

    // ------------------------------------------------------------------ pieces

    private fun derivedSpeed(t: LongArray, x: FloatArray, y: FloatArray, i: Int, n: Int): Float {
        var j = i
        while (j > 0 && t[i] - t[j] < 2000L) j--
        var k = i
        while (k < n - 1 && t[k] - t[i] < 2000L) k++
        // (across a hole in the recording a "speed" means nothing)
        if (t[i] - t[j] > 40_000L) j = i
        if (t[k] - t[i] > 40_000L) k = i
        val dt = t[k] - t[j]
        if (dt <= 0L) return 0f
        return hypot(x[k] - x[j], y[k] - y[j]) / (dt / 1000f)
    }

    /** Median of up to five neighbours that lie within 6 s of the sample. */
    private fun median5(t: LongArray, src: FloatArray, n: Int): FloatArray {
        val out = FloatArray(n)
        val w = FloatArray(5)
        for (i in 0 until n) {
            var m = 0
            for (j in max(0, i - 2)..min(n - 1, i + 2)) {
                val d = t[j] - t[i]
                if (d >= -6000L && d <= 6000L) {
                    // insertion sort
                    var p = m++
                    val value = src[j]
                    while (p > 0 && w[p - 1] > value) {
                        w[p] = w[p - 1]
                        p--
                    }
                    w[p] = value
                }
            }
            out[i] = if (m % 2 == 1) w[m / 2] else (w[m / 2 - 1] + w[m / 2]) / 2f
        }
        return out
    }

    private fun mean3(t: LongArray, src: FloatArray, n: Int): FloatArray {
        val out = FloatArray(n)
        for (i in 0 until n) {
            var s = src[i]
            var m = 1
            if (i > 0 && t[i] - t[i - 1] <= 4000L) {
                s += src[i - 1]; m++
            }
            if (i < n - 1 && t[i + 1] - t[i] <= 4000L) {
                s += src[i + 1]; m++
            }
            out[i] = s / m
        }
        return out
    }

    /** Mean over the samples within +-[halfMs] of each sample. */
    private fun windowMean(t: LongArray, src: FloatArray, n: Int, halfMs: Long): FloatArray {
        val out = FloatArray(n)
        var lo = 0
        var hi = 0
        var sum = 0.0
        for (i in 0 until n) {
            while (hi < n && t[hi] - t[i] <= halfMs) sum += src[hi++]
            while (t[i] - t[lo] > halfMs) sum -= src[lo++]
            out[i] = (sum / (hi - lo)).toFloat()
        }
        return out
    }

    /** Turning points of the altitude with hysteresis -> legs as (RUN or LIFT, first index, last index). */
    private fun legs(a: FloatArray, n: Int): List<IntArray> {
        val out = ArrayList<IntArray>()
        var state = REST
        var iMin = 0
        var iMax = 0
        var start = 0
        var ext = 0
        for (i in 1 until n) {
            when (state) {
                REST -> {
                    if (a[i] > a[iMax]) iMax = i
                    if (a[i] < a[iMin]) iMin = i
                    if (a[i] - a[iMin] >= UP_H) {
                        state = LIFT; start = iMin; ext = i
                    } else if (a[iMax] - a[i] >= DOWN_H) {
                        state = RUN; start = iMax; ext = i
                    }
                }
                LIFT -> if (a[i] >= a[ext]) ext = i else if (a[ext] - a[i] >= DOWN_H) {
                    out.add(intArrayOf(LIFT, start, ext))
                    state = RUN; start = ext; ext = i
                }
                else -> if (a[i] <= a[ext]) ext = i else if (a[i] - a[ext] >= UP_H) {
                    out.add(intArrayOf(RUN, start, ext))
                    state = LIFT; start = ext; ext = i
                }
            }
        }
        if (state != REST && ext > start) out.add(intArrayOf(state, start, ext))
        return out
    }

    /** A descending leg -> one run, or several when the skier stopped for long in the middle. */
    private fun addRuns(out: ArrayList<Segment>, t: LongArray, x: FloatArray, y: FloatArray, a: FloatArray, v: FloatArray, i0: Int, i1: Int) {
        var pieceStart = i0
        var i = i0
        while (i <= i1) {
            // a long stop (or a hole in the recording) starting at i?
            var cut = -1
            var resume = -1
            if (i < i1 && t[i + 1] - t[i] >= SPLIT_STOP_MS) {
                cut = i; resume = i + 1
            } else if (v[i] < STOP_V) {
                var j = i
                while (j < i1 && v[j + 1] < STOP_V) j++
                if (t[j] - t[i] >= SPLIT_STOP_MS) {
                    cut = i; resume = j
                }
                if (cut < 0) i = j
            }
            if (cut >= 0) {
                addRun(out, t, x, y, a, v, pieceStart, cut)
                pieceStart = resume
                i = resume
            }
            i++
        }
        addRun(out, t, x, y, a, v, pieceStart, i1)
    }

    private fun addRun(out: ArrayList<Segment>, t: LongArray, x: FloatArray, y: FloatArray, a: FloatArray, v: FloatArray, from: Int, to: Int) {
        var i0 = from
        var i1 = to
        while (i0 < i1 && v[i0] < MOVE_V) i0++
        while (i1 > i0 && v[i1] < MOVE_V) i1--
        if (i1 - i0 < 2) return
        val drop = a[i0] - a[i1]
        if (drop < MIN_RUN_DROP) return
        val s = measure(RUN, t, x, y, a, v, i0, i1, STOP_V) ?: return
        if (s.distM < MIN_RUN_DIST) return
        if (isVehicle(s) || isRideDown(s, x, y, v)) return
        out.add(s)
    }

    /**
     * The drive home down the valley is not a run: nobody on skis averages such a speed on so gentle a
     * slope (the limit grows with the gradient: 36 km/h on 5 %, 58 km/h on 15 %, 79 km/h on 25 %).
     */
    private fun isVehicle(s: Segment): Boolean {
        val grade = s.vertM / max(1f, s.distM)
        return s.avgMs > VEHICLE_BASE_MS + VEHICLE_PER_GRADE_MS * grade
    }

    /**
     * Going DOWN on a lift (the gondola back to the village) is not a run either: it is a straight
     * line at a constant speed, which no skier keeps up for hundreds of metres.
     */
    private fun isRideDown(s: Segment, x: FloatArray, y: FloatArray, v: FloatArray): Boolean {
        if (s.distM < RIDE_MIN_DIST) return false
        val chord = hypot(x[s.i1] - x[s.i0], y[s.i1] - y[s.i0])
        if (chord < s.distM * RIDE_STRAIGHT) return false
        var sum = 0.0
        var sq = 0.0
        var m = 0
        for (i in s.i0..s.i1) {
            if (v[i] >= STOP_V) {
                sum += v[i]; sq += v[i].toDouble() * v[i]; m++
            }
        }
        if (m < 30) return false
        val mean = sum / m
        val sd = Math.sqrt(max(0.0, sq / m - mean * mean))
        return sd < mean * RIDE_STEADY
    }

    private fun addLift(out: ArrayList<Segment>, t: LongArray, x: FloatArray, y: FloatArray, a: FloatArray, v: FloatArray, from: Int, to: Int) {
        var i0 = from
        var i1 = to
        while (i0 < i1 && v[i0] < LIFT_MOVE_V) i0++
        while (i1 > i0 && v[i1] < LIFT_MOVE_V) i1--
        if (i1 - i0 < 2) return
        if (a[i1] - a[i0] < MIN_LIFT_GAIN) return
        if (hypot(x[i1] - x[i0], y[i1] - y[i0]) < MIN_LIFT_SPAN) return
        val elapsed = t[i1] - t[i0]
        if (elapsed < 30_000L) return
        val s = measure(LIFT, t, x, y, a, v, i0, i1, LIFT_MOVE_V) ?: return
        if (s.distM / (elapsed / 1000f) > MAX_LIFT_AVG_MS) return
        out.add(s)
    }

    private fun measure(type: Int, t: LongArray, x: FloatArray, y: FloatArray, a: FloatArray, v: FloatArray, i0: Int, i1: Int, moveV: Float): Segment? {
        var dist = 0.0
        var moving = 0L
        var maxV = 0f
        var top = a[i0]
        var bottom = a[i0]
        val cum = FloatArray(i1 - i0 + 1)
        for (i in i0..i1) {
            if (v[i] > maxV) maxV = v[i]
            if (a[i] > top) top = a[i]
            if (a[i] < bottom) bottom = a[i]
            if (i > i0) {
                val dt = t[i] - t[i - 1]
                if (dt <= 5000L) {
                    if (max(v[i], v[i - 1]) >= moveV) {
                        dist += (v[i] + v[i - 1]) / 2.0 * (dt / 1000.0)
                        moving += dt
                    }
                } else {
                    // a hole in the recording: the straight line across it
                    val d = hypot(x[i] - x[i - 1], y[i] - y[i - 1])
                    if (d / (dt / 1000f) >= moveV) {
                        dist += d
                        moving += dt
                    }
                }
                cum[i - i0] = dist.toFloat()
            }
        }
        if (moving <= 0L) return null
        var steepest = 0f
        var diff = -1
        if (type == RUN) {
            // gradient over about 50 m of skiing, against the straight line between the two ends
            val grades = ArrayList<Float>()
            var j = i0
            for (i in i0..i1) {
                if (j < i) j = i
                while (j < i1 && cum[j - i0] - cum[i - i0] < PITCH_WINDOW_M) j++
                if (cum[j - i0] - cum[i - i0] < PITCH_WINDOW_M) break
                val span = hypot(x[j] - x[i], y[j] - y[i])
                if (span >= PITCH_WINDOW_M * 0.5f && t[j] - t[i] <= 60_000L) grades.add((a[i] - a[j]) / span)
            }
            if (grades.isNotEmpty()) {
                grades.sort()
                // (the top 2 % are left to the noise)
                steepest = max(0f, grades[((grades.size - 1) * 0.98f).toInt()])
                diff = difficultyOf(grades[((grades.size - 1) * 0.85f).toInt()])
            } else {
                diff = difficultyOf((a[i0] - a[i1]) / max(1f, dist.toFloat()))
            }
        }
        val vert = if (type == RUN) a[i0] - a[i1] else a[i1] - a[i0]
        return Segment(type, i0, i1, t[i0], t[i1], dist.toFloat(), vert, maxV, moving, top, bottom, steepest, diff)
    }

    private fun emptySummary(dayStartMs: Long, n: Int, lastMs: Long) =
        DaySummary(dayStartMs, n, lastMs, 0, 0, 0f, 0f, 0f, 0f, 0L, 0L, 0L, Float.NaN, Float.NaN, 0f, 0f, 0L, 0L)

    private fun summarize(dayStartMs: Long, n: Int, t: LongArray, a: FloatArray, segs: List<Segment>, hasAlt: Boolean): DaySummary {
        var runs = 0
        var lifts = 0
        var top = 0f
        var dist = 0.0
        var vert = 0.0
        var ski = 0L
        var lift = 0L
        var longest = 0f
        var steep = 0f
        var firstLift = 0L
        var lastRun = 0L
        for (s in segs) {
            if (s.type == RUN) {
                runs++
                top = max(top, s.maxMs)
                dist += s.distM
                vert += s.vertM
                ski += s.movingMs
                longest = max(longest, s.distM)
                steep = max(steep, s.steepest)
                lastRun = s.endMs
            } else if (s.type == LIFT) {
                lifts++
                lift += s.durationMs
                if (firstLift == 0L) firstLift = s.startMs
            }
        }
        var lo = 0
        var hi = n - 1
        var rest = 0L
        if (segs.isNotEmpty()) {
            lo = segs.first().i0
            hi = segs.last().i1
            rest = max(0L, t[hi] - t[lo] - ski - lift)
        }
        var maxAlt = Float.NaN
        var minAlt = Float.NaN
        if (hasAlt) {
            maxAlt = a[lo]
            minAlt = a[lo]
            for (i in lo..hi) {
                if (a[i] > maxAlt) maxAlt = a[i]
                if (a[i] < minAlt) minAlt = a[i]
            }
        }
        val avg = if (ski > 0L) (dist / (ski / 1000.0)).toFloat() else 0f
        return DaySummary(
            dayStartMs, n, t[n - 1], runs, lifts, top, avg, dist.toFloat(), vert.toFloat(), ski, lift, rest,
            maxAlt, minAlt, longest, steep, firstLift, lastRun,
        )
    }

    /** Totals and records over the days of one device. */
    fun allTime(days: List<DaySummary>): AllTime {
        val act = days.filter { it.active }
        return AllTime(
            days = act.size,
            runs = act.sumOf { it.runs },
            lifts = act.sumOf { it.lifts },
            distM = act.sumOf { it.distM.toDouble() },
            vertM = act.sumOf { it.vertM.toDouble() },
            skiMs = act.sumOf { it.skiMs },
            top = act.filter { it.runs > 0 }.maxByOrNull { it.topMs },
            mostVert = act.filter { it.runs > 0 }.maxByOrNull { it.vertM },
            longestRun = act.filter { it.runs > 0 }.maxByOrNull { it.longestRunM },
            mostRuns = act.filter { it.runs > 0 }.maxByOrNull { it.runs },
            mostDist = act.filter { it.runs > 0 }.maxByOrNull { it.distM },
            highest = act.filter { !it.maxAlt.isNaN() }.maxByOrNull { it.maxAlt },
            steepest = act.filter { it.runs > 0 }.maxByOrNull { it.steepest },
        )
    }
}
