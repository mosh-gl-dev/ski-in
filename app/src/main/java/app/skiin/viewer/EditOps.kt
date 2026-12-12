package app.skiin.viewer

import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/**
 * Pure geometry behind the comfortable parts of the map editor (no Android, unit-tested in
 * EditOpsTest): what a brush stroke turns into when the finger lifts, the eraser, and the magnets.
 * All coordinates are frame metres, polylines are x, y pairs.
 */
internal object StrokeOps {

    fun length(pts: FloatArray, n: Int = pts.size / 2): Float {
        var len = 0f
        for (i in 1 until n) len += hypot(pts[i * 2] - pts[i * 2 - 2], pts[i * 2 + 1] - pts[i * 2 - 1])
        return len
    }

    /** Signed area of the polygon through the points (shoelace). */
    fun area(pts: FloatArray, n: Int = pts.size / 2): Float {
        var a = 0.0
        for (i in 0 until n) {
            val j = (i + 1) % n
            a += pts[i * 2].toDouble() * pts[j * 2 + 1] - pts[j * 2].toDouble() * pts[i * 2 + 1]
        }
        return (a / 2.0).toFloat()
    }

    /**
     * True when a brush stroke of [radius] came back to where it began and really goes AROUND something:
     * the user outlined an area and means all of it ("draw a loop to fill").
     * A stroke that only wiggles on the spot, or a long line whose ends happen to be near, is not a loop:
     * the enclosed area must be a fair part of what a circle of the same length would hold.
     */
    fun closesLoop(pts: FloatArray, n: Int, radius: Float): Boolean {
        if (n < 4) return false
        val len = length(pts, n)
        if (len < radius * 8f || len < 30f) return false
        val gap = hypot(pts[n * 2 - 2] - pts[0], pts[n * 2 - 1] - pts[1])
        if (gap > max(radius * 2.2f, len * 0.10f)) return false
        val a = abs(area(pts, n))
        val circle = len * len / (4f * Math.PI.toFloat())
        return a > circle * 0.22f && a > radius * radius * 12f
    }

    /** The corners of the polygon a closed stroke outlines (simplified; the last point is not repeated). */
    fun loopPolygon(pts: FloatArray, n: Int, radius: Float): FloatArray {
        val s = Shape.simplify(pts, n, max(2f, radius * 0.3f))
        var m = s.size / 2
        while (m > 3 && hypot(s[m * 2 - 2] - s[0], s[m * 2 - 1] - s[1]) < max(2f, radius * 0.6f)) m--
        return s.copyOf(m * 2)
    }

    fun reversed(pts: FloatArray): FloatArray {
        val n = pts.size / 2
        val out = FloatArray(pts.size)
        for (i in 0 until n) {
            out[i * 2] = pts[(n - 1 - i) * 2]
            out[i * 2 + 1] = pts[(n - 1 - i) * 2 + 1]
        }
        return out
    }

    /**
     * Two strokes of the same kind that touch end to end become ONE line: returns the joined polyline
     * when an end of [b] lies within [reach] metres of an end of [a], else null. The order of [a] is
     * kept (it is the older stroke), [b] is appended or prepended, reversed when needed.
     */
    fun join(a: FloatArray, b: FloatArray, reach: Float, maxPoints: Int = 1500): FloatArray? {
        val na = a.size / 2
        val nb = b.size / 2
        if (na == 0 || nb == 0 || na + nb > maxPoints) return null
        fun d(pa: Int, pb: Int): Float = hypot(a[pa * 2] - b[pb * 2], a[pa * 2 + 1] - b[pb * 2 + 1])
        val tailHead = d(na - 1, 0)
        val tailTail = d(na - 1, nb - 1)
        val headHead = d(0, 0)
        val headTail = d(0, nb - 1)
        val best = min(min(tailHead, tailTail), min(headHead, headTail))
        if (best > reach) return null
        return when (best) {
            tailHead -> a + b
            tailTail -> a + reversed(b)
            headTail -> b + a
            else -> reversed(b) + a
        }
    }

    /**
     * True when everything a stroke ([pts], [radius]) would paint is already painted by [by] (a brush
     * stroke of the same kind): painting over one's own forest again must not add a second record.
     */
    fun covered(pts: FloatArray, n: Int, radius: Float, by: Shape): Boolean {
        if (n == 0 || by.isPolygon && by.n < 3) return false
        val slack = max(1f, radius * 0.25f)
        for (i in 0 until n) {
            val x = pts[i * 2]
            val y = pts[i * 2 + 1]
            if (by.isPolygon) {
                if (!by.contains(x, y)) return false
            } else if (by.lineDist(x, y) + radius > by.radius + slack) {
                return false
            }
        }
        return true
    }

