package app.skiin.core.day

import app.skiin.core.Rules
import app.skiin.core.sitedoc.Heights
import app.skiin.core.sitedoc.Lift
import app.skiin.core.sitedoc.Run
import app.skiin.core.sitedoc.SiteDoc
import java.util.PriorityQueue
import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.hypot

/**
 * A lift line of the day network, valley station first. One per lift (its sections joined), and one per
 * section when a lift has a middle station.
 */
internal class NetLift(
    val lift: Lift,
    val x: DoubleArray,
    val y: DoubleArray,
    val bottomH: Double,
    val topH: Double,
    /** The whole lift, not one section of it. */
    val whole: Boolean,
) {
    val id: String get() = lift.id
    val cum = DoubleArray(x.size).also { for (i in 1 until x.size) it[i] = it[i - 1] + hypot(x[i] - x[i - 1], y[i] - y[i - 1]) }
    val lengthM: Double get() = cum[cum.size - 1]
    val riseM: Double get() = topH - bottomH
    /** Spec "רכבל סגור": only these are ridden down. */
    val closed: Boolean get() = lift.liftKind in CLOSED
    /** Spec "רכבל שטוח": never completed from the altitude. */
    val flat: Boolean get() = riseM < Rules.DAY_FLAT_LIFT_M
    /** The map has no ride times yet, so the ride is as long as the line at the pace of its kind. */
    val rideMs: Long get() = (lengthM / (if (lift.liftKind in SLOW) Rules.DRAG_LIFT_MPS else Rules.LIFT_MPS) * 1000).toLong()

    /** Metres from the valley station of the foot of the last [distance] call. */
    var along = 0.0
        private set
    private var seg = 0

    /** Distance of a place from the line; sets [along]. Not thread-safe. */
    fun distance(e: Double, n: Double): Double {
        var best = Double.MAX_VALUE
        for (i in 0 until x.size - 1) {
            val dx = x[i + 1] - x[i]
            val dy = y[i + 1] - y[i]
            val l2 = dx * dx + dy * dy
            val u = if (l2 > 1e-9) (((e - x[i]) * dx + (n - y[i]) * dy) / l2).coerceIn(0.0, 1.0) else 0.0
            val d = hypot(x[i] + dx * u - e, y[i] + dy * u - n)
            if (d < best) {
                best = d; seg = i; along = cum[i] + (cum[i + 1] - cum[i]) * u
            }
        }
        return best
    }

    /** Degrees between a direction of travel and the line going up at the foot of the last [distance] call. */
    fun offLine(dx: Double, dy: Double): Double = angle(dx, dy, x[seg + 1] - x[seg], y[seg + 1] - y[seg])

    fun eAt(s: Double): Double = at(s, x)
    fun nAt(s: Double): Double = at(s, y)

    private fun at(s: Double, v: DoubleArray): Double {
        val c = s.coerceIn(0.0, lengthM)
        var i = 0
        while (i < cum.size - 2 && cum[i + 1] < c) i++
        val span = cum[i + 1] - cum[i]
        return if (span <= 0) v[i] else v[i] + (v[i + 1] - v[i]) * (c - cum[i]) / span
    }

    fun toBottom(e: Double, n: Double): Double = hypot(e - x[0], n - y[0])
    fun toTop(e: Double, n: Double): Double = hypot(e - x[x.size - 1], n - y[y.size - 1])

    companion object {
        val CLOSED = setOf("gondola", "big", "tram", "double", "funicular")
        val SLOW = setOf("drag", "carpet")
        const val ZIP = "zip"

        fun angle(ax: Double, ay: Double, bx: Double, by: Double): Double {
            val la = hypot(ax, ay)
            val lb = hypot(bx, by)
            if (la < 1e-9 || lb < 1e-9) return 0.0
            return Math.toDegrees(Math.acos(((ax * bx + ay * by) / (la * lb)).coerceIn(-1.0, 1.0)))
        }
    }
}

/** A place where a way through the runs may start or end: a node and the metres to get to it. */
internal class Seed(val node: Int, val cost: Double)

/** A run line near a position. */
internal class Snap(val run: Int, val line: Int, val node: Int, val dist: Double)

