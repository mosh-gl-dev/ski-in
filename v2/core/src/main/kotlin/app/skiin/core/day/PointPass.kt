package app.skiin.core.day

import app.skiin.core.Rules
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.max

/** A time the skier stood in one place: the positions wandered around it, the skier did not. */
internal class Stand(val t0: Long, val t1: Long, val e: Double, val n: Double, val points: Int) {
    /** A chair that stopped on the line: part of the ride, no stop and no rest. */
    var onRide = false
}

/**
 * Stages 5 and 6 of the cleanup, on the usable positions in time order: which of them no other position
 * agrees with, which need an impossible speed, which are the first seconds after the signal came back, and
 * where the skier stood.
 */
internal object PointPass {
    fun dist(a: CleanPoint, b: CleanPoint): Double = hypot(a.e - b.e, a.n - b.n)
    fun acc(p: CleanPoint): Double = p.raw.hAcc.toDouble()

    /** Spec "אישור בין שתי נקודות". */
    fun confirms(a: CleanPoint, b: CleanPoint): Boolean {
        val va = a.raw.speed
        val vb = b.raw.speed
        val v = if (va.isNaN() && vb.isNaN()) Rules.DAY_MAX_SPEED_MPS else max(if (va.isNaN()) 0f else va, if (vb.isNaN()) 0f else vb).toDouble()
        return dist(a, b) <= acc(a) + acc(b) + Rules.DAY_ACC_EXTRA_M + v * abs(b.t - a.t) / 1000.0
    }

    private fun samePlace(a: CleanPoint, b: CleanPoint): Boolean = dist(a, b) <= acc(a) + acc(b) + Rules.DAY_ACC_EXTRA_M

    /** Spec "נקודה לא מאושרת": sets [CleanPoint.confirmed]. */
    fun confirm(u: List<CleanPoint>) {
        for (i in u.indices) {
            val p = u[i]
            var ok = (i > 0 && samePlace(p, u[i - 1])) || (i + 1 < u.size && samePlace(p, u[i + 1]))
            var j = i - 1
            while (!ok && j >= 0 && p.t - u[j].t <= Rules.DAY_CONFIRM_MS) ok = confirms(u[j--], p)
            j = i + 1
            while (!ok && j < u.size && u[j].t - p.t <= Rules.DAY_CONFIRM_MS) ok = confirms(p, u[j++])
            p.confirmed = ok
        }
    }

    /** The speed check between two usable positions; [before] is the speed the skier had coming into [a], or NaN. */
    private fun fails(a: CleanPoint, b: CleanPoint, before: Double): Boolean {
        val dtMs = b.t - a.t
        if (dtMs <= 0 || dtMs > Rules.DAY_SPEED_CHECK_MAX_MS) return false
        val d = dist(a, b)
        // (a distance the reported accuracy explains is no jump)
        if (d <= Rules.DAY_JUMP_ACC_FACTOR * (acc(a) + acc(b)) + Rules.DAY_ACC_EXTRA_M) return false
        val v = d / (dtMs / 1000.0)
        val tooFast = v > Rules.DAY_MAX_SPEED_MPS
        val tooSudden = !before.isNaN() && dtMs <= Rules.DAY_ACCEL_MAX_DT_MS && v > Rules.DAY_ACCEL_MIN_SPEED_MPS &&
            (v - before) / (dtMs / 1000.0) > Rules.DAY_MAX_ACCEL_MPS2
        if (!tooFast && !tooSudden) return false
        // real fast skiing is never taken out: the receiver's own speed says the same
        val own = b.raw.speed
        if (!own.isNaN() && abs(own - v) <= max(Rules.DAY_SPEED_MATCH_MPS, v * Rules.DAY_SPEED_MATCH_SHARE)) return false
        return true
    }

    private fun agree(f: List<CleanPoint>): Boolean {
        for (i in 1 until f.size) if (!confirms(f[i - 1], f[i])) return false
        return true
    }

