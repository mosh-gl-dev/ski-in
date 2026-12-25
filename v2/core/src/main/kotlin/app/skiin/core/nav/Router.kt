package app.skiin.core.nav

import app.skiin.core.Rules
import app.skiin.core.sitedoc.Grade
import app.skiin.core.sitedoc.Run
import java.util.PriorityQueue

/** What a search makes smallest, before the minutes. */
enum class Goal { TIME, LIFTS, HARD_METERS }

/**
 * Finds a way through a [SiteNet]: nothing above the level, nothing closed, no lift that would be reached
 * after it closes. Among the ways left it takes the one with the least of [Goal] and then the least time.
 * Also turns the way found into the legs the skier sees.
 */
class Router(private val net: SiteNet) {

    /** The edges of the way found, in order, as indices into the network's edge arrays; null when there is none. */
    fun search(
        start: Int,
        targets: Collection<Int>,
        maxRank: Int,
        goal: Goal,
        nowMs: Long,
        cond: NavConditions,
        /** For [Goal.HARD_METERS]: metres on runs of this rank are what counts. */
        hardRank: Int = maxRank,
    ): IntArray? {
        val n = net.size
        val cost = DoubleArray(n) { Double.MAX_VALUE }
        val time = FloatArray(n)
        val prevEdge = IntArray(n) { -1 }
        val prevNode = IntArray(n) { -1 }
        val done = BooleanArray(n)
        val isTarget = BooleanArray(n)
        for (t in targets) isTarget[t] = true
        val lineOk = BooleanArray(net.lines.size) { i ->
            val l = net.lines[i]
            l.ownerId !in cond.closed && (l.run == null || l.run.grade.rank <= maxRank)
        }
        val rideOk = BooleanArray(net.rides.size) { net.rides[it].lift.id !in cond.closed }
        val rideWait = FloatArray(net.rides.size) { waitMinutes(net.rides[it].lift.id, nowMs, cond) * 60f }

        val heap = PriorityQueue<Entry>(256)
        cost[start] = 0.0
        heap.add(Entry(0.0, start))
        var found = -1
        while (true) {
            val top = heap.poll() ?: break
            val u = top.node
            if (done[u] || top.cost > cost[u]) continue
            done[u] = true
            if (isTarget[u]) {
                found = u
                break
            }
            for (e in net.head[u] until net.head[u + 1]) {
                val v = net.edgeTo[e]
                if (done[v]) continue
                val sec: Float
                var first = 0.0
                when (net.edgeKind[e]) {
                    SiteNet.SKI -> {
                        val l = net.edgeRef[e]
                        if (!lineOk[l]) continue
                        sec = skiSeconds(net.edgeM[e])
                        if (goal == Goal.HARD_METERS && net.lines[l].run!!.grade.rank == hardRank) first = net.edgeM[e].toDouble()
                    }
                    SiteNet.RIDE -> {
                        val r = net.edgeRef[e]
                        if (!rideOk[r]) continue
                        val closes = cond.closesAtMs[net.rides[r].lift.id]
                        if (closes != null && nowMs + (time[u] * 1000).toLong() > closes) continue
                        sec = net.rides[r].seconds + rideWait[r]
                        if (goal == Goal.LIFTS) first = 1.0
                    }
                    else -> sec = joinSeconds(net.edgeM[e])
                }
                val c = cost[u] + first * WEIGHT + sec
                if (c < cost[v]) {
                    cost[v] = c; time[v] = time[u] + sec; prevEdge[v] = e; prevNode[v] = u
                    heap.add(Entry(c, v))
                }
            }
        }
        if (found < 0) return null
        val out = ArrayList<Int>()
        var at = found
        while (prevEdge[at] >= 0) {
            out.add(prevEdge[at]); at = prevNode[at]
        }
        out.reverse()
        return out.toIntArray()
    }

    /** Every node that can be reached from [start] with everything open, at any level. */
    fun reachable(start: Int): BooleanArray {
        val seen = BooleanArray(net.size)
        val stack = ArrayDeque<Int>()
        seen[start] = true; stack.add(start)
        while (stack.isNotEmpty()) {
            val u = stack.removeLast()
            for (e in net.head[u] until net.head[u + 1]) {
                val v = net.edgeTo[e]
                if (!seen[v]) {
                    seen[v] = true; stack.add(v)
                }
            }
        }
        return seen
    }

    /** Turns the edges of a way from node [start] into legs. */
    fun legs(start: Int, edges: IntArray, nowMs: Long, cond: NavConditions): List<Leg> = build(start, edges, nowMs, cond).first