/** A way down through the runs: its line (the two end places included), and what else would have been possible. */
internal class Way(
    val x: DoubleArray,
    val y: DoubleArray,
    val h: DoubleArray,
    /** Index into [DayNet.runs] under every vertex, -1 off the runs (the two ends). */
    val run: IntArray,
    /** Another way that also fits leaves this one by more than [Rules.DAY_SECOND_PATH_M]. */
    val second: Boolean,
    /** Another run lies all along beside this way: which of them it was cannot be told. */
    val runUnsure: Boolean,
) {
    val cum = DoubleArray(x.size).also { for (i in 1 until x.size) it[i] = it[i - 1] + hypot(x[i] - x[i - 1], y[i] - y[i - 1]) }
    val lengthM: Double get() = cum[cum.size - 1]
}

/**
 * The runs and lifts of a site as a network for reading a day: a node every [Rules.DAY_NODE_STEP_M] along
 * each run, travelled downhill by the heights of the map (nearly flat stretches both ways), with a crossing
 * where two runs come close. Immutable after the constructor; the lifts' [NetLift.distance] is not thread-safe.
 */
internal class DayNet(val site: SiteDoc, val heights: Heights) {
    val runs: List<Run> = site.runs
    /** One line per lift, for following a ride. */
    val lifts: List<NetLift>
    /** Every stretch between two stations that can be ridden: whole lifts and their sections. */
    val rides: List<NetLift>

    val size: Int
    val nx: DoubleArray
    val ny: DoubleArray
    val nh: DoubleArray
    val nodeRun: IntArray
    private val nodeLine: IntArray
    private val head: IntArray
    private val eTo: IntArray
    private val eLen: DoubleArray
    private val rHead: IntArray
    private val rTo: IntArray
    private val rLen: DoubleArray
    private val cells = HashMap<Long, IntArray>()

    init {
        // ---- lifts
        val whole = ArrayList<NetLift>()
        val all = ArrayList<NetLift>()
        for (f in site.lifts) {
            if (f.liftKind == NetLift.ZIP) continue
            val parts = f.lines.map { l -> Pair(DoubleArray(l.size) { l.xy[it * 2].toDouble() }, DoubleArray(l.size) { l.xy[it * 2 + 1].toDouble() }) }
            val joined = chain(parts)
            if (joined != null) {
                val w = lift(f, joined.first, joined.second, true)
                whole.add(w); all.add(w)
                if (parts.size > 1) for (p in parts) all.add(lift(f, p.first, p.second, false))
            } else for (p in parts) lift(f, p.first, p.second, true).let { whole.add(it); all.add(it) }
        }
        lifts = whole
        rides = all

        // ---- runs: resampled, tied along the line
        val xs = ArrayList<Double>()
        val ys = ArrayList<Double>()
        val rs = ArrayList<Int>()
        val ls = ArrayList<Int>()
        val from = ArrayList<Int>()
        val to = ArrayList<Int>()
        val len = ArrayList<Double>()
        var lineCount = 0
        val lineFirst = ArrayList<Int>()
        for ((ri, r) in runs.withIndex()) for (l in r.lines) {
            lineFirst.add(xs.size)
            for (i in 0 until l.size) {
                val px = l.xy[i * 2].toDouble()
                val py = l.xy[i * 2 + 1].toDouble()
                if (i > 0) {
                    val qx = xs[xs.size - 1]
                    val qy = ys[ys.size - 1]
                    val parts = maxOf(1, Math.ceil(hypot(px - qx, py - qy) / Rules.DAY_NODE_STEP_M).toInt())
                    for (k in 1 until parts) {
                        xs.add(qx + (px - qx) * k / parts); ys.add(qy + (py - qy) * k / parts); rs.add(ri); ls.add(lineCount)
                    }
                }
                xs.add(px); ys.add(py); rs.add(ri); ls.add(lineCount)
            }
            lineCount++
        }
        lineFirst.add(xs.size)
        size = xs.size
        nx = DoubleArray(size) { xs[it] }
        ny = DoubleArray(size) { ys[it] }
        nh = DoubleArray(size) { heights.at(nx[it], ny[it]).toDouble() }
        nodeRun = IntArray(size) { rs[it] }
        nodeLine = IntArray(size) { ls[it] }
        for (l in 0 until lineCount) {
            val first = lineFirst[l]
            val end = lineFirst[l + 1]
            // which way is down: from the higher end to the lower one
            val forward = nh[first] >= nh[end - 1]
            for (i in first until end - 1) {
                val d = hypot(nx[i + 1] - nx[i], ny[i + 1] - ny[i])
                val a = if (forward) i else i + 1
                val b = if (forward) i + 1 else i
                from.add(a); to.add(b); len.add(d)
                // against the run only where it is nearly flat
                if (nh[a] - nh[b] < d * Rules.DAY_FLAT_SLOPE) {
                    from.add(b); to.add(a); len.add(d)
                }
            }
        }
        // ---- where two lines come close one changes from one to the other
        val grid = HashMap<Long, ArrayList<Int>>()
        for (i in 0 until size) grid.getOrPut(key(cell(nx[i]), cell(ny[i]))) { ArrayList() }.add(i)
        for ((k, v) in grid) cells[k] = v.toIntArray()
        val nearest = HashMap<Int, Int>()
        for (i in 0 until size) {
            nearest.clear()
            val cx = cell(nx[i])
            val cy = cell(ny[i])
            for (yy in cy - 1..cy + 1) for (xx in cx - 1..cx + 1) for (j in cells[key(xx, yy)] ?: continue) {
                if (nodeLine[j] == nodeLine[i]) continue
                val d = hypot(nx[j] - nx[i], ny[j] - ny[i])
                if (d > Rules.DAY_JOIN_RUN_M || nh[j] - nh[i] > Rules.DAY_JOIN_UP_M) continue
                val old = nearest[nodeLine[j]]
                if (old == null || hypot(nx[old] - nx[i], ny[old] - ny[i]) > d) nearest[nodeLine[j]] = j
            }
            for (j in nearest.values) {
                from.add(i); to.add(j); len.add(hypot(nx[j] - nx[i], ny[j] - ny[i]))
            }
        }
        val m = from.size
        head = IntArray(size + 1); eTo = IntArray(m); eLen = DoubleArray(m)
        rHead = IntArray(size + 1); rTo = IntArray(m); rLen = DoubleArray(m)
        for (i in 0 until m) {
            head[from[i] + 1]++; rHead[to[i] + 1]++
        }
        for (i in 0 until size) {
            head[i + 1] += head[i]; rHead[i + 1] += rHead[i]
        }
        val at = head.copyOf()
        val rat = rHead.copyOf()
        for (i in 0 until m) {
            val p = at[from[i]]++
            eTo[p] = to[i]; eLen[p] = len[i]
            val q = rat[to[i]]++
            rTo[q] = from[i]; rLen[q] = len[i]
        }
    }

