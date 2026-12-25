package app.skiin.core.sitedoc.ops

import app.skiin.core.sitedoc.Heights
import kotlin.math.floor

/**
 * The ops engine's [DocHeights]: bilinear exactly as ops.Heights.at (Python), over the grid of
 * app.skiin.core.sitedoc.Heights, the one reader of `sitedoc-heights/1` in core (the other session's file; this
 * class does not read the format itself).
 *
 * Why not core Heights.at directly: it returns Float and clamps at nx - 1, Python clamps at nx - 1.000001 and keeps
 * doubles; the difference (up to ~6e-5 m on the Ischgl probe points) can flip a close liftReversed or uphill/downhill
 * decision against the golden cases. [of] copies the int16 nodes out of a core Heights (at() returns a node's
 * value exactly), so both read the same file and the ops results stay bit-exact with ops.py.
 */
class HeightsGrid(
    val stepM: Double,
    val e0: Double,
    val n0: Double,
    val nx: Int,
    val ny: Int,
    private val h: ShortArray,
    val site: String? = null,
) : DocHeights {

    init {
        require(nx >= 2 && ny >= 2 && h.size == nx * ny) { "heights grid $nx x $ny with ${h.size} values" }
        require(stepM > 0) { "heights step $stepM" }
    }

    override fun at(e: Double, n: Double): Double {
        // Python int(math.floor(nan)) raises ValueError; floor(NaN).toInt() would be 0 here
        require(!e.isNaN() && !n.isNaN()) { "cannot convert float NaN to integer (height at $e, $n)" }
        val x = minOf(maxOf((e - e0) / stepM, 0.0), nx - 1.000001)
        val y = minOf(maxOf((n - n0) / stepM, 0.0), ny - 1.000001)
        val i = floor(x).toInt()
        val j = floor(y).toInt()
        val fx = x - i
        val fy = y - j
        val k = j * nx + i
        val a = h[k] + fx * (h[k + 1] - h[k])
        val b = h[k + nx] + fx * (h[k + nx + 1] - h[k + nx])
        return a + fy * (b - a)
    }

    companion object {
        /** The nodes of a core Heights grid, read back through its at() (exact at the nodes, edges included). */
        fun of(g: Heights): HeightsGrid {
            val step = g.stepM.toDouble()
            val h = ShortArray(g.nx * g.ny)
            for (j in 0 until g.ny) for (i in 0 until g.nx) {
                val v = g.at(g.e0 + i * step, g.n0 + j * step)
                val s = v.toInt()
                check(s.toFloat() == v && s in Short.MIN_VALUE..Short.MAX_VALUE) { "heights node ($i, $j) = $v is not an int16" }
                h[j * g.nx + i] = s.toShort()
            }
            return HeightsGrid(step, g.e0.toDouble(), g.n0.toDouble(), g.nx, g.ny, h, g.site.ifEmpty { null })
        }

        /** A `sitedoc-heights/1` text, read by core Heights.parse. */
        fun parse(text: String): HeightsGrid = of(Heights.parse(text))
    }
}
