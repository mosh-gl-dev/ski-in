package app.skiin.nav

import java.util.PriorityQueue
import kotlin.math.atan2
import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

internal enum class LegKind { RUN, LIFT, WALK, TRANSFER }

internal enum class Turn { NONE, LEFT, RIGHT, STRAIGHT }

/** One step of a route: one run, one lift, a walk, or a stretch that is not skied at all. */
internal class Leg(
    val kind: LegKind,
    /** The line it follows (the longest one when several pieces of one run were joined), -1 for a walk. */
    val line: NetLine?,
    /** Every line of the net it uses: these are closed when the skier says that this step is closed. */
    val lines: Set<Int>,
    val grade: Int,
    val km: Float,
    val seconds: Float,
    /** Which way to turn when this step begins. */
    val turn: Turn,
    /** A lift ridden down. */
    val down: Boolean,
    /** First and last point of the step in [SkiRoute.pts]. */
    val first: Int,
    val last: Int,
)

/** A way from one place to another, as steps and as one line over the mountain. */
internal class SkiRoute(
    val legs: List<Leg>,
    /** x, y, z in km from the centre of the planet, on the snow or on the cable. */
    val pts: FloatArray,
    /** Km from the start along the map, per point. */
    val cum: FloatArray,
    /** Km on runs by grade ([NetLine.BLUE]...). */
    val kmByGrade: FloatArray,
    val taste: Taste,
) {
    val km: Float get() = cum[cum.size - 1]
    val seconds: Float = legs.fold(0f) { s, l -> s + l.seconds }
    val lifts: Int = legs.count { it.kind == LegKind.LIFT }
    val skiKm: Float = kmByGrade.sum()
    val walkKm: Float = legs.filter { it.kind == LegKind.WALK }.fold(0f) { s, l -> s + l.km }
    val hasTransfer: Boolean = legs.any { it.kind == LegKind.TRANSFER }

    /** Km on runs harder than what was asked for: there was no reasonable way round them. */
    val tooHardKm: Float get() = kmByGrade.indices.fold(0f) { s, g -> if (taste.tooHard(g)) s + kmByGrade[g] else s }

    /** Seconds from a place [along] km from the start to the end. */
    fun secondsLeft(along: Float): Float {
        var s = 0f
        for (l in legs) {
            val a = cum[l.first]; val b = cum[l.last]
            if (along >= b) continue
            s += if (along <= a || b <= a) l.seconds else l.seconds * (b - along) / (b - a)
        }
        return s
    }
}

/**
 * The skier sits on a lift: [line] is its index in the net, [along] km from the first point of the
 * line, and [toEnd] whether the ride goes to the last point of the line or back to the first.
 */
internal class Riding(val line: Int, val along: Float, val toEnd: Boolean)

/** Finds the quickest way that suits the skier ([Taste]) over a [SkiNet]. Blocking; any thread. */
internal class SkiRouter(private val net: SkiNet) {

    private class Piece(val kind: LegKind, val line: Int, val silent: Boolean, val km: Float, val seconds: Float, val pts: FloatArray, val down: Boolean = false)