    /** Turns the edges of a way from node [start] into a whole route, the last steps to the destination included. */
    fun route(from: NavEnd, to: NavEnd, start: Int, edges: IntArray, nowMs: Long, cond: NavConditions): NavRoute {
        val (legs, finish) = build(start, edges, nowMs, cond)
        return NavRoute(from, to, legs, finish)
    }

    /** The legs of a way, and the steps from the end of the last leg to where the way ends. */
    private fun build(start: Int, edges: IntArray, nowMs: Long, cond: NavConditions): Pair<List<Leg>, IntArray> {
        // ---- what was travelled: a part for every run and every lift on the way
        val parts = ArrayList<Part>()
        val nodes = IntArray(edges.size + 1)
        nodes[0] = start
        var at = start
        var sec = 0f
        for ((k, e) in edges.withIndex()) {
            val to = net.edgeTo[e]
            nodes[k + 1] = to
            val last = parts.lastOrNull()
            when (net.edgeKind[e]) {
                SiteNet.SKI -> {
                    val l = net.lines[net.edgeRef[e]]
                    val p: Part
                    if (last != null && last.ride == null && last.line === l && last.endNode == at) {
                        p = last
                    } else {
                        last?.flush()
                        p = if (last != null && last.ride == null && last.run === l.run) last else Part(l.run, null, at, sec, k).also { parts.add(it) }
                        p.line = l; p.lineFrom = net.nodeAlong[at]
                        p.pieceIds.add(l.pieceId)
                        p.harden(l.run!!.grade)
                    }
                    p.lineTo = net.nodeAlong[to]
                    p.meters += net.edgeM[e]; p.endNode = to; p.lastEdge = k
                    sec += skiSeconds(net.edgeM[e])
                }
                SiteNet.RIDE -> {
                    last?.flush()
                    val r = net.rides[net.edgeRef[e]]
                    val p: Part
                    if (last?.ride != null && last.ride.lift === r.lift && last.ride.down == r.down) {
                        p = last // two sections boarded one after the other are still one ride of one lift
                    } else {
                        p = Part(null, r, at, sec, k).also { parts.add(it) }
                        sec += waitMinutes(r.lift.id, nowMs, cond) * 60f
                    }
                    p.meters += r.meters; p.rideSec += r.seconds; p.endNode = to; p.lastEdge = k
                    for (l in r.lines) {
                        p.pieceIds.add(l.pieceId)
                        val drawnIsTravel = (net.bottom(l) == l.first) != r.down
                        p.pts.add(if (drawnIsTravel) l.path.xy else l.path.slice(l.path.length, 0f))
                    }
                    sec += r.seconds
                }
                else -> sec += joinSeconds(net.edgeM[e])
            }
            at = to
        }
        parts.lastOrNull()?.flush()

        // ---- short and nameless pieces are not legs of their own when a neighbour is at least as hard
        var i = 0
        while (i < parts.size) {
            val p = parts[i]
            val prev = parts.getOrNull(i - 1)?.takeIf { it.ride == null }
            val next = parts.getOrNull(i + 1)?.takeIf { it.ride == null }
            if (p.ride == null && prev != null && (prev.run === p.run || (p.minor && p.grade!!.rank <= prev.grade!!.rank))) {
                prev.take(p)
                parts.removeAt(i)
                i = maxOf(0, i - 1) // the grown part may now meet the same run after it
            } else if (p.ride == null && p.minor && next != null && p.grade!!.rank <= next.grade!!.rank) {
                p.take(next)
                p.run = next.run
                parts.removeAt(i + 1)
            } else i++
        }

        // ---- a few metres between two lifts, or to the door of the destination, are walked, not skied as a leg
        // one at a time, so that the hardest grade of the way is never dropped with them
        i = 0
        while (i < parts.size) {
            val p = parts[i]
            val small = p.ride == null && p.meters < (if (p.nameless) Rules.NAV_SHORT_PIECE_M else Rules.NAV_WALKED_PIECE_M)
            val hardestLeft = parts.maxOfOrNull { if (it === p || it.ride != null) -1 else it.grade!!.rank } ?: -1
            if (small && (p.grade!!.rank == 0 || p.grade!!.rank <= hardestLeft)) parts.removeAt(i) else i++
        }

        // ---- what lies between the legs (crossings, the pieces just dropped) is kept as the way to each leg
        val finish = steps(nodes, (parts.lastOrNull()?.lastEdge ?: -1) + 1, edges.size)
        return parts.mapIndexed { at, p ->
            val pts = join(p.pts)
            val approach = steps(nodes, (parts.getOrNull(at - 1)?.lastEdge ?: -1) + 1, p.firstEdge)
            if (p.ride != null) {
                val f = p.ride.lift
                val queue = cond.busyMinutes(f.id, nowMs)
                val closes = cond.closesAtMs[f.id]
                val arrive = nowMs + (p.startSec * 1000).toLong()
                Leg(
                    LegKind.LIFT, f.id, p.pieceIds, f.ref ?: (f.name ?: "").take(SIGN_LETTERS), f.name, f.he, null, f.liftKind, p.ride.down,
                    p.meters, NavRoute.rideMinutes(p.rideSec), if (queue > 0) queue else Rules.NAV_LIFT_WAIT_MIN, queue > 0,
                    closes?.takeIf { it - arrive <= Rules.NAV_CLOSING_WARN_MS },
                    net.nodeH[p.startNode], net.nodeH[p.endNode], pts,
                    if (p.rideSec > 0f) p.meters / p.rideSec else Rules.LIFT_MPS.toFloat(), approach,
                )
            } else {
                val run = p.run!!
                Leg(
                    LegKind.SKI, run.id, p.pieceIds, run.ref ?: (run.name ?: "").take(SIGN_LETTERS), run.name, null, p.grade, null, false,
                    p.meters, NavRoute.skiMinutes(p.meters), 0, false, null,
                    net.nodeH[p.startNode], net.nodeH[p.endNode], pts, 0f, approach,
                )
            }
        } to finish
    }

