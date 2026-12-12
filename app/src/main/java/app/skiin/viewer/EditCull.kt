package app.skiin.viewer

import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min

/**
 * Keeps the frame time of the map-edit layer independent of how much the users have drawn: the baked
 * buffers (patches on the snow, boulders, outlines and cables) are ordered by ground cell, and every
 * frame only the cells that can be on screen are sent to the GPU. With a few thousand recommendations
 * and the camera close to the snow that is a small part of the vertices.
 *
 * [ranges] = [FLOATS] values per cell: first vertex, vertex count, min x, min y, min z, max x, max y,
 * max z (frame metres, true altitude). Pure data; [spans] is called on the GL thread.
 */
internal class CullRanges(val ranges: FloatArray) {

    val count: Int get() = ranges.size / FLOATS
    private val c = FloatArray(4)

    /**
     * Writes the visible parts of the buffer to [out] as (first vertex, vertex count) pairs, neighbours
     * merged (unless [merge] is off: one pair per cell), and returns the number of pairs. [vpRel] is the camera matrix relative to the eye, the
     * vertices are placed like in the shaders: (x - ex, y - ey, (z - zRef) * exag - ez).
     */
    fun spans(vpRel: FloatArray, ex: Float, ey: Float, ez: Float, zRef: Float, exag: Float, marginM: Float, out: IntArray, merge: Boolean = true): Int {
        var n = 0
        var i = 0
        while (i + FLOATS <= ranges.size) {
            val first = ranges[i].toInt()
            val cnt = ranges[i + 1].toInt()
            if (cnt > 0 && visible(vpRel, ranges[i + 2] - marginM - ex, ranges[i + 3] - marginM - ey, (ranges[i + 4] - marginM - zRef) * exag - ez,
                    ranges[i + 5] + marginM - ex, ranges[i + 6] + marginM - ey, (ranges[i + 7] + marginM - zRef) * exag - ez)
            ) {
                if (merge && n > 0 && out[n * 2 - 2] + out[n * 2 - 1] == first) {
                    out[n * 2 - 1] += cnt
                } else if (n * 2 + 2 <= out.size) {
                    out[n * 2] = first
                    out[n * 2 + 1] = cnt
                    n++
                } else {
                    // out of room (cannot happen with out sized 2 * count): draw the rest in one piece
                    out[n * 2 - 1] = max(out[n * 2 - 1], first + cnt - out[n * 2 - 2])
                }
            }
            i += FLOATS
        }
        return n
    }

    /** False when all eight corners of the box are outside the same side of the view frustum. */
    private fun visible(m: FloatArray, x0: Float, y0: Float, z0: Float, x1: Float, y1: Float, z1: Float): Boolean {
        var left = 0; var right = 0; var below = 0; var above = 0; var behind = 0
        for (k in 0 until 8) {
            val x = if (k and 1 == 0) x0 else x1
            val y = if (k and 2 == 0) y0 else y1
            val z = if (k and 4 == 0) z0 else z1
            val cx = m[0] * x + m[4] * y + m[8] * z + m[12]
            val cy = m[1] * x + m[5] * y + m[9] * z + m[13]
            val cw = m[3] * x + m[7] * y + m[11] * z + m[15]
            if (cx < -cw) left++
            if (cx > cw) right++
            if (cy < -cw) below++
            if (cy > cw) above++
            if (cw < 0f) behind++
        }
        return left < 8 && right < 8 && below < 8 && above < 8 && behind < 8
    }

    companion object {
        const val FLOATS = 8
        val NONE = CullRanges(FloatArray(0))

        /**
         * Orders the primitives of a vertex buffer by ground cell. Every primitive is [prim] vertices of
         * [stride] floats that start with x, y, z; primitives keep their order inside a cell (the
         * translucent patches are blended in the order they were made).
         * @return the reordered buffer ([floats] values) and its cells
         */
        fun sort(data: FloatArray, floats: Int, stride: Int, prim: Int, cell: Float): Pair<FloatArray, CullRanges> {
            val step = stride * prim
            val n = floats / step
            if (n == 0) return FloatArray(0) to NONE
            // (cell, primitive) packed into one long: sorting them groups the primitives by cell and keeps
            // their order inside each cell - no hashing, no boxing, a few milliseconds for 100,000
            val keys = LongArray(n)
            for (i in 0 until n) {
                val o = i * step
                val cx = (floor(data[o] / cell).toInt() + 32768).coerceIn(0, 65535)
                val cy = (floor(data[o + 1] / cell).toInt() + 32768).coerceIn(0, 65535)
                keys[i] = (((cx shl 16) or cy).toLong() shl 32) or i.toLong()
            }
            keys.sort()
            val out = FloatArray(n * step)
            var cells = 1
            for (i in 0 until n) {
                System.arraycopy(data, (keys[i] and 0xFFFFFFFFL).toInt() * step, out, i * step, step)
                if (i > 0 && (keys[i] ushr 32) != (keys[i - 1] ushr 32)) cells++
            }
            val ranges = FloatArray(cells * FLOATS)
            var r = 0
            var from = 0
            for (i in 1..n) {
                if (i == n || (keys[i] ushr 32) != (keys[i - 1] ushr 32)) {
                    bounds(out, from, i - from, stride, prim, ranges, r)
                    r += FLOATS
                    from = i
                }
            }
            return out to CullRanges(ranges)
        }

        private fun bounds(data: FloatArray, firstPrim: Int, prims: Int, stride: Int, prim: Int, out: FloatArray, at: Int): FloatArray {
            var x0 = Float.MAX_VALUE; var y0 = Float.MAX_VALUE; var z0 = Float.MAX_VALUE
            var x1 = -Float.MAX_VALUE; var y1 = -Float.MAX_VALUE; var z1 = -Float.MAX_VALUE
            val from = firstPrim * prim
            val to = from + prims * prim
            for (v in from until to) {
                val o = v * stride
                val x = data[o]; val y = data[o + 1]; val z = data[o + 2]
                if (x.isNaN() || y.isNaN() || z.isNaN()) continue
                x0 = min(x0, x); x1 = max(x1, x)
                y0 = min(y0, y); y1 = max(y1, y)
                z0 = min(z0, z); z1 = max(z1, z)
            }
            out[at] = from.toFloat(); out[at + 1] = (prims * prim).toFloat()
            out[at + 2] = x0; out[at + 3] = y0; out[at + 4] = z0
            out[at + 5] = x1; out[at + 6] = y1; out[at + 7] = z1
            return out
        }
    }
}