    /**
     * From [a] to [b] (unit directions from the centre of the planet). [closed] = lines of the net
     * that are not to be used. [riding] = the skier is on a lift now and will leave it at its end.
     * Null when there is nothing to go on.
     */
    fun route(a: FloatArray, b: FloatArray, taste: Taste, closed: Set<Int> = emptySet(), riding: Riding? = null): SkiRoute? {
        val n = net.size
        if (n == 0) return null
        val r = net.radiusKm
        val ax = a[0] * r; val ay = a[1] * r; val az = a[2] * r
        val bx = b[0] * r; val by = b[1] * r; val bz = b[2] * r
        val ha = net.heightM(a); val hb = net.heightM(b)
        val start = n; val goal = n + 1

        val cost = FloatArray(n + 2) { Float.MAX_VALUE }
        val prev = IntArray(n + 2) { -1 }
        val via = IntArray(n + 2) { -1 }          // the edge, or -1 for the walk at either end
        val done = BooleanArray(n + 2)
        val heap = PriorityQueue<Long>(1024)
        fun offer(node: Int, c: Float, from: Int, edge: Int) {
            if (c >= cost[node]) return
            cost[node] = c; prev[node] = from; via[node] = edge
            heap.add((java.lang.Float.floatToIntBits(c).toLong() shl 32) or node.toLong())
        }

        // ---- the last steps: from the network to the goal
        val goalSec = FloatArray(n) { -1f }
        for (i in doors(bx, by, bz, closed)) {
            val d = SkiNet.dist(net.nx[i], net.ny[i], net.nz[i], bx, by, bz)
            goalSec[i] = SkiNet.walkSeconds(d, hb - net.nh[i])
        }
        // ---- the first steps
        cost[start] = 0f; done[start] = true
        if (riding != null) {
            val l = riding.line
            val len = net.lengthKm[l]
            val left = if (riding.toEnd) len - riding.along else riding.along
            offer(if (riding.toEnd) net.to[l] - 1 else net.from[l], net.rideSeconds(l) * left / max(0.001f, len), start, -1)
        } else {
            for (i in doors(ax, ay, az, closed)) {
                val d = SkiNet.dist(net.nx[i], net.ny[i], net.nz[i], ax, ay, az)
                offer(i, SkiNet.walkSeconds(d, net.nh[i] - ha) * WALK_COST, start, -1)
            }
            val d = SkiNet.dist(ax, ay, az, bx, by, bz)
            if (d < DIRECT_KM) offer(goal, SkiNet.walkSeconds(d, hb - ha) * WALK_COST, start, -1)
        }

        while (true) {
            val top = heap.poll() ?: break
            val u = (top and 0xffffffffL).toInt()
            if (done[u]) continue
            done[u] = true
            if (u == goal) break
            val c = cost[u]
            if (goalSec[u] >= 0f) offer(goal, c + goalSec[u] * WALK_COST, u, -1)
            for (e in net.head[u] until net.head[u + 1]) {
                val v = net.eTo[e]
                if (done[v]) continue
                val line = net.lines[net.nLine[u]]
                val k = when (net.eKind[e]) {
                    SkiNet.SKI -> {
                        if (net.nLine[u] in closed) continue
                        if (line.way == Way.LINK) 1f else taste.of(line.grade)
                    }
                    SkiNet.RIDE -> {
                        if (net.nLine[u] in closed) continue
                        1f
                    }
                    SkiNet.WALK -> WALK_COST
                    SkiNet.TRANSFER -> TRANSFER_COST
                    else -> 1f
                }
                offer(v, c + net.eSec[e] * k, u, e)
            }
        }
        if (cost[goal] == Float.MAX_VALUE) return null

        // ---- back along the way
        val nodes = ArrayList<Int>()
        var q = goal
        while (q >= 0) {
            nodes.add(q)
            q = prev[q]
        }
        nodes.reverse()
        val pieces = ArrayList<Piece>()
        var i = 1
        while (i < nodes.size) {
            val u = nodes[i - 1]; val v = nodes[i]
            val e = via[v]
            if (e < 0) {
                if (u == start && riding != null) {
                    pieces.add(ridePiece(riding.line, riding.along, if (riding.toEnd) net.lengthKm[riding.line] else 0f, 0f))
                } else {
                    val fx = if (u == start) ax else net.nx[u]; val fy = if (u == start) ay else net.ny[u]; val fz = if (u == start) az else net.nz[u]
                    val tx = if (v == goal) bx else net.nx[v]; val ty = if (v == goal) by else net.ny[v]; val tz = if (v == goal) bz else net.nz[v]
                    val d = SkiNet.dist(fx, fy, fz, tx, ty, tz)
                    val climb = (if (v == goal) hb else net.nh[v]) - (if (u == start) ha else net.nh[u])
                    pieces.add(Piece(LegKind.WALK, -1, d < SILENT_KM, d, SkiNet.walkSeconds(d, climb), straight(fx, fy, fz, tx, ty, tz)))
                }
                i++
                continue
            }
            val kind = net.eKind[e]
            val l = net.nLine[u]
            when (kind) {
                SkiNet.RIDE -> {
                    val full = net.lengthKm[l]
                    val fwd = v > u
                    pieces.add(ridePiece(l, if (fwd) 0f else full, if (fwd) full else 0f, SkiNet.WAIT_S))
                    i++
                }
                SkiNet.SKI, SkiNet.WALK -> {
                    // as far as the same line goes on in the same manner
                    var j = i
                    var km = 0f; var sec = 0f
                    val way = ArrayList<Int>()
                    way.add(u)
                    while (j < nodes.size && via[nodes[j]] >= 0 && net.eKind[via[nodes[j]]] == kind && net.nLine[nodes[j - 1]] == l && net.nLine[nodes[j]] == l) {
                        km += net.eKm[via[nodes[j]]]; sec += net.eSec[via[nodes[j]]]
                        way.add(nodes[j])
                        j++
                    }
                    val p = FloatArray(way.size * 3)
                    for ((k, w) in way.withIndex()) {
                        val s = (r + net.nh[w] / 1000f + SNOW_KM) / r
                        p[k * 3] = net.nx[w] * s; p[k * 3 + 1] = net.ny[w] * s; p[k * 3 + 2] = net.nz[w] * s
                    }
                    pieces.add(Piece(if (kind == SkiNet.SKI) LegKind.RUN else LegKind.WALK, if (kind == SkiNet.SKI) l else -1, false, km, sec, p))
                    i = j
                }
                else -> {
                    val p = straight(net.nx[u], net.ny[u], net.nz[u], net.nx[v], net.ny[v], net.nz[v])
                    val walk = kind == SkiNet.CHANGE
                    pieces.add(Piece(if (walk) LegKind.WALK else LegKind.TRANSFER, -1, walk && net.eKm[e] < SILENT_KM, net.eKm[e], net.eSec[e], p))
                    i++
                }
            }
        }
        return assemble(pieces, taste)
    }