    /** The line through the way's nodes [a]..[b]; empty when it does not get anywhere. */
    private fun steps(nodes: IntArray, a: Int, b: Int): IntArray {
        val out = ArrayList<Int>()
        for (k in a..b) {
            val e = Math.round(net.nodeE[nodes[k]]); val n = Math.round(net.nodeN[nodes[k]])
            if (out.size < 2 || out[out.size - 2] != e || out[out.size - 1] != n) {
                out.add(e); out.add(n)
            }
        }
        return if (out.size < 4) IntArray(0) else out.toIntArray()
    }

    private fun skiSeconds(m: Float): Float = (m / 1000.0 * Rules.NAV_PACE_MIN_PER_KM * 60.0).toFloat()
    private fun joinSeconds(m: Float): Float = Rules.NAV_JOIN_BASE_S + m / Rules.NAV_JOIN_MPS

    private fun waitMinutes(liftId: String, nowMs: Long, cond: NavConditions): Int =
        cond.busyMinutes(liftId, nowMs).let { if (it > 0) it else Rules.NAV_LIFT_WAIT_MIN }

    private fun join(pts: List<IntArray>): IntArray {
        val out = ArrayList<Int>()
        for (a in pts) {
            var i = 0
            while (i < a.size) {
                if (out.size < 2 || out[out.size - 2] != a[i] || out[out.size - 1] != a[i + 1]) {
                    out.add(a[i]); out.add(a[i + 1])
                }
                i += 2
            }
        }
        if (out.size == 2) {
            out.add(out[0]); out.add(out[1])
        }
        return out.toIntArray()
    }

    private class Entry(val cost: Double, val node: Int) : Comparable<Entry> {
        override fun compareTo(other: Entry): Int = cost.compareTo(other.cost)
    }

    /** A stretch of the way on one run or one lift, while the legs are being put together. */
    private class Part(var run: Run?, val ride: Ride?, val startNode: Int, val startSec: Float, val firstEdge: Int) {
        /** Places in the way's edge list: the part runs from [firstEdge] to [lastEdge]. */
        var lastEdge = firstEdge
        var endNode = startNode
        var meters = 0f
        var rideSec = 0f
        var grade: Grade? = null
        val pieceIds = ArrayList<String>()
        val pts = ArrayList<IntArray>()

        /** The run line being travelled now, and from where to where along it. */
        var line: NetLine? = null
        var lineFrom = 0f
        var lineTo = 0f

        /** Too small or too anonymous to be a leg the skier is told about. */
        val nameless: Boolean get() = run != null && run!!.ref == null && run!!.name.isNullOrBlank()
        val minor: Boolean get() = run != null && (nameless || meters < Rules.NAV_SHORT_PIECE_M)

        fun harden(g: Grade) {
            val now = grade
            if (now == null || g.rank > now.rank || (g.rank == now.rank && now == Grade.LINK)) grade = g
        }

        /** The line being travelled is left: its travelled part becomes geometry. */
        fun flush() {
            val l = line ?: return
            pts.add(l.path.slice(lineFrom, lineTo))
            line = null
        }

        fun take(o: Part) {
            meters += o.meters; endNode = o.endNode; lastEdge = o.lastEdge
            pieceIds.addAll(o.pieceIds); pts.addAll(o.pts)
            o.grade?.let { harden(it) }
        }
    }

    companion object {
        private const val WEIGHT = 1e6
        /** A run or lift without a number shows this many letters of its name on its sign (spec 04). */
        const val SIGN_LETTERS = 3
    }
}
