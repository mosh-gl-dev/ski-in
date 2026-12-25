package app.skiin.map3d

import kotlin.math.ceil
import kotlin.math.hypot

/**
 * One stretch of a route drawn over the map: a line in site metres (e0, n0, e1, n1, ...), its ARGB colour, and
 * [dashed] for a way that is walked between two legs and is no leg itself.
 */
class RouteLine(val xy: IntArray, val colour: Int, val dashed: Boolean = false)

/**
 * A navigation route as the map draws it: its stretches in travel order and the place it ends at. The top view
 * and the 3D view draw the same object, so the two never disagree about the way.
 */
class MapRoute(val lines: List<RouteLine>, val endE: Double, val endN: Double) {
    /** minE, minN, maxE, maxN over all stretches and the end. */
    val bounds: DoubleArray by lazy {
        val b = doubleArrayOf(endE, endN, endE, endN)
        for (l in lines) {
            var i = 0
            while (i + 1 < l.xy.size) {
                val e = l.xy[i].toDouble()
                val n = l.xy[i + 1].toDouble()
                if (e < b[0]) b[0] = e
                if (n < b[1]) b[1] = n
                if (e > b[2]) b[2] = e
                if (n > b[3]) b[3] = n
                i += 2
            }
        }
        b
    }

    /**
     * Every stretch with a point at least every [Map3dRules.ROUTE_STEP_M] metres, so that a long straight piece
     * follows the ground it is draped on instead of cutting through a ridge. x0, y0, x1, y1, ... per stretch.
     */
    internal val dense: List<DoubleArray> by lazy { lines.map { densify(it.xy, Map3dRules.ROUTE_STEP_M) } }

    companion object {
        /** [xy] with points added so that no two neighbours are more than [stepM] apart. Ends are kept exactly. */
        fun densify(xy: IntArray, stepM: Float): DoubleArray {
            val n = xy.size / 2
            if (n == 0) return DoubleArray(0)
            val out = ArrayList<Double>(n * 4)
            out.add(xy[0].toDouble()); out.add(xy[1].toDouble())
            for (i in 1 until n) {
                val ax = xy[i * 2 - 2].toDouble()
                val ay = xy[i * 2 - 1].toDouble()
                val bx = xy[i * 2].toDouble()
                val by = xy[i * 2 + 1].toDouble()
                val parts = ceil(hypot(bx - ax, by - ay) / stepM).toInt().coerceAtLeast(1)
                for (k in 1..parts) {
                    val t = k.toDouble() / parts
                    out.add(ax + (bx - ax) * t); out.add(ay + (by - ay) * t)
                }
            }
            return out.toDoubleArray()
        }
    }
}
