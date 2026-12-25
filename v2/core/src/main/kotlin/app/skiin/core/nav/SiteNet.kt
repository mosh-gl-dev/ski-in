package app.skiin.core.nav

import app.skiin.core.Rules
import app.skiin.core.sitedoc.Grade
import app.skiin.core.sitedoc.Lift
import app.skiin.core.sitedoc.Run
import app.skiin.core.sitedoc.SiteDoc
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.sqrt

/** One drawn line of the network: a piece of a run, or a section of a lift. Exactly one of [run] and [lift] is set. */
class NetLine(
    val index: Int,
    /** Id of the line itself (`run:4/s02`, `lift:a1/sec.1`). */
    val pieceId: String,
    val run: Run?,
    val lift: Lift?,
    xy: IntArray,
) {
    val path = Polyline(xy)

    /** Id of the run or lift the line belongs to: what a leg is made of and what a closure names. */
    val ownerId: String get() = run?.id ?: lift!!.id

    /** Travelled from the last drawn point to the first. */
    var reversed = false
        internal set

    /** Travelled both ways: a connector between runs, a lift with closed cabins. */
    var twoWay = false
        internal set

    /** Nodes of the line, in drawn order: [first]..[last]. */
    var first = 0
        internal set
    var last = 0
        internal set
}

/** One ride without getting off: one section of a lift, or several in a row through the middle stations. */
class Ride(
    val lift: Lift,
    /** The sections in the order they are ridden. */
    val lines: List<NetLine>,
    /** Ridden downwards (only a lift with closed cabins). */
    val down: Boolean,
    val fromNode: Int,
    val toNode: Int,
    val meters: Float,
    val seconds: Float,
)

/**
 * The runs and lifts of one site as a one-way network for skis: a node every [Rules.NAV_NODE_STEP_M] along
 * a run and one at each lift station; a run is skied downhill, a lift is ridden up (both ways when its cabins
 * are closed), and where lines meet or nearly meet one can cross, but not to a place that is clearly higher.
 * An object that is not open in the document is left out. Built once per document and never changed
 * afterwards, so it can be read from any thread.
 *
 * [ground] tells up from down; without it every line is travelled the way it was drawn and every crossing is allowed.
 */
class SiteNet(val doc: SiteDoc, val ground: Ground?) {
    val lines: List<NetLine>
    val rides: List<Ride>

    val size: Int
    val nodeE: FloatArray
    val nodeN: FloatArray
    /** Ground height of a node, NaN without [ground]. */
    val nodeH: FloatArray
    val nodeLine: IntArray
    /** Metres from the drawn start of the node's line. */
    val nodeAlong: FloatArray

    // edges, sorted by their first node: those of node i are head[i] until head[i + 1]
    val head: IntArray
    val edgeTo: IntArray
    val edgeKind: ByteArray
    /** SKI: index in [lines]. RIDE: index in [rides]. JOIN: -1. */
    val edgeRef: IntArray
    val edgeM: FloatArray
    val edgeCount: Int get() = edgeTo.size

    private val cell = Rules.NAV_JOIN_STATION_M
    private val grid = HashMap<Long, IntArray>()