    /** Spec "כללים לקפיצות": marks [Mark.JUMP]. Returns how many positions the speed check itself took out. */
    fun jumps(u: List<CleanPoint>): Int {
        var bySpeed = 0
        var old: CleanPoint? = null
        var before = Double.NaN
        val failed = ArrayList<CleanPoint>()
        fun drop() {
            for (f in failed) f.mark = Mark.JUMP
            bySpeed += failed.size
            failed.clear()
        }
        for (p in u) {
            val o = old
            if (o == null) {
                old = p; continue
            }
            if (p.t - o.t > Rules.DAY_SPEED_CHECK_MAX_MS) {
                // too long ago to check a speed: the marked ones stay only when this one agrees with them
                if (failed.isNotEmpty() && !(agree(failed) && confirms(failed.last(), p))) drop()
                failed.clear()
                old = p; before = Double.NaN
            } else if (fails(o, p, before)) {
                failed.add(p)
                val newPlace = agree(failed) && (failed.size >= Rules.DAY_NEW_PLACE_POINTS ||
                    (failed.size >= Rules.DAY_NEW_PLACE_FEW_POINTS && p.t - failed[0].t >= Rules.DAY_NEW_PLACE_FEW_MS))
                if (newPlace) {
                    // the phone really is somewhere else: they stay, and between the two places is a gap
                    failed.clear()
                    old = p; before = Double.NaN
                } else if (failed.size > Rules.DAY_JUMP_MAX_POINTS && !agree(failed)) drop()
            } else {
                drop()
                val dt = (p.t - o.t) / 1000.0
                before = if (dt > 0 && dt <= Rules.DAY_ACCEL_MAX_DT_MS / 1000.0) dist(o, p) / dt else Double.NaN
                old = p
            }
        }
        if (failed.size < 2 || !agree(failed)) drop()

        // ---- out and back: the way through one to four points is far longer than the direct one
        val v = u.filter { it.mark == Mark.NONE }
        var i = 0
        while (i < v.size - 2) {
            var hit = 0
            for (k in 1..Rules.DAY_JUMP_MAX_POINTS) {
                val b = i + k + 1
                if (b >= v.size || v[b].t - v[i].t > Rules.DAY_SPEED_CHECK_MAX_MS) break
                val direct = dist(v[i], v[b])
                var via = 0.0
                for (q in i until b) via += dist(v[q], v[q + 1])
                if (via > Rules.DAY_TRIANGLE_RATIO * direct &&
                    via - direct > Rules.DAY_JUMP_ACC_FACTOR * (acc(v[i]) + acc(v[b])) + Rules.DAY_ACC_EXTRA_M && !fails(v[i], v[b], Double.NaN)
                ) {
                    // (only a point that really leaves the two around it, not the wander of a stand)
                    var far = false
                    for (q in i + 1 until b) if (dist(v[q], v[i]) > Rules.DAY_JUMP_ACC_FACTOR * (acc(v[q]) + acc(v[i])) + Rules.DAY_ACC_EXTRA_M) far = true
                    if (far) {
                        hit = k; break
                    }
                }
            }
            for (q in i + 1..i + hit) v[q].mark = Mark.JUMP
            i += hit + 1
        }
        return bySpeed
    }

    /** Spec "קפיצת מדרגה אחרי חזרת אות": marks [Mark.SETTLING] on the first seconds after 30 s without a position. */
    fun settle(u: List<CleanPoint>) {
        val g = u.filter { it.mark == Mark.NONE }
        var i = 1
        while (i < g.size) {
            if (g[i].t - g[i - 1].t < Rules.DAY_SETTLE_AFTER_MS || samePlace(g[i], g[i - 1])) {
                i++; continue
            }
            var end = i
            while (end + 1 < g.size && g[end + 1].t - g[end].t <= Rules.DAY_MEASURED_GAP_MS) end++
            val back = g[i].t
            if (g[end].t - back >= Rules.DAY_SETTLE_MS) {
                var j = i
                while (j < end && g[j].t - back < Rules.DAY_SETTLE_MS) g[j++].mark = Mark.SETTLING
            } else {
                // a short burst: its last point is the end of the gap (a burst of one stays as it is)
                for (j in i until end) g[j].mark = Mark.SETTLING
            }
            i = end + 1
        }
    }