    /** A ride from [s0] to [s1] (km along the line as it was drawn). */
    private fun ridePiece(l: Int, s0: Float, s1: Float, wait: Float): Piece {
        val q = net.lines[l]
        val w = LineWalk(q.pts, net.radiusKm)
        val km = kotlin.math.abs(s1 - s0)
        val m = max(2, ceil(km / 0.03f).toInt() + 1)
        val p = FloatArray(m * 3)
        val t = FloatArray(3)
        for (k in 0 until m) {
            w.high(s0 + (s1 - s0) * k / (m - 1), t)
            System.arraycopy(t, 0, p, k * 3, 3)
        }
        val up = if (net.reversed[l]) s1 < s0 else s1 > s0
        val len = max(0.001f, net.lengthKm[l])
        val rise = kotlin.math.abs(net.nh[net.to[l] - 1] - net.nh[net.from[l]])
        return Piece(LegKind.LIFT, l, false, km, net.rideSeconds(l) * km / len + wait, p, !up && rise > 12f)
    }

    private fun straight(ax: Float, ay: Float, az: Float, bx: Float, by: Float, bz: Float): FloatArray {
        val r = net.radiusKm
        val d = SkiNet.dist(ax, ay, az, bx, by, bz)
        val m = min(400, max(2, ceil(d / 0.025f).toInt() + 1))
        val p = FloatArray(m * 3)
        val v = FloatArray(3)
        for (k in 0 until m) {
            val t = k.toFloat() / (m - 1)
            v[0] = ax + (bx - ax) * t; v[1] = ay + (by - ay) * t; v[2] = az + (bz - az) * t
            val l = sqrt(v[0] * v[0] + v[1] * v[1] + v[2] * v[2])
            for (a in 0..2) v[a] /= l
            val s = r + net.heightM(v) / 1000f + SNOW_KM
            for (a in 0..2) p[k * 3 + a] = v[a] * s
        }
        return p
    }

    /** The nodes one can walk to from a place: the nearest one of every line around it. */
    private fun doors(x: Float, y: Float, z: Float, closed: Set<Int>): List<Int> {
        class Door(val node: Int, val d: Float)
        val all = ArrayList<Door>()
        for (l in net.lines.indices) {
            if (l in closed) continue
            if (net.lines[l].isLift) {
                // both stations: at one a ride begins, at the other one a run
                for (i in intArrayOf(net.from[l], net.to[l] - 1)) all.add(Door(i, SkiNet.dist(net.nx[i], net.ny[i], net.nz[i], x, y, z)))
                continue
            }
            var best = -1
            var bd = Float.MAX_VALUE
            for (i in net.from[l] until net.to[l]) {
                val d = SkiNet.dist(net.nx[i], net.ny[i], net.nz[i], x, y, z)
                if (d < bd) {
                    bd = d; best = i
                }
            }
            if (best >= 0) all.add(Door(best, bd))
        }
        all.sortBy { it.d }
        if (all.isEmpty()) return emptyList()
        val reach = max(0.15f, all[0].d * 1.5f + 0.08f)
        return all.takeWhile { it.d <= reach }.take(MAX_DOORS).map { it.node }
    }

