package app.skiin.core.day

import app.skiin.core.Rules
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.max

/** A stop: a stand that positions saw, a time the altitude stood still inside a gap, or both one after the other. */
internal class Stop(val t0: Long, var t1: Long, var e: Double, var n: Double) {
    val hasPlace: Boolean get() = !e.isNaN()
}

/** A steady climb of the altitude line, and the lift it was. */
internal class Climb(val t0: Long, val t1: Long, val gainM: Double) {
    /** The stretch between two stations that was ridden; null = a lift by the altitude only, or no lift at all. */
    var lift: NetLift? = null
    /** The ride positions saw inside it, if any. */
    var ride: Ride? = null
    /** Too slow for a lift and no ride: walking up. */
    var walk = false
    /** The altitude fits the two stations of [lift]: the ride went from one to the other. */
    var full = false
}

/**
 * Stage 8 of the cleanup: the day cut by the altitude. A net climb of 25 m or a net drop of 20 m changes the
 * segment; a time the altitude stood still inside a gap is a stop without a position.
 */
internal object Segments {
    /**
     * Spec "עצירה בלי מיקום": the spans of a minute or more in which the altitude changes by less than 9 m in
     * every ten minutes (which also keeps it under 0.3 m/s over every 30 s). The few metres at the two ends
     * where the skier was still arriving or already leaving are cut off.
     */
    fun still(alt: AltLine): Spans {
        val out = ArrayList<LongArray>()
        val t = alt.t
        val a = alt.a
        var i = 0
        while (i < t.size - 1) {
            var j = i
            var w = i
            while (j + 1 < t.size) {
                // the ten minutes that end at the next sample
                while (t[j + 1] - t[w] > Rules.DAY_STILL_RANGE_MS) w++
                var lo = a[j + 1]
                var hi = lo
                for (q in w..j) {
                    if (a[q] < lo) lo = a[q]
                    if (a[q] > hi) hi = a[q]
                }
                if (hi - lo >= Rules.DAY_STILL_RANGE_M) break
                j++
            }
            if (t[j] - t[i] >= Rules.DAY_STILL_MIN_MS) {
                // the height it stood at when it came and when it left, and from where to where it really was there
                var s = i
                var e = j
                var k = i
                while (k < j && t[k + 1] - t[i] <= Rules.DAY_STILL_RANGE_MS) k++
                val first = middle(a, i, k)
                k = j
                while (k > i && t[j] - t[k - 1] <= Rules.DAY_STILL_RANGE_MS) k--
                val last = middle(a, k, j)
                while (s < e && abs(a[s] - first) > Rules.DAY_STILL_CORE_M) s++
                while (e > s && abs(a[e] - last) > Rules.DAY_STILL_CORE_M) e--
                if (t[e] - t[s] >= Rules.DAY_STILL_MIN_MS && t[e] - t[s] >= (t[j] - t[i]) * Rules.DAY_STILL_CORE_SHARE) out.add(longArrayOf(t[s], t[e]))
            }
            i = if (j > i) j else i + 1
        }
        return Spans.of(out)
    }

    /** The middle value of a[from..to]. */
    private fun middle(a: DoubleArray, from: Int, to: Int): Double {
        val w = a.copyOfRange(from, to + 1).also { it.sort() }
        return w[w.size / 2]
    }

    /** All stops of the day in time order: stands, and still spans inside gaps between good positions. */
    fun stops(good: List<CleanPoint>, stands: List<Stand>, still: Spans, dayStart: Long, dayEnd: Long): List<Stop> {
        val all = ArrayList<Stop>()
        for (s in stands) if (!s.onRide) all.add(Stop(s.t0, s.t1, s.e, s.n))
        // the gaps: more than 10 s between two good positions, and the day's two ends
        var prev = dayStart
        fun gap(from: Long, to: Long) {
            if (to - from <= Rules.DAY_MEASURED_GAP_MS) return
            for (k in 0 until still.size) {
                val a = max(still.from(k), from)
                val b = minOf(still.to(k), to)
                if (b - a >= Rules.DAY_STILL_MIN_MS) all.add(Stop(a, b, Double.NaN, Double.NaN))
            }
        }
        for (p in good) {
            gap(prev, p.t); prev = p.t
        }
        gap(prev, dayEnd)
        all.sortBy { it.t0 }
        val out = ArrayList<Stop>()
        for (s in all) {
            val last = out.lastOrNull()
            val near = last != null && s.t0 - last.t1 <= Rules.DAY_JOIN_STOPS_MS &&
                (!last.hasPlace || !s.hasPlace || hypot(last.e - s.e, last.n - s.n) <= Rules.DAY_STAND_EXIT_M)
            if (last != null && near) {
                last.t1 = max(last.t1, s.t1)
                if (!last.hasPlace) {
                    last.e = s.e; last.n = s.n
                }
            } else out.add(s)
        }
        return out
    }

