package app.skiin.nav

import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/** What a line of the map is for somebody on skis. */
internal enum class Way { RUN, LINK, LIFT, CARPET }

/** One run or lift of a site. [pts] are x, y, z in km from the centre of the planet, in the order the line was drawn. */
internal class NetLine(
    /** Index of the line on the planet. */
    val id: Int,
    val way: Way,
    val grade: Int,
    /** A lift with cabins carries people down as well. */
    val cabin: Boolean,
    /** Metres a second of the lift (runs: not used). */
    val speed: Float,
    /** Seconds the whole ride takes as the map data says, 0 = not known. */
    val rideS: Int,
    val pts: FloatArray,
    val ref: String = "",
    val name: String = "",
    val nameHe: String = "",
) {
    val isLift: Boolean get() = way == Way.LIFT || way == Way.CARPET
    val title: String get() = nameHe.ifEmpty { name }

    /** What makes two pieces the same run or the same lift for a person ("" = nothing is known). */
    val key: String get() = if (ref.isNotEmpty()) ref else name

    companion object {
        const val BLUE = 0
        const val RED = 1
        const val BLACK = 2
        /** An ungroomed route. */
        const val OFF_PISTE = 3
        /** The map does not say how hard it is. */
        const val UNKNOWN = 4
    }
}

/** What the skier is ready to go down. Harder pistes are not forbidden, they only cost a lot: sometimes there is no other way. */
internal enum class Taste(private val cost: FloatArray) {
    EASY(floatArrayOf(1f, 6f, 16f, 24f, 4f)),
    MEDIUM(floatArrayOf(1f, 1f, 7f, 14f, 1.6f)),
    ALL(floatArrayOf(1f, 1f, 1f, 3.5f, 1.2f));

    fun of(grade: Int): Float = cost[grade]

    /** Is a run of this grade harder than what was asked for? */
    fun tooHard(grade: Int): Boolean = when (this) {
        EASY -> grade == NetLine.RED || grade == NetLine.BLACK || grade == NetLine.OFF_PISTE
        MEDIUM -> grade == NetLine.BLACK || grade == NetLine.OFF_PISTE
        ALL -> grade == NetLine.OFF_PISTE
    }
}

/**
 * The runs and lifts of one site as a network: a node every [STEP_KM] along the runs, one at each
 * station of a lift. A run goes down, a lift goes up (one with cabins both ways); where two lines
 * come close one can change from one to the other; against the run one walks, slowly. Parts that
 * nothing connects (a valley with a bus between two mountains) are tied together by a transfer,
 * which the route shows for what it is.
 *
 * Pure geometry, no Android: built off the UI thread, immutable afterwards.
 *
 * [ground] = height of the ground above the base sphere, km, in a direction.
 */
internal class SkiNet(val lines: List<NetLine>, val radiusKm: Float, private val ground: (Float, Float, Float) -> Float) {

    /** Nodes: position on the base sphere (so that distances are those of the map), height in metres, line, km along the line. */
    val nx: FloatArray; val ny: FloatArray; val nz: FloatArray; val nh: FloatArray
    val nLine: IntArray
    val nAlong: FloatArray
    val size: Int

    /** First node of a line, and one past its last. */
    val from: IntArray
    val to: IntArray

    /** True when the line is travelled from its last point to its first. */
    val reversed = BooleanArray(lines.size)
    /** A lift that takes people both ways. */
    val twoWay = BooleanArray(lines.size)
    val lengthKm = FloatArray(lines.size)

    // edges, sorted by their first node
    val head: IntArray
    val eTo: IntArray
    val eKind: ByteArray
    val eSec: FloatArray
    val eKm: FloatArray

    private var cnt = 0
    private var tmpFrom = IntArray(4096)
    private var tmpTo = IntArray(4096)
    private var tmpKind = ByteArray(4096)
    private var tmpSec = FloatArray(4096)
    private var tmpKm = FloatArray(4096)

