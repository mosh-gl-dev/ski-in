package app.skiin.core.day

import app.skiin.core.Rules
import kotlin.math.hypot

/**
 * Stage 7 of the cleanup for runs: which run every point of a measured stretch is on. A point is never moved
 * (the skier's turns are real, and a run is wide); the snap only names the run. Decided for the whole stretch
 * at once, so one point that lies nearer to a neighbouring run does not change the name.
 */
internal object RunSnap {
    /** What it costs to be off every run, as metres of distance. */
    private const val OFF_COST = Rules.RUN_SNAP_M
    /** Changing run costs as much as being nearer by the switch distance for the switch time, at a point a second. */
    private const val SWITCH_COST = Rules.DAY_RUN_SWITCH_M * (Rules.DAY_RUN_SWITCH_MS / 1000)

    /** Index into [DayNet.runs] for every point, -1 off the runs. */
    fun assign(net: DayNet, t: LongArray, e: DoubleArray, n: DoubleArray): IntArray {
        val m = t.size
        val out = IntArray(m) { -1 }
        if (m == 0) return out
        val cand = ArrayList<IntArray>(m)
        val cost = ArrayList<DoubleArray>(m)
        val down = DoubleArray(3)
        for (i in 0 until m) {
            // direction of travel, when a neighbour within 10 s says one
            val a = if (i > 0 && t[i] - t[i - 1] <= Rules.DAY_MEASURED_GAP_MS) i - 1 else i
            val b = if (i + 1 < m && t[i + 1] - t[i] <= Rules.DAY_MEASURED_GAP_MS) i + 1 else i
            val dx = e[b] - e[a]
            val dy = n[b] - n[a]
            val dt = (t[b] - t[a]) / 1000.0
            val moving = dt > 0 && hypot(dx, dy) / dt >= Rules.STOP_SPEED_MPS && hypot(dx, dy) >= Rules.DAY_HEADING_MIN_M
            val runs = ArrayList<Int>()
            val costs = ArrayList<Double>()
            runs.add(-1); costs.add(OFF_COST)
            for (s in net.near(e[i], n[i], Rules.RUN_SNAP_M)) {
                if (moving) {
                    net.downAt(s.node, down)
                    // against the run only where it is nearly flat
                    if (down[2] >= Rules.DAY_FLAT_SLOPE && NetLift.angle(dx, dy, down[0], down[1]) > Rules.DAY_RUN_HEADING_DEG) continue
                }
                val k = runs.indexOf(s.run)
                if (k < 0) {
                    runs.add(s.run); costs.add(s.dist)
                } else if (s.dist < costs[k]) costs[k] = s.dist
            }
            cand.add(runs.toIntArray()); cost.add(costs.toDoubleArray())
        }
        // the cheapest chain of runs through the stretch
        val back = ArrayList<IntArray>(m)
        var total = cost[0].copyOf()
        back.add(IntArray(total.size) { -1 })
        for (i in 1 until m) {
            val c = cand[i]
            val now = DoubleArray(c.size)
            val from = IntArray(c.size)
            for (k in c.indices) {
                var best = Double.MAX_VALUE
                var arg = 0
                for (q in cand[i - 1].indices) {
                    val v = total[q] + if (cand[i - 1][q] == c[k]) 0.0 else SWITCH_COST
                    if (v < best) {
                        best = v; arg = q
                    }
                }
                now[k] = best + cost[i][k]; from[k] = arg
            }
            total = now; back.add(from)
        }
        var k = total.indices.minByOrNull { total[it] } ?: 0
        for (i in m - 1 downTo 0) {
            out[i] = cand[i][k]
            k = back[i][k].coerceAtLeast(0)
        }
        return out
    }
}