    /** The steady climbs of the day by the turning points of the altitude, cut at the stops inside them. */
    fun climbs(alt: AltLine, stops: List<Stop>): List<List<Climb>> {
        val t = alt.t
        val a = alt.a
        val n = t.size
        if (n < 2) return emptyList()
        val pivots = ArrayList<Int>()
        pivots.add(0)
        var dir = 0
        var lo = 0
        var hi = 0
        var ext = 0
        for (i in 1 until n) {
            when (dir) {
                0 -> {
                    if (a[i] < a[lo]) lo = i
                    if (a[i] > a[hi]) hi = i
                    if (a[i] - a[lo] >= Rules.DAY_SEGMENT_UP_M) {
                        if (lo != 0) pivots.add(lo)
                        dir = 1; ext = i
                    } else if (a[hi] - a[i] >= Rules.DAY_SEGMENT_DOWN_M) {
                        if (hi != 0) pivots.add(hi)
                        dir = -1; ext = i
                    }
                }
                1 -> if (a[i] >= a[ext]) ext = i else if (a[ext] - a[i] >= Rules.DAY_SEGMENT_DOWN_M) {
                    pivots.add(ext); dir = -1; ext = i
                }
                else -> if (a[i] <= a[ext]) ext = i else if (a[i] - a[ext] >= Rules.DAY_SEGMENT_UP_M) {
                    pivots.add(ext); dir = 1; ext = i
                }
            }
        }
        if (dir != 0 && ext != pivots[pivots.size - 1]) pivots.add(ext)
        val out = ArrayList<List<Climb>>()
        for (k in 0 until pivots.size - 1) {
            val p0 = pivots[k]
            val p1 = pivots[k + 1]
            if (a[p1] - a[p0] < Rules.DAY_SEGMENT_UP_M) continue
            // from where it really left the bottom to where it reached the top (the queue is not the ride)
            var i0 = p1
            var i1 = p0
            while (i0 > p0 && a[i0] - a[p0] >= Rules.DAY_CLIMB_EDGE_M) i0--
            while (i1 < p1 && a[p1] - a[i1] >= Rules.DAY_CLIMB_EDGE_M) i1++
            if (i1 <= i0) continue
            val pieces = ArrayList<Climb>()
            var from = t[i0]
            for (s in stops) {
                if (s.t1 <= from || s.t0 >= t[i1]) continue
                if (s.t0 > from) pieces.add(Climb(from, s.t0, alt.at(s.t0) - alt.at(from)))
                from = minOf(s.t1, t[i1])
            }
            if (t[i1] > from) pieces.add(Climb(from, t[i1], alt.at(t[i1]) - alt.at(from)))
            // (the whole climb keeps the metres of its two turns; a piece has what lies between its ends)
            if (pieces.size == 1) out.add(listOf(Climb(t[i0], t[i1], a[p1] - a[p0])))
            else if (pieces.isNotEmpty()) out.add(pieces)
        }
        return out
    }

    /** What a climb needs to know to find its lift. */
    class Around(
        val good: List<CleanPoint>,
        val rides: List<Ride>,
        val alt: AltLine,
        val stopped: Spans,
        val net: DayNet,
        /** Tests: what was made of every climb. */
        val trace: StringBuilder? = null,
    )