    init {
        // ---- nodes
        var n = 0
        val steps = IntArray(lines.size)
        for ((l, q) in lines.withIndex()) {
            lengthKm[l] = flatLength(q.pts)
            steps[l] = if (q.isLift) 2 else max(2, ceil(lengthKm[l] / STEP_KM).toInt() + 1)
            n += steps[l]
        }
        size = n
        nx = FloatArray(n); ny = FloatArray(n); nz = FloatArray(n); nh = FloatArray(n); nLine = IntArray(n); nAlong = FloatArray(n)
        from = IntArray(lines.size); to = IntArray(lines.size)
        var at = 0
        val p = FloatArray(3)
        for ((l, q) in lines.withIndex()) {
            from[l] = at
            val m = steps[l]
            val walk = LineWalk(q.pts, radiusKm)
            for (i in 0 until m) {
                val s = lengthKm[l] * i / (m - 1)
                walk.at(s, p)
                nx[at] = p[0]; ny[at] = p[1]; nz[at] = p[2]
                nh[at] = ground(p[0] / radiusKm, p[1] / radiusKm, p[2] / radiusKm) * 1000f
                nLine[at] = l; nAlong[at] = s
                at++
            }
            to[l] = at
            val rise = nh[at - 1] - nh[from[l]]
            if (q.isLift) {
                twoWay[l] = q.cabin || (kotlin.math.abs(rise) < FLAT_LIFT_M && q.way == Way.LIFT)
                reversed[l] = rise < -FLAT_LIFT_M
            } else reversed[l] = rise > WRONG_WAY_M && q.way == Way.RUN
        }

        for (l in lines.indices) ride(l)
        changes()
        transfers()

        // ---- the edges by their first node
        head = IntArray(size + 1)
        for (i in 0 until cnt) head[tmpFrom[i] + 1]++
        for (i in 0 until size) head[i + 1] += head[i]
        eTo = IntArray(cnt); eKind = ByteArray(cnt); eSec = FloatArray(cnt); eKm = FloatArray(cnt)
        val put = head.copyOf()
        for (i in 0 until cnt) {
            val o = put[tmpFrom[i]]++
            eTo[o] = tmpTo[i]; eKind[o] = tmpKind[i]; eSec[o] = tmpSec[i]; eKm[o] = tmpKm[i]
        }
        tmpFrom = IntArray(0); tmpTo = IntArray(0); tmpKind = ByteArray(0); tmpSec = FloatArray(0); tmpKm = FloatArray(0)
    }

    private fun flatLength(pts: FloatArray): Float {
        val w = LineWalk(pts, radiusKm)
        return w.length
    }

    private fun edge(a: Int, b: Int, kind: Byte, sec: Float, km: Float) {
        if (cnt == tmpFrom.size) {
            val c = cnt * 2
            tmpFrom = tmpFrom.copyOf(c); tmpTo = tmpTo.copyOf(c); tmpKind = tmpKind.copyOf(c); tmpSec = tmpSec.copyOf(c); tmpKm = tmpKm.copyOf(c)
        }
        tmpFrom[cnt] = a; tmpTo[cnt] = b; tmpKind[cnt] = kind; tmpSec[cnt] = sec; tmpKm[cnt] = km
        cnt++
    }

    private fun ride(l: Int) {
        val q = lines[l]
        val a = from[l]; val b = to[l]
        if (q.isLift) {
            val sec = rideSeconds(l) + WAIT_S
            val lo = if (reversed[l]) b - 1 else a
            val hi = if (reversed[l]) a else b - 1
            edge(lo, hi, RIDE, sec, lengthKm[l])
            if (twoWay[l]) edge(hi, lo, RIDE, sec, lengthKm[l])
            return
        }
        for (i in a until b - 1) {
            val u = if (reversed[l]) i + 1 else i
            val v = if (reversed[l]) i else i + 1
            val km = nAlong[i + 1] - nAlong[i]
            // how steep it is here, over a piece long enough to mean something
            val i0 = max(a, i - 3); val i1 = min(b - 1, i + 4)
            var drop = (nh[i0] - nh[i1]) / max(1f, (nAlong[i1] - nAlong[i0]) * 1000f)
            if (reversed[l]) drop = -drop
            edge(u, v, SKI, km * 1000f / runSpeed(q, drop), km)
            edge(v, u, if (q.way == Way.LINK) SKI else WALK, if (q.way == Way.LINK) km * 1000f / runSpeed(q, -drop) else walkSeconds(km, nh[u] - nh[v]), km)
        }
    }

