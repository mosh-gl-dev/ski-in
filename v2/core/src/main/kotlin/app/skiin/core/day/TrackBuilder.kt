package app.skiin.core.day

import app.skiin.core.Rules
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.max

/** A place the clean track passes through at a known time: a good position, or a station of a ride that was read. */
internal class Anchor(val t: Long, val e: Double, val n: Double, val point: CleanPoint?) {
    val station: Boolean get() = point == null
}

/**
 * Stages 9 and 10 of the cleanup on skis: turns the places the skier was seen at into the clean track.
 * Positions up to 10 s apart are joined into a measured stretch; a longer hole is filled along the runs only
 * when one way explains it (spec "השלמת מיקומים חסרים"), and stays a gap otherwise.
 */
internal class TrackBuilder(
    private val net: DayNet,
    private val alt: AltLine,
    private val stopped: Spans,
    /** Display-only and unconfirmed positions, in time order: they can speak against a way, never for one. */
    private val evidence: List<CleanPoint>,
) {
    /** The clean track from the first anchor to the last one. */
    fun build(anchors: List<Anchor>): List<TrackPart> {
        val out = ArrayList<TrackPart>()
        val run = ArrayList<Anchor>()
        fun flush() {
            if (run.size >= 2) out.add(measured(run))
            run.clear()
        }
        for (k in anchors.indices) {
            val b = anchors[k]
            if (k > 0) {
                val a = anchors[k - 1]
                val joined = a.point != null && b.point != null &&
                    (b.t - a.t <= Rules.DAY_MEASURED_GAP_MS || (a.point.mark == Mark.STANDING && b.point.mark == Mark.STANDING && a.e == b.e && a.n == b.n))
                if (joined) {
                    run.add(b); continue
                }
                flush()
                if (b.t > a.t) out.add(fill(a, b))
            }
            if (b.point != null) run.add(b)
        }
        flush()
        return out
    }

    private fun measured(run: List<Anchor>): TrackPart {
        val m = run.size
        val t = LongArray(m) { run[it].t }
        val e = DoubleArray(m) { run[it].e }
        val n = DoubleArray(m) { run[it].n }
        val on = RunSnap.assign(net, t, e, n)
        val ids = arrayOfNulls<String>(m)
        for (i in 0 until m) if (on[i] >= 0) {
            ids[i] = net.runs[on[i]].id
            run[i].point?.let { if (it.mark == Mark.NONE) it.on = ids[i] }
        }
        // spec "צבירת מרחק נמדד": a step counts only when it is longer than the point's accuracy and than 8 m
        var len = 0.0
        var last = 0
        for (i in 1 until m) {
            val d = hypot(e[i] - e[last], n[i] - n[last])
            val acc = run[i].point?.raw?.hAcc?.toDouble() ?: 0.0
            if (d > max(Rules.DAY_MEASURED_STEP_M, acc)) {
                len += d; last = i
            }
        }
        return TrackPart(PartKind.MEASURED, null, ids, t, e, n, alts(t), len)
    }

    private fun alts(t: LongArray): DoubleArray = DoubleArray(t.size) { alt.mapAt(t[it]) }

    private fun gap(a: Anchor, b: Anchor): TrackPart =
        TrackPart(PartKind.GAP, null, emptyArray(), longArrayOf(a.t, b.t), doubleArrayOf(a.e, b.e), doubleArrayOf(a.n, b.n), alts(longArrayOf(a.t, b.t)), 0.0)

    /** The hole between two anchors: an estimated stretch when one way explains it, else a gap. */
    private fun fill(a: Anchor, b: Anchor): TrackPart {
        // (spec "שרשור" holds by the way anchors are made: an end is a measured position or a station of a ride that
        // a measured position named, so no stretch ever leans on one that was itself only worked out)
        val spanMs = b.t - a.t
        val movingS = max(1.0, (spanMs - stopped.inside(a.t, b.t)) / 1000.0)
        val drop = alt.at(a.t) - alt.at(b.t)
        downRide(a, b, drop, movingS)?.let { return it }

        val pa = a.point
        val pb = b.point
        // ---- a short hole on one run
        if (pa != null && pb != null && spanMs <= Rules.DAY_SHORT_GAP_MS) {
            val na = net.near(a.e, a.n, Rules.RUN_SNAP_M)
            val nb = net.near(b.e, b.n, Rules.RUN_SNAP_M)
            for (s in na) {
                if (nb.none { it.run == s.run }) continue
                val w = net.way(
                    a.e, a.n, net.seeds(a.e, a.n, Rules.RUN_SNAP_M), b.e, b.n, net.seeds(b.e, b.n, Rules.RUN_SNAP_M),
                    Rules.DAY_MAX_SPEED_MPS * movingS, s.run,
                ) ?: continue
                if (w.lengthM / movingS < Rules.STOP_SPEED_MPS) continue
                val slope = if (w.lengthM > 0) abs(w.h[0] - w.h[w.h.size - 1]) / w.lengthM else 0.0
                if (-drop > Rules.DAY_SHORT_GAP_RISE_M && slope >= Rules.DAY_FLAT_SLOPE) continue
                return estimated(w, a.t, b.t, false)
            }
        }
        // ---- down the runs, when there is one way only
        val hop = (a.station != b.station) && spanMs <= Rules.DAY_STATION_HOP_MS
        val seedsA = if (pa != null) net.seeds(a.e, a.n, Rules.RUN_SNAP_M) else net.seeds(a.e, a.n, Rules.DAY_RUN_END_TO_STATION_M)
        val seedsB = if (pb != null) net.seeds(b.e, b.n, Rules.RUN_SNAP_M) else net.seeds(b.e, b.n, Rules.DAY_RUN_END_TO_STATION_M)
        if (seedsA.isEmpty() || seedsB.isEmpty()) return gap(a, b)
        var way: Way? = null
        if (hop) way = net.way(a.e, a.n, seedsA, b.e, b.n, seedsB, Rules.DAY_STATION_HOP_M)?.takeIf { !it.second }
        if (way == null) {
            if (drop < Rules.DAY_SEGMENT_DOWN_M || movingS * 1000 > Rules.DAY_EST_RUN_MAX_MS) return gap(a, b)
            val w = net.way(a.e, a.n, seedsA, b.e, b.n, seedsB, minOf(Rules.DAY_EST_RUN_MAX_M, Rules.DAY_EST_RUN_MAX_SPEED_MPS * movingS)) ?: return gap(a, b)
            val mapDrop = w.h[0] - w.h[w.h.size - 1]
            if (w.second || abs(drop / alt.scale - mapDrop) > max(Rules.DAY_DROP_MATCH_M, abs(mapDrop) * Rules.DAY_DROP_MATCH_SHARE)) return gap(a, b)
            way = w
        }
        if (way.lengthM / movingS < Rules.STOP_SPEED_MPS) return gap(a, b)
        if (closedLiftFits(a, b, movingS)) return gap(a, b)
        // a position that was not good enough to build on still says where the skier was not
        for (p in evidence) {
            if (p.t <= a.t) continue
            if (p.t >= b.t) break
            val acc = p.raw.hAcc
            if (acc.isNaN()) continue
            if (distance(way, p.e, p.n) > Rules.DAY_EVIDENCE_ACC_FACTOR * acc) return gap(a, b)
        }
        return estimated(way, a.t, b.t, way.runUnsure)
    }

    private fun distance(w: Way, e: Double, n: Double): Double {
        var best = Double.MAX_VALUE
        for (i in 0 until w.x.size - 1) {
            val dx = w.x[i + 1] - w.x[i]
            val dy = w.y[i + 1] - w.y[i]
            val l2 = dx * dx + dy * dy
            val u = if (l2 > 1e-9) (((e - w.x[i]) * dx + (n - w.y[i]) * dy) / l2).coerceIn(0.0, 1.0) else 0.0
            best = minOf(best, hypot(w.x[i] + dx * u - e, w.y[i] + dy * u - n))
        }
        return best
    }

    /**
     * Spec "רכבל או מסלול": a drop whose two ends stand at the two stations of a closed lift, in the time its
     * ride takes, was the lift.
     */
    private fun downRide(a: Anchor, b: Anchor, drop: Double, movingS: Double): TrackPart? {
        if (drop < Rules.DAY_SEGMENT_UP_M) return null
        for (l in net.rides) {
            if (!l.closed || l.flat) continue
            if (l.toTop(a.e, a.n) > Rules.DAY_STATION_M || l.toBottom(b.e, b.n) > Rules.DAY_STATION_M) continue
            if (abs(drop - l.riseM) > max(Rules.DAY_DROP_MATCH_M, l.riseM * Rules.DAY_DROP_MATCH_SHARE)) continue
            val rideS = l.rideMs / 1000.0
            if (movingS < rideS * Rules.DAY_RIDE_DOWN_TIME_MIN || movingS > rideS * Rules.DAY_RIDE_DOWN_TIME_MAX) continue
            val m = l.x.size
            val x = DoubleArray(m) { l.x[m - 1 - it] }
            val y = DoubleArray(m) { l.y[m - 1 - it] }
            val frac = DoubleArray(m) { (l.lengthM - l.cum[m - 1 - it]) / l.lengthM }
            return spread(x, y, frac, null, a.t, b.t, l.id, 1.0, false)
        }
        return null
    }

    /** A closed lift that could have carried the skier down between these two places in this time. */
    private fun closedLiftFits(a: Anchor, b: Anchor, movingS: Double): Boolean {
        for (l in net.rides) {
            if (!l.closed || l.flat) continue
            if (l.toTop(a.e, a.n) > Rules.DAY_STATION_M || l.toBottom(b.e, b.n) > Rules.DAY_STATION_M) continue
            val rideS = l.rideMs / 1000.0
            if (movingS >= rideS * Rules.DAY_RIDE_TIME_MIN && movingS <= rideS * Rules.DAY_RIDE_TIME_MAX) return true
        }
        return false
    }

    private fun estimated(w: Way, t0: Long, t1: Long, unsure: Boolean): TrackPart {
        // how much of the way's own drop is done at each vertex (a way never climbs back in this count)
        val m = w.x.size
        val frac = DoubleArray(m)
        var low = w.h[0]
        for (i in 0 until m) {
            low = minOf(low, w.h[i]); frac[i] = w.h[0] - low
        }
        val total = frac[m - 1]
        if (total >= Rules.DAY_SEGMENT_DOWN_M) for (i in 0 until m) frac[i] /= total
        else for (i in 0 until m) frac[i] = if (w.lengthM > 0) w.cum[i] / w.lengthM else 1.0
        return spread(w.x, w.y, frac, w.run, t0, t1, null, Rules.DAY_TURNS_FACTOR, unsure)
    }

    /**
     * An estimated stretch along a line, with a time at every vertex: spec "איך הזמן מתחלק לאורך החלק
     * המשוער". The place is where the share [frac] of the line equals the share of the altitude change that
     * was measured so far; on a flat stretch, and with no altitude in the hole, it moves on evenly.
     */
    fun spread(x: DoubleArray, y: DoubleArray, frac: DoubleArray, run: IntArray?, t0: Long, t1: Long, liftId: String?, factor: Double, unsure: Boolean): TrackPart {
        val m = x.size
        val cum = DoubleArray(m)
        for (i in 1 until m) cum[i] = cum[i - 1] + hypot(x[i] - x[i - 1], y[i] - y[i - 1])
        val len = cum[m - 1]
        val ts = ArrayList<Long>()
        ts.add(t0)
        var k = alt.lower(t0 + 1)
        val every = max(1, (alt.lower(t1) - k) / MAX_SAMPLES)
        while (k < alt.size && alt.t[k] < t1) {
            ts.add(alt.t[k]); k += every
        }
        ts.add(t1)
        val s = DoubleArray(ts.size)
        val a0 = alt.at(t0)
        val change = alt.at(t1) - a0
        val moving = max(1L, (t1 - t0) - stopped.inside(t0, t1))
        fun even(time: Long): Double = ((time - t0) - stopped.inside(t0, time)).toDouble() / moving
        val byAlt = abs(change) >= Rules.DAY_SEGMENT_DOWN_M && ts.size > 2
        var done = 0.0
        for (i in ts.indices) {
            val f = if (byAlt) ((alt.at(ts[i]) - a0) / change).coerceIn(0.0, 1.0) else even(ts[i]).coerceIn(0.0, 1.0)
            if (f > done) done = f
            var q = 0
            while (q < m - 1 && frac[q + 1] < done) q++
            val span = frac[minOf(q + 1, m - 1)] - frac[q]
            s[i] = if (q >= m - 1) len else cum[q] + (cum[q + 1] - cum[q]) * (if (span > 1e-9) ((done - frac[q]) / span).coerceIn(0.0, 1.0) else 0.0)
            if (i > 0 && s[i] < s[i - 1]) s[i] = s[i - 1]
        }
        s[ts.size - 1] = len
        // where the altitude said nothing (a flat stretch) the place moves on evenly instead of jumping
        var i0 = 0
        while (i0 < ts.size - 1) {
            var i1 = i0 + 1
            while (i1 < ts.size - 1 && s[i1] <= s[i0] + 1.0) i1++
            if (s[i1] - s[i0] > Rules.DAY_FLAT_UNIFORM_M && i1 - i0 > 1) {
                val span = max(1e-9, even(ts[i1]) - even(ts[i0]))
                for (q in i0 + 1 until i1) s[q] = s[i0] + (s[i1] - s[i0]) * (even(ts[q]) - even(ts[i0])) / span
            }
            i0 = i1
        }
        val ot = ArrayList<Long>()
        val oe = ArrayList<Double>()
        val on = ArrayList<Double>()
        val orun = ArrayList<Int>()
        var v = 0
        fun put(time: Long, at: Double) {
            while (v < m - 2 && cum[v + 1] < at) v++
            val span = cum[v + 1] - cum[v]
            val u = if (span > 0) ((at - cum[v]) / span).coerceIn(0.0, 1.0) else 0.0
            ot.add(time); oe.add(x[v] + (x[v + 1] - x[v]) * u); on.add(y[v] + (y[v + 1] - y[v]) * u)
            orun.add(if (run == null) -1 else if (run[v] >= 0) run[v] else run[v + 1])
        }
        var next = 1
        for (i in ts.indices) {
            if (i > 0) {
                // the corners of the line between two samples, so the stretch never cuts across the map
                while (next < m - 1 && cum[next] <= s[i - 1]) next++
                while (next < m - 1 && cum[next] < s[i]) {
                    val u = (cum[next] - s[i - 1]) / (s[i] - s[i - 1])
                    put(ts[i - 1] + ((ts[i] - ts[i - 1]) * u).toLong(), cum[next])
                    next++
                }
            }
            put(ts[i], s[i])
        }
        val t = ot.toLongArray()
        val ids = Array(t.size) { i -> if (unsure || orun[i] < 0) null else net.runs[orun[i]].id }
        return TrackPart(PartKind.ESTIMATED, liftId, ids, t, oe.toDoubleArray(), on.toDoubleArray(), alts(t), len * factor, unsure)
    }

    private companion object {
        /** An estimated stretch has at most about this many timed vertices of its own. */
        const val MAX_SAMPLES = 400
    }
}
