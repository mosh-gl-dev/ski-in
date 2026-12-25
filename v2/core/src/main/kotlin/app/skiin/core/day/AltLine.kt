package app.skiin.core.day

import app.skiin.core.Rules
import kotlin.math.abs
import kotlin.math.pow

/**
 * Stage 4 of the cleanup: one continuous altitude line for the day. Its shape comes from the pressure sensor
 * (every recorded line carries the pressure, also when it has no position); on a phone without one, from
 * the satellites' altitude. [a] is the shape as measured; [level] ties it to the heights of the map.
 */
internal class AltLine(val t: LongArray, val a: DoubleArray, val baro: Boolean) {
    val size: Int get() = t.size

    /**
     * The level: map height = (shape - offset) / [scale]. The offset moves slowly through the day with the
     * weather, so it is held at a few times ([levelT]) and read between them. Empty = the level is not
     * known ("לא מכוילת") and nothing compares an absolute height.
     */
    private var levelT = LongArray(0)
    private var levelOff = DoubleArray(0)
    var scale: Double = 1.0
        private set
    val levelKnown: Boolean get() = levelT.isNotEmpty()

    fun setLevel(times: LongArray, offsets: DoubleArray, scale: Double) {
        levelT = times; levelOff = offsets; this.scale = scale
    }

    fun offsetAt(time: Long): Double {
        if (levelT.isEmpty()) return Double.NaN
        var i = 0
        while (i < levelT.size && levelT[i] < time) i++
        if (i == 0) return levelOff[0]
        if (i == levelT.size) return levelOff[i - 1]
        return levelOff[i - 1] + (levelOff[i] - levelOff[i - 1]) * (time - levelT[i - 1]) / (levelT[i] - levelT[i - 1])
    }

    /** The clean altitude at a time on the heights of the map; NaN while the level is not known. */
    fun mapAt(time: Long): Double = if (levelKnown) (at(time) - offsetAt(time)) / scale else Double.NaN

    /** "סף צבירה של הפרש גובה" of this day's source. */
    val countStepM: Double get() = if (baro) Rules.DAY_ALT_COUNT_M else Rules.DAY_ALT_COUNT_NO_BARO_M

    /** First sample at or after a time. */
    fun lower(time: Long): Int {
        var lo = 0
        var hi = t.size
        while (lo < hi) {
            val m = (lo + hi) ushr 1
            if (t[m] < time) lo = m + 1 else hi = m
        }
        return lo
    }

    /** The shape at a time, between the two samples around it; NaN on an empty line. */
    fun at(time: Long): Double {
        if (t.isEmpty()) return Double.NaN
        val i = lower(time)
        if (i == 0) return a[0]
        if (i == t.size) return a[t.size - 1]
        val span = t[i] - t[i - 1]
        if (span <= 0) return a[i]
        return a[i - 1] + (a[i] - a[i - 1]) * (time - t[i - 1]) / span
    }

    /** Metres down between two times, counting only changes of [countStepM] or more in one direction. */
    fun descent(from: Long, to: Long): Double = turn(from, to, down = true)

    fun climb(from: Long, to: Long): Double = turn(from, to, down = false)

    /**
     * Metres down between two times as [descent] counts them, shared out between the spans that end at
     * [cuts] (rising times; the first span starts at [from]): each counted metre goes to the span in which the
     * altitude reached it. A time after the last cut is in no span.
     */
    fun descentBy(from: Long, to: Long, cuts: LongArray): DoubleArray {
        val out = DoubleArray(cuts.size)
        if (t.isEmpty() || to <= from) return out
        val step = countStepM
        var ext = at(from)
        var dir = 0
        var k = 0
        fun eat(time: Long, v: Double) {
            val up = v - ext
            if ((dir == 1 && up >= 0) || (dir == -1 && up <= 0) || abs(up) >= step) {
                while (k < cuts.size && cuts[k] < time) k++
                if (up < 0 && k < cuts.size) out[k] -= up
                if (up > 0) dir = 1 else if (up < 0) dir = -1
                ext = v
            }
        }
        var i = lower(from)
        while (i < t.size && t[i] < to) {
            eat(t[i], a[i]); i++
        }
        eat(to, at(to))
        return out
    }

    private fun turn(from: Long, to: Long, down: Boolean): Double {
        if (t.isEmpty() || to <= from) return 0.0
        val step = countStepM
        var sum = 0.0
        var ext = at(from)         // the last counted height
        var dir = 0
        fun eat(v: Double) {
            val up = v - ext
            // on in the same direction, or a turn that is large enough to count
            if ((dir == 1 && up >= 0) || (dir == -1 && up <= 0) || abs(up) >= step) {
                if (up > 0 && !down) sum += up
                if (up < 0 && down) sum -= up
                if (up > 0) dir = 1 else if (up < 0) dir = -1
                ext = v
            }
        }
        var i = lower(from)
        while (i < t.size && t[i] < to) eat(a[i++])
        eat(at(to))
        return sum
    }