    init {
        val ls = ArrayList<NetLine>()
        for (r in doc.runs) if (r.open) for (l in r.lines) ls.add(NetLine(ls.size, l.id, r, null, l.xy))
        for (f in doc.lifts) if (f.open && f.liftKind != ZIP) for (l in f.lines) ls.add(NetLine(ls.size, l.id, null, f, l.xy))
        lines = ls

        // ---- nodes
        var n = 0
        val steps = IntArray(ls.size)
        for (l in ls) {
            steps[l.index] = if (l.lift != null) 2 else max(2, ceil(l.path.length / Rules.NAV_NODE_STEP_M).toInt() + 1)
            n += steps[l.index]
        }
        size = n
        nodeE = FloatArray(n); nodeN = FloatArray(n); nodeH = FloatArray(n); nodeLine = IntArray(n); nodeAlong = FloatArray(n)
        var at = 0
        val p = FloatArray(2)
        for (l in ls) {
            l.first = at
            val m = steps[l.index]
            for (i in 0 until m) {
                val s = l.path.length * i / (m - 1)
                l.path.at(s, p)
                nodeE[at] = p[0]; nodeN[at] = p[1]
                nodeH[at] = ground?.heightM(p[0], p[1]) ?: Float.NaN
                nodeLine[at] = l.index; nodeAlong[at] = s
                at++
            }
            l.last = at - 1
            val rise = if (ground == null) 0f else nodeH[l.last] - nodeH[l.first]
            if (l.lift != null) {
                l.twoWay = l.lift.liftKind in TWO_WAY
                l.reversed = rise < -Rules.NAV_LIFT_WRONG_WAY_M
            } else {
                l.reversed = rise > Rules.NAV_RUN_WRONG_WAY_M
                // a connector is crossed both ways only while it is nearly level; a steep one is a run like any other
                l.twoWay = l.run!!.grade == Grade.LINK && !(abs(rise) > Rules.NAV_RUN_WRONG_WAY_M)
            }
        }
        index()

        // ---- edges
        val b = EdgeList()
        for (l in ls) if (l.run != null) {
            for (i in l.first until l.last) {
                val m = nodeAlong[i + 1] - nodeAlong[i]
                if (l.twoWay || !l.reversed) b.add(i, i + 1, SKI, l.index, m)
                if (l.twoWay || l.reversed) b.add(i + 1, i, SKI, l.index, m)
            }
        }
        val rs = ArrayList<Ride>()
        for (f in doc.lifts) {
            val secs = ls.filter { it.lift === f }
            if (secs.isEmpty()) continue
            val up = if (ground == null) secs else secs.sortedBy { nodeH[bottom(it)] }
            var i = 0
            while (i < up.size) {
                // the sections that follow one another through middle stations
                var j = i
                while (j + 1 < up.size && flat(top(up[j]), bottom(up[j + 1])) <= Rules.NAV_JOIN_RUN_M) j++
                for (a in i..j) for (c in a..j) {
                    val part = up.subList(a, c + 1)
                    val m = part.sumOf { it.path.length.toDouble() }.toFloat()
                    val sec = (m / if (f.liftKind in SLOW) Rules.DRAG_LIFT_MPS else Rules.LIFT_MPS).toFloat()
                    b.add(bottom(up[a]), top(up[c]), RIDE, rs.size, m)
                    rs.add(Ride(f, part, false, bottom(up[a]), top(up[c]), m, sec))
                    if (f.liftKind in TWO_WAY) {
                        b.add(top(up[c]), bottom(up[a]), RIDE, rs.size, m)
                        rs.add(Ride(f, part.reversed(), true, top(up[c]), bottom(up[a]), m, sec))
                    }
                }
                i = j + 1
            }
        }
        rides = rs
        joins(b)

        head = IntArray(size + 1)
        for (i in 0 until b.count) head[b.from[i] + 1]++
        for (i in 0 until size) head[i + 1] += head[i]
        edgeTo = IntArray(b.count); edgeKind = ByteArray(b.count); edgeRef = IntArray(b.count); edgeM = FloatArray(b.count)
        val put = head.copyOf()
        for (i in 0 until b.count) {
            val o = put[b.from[i]]++
            edgeTo[o] = b.to[i]; edgeKind[o] = b.kind[i]; edgeRef[o] = b.ref[i]; edgeM[o] = b.m[i]
        }
    }

    /** The station node where a lift section is boarded to go up, and the one at its upper end. */
    fun bottom(l: NetLine): Int = if (l.reversed) l.last else l.first
    fun top(l: NetLine): Int = if (l.reversed) l.first else l.last

    /** Metres between two nodes on the map. */
    fun flat(a: Int, b: Int): Float = dist(nodeE[a], nodeN[a], nodeE[b], nodeN[b])

    /** The lowest station of a lift, where one gets on to ride it up; -1 when the lift is not in the network. */
    fun liftBottom(liftId: String): Int {
        val secs = lines.filter { it.lift?.id == liftId }
        if (secs.isEmpty()) return -1
        return if (ground == null) bottom(secs.first()) else secs.map { bottom(it) }.minByOrNull { nodeH[it] }!!
    }

