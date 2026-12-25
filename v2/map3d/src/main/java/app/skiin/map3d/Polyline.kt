package app.skiin.map3d

import app.skiin.core.sitedoc.Line
import kotlin.math.ceil
import kotlin.math.hypot

/** Polyline helpers shared by the runs and the lifts. Points are x0, y0, x1, y1 ... in site metres. */
internal object Polyline {
    /** The points of a document line without repeated points. */
    fun clean(line: Line): DoubleArray {
        val out = DoubleArray(line.xy.size)
        var n = 0
        var i = 0
        while (i < line.xy.size) {
            val x = line.xy[i].toDouble()
            val y = line.xy[i + 1].toDouble()
            if (n == 0 || x != out[n - 2] || y != out[n - 1]) { out[n] = x; out[n + 1] = y; n += 2 }
            i += 2
        }
        return out.copyOf(n)
    }

    /**
     * A smooth curve through every point of [p] (Catmull-Rom), sampled at most [step] metres apart.
     * The document points stay on the curve, so what is edited in the JSON is where the line goes.
     */
    fun smooth(p: DoubleArray, step: Float): DoubleArray {
        val n = p.size / 2
        if (n < 2) return p
        val out = ArrayList<Double>(p.size * 4)
        fun px(i: Int) = p[i.coerceIn(0, n - 1) * 2]
        fun py(i: Int) = p[i.coerceIn(0, n - 1) * 2 + 1]
        fun cr(a: Double, b: Double, c: Double, d: Double, t: Double) =
            b + 0.5 * t * (c - a + t * (2 * a - 5 * b + 4 * c - d + t * (3 * (b - c) + d - a)))
        out.add(px(0)); out.add(py(0))
        for (i in 0 until n - 1) {
            val parts = ceil(hypot(px(i + 1) - px(i), py(i + 1) - py(i)) / step).toInt().coerceAtLeast(1)
            for (k in 1..parts) {
                val t = k.toDouble() / parts
                out.add(cr(px(i - 1), px(i), px(i + 1), px(i + 2), t))
                out.add(cr(py(i - 1), py(i), py(i + 1), py(i + 2), t))
            }
        }
        return out.toDoubleArray()
    }

    /** Points every [step] metres at most along the straight segments of [p]; the corners stay. */
    fun resample(p: DoubleArray, step: Float): DoubleArray {
        val n = p.size / 2
        if (n < 2) return p
        val out = ArrayList<Double>(p.size * 2)
        out.add(p[0]); out.add(p[1])
        for (i in 0 until n - 1) {
            val ax = p[i * 2]; val ay = p[i * 2 + 1]; val bx = p[i * 2 + 2]; val by = p[i * 2 + 3]
            val parts = ceil(hypot(bx - ax, by - ay) / step).toInt().coerceAtLeast(1)
            for (k in 1..parts) {
                val t = k.toDouble() / parts
                out.add(ax + (bx - ax) * t); out.add(ay + (by - ay) * t)
            }
        }
        return out.toDoubleArray()
    }

    fun length(p: DoubleArray): Double {
        var s = 0.0
        var i = 2
        while (i < p.size) { s += hypot(p[i] - p[i - 2], p[i + 1] - p[i - 1]); i += 2 }
        return s
    }
}