    /**
     * Spec "כללים לסחיפה בזמן עמידה": finds the stands, marks their points [Mark.STANDING] and puts them all
     * at the place of the stand. A point outside a stand that no second point followed is evidence only.
     */
    fun stands(u: List<CleanPoint>, moving: Spans): List<Stand> {
        val g = u.filter { it.mark == Mark.NONE }
        val out = ArrayList<Stand>()
        var i = 0
        val members = ArrayList<CleanPoint>()
        val outside = ArrayList<CleanPoint>()
        while (i < g.size) {
            members.clear(); outside.clear()
            members.add(g[i])
            var cx = g[i].e
            var cy = g[i].n
            var entered = false
            var endT = -1L
            var lastIn = i
            var pending: CleanPoint? = null
            var j = i + 1
            while (j < g.size) {
                val p = g[j]
                val last = members[members.size - 1]
                val mv = moving.firstIn(last.t, p.t)
                if (mv >= 0) {
                    // the altitude says the skier left, with or without a position
                    endT = max(last.t, mv); break
                }
                val d = hypot(p.e - cx, p.n - cy)
                val limit = if (entered) max(Rules.DAY_STAND_EXIT_M, Rules.DAY_STAND_EXIT_ACC_FACTOR * acc(p)) else Rules.DAY_STAND_ENTER_M
                if (d <= limit) {
                    members.add(p); lastIn = j; pending = null
                    val size = members.size
                    if (size <= 16 || size and (size - 1) == 0 || size % 256 == 0) {
                        cx = median(members) { it.e }; cy = median(members) { it.n }
                    }
                    if (!entered && size >= Rules.DAY_STAND_MIN_POINTS && p.t - members[0].t >= Rules.DAY_STAND_ENTER_MS) {
                        val slow = dist(members[0], p) / ((p.t - members[0].t) / 1000.0) < Rules.STOP_SPEED_MPS
                        entered = slow && members.all { hypot(it.e - cx, it.n - cy) <= Rules.DAY_STAND_ENTER_M }
                    }
                } else if (!entered) break
                else if (pending != null) break
                else {
                    pending = p; outside.add(p)
                }
                j++
            }
            if (!entered) {
                i++; continue
            }
            if (pending != null && j < g.size) outside.remove(pending)   // the skier left: that one was real
            cx = median(members) { it.e }; cy = median(members) { it.n }
            for (p in members) {
                p.mark = Mark.STANDING; p.e = cx; p.n = cy
            }
            for (p in outside) p.mark = Mark.UNCONFIRMED
            out.add(Stand(members[0].t, if (endT >= 0) endT else members[members.size - 1].t, cx, cy, members.size))
            i = lastIn + 1
        }
        return out
    }

    private inline fun median(list: List<CleanPoint>, f: (CleanPoint) -> Double): Double {
        val a = DoubleArray(list.size) { f(list[it]) }
        a.sort()
        return a[a.size / 2]
    }
}

/** Sorted, separate spans of time. */
internal class Spans(private val from: LongArray, private val to: LongArray) {
    val size: Int get() = from.size
    fun from(i: Int) = from[i]
    fun to(i: Int) = to[i]

    /** The start of the first span that reaches into (t0, t1), or -1. */
    fun firstIn(t0: Long, t1: Long): Long {
        var lo = 0
        var hi = from.size
        while (lo < hi) {
            val m = (lo + hi) ushr 1
            if (to[m] <= t0) lo = m + 1 else hi = m
        }
        return if (lo < from.size && from[lo] < t1) from[lo] else -1
    }

    /** Milliseconds of the spans inside [t0, t1]. */
    fun inside(t0: Long, t1: Long): Long {
        var sum = 0L
        for (i in from.indices) {
            if (to[i] <= t0) continue
            if (from[i] >= t1) break
            sum += minOf(to[i], t1) - maxOf(from[i], t0)
        }
        return sum
    }

    companion object {
        /** Spans from pairs in any order, overlapping ones joined. */
        fun of(pairs: List<LongArray>): Spans {
            val s = pairs.filter { it[1] > it[0] }.sortedBy { it[0] }
            val a = ArrayList<Long>()
            val b = ArrayList<Long>()
            for (p in s) {
                if (a.isNotEmpty() && p[0] <= b[b.size - 1]) b[b.size - 1] = max(b[b.size - 1], p[1])
                else {
                    a.add(p[0]); b.add(p[1])
                }
            }
            return Spans(a.toLongArray(), b.toLongArray())
        }
    }
}