    /** The node nearest to a point, or -1 when none is within [reachM]. */
    fun nearest(e: Float, n: Float, reachM: Float): Int {
        var best = -1
        var bestD = reachM
        around(e, n, reachM) { i ->
            val d = dist(e, n, nodeE[i], nodeN[i])
            if (d <= bestD) {
                bestD = d; best = i
            }
        }
        return best
    }

    /** Every node within [reachM] of a point. */
    fun within(e: Float, n: Float, reachM: Float): List<Int> {
        val out = ArrayList<Int>()
        around(e, n, reachM) { i -> if (dist(e, n, nodeE[i], nodeN[i]) <= reachM) out.add(i) }
        return out
    }

    private fun key(x: Int, y: Int): Long = (x.toLong() shl 32) or (y.toLong() and 0xffffffffL)
    private fun c(v: Float): Int = floor(v / cell).toInt()

    private fun index() {
        val fill = HashMap<Long, ArrayList<Int>>()
        for (i in 0 until size) fill.getOrPut(key(c(nodeE[i]), c(nodeN[i]))) { ArrayList() }.add(i)
        for ((k, v) in fill) grid[k] = v.toIntArray()
    }

    private inline fun around(e: Float, n: Float, reachM: Float, f: (Int) -> Unit) {
        for (x in c(e - reachM)..c(e + reachM)) for (y in c(n - reachM)..c(n + reachM)) {
            val arr = grid[key(x, y)] ?: continue
            for (i in arr) f(i)
        }
    }

    /**
     * Where one crosses from a line to another: between every node and the nearest node of each line that comes
     * close, in each direction that does not climb more than [Rules.NAV_JOIN_MAX_RISE_M].
     */
    private fun joins(b: EdgeList) {
        val bestD = FloatArray(lines.size) { Float.MAX_VALUE }
        val bestN = IntArray(lines.size)
        val touched = IntArray(lines.size)
        val made = HashSet<Long>()
        for (i in 0 until size) {
            val mine = lines[nodeLine[i]]
            var t = 0
            around(nodeE[i], nodeN[i], Rules.NAV_JOIN_STATION_M) { o ->
                val ol = nodeLine[o]
                if (ol != mine.index) {
                    val d = flat(i, o)
                    val reach = if (mine.lift != null || lines[ol].lift != null) Rules.NAV_JOIN_STATION_M else Rules.NAV_JOIN_RUN_M
                    if (d <= reach) {
                        if (bestD[ol] == Float.MAX_VALUE) touched[t++] = ol
                        if (d < bestD[ol]) {
                            bestD[ol] = d; bestN[ol] = o
                        }
                    }
                }
            }
            for (q in 0 until t) {
                val ol = touched[q]
                val o = bestN[ol]
                if (canCross(i, o) && made.add(key(i, o))) b.add(i, o, JOIN, -1, bestD[ol])
                if (canCross(o, i) && made.add(key(o, i))) b.add(o, i, JOIN, -1, bestD[ol])
                bestD[ol] = Float.MAX_VALUE
            }
        }
    }

    /** Nobody crosses on skis to a place that is clearly higher; without heights every crossing is allowed. */
    private fun canCross(from: Int, to: Int): Boolean = !(nodeH[to] - nodeH[from] > Rules.NAV_JOIN_MAX_RISE_M)

    private class EdgeList {
        var count = 0
        var from = IntArray(4096); var to = IntArray(4096); var kind = ByteArray(4096); var ref = IntArray(4096); var m = FloatArray(4096)
        fun add(a: Int, b: Int, k: Byte, r: Int, metres: Float) {
            if (count == from.size) {
                val c = count * 2
                from = from.copyOf(c); to = to.copyOf(c); kind = kind.copyOf(c); ref = ref.copyOf(c); m = m.copyOf(c)
            }
            from[count] = a; to[count] = b; kind[count] = k; ref[count] = r; m[count] = metres
            count++
        }
    }