    private fun runSpeed(q: NetLine, drop: Float): Float {
        val v = when (q.grade) {
            NetLine.BLUE -> 4.4f
            NetLine.RED -> 4.6f
            NetLine.BLACK -> 3.5f
            NetLine.OFF_PISTE -> 2.6f
            else -> 4f
        }
        return when {
            drop < -0.03f -> 0.8f            // up hill on skis
            drop < 0.02f -> 1.9f             // pushing along the flat
            drop < 0.06f -> min(v, 3.2f)
            else -> v
        }
    }

    fun rideSeconds(l: Int): Float {
        val q = lines[l]
        val usual = lengthKm[l] * 1000f / max(0.4f, q.speed)
        // (a lift in two sections often carries the time of the whole ride on each of them)
        return if (q.rideS >= 20 && q.rideS < usual * 1.7f && q.rideS > usual * 0.4f) q.rideS.toFloat() else usual
    }

    /** Where one changes from a line to another: the nearest node of every other line that comes close. */
    private fun changes() {
        val cell = STATION_KM
        val grid = HashMap<Long, IntArray>()
        val fill = HashMap<Long, Int>()
        fun key(x: Int, y: Int, z: Int): Long = ((x + 4096L) shl 28) or ((y + 4096L) shl 14) or (z + 4096L)
        fun c(v: Float) = floor(v / cell).toInt()
        for (i in 0 until size) {
            val k = key(c(nx[i]), c(ny[i]), c(nz[i]))
            val k0 = fill[k] ?: 0
            var arr = grid[k] ?: IntArray(8)
            if (k0 == arr.size) arr = arr.copyOf(k0 * 2)
            arr[k0] = i
            grid[k] = arr; fill[k] = k0 + 1
        }
        val bestD = FloatArray(lines.size) { Float.MAX_VALUE }
        val bestN = IntArray(lines.size)
        val touched = IntArray(lines.size)
        for (i in 0 until size) {
            val mine = lines[nLine[i]]
            var t = 0
            val cx = c(nx[i]); val cy = c(ny[i]); val cz = c(nz[i])
            for (x in cx - 1..cx + 1) for (y in cy - 1..cy + 1) for (z in cz - 1..cz + 1) {
                val k = key(x, y, z)
                val arr = grid[k] ?: continue
                for (j in 0 until fill.getValue(k)) {
                    val o = arr[j]
                    val ol = nLine[o]
                    if (ol == nLine[i]) continue
                    val d = flat(i, o)
                    val reach = if (mine.isLift || lines[ol].isLift) STATION_KM else CROSS_KM
                    if (d > reach) continue
                    if (bestD[ol] == Float.MAX_VALUE) touched[t++] = ol
                    if (d < bestD[ol]) {
                        bestD[ol] = d; bestN[ol] = o
                    }
                }
            }
            for (q in 0 until t) {
                val ol = touched[q]; val o = bestN[ol]; val d = bestD[ol]
                bestD[ol] = Float.MAX_VALUE
                val go = changeSeconds(d, nh[o] - nh[i])
                val back = changeSeconds(d, nh[i] - nh[o])
                edge(i, o, CHANGE, go, d)
                edge(o, i, CHANGE, back, d)
            }
        }
    }

    private fun changeSeconds(km: Float, climbM: Float): Float =
        5f + if (climbM < -2f && km < CROSS_KM) km * 1000f / 2.2f else walkSeconds(km, climbM)

