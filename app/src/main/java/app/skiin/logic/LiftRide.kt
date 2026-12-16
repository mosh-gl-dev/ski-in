package app.skiin.logic

import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/**
 * One lift as it stands on the real mountain. [key] is whatever the caller knows it by.
 * [rise]: +1 when it climbs from its first point to its last, -1 the other way, 0 when it is about level.
 * [cabins]: people also ride it down (a gondola, a cable car); nobody is looked for on a chair going down,
 * because the piste under a chair is skied all day and the ride down on one almost never happens.
 */
class LiftTrack(val key: Int, val lat: DoubleArray, val lon: DoubleArray, val rise: Int, val cabins: Boolean)

/**
 * "Is this phone on a lift now, on which one and where on it?" Pure logic, no Android, one thread.
 *
 * Fed with the fixes of one device in time order ([add]); [ride] is the answer after the last one.
 *
 * Getting on: for a while (20 s, 40 s, or 75 s on the way down) every fix lies along one cable, does not
 * drift from one side of it to the other, and moves along it steadily at the speed of a lift. Up the
 * mountain that is enough, nothing else does it. Down the mountain a skier on the piste under the
 * cable comes close, so there it takes a lift with cabins, a longer stretch and a nearly constant speed.
 *
 * Staying on: a lift that stops, a bad fix, or a minute without fixes ends nothing. Getting off: the
 * end of the cable, several fixes in a row away from it, or going back the other way.
 */
class LiftRideTracker(private val lifts: List<LiftTrack>) {

    /** Where on which lift. The place is the point [part] (0..1) of the way from point [seg] of the line to the next. */
    class Ride(
        val lift: LiftTrack,
        /** +1: from the first point of the line to its last, -1: back. */
        val way: Int,
        val seg: Int,
        val part: Float,
        /** 0 at the first point of the line, 1 at the last. */
        val share: Float,
        /** Metres a second along the line (never negative; 0 = the lift stands). */
        val speedMs: Float,
        /** The fix this was computed from. */
        val timeMs: Long,
        val sinceMs: Long,
        /** Metres to the end of the cable. */
        val leftM: Float,
    ) {
        /**
         * Can he still be on it at [now]? The last good fix may be old (a cabin of steel, a station of
         * concrete): as long as the rest of the way takes, and some more, but not for ever.
         */
        fun stillOn(now: Long): Boolean {
            val most = if (speedMs > 0.8f) 1000L * (leftM / speedMs * 1.2f).toLong() + 45_000L else STANDS_MS
            return now - timeMs <= most
        }
    }

    var ride: Ride? = null
        private set

    private class Fix(val t: Long, val x: Double, val y: Double, val acc: Double)

    /** A lift in metres, with the length up to every point. */
    private class Line(val lift: LiftTrack, val x: DoubleArray, val y: DoubleArray) {
        val cum = DoubleArray(x.size)
        var x0 = Double.MAX_VALUE; var x1 = -Double.MAX_VALUE; var y0 = Double.MAX_VALUE; var y1 = -Double.MAX_VALUE

        init {
            for (i in x.indices) {
                if (i > 0) cum[i] = cum[i - 1] + hypot(x[i] - x[i - 1], y[i] - y[i - 1])
                x0 = min(x0, x[i]); x1 = max(x1, x[i]); y0 = min(y0, y[i]); y1 = max(y1, y[i])
            }
        }

        val length: Double get() = cum[cum.size - 1]
        fun near(px: Double, py: Double, m: Double) = px > x0 - m && px < x1 + m && py > y0 - m && py < y1 + m
    }

    private val lat0 = lifts.firstOrNull()?.lat?.firstOrNull() ?: 0.0
    private val lon0 = lifts.firstOrNull()?.lon?.firstOrNull() ?: 0.0
    private val kx = M_PER_DEG * cos(Math.toRadians(lat0))
    private val lines: List<Line> = lifts.filter { it.lat.size >= 2 }.map { l ->
        Line(l, DoubleArray(l.lon.size) { (l.lon[it] - lon0) * kx }, DoubleArray(l.lat.size) { (l.lat[it] - lat0) * M_PER_DEG })
    }.filter { it.length >= MIN_LENGTH_M }