    companion object {
        const val SKI: Byte = 0
        const val RIDE: Byte = 1
        /** From one line to another close by. */
        const val JOIN: Byte = 2

        /** Lift kinds of the map document whose cabins are closed, so people ride down in them too. */
        val TWO_WAY = setOf("gondola", "big", "tram", "double")
        /** Lift kinds that move at the pace of a drag lift. */
        val SLOW = setOf("drag", "carpet")
        /** A zip line is drawn as a lift but takes nobody anywhere on skis. */
        const val ZIP = "zip"

        fun dist(ae: Float, an: Float, be: Float, bn: Float): Float {
            val x = ae - be; val y = an - bn
            return sqrt(x * x + y * y)
        }
    }
}

/** A line in site metres with its length, for walking along it and for measuring how far a point is from it. */
class Polyline(val xy: IntArray) {
    private val n = xy.size / 2
    private val cum = FloatArray(n)

    init {
        for (i in 1 until n) {
            cum[i] = cum[i - 1] + SiteNet.dist(
                xy[i * 2].toFloat(), xy[i * 2 + 1].toFloat(), xy[i * 2 - 2].toFloat(), xy[i * 2 - 1].toFloat(),
            )
        }
    }

    val length: Float get() = if (n == 0) 0f else cum[n - 1]

    private fun seg(s: Float): Int {
        var lo = 0; var hi = n - 1
        while (hi - lo > 1) {
            val m = (lo + hi) ushr 1
            if (cum[m] <= s) lo = m else hi = m
        }
        return lo
    }

    /** The point [s] metres from the start. */
    fun at(s: Float, out: FloatArray) {
        val i = seg(s)
        val j = minOf(n - 1, i + 1)
        val t = if (cum[j] > cum[i]) ((s - cum[i]) / (cum[j] - cum[i])).coerceIn(0f, 1f) else 0f
        out[0] = xy[i * 2] + (xy[j * 2] - xy[i * 2]) * t
        out[1] = xy[i * 2 + 1] + (xy[j * 2 + 1] - xy[i * 2 + 1]) * t
    }

    /** The part between two distances from the start, in the direction from [a] to [b] (so backwards when a > b). */
    fun slice(a: Float, b: Float): IntArray {
        val lo = minOf(a, b); val hi = maxOf(a, b)
        val out = ArrayList<Int>()
        val p = FloatArray(2)
        fun put(s: Float) {
            at(s, p)
            val e = Math.round(p[0]); val nn = Math.round(p[1])
            if (out.size < 2 || out[out.size - 2] != e || out[out.size - 1] != nn) {
                out.add(e); out.add(nn)
            }
        }
        put(lo)
        for (i in 0 until n) if (cum[i] > lo && cum[i] < hi) put(cum[i])
        put(hi)
        if (out.size == 2) {
            out.add(out[0]); out.add(out[1])
        }
        val arr = out.toIntArray()
        if (a > b) {
            var i = 0; var j = arr.size - 2
            while (i < j) {
                val e = arr[i]; val nn = arr[i + 1]
                arr[i] = arr[j]; arr[i + 1] = arr[j + 1]; arr[j] = e; arr[j + 1] = nn
                i += 2; j -= 2
            }
        }
        return arr
    }

    /** How far a point is from the line, in metres; [along] gets the place on the line nearest to it. */
    fun near(e: Float, nn: Float, along: FloatArray): Float {
        var best = Float.MAX_VALUE
        if (n == 1) {
            along[0] = 0f
            return SiteNet.dist(e, nn, xy[0].toFloat(), xy[1].toFloat())
        }
        for (i in 0 until n - 1) {
            val ax = xy[i * 2].toFloat(); val ay = xy[i * 2 + 1].toFloat()
            val dx = xy[i * 2 + 2] - ax; val dy = xy[i * 2 + 3] - ay
            val ll = dx * dx + dy * dy
            val t = if (ll > 0f) (((e - ax) * dx + (nn - ay) * dy) / ll).coerceIn(0f, 1f) else 0f
            val d = SiteNet.dist(e, nn, ax + dx * t, ay + dy * t)
            if (d < best) {
                best = d; along[0] = cum[i] + (cum[i + 1] - cum[i]) * t
            }
        }
        return best
    }
}