    /**
     * Parts of the site that skis and lifts do not connect. First everything is made one piece,
     * then every dead end in a valley gets a way out: to the nearest lift that goes up again.
     */
    private fun transfers() {
        if (size == 0) return
        // ---- one piece
        val uf = IntArray(size) { it }
        fun find(a0: Int): Int {
            var a = a0
            while (uf[a] != a) {
                uf[a] = uf[uf[a]]; a = uf[a]
            }
            return a
        }
        for (i in 0 until cnt) {
            val a = find(tmpFrom[i]); val b = find(tmpTo[i])
            if (a != b) uf[a] = b
        }
        val ends = IntArray(lines.size * 2) { if (it and 1 == 0) from[it shr 1] else to[it shr 1] - 1 }
        val lowest = HashMap<Int, Float>()
        for (i in 0 until size) {
            val r = find(i)
            lowest[r] = min(lowest[r] ?: Float.MAX_VALUE, nh[i])
        }
        if (lowest.size > 1) {
            val root = IntArray(ends.size) { find(ends[it]) }
            val over = FloatArray(ends.size) { (nh[ends[it]] - lowest.getValue(root[it])) / 1000f }
            class Tie(val a: Int, val b: Int, val cost: Float)
            val best = HashMap<Long, Tie>()
            for (i in ends.indices) for (j in i + 1 until ends.size) {
                if (root[i] == root[j]) continue
                val c = flat(ends[i], ends[j]) + TRANSFER_HIGH * (over[i] + over[j])
                val k = (min(root[i], root[j]).toLong() shl 32) or max(root[i], root[j]).toLong()
                val b = best[k]
                if (b == null || c < b.cost) best[k] = Tie(ends[i], ends[j], c)
            }
            for (t in best.values.sortedBy { it.cost }) {
                val a = find(t.a); val b = find(t.b)
                if (a == b) continue
                uf[a] = b
                transfer(t.a, t.b)
                transfer(t.b, t.a)
            }
        }
        // ---- ways out of the dead ends. A way out may lead into a corner that itself only comes back
        // here, so it is done again until nothing is closed in
        val doors = lines.indices.filter { lines[it].way == Way.LIFT }.map { if (reversed[it]) to[it] - 1 else from[it] }
        for (round in 0 until DEAD_END_ROUNDS) if (!openDeadEnds(doors)) break
        for (round in 0 until DEAD_END_ROUNDS) if (!reachLonelyStarts(ends)) break
    }

    /** The bottom of a lift that nothing comes to (no run ends there, the map shows none): a way to it from the nearest place. */
    private fun reachLonelyStarts(ends: IntArray): Boolean {
        val comp = strong(walking = true)
        val starts = comp.toHashSet()
        for (i in 0 until cnt) if (comp[tmpFrom[i]] != comp[tmpTo[i]]) starts.remove(comp[tmpTo[i]])
        val sizes = HashMap<Int, Int>()
        for (c in comp) sizes[c] = (sizes[c] ?: 0) + 1
        starts.remove(sizes.maxByOrNull { it.value }?.key ?: return false)
        var opened = false
        for (i in ends) {
            if (!starts.remove(comp[i])) continue
            val o = ends.filter { comp[it] != comp[i] }.minByOrNull { flat(it, i) + TRANSFER_HIGH * kotlin.math.abs(nh[it] - nh[i]) / 1000f } ?: continue
            transfer(o, i)
            opened = true
        }
        return opened
    }