    private val fixes = ArrayDeque<Fix>()
    private var lastT = Long.MIN_VALUE
    private var lastTry = Long.MIN_VALUE

    // ---- the ride that goes on
    private var on: Line? = null
    private var way = 1
    private var since = 0L
    private var farthest = 0.0
    private var movedAt = 0L
    private var movedS = 0.0
    private var speed = 0.0
    private var offN = 0
    private var offSince = 0L

    // ---- the result of a projection
    private var pS = 0.0
    private var pSide = 0.0
    private var pD = 0.0

    /** The nearest point of the line: how far along it, how far away, and on which side. */
    private fun project(l: Line, x: Double, y: Double) {
        var best = Double.MAX_VALUE
        for (i in 0 until l.x.size - 1) {
            val dx = l.x[i + 1] - l.x[i]; val dy = l.y[i + 1] - l.y[i]
            val l2 = dx * dx + dy * dy
            if (l2 < 1e-9) continue
            val qx = x - l.x[i]; val qy = y - l.y[i]
            val t = ((qx * dx + qy * dy) / l2).coerceIn(0.0, 1.0)
            val d = hypot(qx - dx * t, qy - dy * t)
            if (d < best) {
                best = d
                pS = l.cum[i] + sqrt(l2) * t
                pSide = if (dx * qy - dy * qx >= 0.0) d else -d
            }
        }
        pD = best
    }

    fun add(timeMs: Long, lat: Double, lon: Double, accM: Double?) {
        if (timeMs <= lastT || lines.isEmpty()) return
        val acc = if (accM != null && accM >= 0.0) accM else UNKNOWN_ACC_M
        if (!(acc <= MAX_ACC_M) || !(lat >= -90.0 && lat <= 90.0 && lon >= -180.0 && lon <= 180.0)) return
        // a long hole: what was before it says nothing about now
        if (lastT != Long.MIN_VALUE && timeMs - lastT > HOLE_MS) {
            end()
            fixes.clear()
        }
        lastT = timeMs
        val f = Fix(timeMs, (lon - lon0) * kx, (lat - lat0) * M_PER_DEG, acc)
        fixes.addLast(f)
        while (fixes.isNotEmpty() && timeMs - fixes.first().t > KEEP_MS) fixes.removeFirst()
        if (on != null) goOn(f)
        if (timeMs - lastTry >= TRY_EVERY_MS || lastTry == Long.MIN_VALUE) {
            lastTry = timeMs
            if (on == null) getOn(f) else compare(f)
        }
    }

    private fun end() {
        on = null
        ride = null
    }

    // ------------------------------------------------------------------ getting on

    private class Match(val line: Line, val way: Int, val side: Double, val s: Double, val speed: Double, val fromT: Long)

    private fun getOn(f: Fix) {
        var best: Match? = null
        for (l in lines) {
            if (!l.near(f.x, f.y, NEAR_M)) continue
            val m = match(l, f.t, SHORT_MS) ?: match(l, f.t, MIDDLE_MS) ?: match(l, f.t, LONG_MS) ?: continue
            if (best == null || m.side < best.side) best = m
        }
        if (best != null) start(best, f)
    }

    private fun start(m: Match, f: Fix) {
        on = m.line; way = m.way; since = m.fromT; farthest = m.s; movedAt = f.t; movedS = m.s; speed = m.speed
        offN = 0
        publish(m.line, m.s, f.t)
    }