    private fun lift(f: Lift, x: DoubleArray, y: DoubleArray, whole: Boolean): NetLift {
        val h0 = heights.at(x[0], y[0]).toDouble()
        val h1 = heights.at(x[x.size - 1], y[y.size - 1]).toDouble()
        return if (h0 <= h1) NetLift(f, x, y, h0, h1, whole) else NetLift(f, x.reversedArray(), y.reversedArray(), h1, h0, whole)
    }

    /** The sections of a lift as one line, or null when they do not meet end to end. */
    private fun chain(parts: List<Pair<DoubleArray, DoubleArray>>): Pair<DoubleArray, DoubleArray>? {
        var x = parts[0].first
        var y = parts[0].second
        for (k in 1 until parts.size) {
            val px = parts[k].first
            val py = parts[k].second
            val n = x.size - 1
            val m = px.size - 1
            when {
                hypot(x[n] - px[0], y[n] - py[0]) < Rules.DAY_LIFT_SECTIONS_MEET_M -> { x += px; y += py }
                hypot(x[n] - px[m], y[n] - py[m]) < Rules.DAY_LIFT_SECTIONS_MEET_M -> { x += px.reversedArray(); y += py.reversedArray() }
                hypot(x[0] - px[m], y[0] - py[m]) < Rules.DAY_LIFT_SECTIONS_MEET_M -> { x = px + x; y = py + y }
                hypot(x[0] - px[0], y[0] - py[0]) < Rules.DAY_LIFT_SECTIONS_MEET_M -> { x = px.reversedArray() + x; y = py.reversedArray() + y }
                else -> return null
            }
        }
        return Pair(x, y)
    }

    // ------------------------------------------------------------------ what is near a place