    /** One round of ways out, false = there was nothing to open. */
    private fun openDeadEnds(doors: List<Int>): Boolean {
        val comp = strong()
        val sizes = HashMap<Int, Int>()
        for (c in comp) sizes[c] = (sizes[c] ?: 0) + 1
        val leaves = HashSet<Int>(sizes.keys)
        for (i in 0 until cnt) if (tmpKind[i] != WALK && comp[tmpFrom[i]] != comp[tmpTo[i]]) leaves.remove(comp[tmpFrom[i]])
        val main = sizes.maxByOrNull { it.value }?.key ?: return false
        leaves.remove(main)
        val low = HashMap<Int, Int>()
        for (i in 0 until size) if (comp[i] in leaves) {
            val o = low[comp[i]]
            if (o == null || nh[i] < nh[o]) low[comp[i]] = i
        }
        var opened = false
        for ((c, i) in low) {
            var best = -1
            var bestC = Float.MAX_VALUE
            for (o in doors) {
                if (comp[o] == c) continue
                val d = flat(i, o) + TRANSFER_HIGH * kotlin.math.abs(nh[o] - nh[i]) / 1000f
                if (d < bestC) {
                    bestC = d; best = o
                }
            }
            if (best >= 0) {
                transfer(i, best)
                opened = true
            }
        }
        return opened
    }

    private fun transfer(a: Int, b: Int) {
        val km = flat(a, b)
        val climb = nh[b] - nh[a]
        if (km < WALKABLE_KM && climb < 60f) edge(a, b, CHANGE, changeSeconds(km, climb), km)
        else edge(a, b, TRANSFER, 900f + km * 1.5f * 1000f / 8f, km)
    }

    /** Strongly connected parts by skis and lifts alone (walking up a run only counts when asked). */
    private fun strong(walking: Boolean = false): IntArray {
        val h = IntArray(size + 1)
        for (i in 0 until cnt) if (walking || tmpKind[i] != WALK) h[tmpFrom[i] + 1]++
        for (i in 0 until size) h[i + 1] += h[i]
        val nb = IntArray(h[size])
        val put = h.copyOf()
        for (i in 0 until cnt) if (walking || tmpKind[i] != WALK) nb[put[tmpFrom[i]]++] = tmpTo[i]
        // Tarjan without recursion
        val comp = IntArray(size) { -1 }
        val idx = IntArray(size) { -1 }
        val low = IntArray(size)
        val onStack = BooleanArray(size)
        val st = IntArray(size); var sp = 0
        val call = IntArray(size); val it = IntArray(size); var cp: Int
        var next = 0; var comps = 0
        for (s in 0 until size) {
            if (idx[s] >= 0) continue
            cp = 0
            call[cp] = s; it[cp] = h[s]; cp++
            idx[s] = next; low[s] = next; next++
            st[sp++] = s; onStack[s] = true
            while (cp > 0) {
                val v = call[cp - 1]
                if (it[cp - 1] < h[v + 1]) {
                    val w = nb[it[cp - 1]++]
                    if (idx[w] < 0) {
                        idx[w] = next; low[w] = next; next++
                        st[sp++] = w; onStack[w] = true
                        call[cp] = w; it[cp] = h[w]; cp++
                    } else if (onStack[w]) low[v] = min(low[v], idx[w])
                } else {
                    cp--
                    if (cp > 0) low[call[cp - 1]] = min(low[call[cp - 1]], low[v])
                    if (low[v] == idx[v]) {
                        while (true) {
                            val w = st[--sp]
                            onStack[w] = false; comp[w] = comps
                            if (w == v) break
                        }
                        comps++
                    }
                }
            }
        }
        return comp
    }

    /** Height of the ground in a direction (a unit vector), metres above the base sphere. */
    fun heightM(dir: FloatArray): Float = ground(dir[0], dir[1], dir[2]) * 1000f

    /** Kilometres between two nodes as the map shows them. */
    fun flat(a: Int, b: Int): Float = dist(nx[a], ny[a], nz[a], nx[b], ny[b], nz[b])