    /** Do the fixes of the last [ms] before [t] look like a ride on this lift? */
    private fun match(l: Line, t: Long, ms: Long): Match? {
        var n = 0
        var from = t
        var sumT = 0.0; var sumS = 0.0; var sumTT = 0.0; var sumTS = 0.0; var sumAcc = 0.0
        val ss = DoubleArray(fixes.size); val side = DoubleArray(fixes.size); val tt = DoubleArray(fixes.size)
        for (f in fixes) {
            if (t - f.t > ms) continue
            if (n == 0) from = f.t
            project(l, f.x, f.y)
            if (pD > FAR_M) return null
            ss[n] = pS; side[n] = pSide
            val q = (f.t - t) / 1000.0
            tt[n] = q
            sumT += q; sumS += pS; sumTT += q * q; sumTS += q * pS; sumAcc += f.acc
            n++
        }
        val span = (t - from) / 1000.0
        if (n < 4 || span < ms / 1000.0 * 0.8) return null
        val den = sumTT - sumT * sumT / n
        if (den < 1e-6) return null
        val v = (sumTS - sumT * sumS / n) / den
        val s1 = (sumS - v * sumT) / n                      // where the steady ride is now
        val dir = if (v >= 0.0) 1 else -1
        val gone = abs(v) * span
        val acc = sumAcc / n
        if (abs(v) < MIN_MS || abs(v) > MAX_MS) return null

        // up: anything; down or level: only a long steady stretch, and down only in a cabin
        val up = l.lift.rise != 0 && dir == l.lift.rise
        if (up) {
            if (gone < 60.0) return null
        } else {
            if (ms < LONG_MS || gone < 200.0) return null
            if (l.lift.rise != 0 && !l.lift.cabins) return null
        }

        // along the cable all the time, not across it
        val sorted = DoubleArray(n) { abs(side[it]) }
        sorted.sort()
        val mid = sorted[n / 2]
        val reach = min(30.0, 10.0 + 0.8 * acc)
        if (mid > reach || sorted[((n - 1) * 0.9).toInt()] > reach * 1.6 + 5.0) return null
        val half = n / 2
        var a = 0.0; var b = 0.0
        for (i in 0 until n) if (i < half) a += side[i] else b += side[i]
        a /= half; b /= (n - half)
        // (the means of the two halves are half the stretch apart)
        if (abs(a - b) * 2.0 > (if (up) 10.0 else 7.0) + acc) return null

        // steadily: a straight line of place against time
        var res = 0.0
        for (i in 0 until n) {
            val e = ss[i] - (s1 + v * tt[i])
            res += e * e
        }
        res = sqrt(res / n)
        if (res > (if (up) 4.0 + 0.05 * gone else 3.0 + 0.012 * gone) + 0.5 * acc) return null
        if (!up) {
            // a skier weaves and brakes: his place swings from side to side and his pace is never the same
            var sway = 0.0
            for (i in 0 until n) {
                val c = side[i] - (a + b) / 2.0
                sway += c * c
            }
            if (sqrt(sway / n) > 2.5 + 0.5 * acc) return null
            val parts = 4
            val step = span / parts
            var lo = Double.MAX_VALUE; var hi = 0.0
            for (k in 0 until parts) {
                val t0 = -span + k * step
                var p0 = Double.NaN; var p1 = Double.NaN; var q0 = 0.0; var q1 = 0.0
                for (i in 0 until n) if (tt[i] >= t0 - 0.01 && tt[i] <= t0 + step + 0.01) {
                    if (p0.isNaN()) {
                        p0 = ss[i]; q0 = tt[i]
                    }
                    p1 = ss[i]; q1 = tt[i]
                }
                if (p0.isNaN() || q1 - q0 < step * 0.5) return null
                val w = abs(p1 - p0) / (q1 - q0)
                lo = min(lo, w); hi = max(hi, w)
            }
            if (hi - lo > abs(v) * 0.22 + 2.0 * min(acc, 12.0) / step) return null
        }
        return Match(l, dir, mid, s1.coerceIn(0.0, l.length), abs(v), from)
    }

    // ------------------------------------------------------------------ on the way