    /** The polyline with a point every [step] metres (corners are kept as they fall). */
    fun resample(pts: FloatArray, n: Int, step: Float): FloatArray {
        if (n <= 1) return pts.copyOf(n * 2)
        val out = ArrayList<Float>(n * 4)
        out.add(pts[0]); out.add(pts[1])
        for (i in 1 until n) {
            val ax = pts[i * 2 - 2]; val ay = pts[i * 2 - 1]
            val bx = pts[i * 2]; val by = pts[i * 2 + 1]
            val len = hypot(bx - ax, by - ay)
            val parts = max(1, Math.ceil((len / max(0.1f, step)).toDouble()).toInt())
            for (k in 1..parts) {
                out.add(ax + (bx - ax) * k / parts)
                out.add(ay + (by - ay) * k / parts)
            }
        }
        return FloatArray(out.size) { out[it] }
    }

    /**
     * The eraser: what is left of a brush stroke ([pts], [radius]) after the eraser path ([eraser],
     * [eraserRadius]) went over it. Null = the eraser did not touch it. An empty list = nothing is left.
     * Otherwise one or more pieces (a stroke cut in the middle becomes two).
     */
    fun erase(pts: FloatArray, radius: Float, eraser: FloatArray, eraserN: Int, eraserRadius: Float): List<FloatArray>? {
        val n = pts.size / 2
        if (n == 0 || eraserN == 0) return null
        val cut = eraserRadius + radius * 0.6f
        val step = max(1f, min(radius, eraserRadius) * 0.5f)
        val dense = if (n == 1) pts.copyOf(2) else resample(pts, n, step)
        val m = dense.size / 2
        val gone = BooleanArray(m)
        var any = false
        for (i in 0 until m) {
            if (Shape.polylineDist(eraser, eraserN, dense[i * 2], dense[i * 2 + 1]) < cut) {
                gone[i] = true
                any = true
            }
        }
        if (!any) return null
        val pieces = ArrayList<FloatArray>()
        var from = -1
        for (i in 0..m) {
            val keep = i < m && !gone[i]
            if (keep && from < 0) from = i
            if (!keep && from >= 0) {
                val piece = dense.copyOfRange(from * 2, i * 2)
                pieces.add(Shape.simplify(piece, piece.size / 2, max(0.8f, radius * 0.12f)))
                from = -1
            }
        }
        return pieces
    }

    /** A polygon with a new corner at (x, y) after corner [after] (so between it and the next one). */
    fun insertCorner(pts: FloatArray, after: Int, x: Float, y: Float): FloatArray {
        val n = pts.size / 2
        val at = (after + 1).coerceIn(0, n)
        val out = FloatArray(pts.size + 2)
        System.arraycopy(pts, 0, out, 0, at * 2)
        out[at * 2] = x
        out[at * 2 + 1] = y
        System.arraycopy(pts, at * 2, out, at * 2 + 2, (n - at) * 2)
        return out
    }

    fun removeCorner(pts: FloatArray, index: Int): FloatArray {
        val n = pts.size / 2
        if (index < 0 || index >= n) return pts
        val out = FloatArray(pts.size - 2)
        System.arraycopy(pts, 0, out, 0, index * 2)
        System.arraycopy(pts, index * 2 + 2, out, index * 2, (n - 1 - index) * 2)
        return out
    }
}

/** The magnets of the editor: lift stations snap to the lift lines found in the GPS data, pistes to the runs. */
internal object EditSnap {

    /**
     * @param end 0 = the base of the trace, 1 = its top, -1 = somewhere along it
     */
    class Hit(val x: Float, val y: Float, val trace: Int, val end: Int, val dist: Float)

    /**
     * The point of the detected lift lines that (x, y) should snap to, or null when none is within
     * [reach] metres. The two ends of a trace are its stations, and a station is what one usually
     * means: a point within [reach] of the line whose foot on the line is within [reach] of an end
     * snaps to that end, and an end also pulls from beyond the line (up to 1.6 x [reach]).
     * @param traces polylines with [stride] floats per point (x, y first), base first
     */
    fun toTraces(traces: List<FloatArray>, stride: Int, x: Float, y: Float, reach: Float): Hit? {
        val hit = nearest(traces, stride, x, y, reach) ?: return null
        if (hit.end >= 0) return hit
        val p = traces[hit.trace]
        val n = p.size / stride
        var best = hit
        var bestD = reach
        for (end in 0 until 2) {
            val o = if (end == 0) 0 else (n - 1) * stride
            val d = hypot(p[o] - hit.x, p[o + 1] - hit.y)
            if (d <= bestD) {
                bestD = d
                best = Hit(p[o], p[o + 1], hit.trace, end, hypot(p[o] - x, p[o + 1] - y))
            }
        }
        return best
    }