    // ------------------------------------------------------------------ steps a person can follow

    private class Draft(val kind: LegKind, var line: Int, val lines: HashSet<Int>, var lineKm: Float, var km: Float, var seconds: Float, val pts: ArrayList<FloatArray>, val down: Boolean)

    private fun assemble(pieces: List<Piece>, taste: Taste): SkiRoute? {
        val byGrade = FloatArray(5)
        for (p in pieces) if (p.kind == LegKind.RUN) byGrade[gradeOf(p.line)] += p.km
        // ---- silent pieces (a few steps across the snow) go into the step that follows them
        var list = ArrayList<Draft>()
        val waiting = ArrayList<Piece>()
        for (p in pieces) {
            if (p.silent) {
                waiting.add(p)
                continue
            }
            val d = Draft(p.kind, p.line, if (p.line >= 0) hashSetOf(p.line) else HashSet(), p.km, p.km, p.seconds, ArrayList(), p.down)
            for (w in waiting) {
                d.km += w.km; d.seconds += w.seconds; d.pts.add(w.pts)
            }
            waiting.clear()
            d.pts.add(p.pts)
            list.add(d)
        }
        if (waiting.isNotEmpty()) {
            if (list.isEmpty()) list.add(Draft(LegKind.WALK, -1, HashSet(), 0f, 0f, 0f, ArrayList(), false))
            val d = list.last()
            for (w in waiting) {
                d.km += w.km; d.seconds += w.seconds; d.pts.add(w.pts)
            }
        }
        if (list.isEmpty()) return null
        // ---- pieces of one run, of one lift with a station in the middle, of one walk
        list = join(list)
        var changed = true
        while (changed) {
            changed = false
            for (i in list.indices) {
                val d = list[i]
                val before = list.getOrNull(i - 1); val after = list.getOrNull(i + 1)
                val tiny = when (d.kind) {
                    LegKind.RUN -> d.km < TINY_RUN_KM || (keyOf(d).isEmpty() && d.km < (if (before?.kind == LegKind.RUN && after?.kind == LegKind.RUN) TINY_LINK_KM else TINY_END_KM))
                    LegKind.WALK -> d.km < SILENT_KM
                    else -> false
                }
                if (!tiny || list.size == 1) continue
                // into the run next to it; a few metres between two lifts belong to the way to the next one
                val into = if (after?.kind == LegKind.RUN) after else if (before?.kind == LegKind.RUN) before else after ?: before!!
                into.km += d.km; into.seconds += d.seconds
                if (into === before) into.pts.addAll(d.pts) else into.pts.addAll(0, d.pts)
                list.removeAt(i)
                list = join(list)
                changed = true
                break
            }
        }
        // ---- one line
        var n = 0
        for (d in list) for (p in d.pts) n += p.size / 3
        val pts = FloatArray(n * 3)
        val cum = FloatArray(n)
        val firsts = IntArray(list.size); val lasts = IntArray(list.size)
        var at = 0
        val r = net.radiusKm
        for ((k, d) in list.withIndex()) {
            firsts[k] = max(0, at - 1)
            for (p in d.pts) for (j in 0 until p.size / 3) {
                System.arraycopy(p, j * 3, pts, at * 3, 3)
                if (at > 0) {
                    val la = len(pts, at - 1); val lb = len(pts, at)
                    cum[at] = cum[at - 1] + SkiNet.dist(
                        pts[at * 3 - 3] / la * r, pts[at * 3 - 2] / la * r, pts[at * 3 - 1] / la * r,
                        pts[at * 3] / lb * r, pts[at * 3 + 1] / lb * r, pts[at * 3 + 2] / lb * r,
                    )
                }
                at++
            }
            lasts[k] = at - 1
        }
        val legs = ArrayList<Leg>()
        for ((k, d) in list.withIndex()) {
            val turn = if (k == 0 || d.kind != LegKind.RUN || (list[k - 1].kind != LegKind.RUN && list[k - 1].kind != LegKind.LIFT)) Turn.NONE
            else turnAt(pts, cum, firsts[k])
            legs.add(Leg(d.kind, if (d.line >= 0) net.lines[d.line] else null, d.lines, if (d.line >= 0) gradeOf(d.line) else 0, d.km, d.seconds, turn, d.down, firsts[k], lasts[k]))
        }
        return SkiRoute(legs, pts, cum, byGrade, taste)
    }