    /** The run lines within [maxM] of a place, nearest first, one entry per line. */
    fun near(e: Double, n: Double, maxM: Double): List<Snap> {
        val reach = (maxM / CELL).toInt() + 1
        val cx = cell(e)
        val cy = cell(n)
        var out: ArrayList<Snap>? = null
        for (yy in cy - reach..cy + reach) for (xx in cx - reach..cx + reach) for (j in cells[key(xx, yy)] ?: continue) {
            var d = hypot(nx[j] - e, ny[j] - n)
            if (d > maxM + Rules.DAY_NODE_STEP_M) continue
            if (j + 1 < size && nodeLine[j + 1] == nodeLine[j]) d = minOf(d, toSegment(e, n, j, j + 1))
            if (j > 0 && nodeLine[j - 1] == nodeLine[j]) d = minOf(d, toSegment(e, n, j - 1, j))
            if (d > maxM) continue
            val list = out ?: ArrayList<Snap>().also { out = it }
            val k = list.indexOfFirst { it.line == nodeLine[j] }
            if (k < 0) list.add(Snap(nodeRun[j], nodeLine[j], j, d))
            else if (hypot(nx[list[k].node] - e, ny[list[k].node] - n) > hypot(nx[j] - e, ny[j] - n)) list[k] = Snap(nodeRun[j], nodeLine[j], j, minOf(d, list[k].dist))
            else if (d < list[k].dist) list[k] = Snap(list[k].run, list[k].line, list[k].node, d)
        }
        return out?.also { it.sortBy { s -> s.dist } } ?: emptyList()
    }

    fun runDistance(e: Double, n: Double, maxM: Double): Double = near(e, n, maxM).firstOrNull()?.dist ?: Double.MAX_VALUE

    /** Distance to the nearest station of any lift. */
    fun stationDistance(e: Double, n: Double): Double {
        var best = Double.MAX_VALUE
        for (l in rides) best = minOf(best, l.toBottom(e, n), l.toTop(e, n))
        return best
    }

    fun liftDistance(e: Double, n: Double): Double {
        var best = Double.MAX_VALUE
        for (l in lifts) best = minOf(best, l.distance(e, n))
        return best
    }

    /** Downhill direction of a run line at a node (towards the lower end of the line), as a vector. */
    fun downAt(node: Int, out: DoubleArray) {
        var a = node
        var b = node
        if (node + 1 < size && nodeLine[node + 1] == nodeLine[node]) b = node + 1
        if (node > 0 && nodeLine[node - 1] == nodeLine[node]) a = node - 1
        var first = node
        while (first > 0 && nodeLine[first - 1] == nodeLine[node]) first--
        var last = node
        while (last + 1 < size && nodeLine[last + 1] == nodeLine[node]) last++
        val sign = if (nh[first] >= nh[last]) 1.0 else -1.0
        out[0] = (nx[b] - nx[a]) * sign; out[1] = (ny[b] - ny[a]) * sign
        // (how steep it is here: against the run is allowed only where it is nearly flat)
        val d = hypot(nx[b] - nx[a], ny[b] - ny[a])
        out[2] = if (d > 0) abs(nh[a] - nh[b]) / d else 0.0
    }

    private fun toSegment(e: Double, n: Double, a: Int, b: Int): Double {
        val dx = nx[b] - nx[a]
        val dy = ny[b] - ny[a]
        val l2 = dx * dx + dy * dy
        val u = if (l2 > 1e-9) (((e - nx[a]) * dx + (n - ny[a]) * dy) / l2).coerceIn(0.0, 1.0) else 0.0
        return hypot(nx[a] + dx * u - e, ny[a] + dy * u - n)
    }

    /** Where a way may start or end for a position: the nearest node of every run line within [maxM]. */
    fun seeds(e: Double, n: Double, maxM: Double): List<Seed> = near(e, n, maxM).map { Seed(it.node, hypot(nx[it.node] - e, ny[it.node] - n)) }

    // ------------------------------------------------------------------ ways