    private fun nearest(traces: List<FloatArray>, stride: Int, x: Float, y: Float, reach: Float): Hit? {
        var best: Hit? = null
        var bestScore = Float.MAX_VALUE
        for (t in traces.indices) {
            val p = traces[t]
            val n = p.size / stride
            if (n < 2) continue
            for (end in 0 until 2) {
                val o = if (end == 0) 0 else (n - 1) * stride
                val d = hypot(p[o] - x, p[o + 1] - y)
                // an end wins over a mid point that is up to 1.6 times closer
                if (d <= reach * 1.6f && d / 1.6f < bestScore) {
                    bestScore = d / 1.6f
                    best = Hit(p[o], p[o + 1], t, end, d)
                }
            }
            for (i in 0 until n - 1) {
                val ax = p[i * stride]; val ay = p[i * stride + 1]
                val bx = p[(i + 1) * stride]; val by = p[(i + 1) * stride + 1]
                val dx = bx - ax; val dy = by - ay
                val len2 = dx * dx + dy * dy
                val u = if (len2 > 1e-9f) (((x - ax) * dx + (y - ay) * dy) / len2).coerceIn(0f, 1f) else 0f
                val qx = ax + dx * u; val qy = ay + dy * u
                val d = hypot(qx - x, qy - y)
                if (d <= reach && d < bestScore) {
                    bestScore = d
                    best = Hit(qx, qy, t, -1, d)
                }
            }
        }
        return best
    }

    /**
     * Pulls a hand-drawn line onto the crest of a field (the centre of a recorded run): every point may
     * move up to [maxMove] metres ACROSS the line to where [field] is largest, but only where the field
     * is at least [minValue] there (elsewhere nobody skied: the line stays as drawn). The result is
     * smoothed along the line so single points do not jump. Returns the points and how many moved.
     */
    fun toRidge(pts: FloatArray, n: Int, maxMove: Float, step: Float, minValue: Float, field: (Float, Float) -> Float, moved: IntArray? = null): FloatArray {
        val out = pts.copyOf(n * 2)
        if (n < 2 || maxMove <= 0f) return out
        val off = FloatArray(n)
        val nxs = FloatArray(n)
        val nys = FloatArray(n)
        var count = 0
        for (i in 0 until n) {
            val i0 = max(0, i - 1)
            val i1 = min(n - 1, i + 1)
            val dx = pts[i1 * 2] - pts[i0 * 2]
            val dy = pts[i1 * 2 + 1] - pts[i0 * 2 + 1]
            val len = hypot(dx, dy)
            if (len < 1e-3f) continue
            val nx = dy / len
            val ny = -dx / len
            nxs[i] = nx; nys[i] = ny
            var bestV = field(pts[i * 2], pts[i * 2 + 1])
            if (bestV.isNaN()) bestV = 0f
            var bestO = 0f
            var o = -maxMove
            while (o <= maxMove + 1e-3f) {
                val v = field(pts[i * 2] + nx * o, pts[i * 2 + 1] + ny * o)
                // a clearly better place only: a flat field must not drag the line about
                if (!v.isNaN() && v > bestV + 0.02f + abs(o) * 0.0005f) {
                    bestV = v
                    bestO = o
                }
                o += step
            }
            if (bestV >= minValue && bestO != 0f) {
                off[i] = bestO
                count++
            }
        }
        if (count == 0) {
            moved?.set(0, 0)
            return out
        }
        // smooth the offsets along the line (two passes of 1-2-1)
        var a = off
        for (pass in 0 until 2) {
            val b = FloatArray(n)
            for (i in 0 until n) {
                val p = a[max(0, i - 1)]
                val q = a[min(n - 1, i + 1)]
                b[i] = (p + 2f * a[i] + q) / 4f
            }
            a = b
        }
        for (i in 0 until n) {
            out[i * 2] = pts[i * 2] + nxs[i] * a[i]
            out[i * 2 + 1] = pts[i * 2 + 1] + nys[i] * a[i]
        }
        moved?.set(0, count)
        return out
    }

    /** Rounds a length to a "nice" step for the handles: 1 m below 20, 5 m below 100, else 10 m. */
    fun nice(v: Float): Float {
        val a = abs(v)
        val s = if (a < 20f) 1f else if (a < 100f) 5f else 10f
        return Math.round(v / s) * s
    }

    fun dist(ax: Float, ay: Float, bx: Float, by: Float): Float = sqrt((ax - bx) * (ax - bx) + (ay - by) * (ay - by))
}