    companion object {
        const val STEP_KM = 0.025f
        /** Runs this close to each other are one snow field: one can ski across. */
        const val CROSS_KM = 0.035f
        /** From a station one walks this far to a run or to the next lift. */
        const val STATION_KM = 0.1f
        private const val WALKABLE_KM = 0.6f
        private const val FLAT_LIFT_M = 12f
        private const val WRONG_WAY_M = 25f
        private const val TRANSFER_HIGH = 5f
        private const val DEAD_END_ROUNDS = 12
        /** Getting on a lift: the queue, the gate, waiting for the cabin. */
        const val WAIT_S = 100f

        const val SKI: Byte = 0
        const val RIDE: Byte = 1
        /** Against a run, on foot. */
        const val WALK: Byte = 2
        /** From one line to another close by. */
        const val CHANGE: Byte = 3
        /** Not on skis at all: a bus, a taxi. */
        const val TRANSFER: Byte = 4

        /** On foot in ski boots: slow along, very slow up. */
        fun walkSeconds(km: Float, climbM: Float): Float = km * 1000f / 0.9f + max(0f, climbM) / 0.11f

        fun dist(ax: Float, ay: Float, az: Float, bx: Float, by: Float, bz: Float): Float {
            val x = ax - bx; val y = ay - by; val z = az - bz
            return sqrt(x * x + y * y + z * z)
        }
    }
}

/** Walks along a polyline that is measured on the base sphere (heights do not make it longer). */
internal class LineWalk(private val pts: FloatArray, private val radiusKm: Float) {
    private val n = pts.size / 3
    private val cum = FloatArray(n)
    private val flat = FloatArray(n * 3)

    init {
        for (i in 0 until n) {
            val o = i * 3
            val l = sqrt(pts[o] * pts[o] + pts[o + 1] * pts[o + 1] + pts[o + 2] * pts[o + 2])
            for (a in 0..2) flat[o + a] = pts[o + a] / l * radiusKm
            if (i > 0) cum[i] = cum[i - 1] + SkiNet.dist(flat[o], flat[o + 1], flat[o + 2], flat[o - 3], flat[o - 2], flat[o - 1])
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

    /** The point [s] km along, on the base sphere. */
    fun at(s: Float, out: FloatArray) {
        val i = seg(s)
        val j = min(n - 1, i + 1)
        val t = if (cum[j] > cum[i]) ((s - cum[i]) / (cum[j] - cum[i])).coerceIn(0f, 1f) else 0f
        for (a in 0..2) out[a] = flat[i * 3 + a] + (flat[j * 3 + a] - flat[i * 3 + a]) * t
        val l = sqrt(out[0] * out[0] + out[1] * out[1] + out[2] * out[2])
        for (a in 0..2) out[a] *= radiusKm / l
    }

    /** The same point at the height the line has there (a lift: on the cable). */
    fun high(s: Float, out: FloatArray) {
        val i = seg(s)
        val j = min(n - 1, i + 1)
        val t = if (cum[j] > cum[i]) ((s - cum[i]) / (cum[j] - cum[i])).coerceIn(0f, 1f) else 0f
        for (a in 0..2) out[a] = pts[i * 3 + a] + (pts[j * 3 + a] - pts[i * 3 + a]) * t
    }

    /** How far a point of the base sphere is from the line; [along] gets the place on it, km. */
    fun near(x: Float, y: Float, z: Float, along: FloatArray): Float {
        var best = Float.MAX_VALUE
        for (i in 0 until n - 1) {
            val o = i * 3
            val dx = flat[o + 3] - flat[o]; val dy = flat[o + 4] - flat[o + 1]; val dz = flat[o + 5] - flat[o + 2]
            val ll = dx * dx + dy * dy + dz * dz
            val t = if (ll > 0f) (((x - flat[o]) * dx + (y - flat[o + 1]) * dy + (z - flat[o + 2]) * dz) / ll).coerceIn(0f, 1f) else 0f
            val d = SkiNet.dist(x, y, z, flat[o] + dx * t, flat[o + 1] + dy * t, flat[o + 2] + dz * t)
            if (d < best) {
                best = d; along[0] = cum[i] + (cum[i + 1] - cum[i]) * t
            }
        }
        return best
    }
}