    /**
     * The shortest way down the runs from one place to another, at most [maxM] long, and whether another way
     * that is also at most [maxM] long leaves it by more than [Rules.DAY_SECOND_PATH_M]. With [onlyRun] the
     * way stays on that run. Null when there is no way.
     */
    fun way(e0: Double, n0: Double, from: List<Seed>, e1: Double, n1: Double, to: List<Seed>, maxM: Double, onlyRun: Int = -1): Way? {
        if (from.isEmpty() || to.isEmpty()) return null
        val dS = DoubleArray(size) { Double.MAX_VALUE }
        val prev = IntArray(size) { -1 }
        spread(from, head, eTo, eLen, dS, prev, maxM, onlyRun)
        var best = -1
        var bestCost = maxM
        for (s in to) if (dS[s.node] < Double.MAX_VALUE && dS[s.node] + s.cost <= bestCost) {
            best = s.node; bestCost = dS[s.node] + s.cost
        }
        if (best < 0) return null
        val nodes = ArrayList<Int>()
        var k = best
        while (k >= 0) {
            nodes.add(k); k = prev[k]
        }
        nodes.reverse()
        val m = nodes.size + 2
        val x = DoubleArray(m)
        val y = DoubleArray(m)
        val h = DoubleArray(m)
        val run = IntArray(m) { -1 }
        x[0] = e0; y[0] = n0; x[m - 1] = e1; y[m - 1] = n1
        for (i in nodes.indices) {
            x[i + 1] = nx[nodes[i]]; y[i + 1] = ny[nodes[i]]; h[i + 1] = nh[nodes[i]]; run[i + 1] = nodeRun[nodes[i]]
        }
        h[0] = heights.at(e0, n0).toDouble(); h[m - 1] = heights.at(e1, n1).toDouble()

        // ---- is there another way
        val dT = DoubleArray(size) { Double.MAX_VALUE }
        spread(to, rHead, rTo, rLen, dT, null, maxM, onlyRun)
        var second = false
        val onWay = HashSet<Int>()
        for (i in nodes) onWay.add(nodeRun[i])
        val beside = HashMap<Int, Int>()
        for (v in 0 until size) {
            if (dS[v] == Double.MAX_VALUE || dT[v] == Double.MAX_VALUE || dS[v] + dT[v] > maxM) continue
            var d = Double.MAX_VALUE
            for (i in 0 until m - 1) {
                val dx = x[i + 1] - x[i]
                val dy = y[i + 1] - y[i]
                val l2 = dx * dx + dy * dy
                val u = if (l2 > 1e-9) (((nx[v] - x[i]) * dx + (ny[v] - y[i]) * dy) / l2).coerceIn(0.0, 1.0) else 0.0
                d = minOf(d, hypot(x[i] + dx * u - nx[v], y[i] + dy * u - ny[v]))
                if (d < 1.0) break
            }
            if (d > Rules.DAY_SECOND_PATH_M) {
                second = true; break
            }
            if (nodeRun[v] !in onWay) beside[nodeRun[v]] = (beside[nodeRun[v]] ?: 0) + 1
        }
        val unsure = beside.values.any { it * Rules.DAY_NODE_STEP_M >= Rules.DAY_BESIDE_RUN_M }
        return Way(x, y, h, run, second, unsure)
    }

    private fun spread(seeds: List<Seed>, head: IntArray, to: IntArray, len: DoubleArray, dist: DoubleArray, prev: IntArray?, maxM: Double, onlyRun: Int) {
        val q = PriorityQueue<Long>()
        for (s in seeds) if (s.cost < dist[s.node] && (onlyRun < 0 || nodeRun[s.node] == onlyRun)) {
            dist[s.node] = s.cost; q.add(pack(s.cost, s.node))
        }
        while (q.isNotEmpty()) {
            val top = q.poll()!!
            val n = (top and 0xFFFFFFFFL).toInt()
            val c = (top ushr 32) / 16.0
            if (c > dist[n] + 0.07) continue
            for (e in head[n] until head[n + 1]) {
                val t = to[e]
                if (onlyRun >= 0 && nodeRun[t] != onlyRun) continue
                val nc = dist[n] + len[e]
                if (nc < dist[t] && nc <= maxM) {
                    dist[t] = nc
                    prev?.set(t, n)
                    q.add(pack(nc, t))
                }
            }
        }
    }

    // (cost in sixteenths of a metre in the high half, so the queue sorts by cost)
    private fun pack(c: Double, n: Int): Long = ((c * 16).toLong() shl 32) or n.toLong()

    private fun cell(v: Double): Int = floor(v / CELL).toInt()
    private fun key(cx: Int, cy: Int): Long = (cx.toLong() shl 32) or (cy.toLong() and 0xFFFFFFFFL)

    private companion object {
        /** The side of a cell of the grid that finds the nodes near a place, metres. Changes the speed only. */
        const val CELL = 40.0
    }
}