    private fun goOn(f: Fix) {
        val l = on ?: return
        project(l, f.x, f.y)
        val back = (farthest - pS) * way
        val away = pD > min(70.0, max(25.0, 12.0 + 1.3 * f.acc)) || back > 40.0 + f.acc
        if (away) {
            if (offN++ == 0) offSince = f.t
            if ((offN >= 3 && f.t - offSince >= 4000L) || pD > 200.0 + f.acc) {
                // (the fixes of this ride must not start the next one)
                end()
                fixes.clear()
            }
            return
        }
        offN = 0

        // the steady ride through the last seconds: calmer than the fix itself
        var n = 0
        var sumT = 0.0; var sumS = 0.0; var sumTT = 0.0; var sumTS = 0.0
        var first = f.t
        val now = pS
        for (q in fixes) {
            if (f.t - q.t > SMOOTH_MS || q.t < since) continue
            project(l, q.x, q.y)
            if (pD > 70.0) continue
            if (n == 0) first = q.t
            val dt = (q.t - f.t) / 1000.0
            sumT += dt; sumS += pS; sumTT += dt * dt; sumTS += dt * pS
            n++
        }
        var s = now
        val den = sumTT - sumT * sumT / max(1, n)
        if (n >= 4 && f.t - first >= 5000L && den > 1e-6) {
            val v = (sumTS - sumT * sumS / n) / den
            s = (sumS - v * sumT) / n
            speed = (v * way).coerceIn(0.0, MAX_MS)
        } else {
            val r = ride
            if (r != null && f.t - r.timeMs > 5000L) speed = ((now - r.share * l.length) * way / ((f.t - r.timeMs) / 1000.0)).coerceIn(0.0, MAX_MS)
        }
        s = s.coerceIn(0.0, l.length)
        if ((s - farthest) * way > 0) farthest = s
        if (abs(s - movedS) > 15.0) {
            movedS = s; movedAt = f.t
        }
        val left = if (way > 0) l.length - s else s
        if (left < END_M || f.t - movedAt > STOOD_MS) {
            end()
            fixes.clear()
            return
        }
        publish(l, s, f.t)
    }

    /** Two lifts side by side: when the other one fits clearly better after a while, it was that one. */
    private fun compare(f: Fix) {
        val l = on ?: return
        if (offN > 0 || f.t - since < LONG_MS) return
        val own = match(l, f.t, LONG_MS) ?: return
        var best: Match? = null
        for (o in lines) {
            if (o === l || !o.near(f.x, f.y, NEAR_M)) continue
            val m = match(o, f.t, LONG_MS) ?: continue
            if (m.side + BETTER_M < own.side && (best == null || m.side < best.side)) best = m
        }
        if (best != null) start(best, f)
    }

    private fun publish(l: Line, s: Double, t: Long) {
        var i = 0
        while (i < l.cum.size - 2 && l.cum[i + 1] <= s) i++
        val seg = l.cum[i + 1] - l.cum[i]
        val part = if (seg > 1e-9) ((s - l.cum[i]) / seg).coerceIn(0.0, 1.0) else 0.0
        ride = Ride(l.lift, way, i, part.toFloat(), (s / l.length).toFloat(), speed.toFloat(), t, since, (if (way > 0) l.length - s else s).toFloat())
    }

    companion object {
        private const val M_PER_DEG = 111_195.0
        /** A lift shorter than this is over before it is recognised. */
        private const val MIN_LENGTH_M = 120.0
        private const val UNKNOWN_ACC_M = 25.0
        /** Worse fixes say nothing about which cable one hangs on. */
        private const val MAX_ACC_M = 65.0
        private const val NEAR_M = 60.0
        private const val FAR_M = 75.0
        private const val SHORT_MS = 20_000L
        private const val MIDDLE_MS = 40_000L
        private const val LONG_MS = 75_000L
        private const val KEEP_MS = 80_000L
        private const val TRY_EVERY_MS = 2000L
        private const val SMOOTH_MS = 12_000L
        /** From a slow drag lift to a fast cable car, m/s along the ground. (Slower than that is somebody walking up.) */
        private const val MIN_MS = 1.5
        private const val MAX_MS = 13.0
        /** This close to the end of the cable one is in the station. */
        private const val END_M = 15.0
        /** Nobody hangs in one place for this long: he got off at a station on the way. */
        private const val STOOD_MS = 12 * 60_000L
        private const val STANDS_MS = 5 * 60_000L
        private const val HOLE_MS = 10 * 60_000L
        private const val BETTER_M = 6.0
    }
}