    private fun gradeOf(l: Int): Int = if (net.lines[l].way == Way.LINK) NetLine.BLUE else net.lines[l].grade

    private fun keyOf(d: Draft): String = if (d.line >= 0) net.lines[d.line].key else ""

    private fun join(list: ArrayList<Draft>): ArrayList<Draft> {
        val out = ArrayList<Draft>()
        for (d in list) {
            val p = out.lastOrNull()
            val same = p != null && p.kind == d.kind && when (d.kind) {
                LegKind.WALK, LegKind.TRANSFER -> true
                LegKind.LIFT -> p.down == d.down && keyOf(p).isNotEmpty() && keyOf(p) == keyOf(d)
                LegKind.RUN -> if (keyOf(p).isNotEmpty() || keyOf(d).isNotEmpty()) keyOf(p) == keyOf(d)
                else net.lines[p.line].way == net.lines[d.line].way && gradeOf(p.line) == gradeOf(d.line)
            }
            if (!same) {
                out.add(d)
                continue
            }
            p!!
            p.km += d.km; p.seconds += d.seconds
            if (d.kind == LegKind.LIFT) p.seconds -= SkiNet.WAIT_S * 0.8f       // one stays in the cabin, or steps over to the next
            p.lines.addAll(d.lines); p.pts.addAll(d.pts)
            if (d.lineKm > p.lineKm) {
                p.line = d.line; p.lineKm = d.lineKm
            }
        }
        return out
    }

    private fun len(p: FloatArray, i: Int): Float = sqrt(p[i * 3] * p[i * 3] + p[i * 3 + 1] * p[i * 3 + 1] + p[i * 3 + 2] * p[i * 3 + 2])

    /** Left or right at a point of the line, from the [LOOK_KM] before it to the [LOOK_KM] after it. */
    private fun turnAt(p: FloatArray, cum: FloatArray, i: Int): Turn {
        var a = i
        while (a > 0 && cum[i] - cum[a] < LOOK_KM) a--
        // the change itself is a few steps across: look at where the new run goes after it
        var b0 = i
        while (b0 < cum.size - 1 && cum[b0] - cum[i] < LOOK_KM * 0.4f) b0++
        var b = b0
        while (b < cum.size - 1 && cum[b] - cum[b0] < LOOK_KM) b++
        if (a == i || b == b0) return Turn.NONE
        val l = len(p, i)
        val ux = p[i * 3] / l; val uy = p[i * 3 + 1] / l; val uz = p[i * 3 + 2] / l
        val ax = p[i * 3] - p[a * 3]; val ay = p[i * 3 + 1] - p[a * 3 + 1]; val az = p[i * 3 + 2] - p[a * 3 + 2]
        val bx = p[b * 3] - p[b0 * 3]; val by = p[b * 3 + 1] - p[b0 * 3 + 1]; val bz = p[b * 3 + 2] - p[b0 * 3 + 2]
        val da = ax * ux + ay * uy + az * uz; val db = bx * ux + by * uy + bz * uz
        val px = ax - ux * da; val py = ay - uy * da; val pz = az - uz * da
        val qx = bx - ux * db; val qy = by - uy * db; val qz = bz - uz * db
        val sin = (py * qz - pz * qy) * ux + (pz * qx - px * qz) * uy + (px * qy - py * qx) * uz
        val cos = px * qx + py * qy + pz * qz
        val deg = Math.toDegrees(atan2(sin.toDouble(), cos.toDouble()))
        return if (deg > 32) Turn.LEFT else if (deg < -32) Turn.RIGHT else Turn.STRAIGHT
    }

    companion object {
        private const val WALK_COST = 1.8f
        private const val TRANSFER_COST = 2.5f
        private const val DIRECT_KM = 0.35f
        private const val MAX_DOORS = 16
        /** A change shorter than this is not a step of its own. */
        private const val SILENT_KM = 0.09f
        private const val TINY_RUN_KM = 0.07f
        /** A nameless connection between two runs, or between a run and a lift. */
        private const val TINY_LINK_KM = 0.2f
        private const val TINY_END_KM = 0.13f
        private const val LOOK_KM = 0.07f
        private const val SNOW_KM = 0.003f
    }
}