    /**
     * When the altitude says the skier moved up or down, with or without a position: spec "קצב גובה שמסיים
     * עמידה" (0.3 m/s as the mean over 30 s); from the satellites' altitude, 25 m within a minute.
     */
    fun movingSpans(): Spans {
        val window = if (baro) Rules.DAY_MOVING_ALT_MS else Rules.DAY_NO_BARO_MOVING_MS
        val out = ArrayList<LongArray>()
        var j = 0
        for (i in t.indices) {
            if (j <= i) j = i + 1
            while (j < t.size && t[j] - t[i] < window) j++
            if (j >= t.size) break
            val change = abs(a[j] - a[i])
            val moved = if (baro) change >= Rules.DAY_MOVING_ALT_RATE_MPS * (t[j] - t[i]) / 1000.0 else change >= Rules.DAY_NO_BARO_MOVING_M
            if (moved) out.add(longArrayOf(t[i], t[j]))
        }
        return Spans.of(out)
    }

    /** The same line with every sample inside the spans held at one height (a stand adds no metres up or down). */
    fun flattened(spans: List<LongArray>): AltLine {
        val b = a.copyOf()
        for (s in spans) {
            var i = lower(s[0])
            if (i >= t.size || t[i] > s[1]) continue
            val h = median(i, lower(s[1] + 1))
            while (i < t.size && t[i] <= s[1]) b[i++] = h
        }
        return AltLine(t, b, baro).also { it.setLevel(levelT, levelOff, scale) }
    }

    private fun median(from: Int, to: Int): Double {
        val w = a.copyOfRange(from, to)
        w.sort()
        return w[w.size / 2]
    }

    companion object {
        /** Standard atmosphere: metres for a pressure. Only its differences are used. */
        fun pressureAlt(hpa: Float): Double = 44330.77 * (1.0 - (hpa / 1013.25).pow(0.190263))

        fun build(points: List<CleanPoint>): AltLine {
            val ts = ArrayList<Long>()
            val vs = ArrayList<Double>()
            for (p in points) {
                if (p.mark == Mark.OUT_OF_ORDER) continue
                val hpa = p.raw.pressureHpa
                if (hpa.isNaN() || hpa < Rules.DAY_PRESSURE_MIN_HPA || hpa > Rules.DAY_PRESSURE_MAX_HPA) continue
                ts.add(p.t); vs.add(pressureAlt(hpa))
            }
            val baro = ts.size >= Rules.DAY_BARO_MIN_RECORDS
            if (!baro) {
                ts.clear(); vs.clear()
                // the satellites' altitude wanders for a while after the signal comes back
                var lastUsable = 0L
                var back = 0L
                var boot = -1
                var seen = 0
                for (p in points) {
                    if (p.mark == Mark.OUT_OF_ORDER || p.mark == Mark.DUPLICATE || p.accuracy != Accuracy.USABLE) continue
                    if (p.boot != boot || p.t - lastUsable >= Rules.DAY_SETTLE_AFTER_MS) back = p.t
                    boot = p.boot; lastUsable = p.t
                    val alt = p.raw.gpsAlt
                    if (alt.isNaN() || alt < Rules.DAY_GPS_ALT_MIN_M || alt > Rules.DAY_GPS_ALT_MAX_M) continue
                    // (the first positions of the day are all there is to set the level by)
                    if (p.t - back < Rules.DAY_GPS_ALT_IGNORE_MS && seen >= Rules.DAY_FIRST_LEVEL_POINTS) continue
                    seen++
                    ts.add(p.t); vs.add(alt)
                }
            }
            // a change faster than anything on a mountain is the sensor, not the skier
            val kt = ArrayList<Long>(ts.size)
            val kv = ArrayList<Double>(ts.size)
            for (i in ts.indices) {
                if (kt.isNotEmpty()) {
                    val dt = ts[i] - kt[kt.size - 1]
                    if (dt <= 0) continue
                    if (abs(vs[i] - kv[kv.size - 1]) > Rules.DAY_MAX_ALT_RATE_MPS * dt / 1000.0) continue
                }
                kt.add(ts[i]); kv.add(vs[i])
            }
            val n = kt.size
            val t = LongArray(n) { kt[it] }
            val raw = DoubleArray(n) { kv[it] }
            // a median of five takes the single wild ones out
            val a = DoubleArray(n)
            val half = Rules.DAY_ALT_MEDIAN_POINTS / 2
            val w = DoubleArray(2 * half + 1)
            for (i in 0 until n) {
                var k = 0
                for (j in maxOf(0, i - half)..minOf(n - 1, i + half)) if (abs(t[j] - t[i]) <= Rules.DAY_ALT_SMOOTH_MS) w[k++] = raw[j]
                java.util.Arrays.sort(w, 0, k)
                a[i] = w[k / 2]
            }
            return AltLine(t, a, baro)
        }
    }
}