    /**
     * Finds the lift of a climb from [t0] to [t1] that gained [gainM]: the ride positions saw, else the one
     * lift whose stations fit the altitude and that a confirmed position stands next to (spec "רכיבת רכבל
     * כלפי מעלה"). Returns the climb, with no lift when none or more than one fits.
     */
    fun identify(t0: Long, t1: Long, gainM: Double, x: Around): Climb {
        val c = Climb(t0, t1, gainM)
        val net = x.net
        val movingS = max(1.0, ((t1 - t0) - x.stopped.inside(t0, t1)) / 1000.0)
        // ---- a ride that positions saw
        var seen: Ride? = null
        for (r in x.rides) {
            if (!r.up || r.used || r.t1 < t0 - Rules.DAY_SHORT_GAP_MS || r.t0 > t1 + Rules.DAY_SHORT_GAP_MS) continue
            if (seen == null || r.points.size > seen.points.size) seen = r
        }
        if (seen != null) {
            c.ride = seen
            // which stations: the stretch of this lift whose height fits best, when one fits at all
            var best: NetLift? = null
            for (l in net.rides) {
                if (l.lift !== seen.lift.lift || !fitsHeight(l, c, x.alt)) continue
                if (best == null || abs(l.riseM - gainM) < abs(best.riseM - gainM)) best = l
            }
            c.lift = best ?: seen.lift
            c.full = best != null
            x.trace?.append("climb $t0..$t1 gain ${gainM.toInt()}: ride on ${seen.lift.id} with ${seen.points.size} positions, ${if (c.full) "station to station" else "a part"}\n")
            return c
        }
        // ---- no ride: by the altitude, next to a confirmed position
        val before = anchor(x, t0, -1)
        val after = anchor(x, t1, 1)
        val inside = x.good.filter { it.t > t0 && it.t < t1 && it.confirmed && it.mark == Mark.NONE }
        var found: NetLift? = null
        var many = false
        x.trace?.append("climb $t0..$t1 gain ${gainM.toInt()} in ${movingS.toInt()} s, from ${x.alt.mapAt(t0).toInt()}; before ${before?.let { (t0 - it.t) / 1000 }} s, after ${after?.let { (it.t - t1) / 1000 }} s, inside ${inside.size}:")
        if (t1 - t0 <= Rules.DAY_EST_RIDE_MAX_MS) for (l in net.rides) {
            if (l.flat || !fitsHeight(l, c, x.alt)) continue
            val rideS = l.rideMs / 1000.0
            val rate = (gainM / movingS) / (l.riseM / rideS)
            x.trace?.append(" ${l.id}(${l.bottomH.toInt()}..${l.topH.toInt()} rate ${"%.2f".format(rate)} time ${"%.2f".format(movingS / rideS)} near ${before?.let { minOf(l.toBottom(it.e, it.n), l.distance(it.e, it.n)).toInt() }}/${after?.let { minOf(l.toTop(it.e, it.n), l.distance(it.e, it.n)).toInt() }}/${inside.minOfOrNull { l.distance(it.e, it.n).toInt() }})")
            if (rate < Rules.DAY_RIDE_RATE_MIN || rate > Rules.DAY_RIDE_RATE_MAX) continue
            if (movingS < rideS * Rules.DAY_RIDE_TIME_MIN || movingS > rideS * Rules.DAY_RIDE_TIME_MAX) continue
            var next = before != null && (l.toBottom(before.e, before.n) <= Rules.DAY_STATION_M || l.distance(before.e, before.n) <= Rules.DAY_STATION_M)
            if (after != null && (l.toTop(after.e, after.n) <= Rules.DAY_STATION_M || l.distance(after.e, after.n) <= Rules.DAY_STATION_M)) next = true
            var against = false
            for (p in inside) {
                val d = l.distance(p.e, p.n)
                if (d <= Rules.DAY_STATION_M) next = true
                else if (d > Rules.DAY_STATION_M + Rules.DAY_EVIDENCE_ACC_FACTOR * PointPass.acc(p)) against = true
            }
            if (!next || against) continue
            val f = found
            if (f == null) found = l
            else if (f.lift === l.lift) {
                if (abs(l.riseM - gainM) < abs(f.riseM - gainM)) found = l
            } else many = true
        }
        if (found != null && !many) {
            c.lift = found; c.full = true
        } else if (gainM / movingS < Rules.DAY_LIFT_MIN_CLIMB_MPS) c.walk = true
        x.trace?.append(" -> ${c.lift?.id ?: if (c.walk) "walk" else if (many) "several" else "none"}\n")
        return c
    }

    private fun fitsHeight(l: NetLift, c: Climb, alt: AltLine): Boolean {
        if (abs(c.gainM - l.riseM) > max(Rules.DAY_DROP_MATCH_M, l.riseM * Rules.DAY_DROP_MATCH_SHARE)) return false
        if (!alt.levelKnown) return true
        val bottom = alt.mapAt(c.t0)
        return abs(bottom - l.bottomH) <= Rules.DAY_ALT_MATCH_M && abs(bottom + c.gainM / alt.scale - l.topH) <= Rules.DAY_ALT_MATCH_M
    }

    /**
     * The confirmed position that stands for the place at [time]: the last one before it ([side] -1) or the
     * first one after it (1), as long as the altitude did not move in between.
     */
    fun anchor(x: Around, time: Long, side: Int): CleanPoint? {
        val g = x.good
        var lo = 0
        var hi = g.size
        while (lo < hi) {
            val m = (lo + hi) ushr 1
            if (g[m].t < time) lo = m + 1 else hi = m
        }
        val slack = Rules.DAY_MEASURED_GAP_MS
        var i = if (side < 0) lo - 1 else lo
        // (a position a few seconds on the other side of the turn is as good)
        if (side < 0) while (i + 1 < g.size && g[i + 1].t <= time + slack) i++
        else while (i - 1 >= 0 && g[i - 1].t >= time - slack) i--
        while (i >= 0 && i < g.size) {
            val p = g[i]
            if (p.confirmed && p.mark != Mark.ON_LIFT) {
                val a = minOf(p.t, time)
                val b = max(p.t, time)
                val h = x.alt.at(time)
                var k = x.alt.lower(a)
                while (k < x.alt.size && x.alt.t[k] <= b) if (abs(x.alt.a[k++] - h) > Rules.DAY_ANCHOR_ALT_M) return null
                return p
            }
            i += side
        }
        return null
    }
}
