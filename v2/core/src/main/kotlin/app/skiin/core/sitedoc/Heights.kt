package app.skiin.core.sitedoc

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.intOrNull
import java.util.Base64
import kotlin.math.floor

/** The height grid cannot be used. [message] says why. */
class HeightsError(message: String) : Exception(message)

/**
 * Ground heights of one site on a regular metre grid (`sitedoc-heights/1`), in the same east/north metres as
 * its [SiteDoc]. This is what tells uphill from downhill on the map. The heights are metres above the base of
 * the planet the site is drawn on, not above sea level: only differences between them mean anything.
 */
class Heights(
    val site: String,
    val stepM: Int,
    val e0: Int,
    val n0: Int,
    val nx: Int,
    val ny: Int,
    private val h: ShortArray,
) {
    init {
        if (nx < 2 || ny < 2 || stepM <= 0 || h.size.toLong() != nx.toLong() * ny) throw HeightsError("heights: bad grid $nx x $ny step $stepM with ${h.size} nodes")
    }

    /** Height at a place, interpolated between the four nodes around it; the edge value outside the grid. */
    fun at(e: Double, n: Double): Float {
        val fx = ((e - e0) / stepM).coerceIn(0.0, (nx - 1).toDouble())
        val fy = ((n - n0) / stepM).coerceIn(0.0, (ny - 1).toDouble())
        val ix = fx.toInt().coerceAtMost(nx - 2)
        val iy = fy.toInt().coerceAtMost(ny - 2)
        val u = fx - ix
        val v = fy - iy
        val a = h[iy * nx + ix] * (1 - u) + h[iy * nx + ix + 1] * u
        val b = h[(iy + 1) * nx + ix] * (1 - u) + h[(iy + 1) * nx + ix + 1] * u
        return (a * (1 - v) + b * v).toFloat()
    }

    /** The height of node ([i], [j]), rows going north; nodes outside the grid repeat the edge. */
    fun node(i: Int, j: Int): Float = h[j.coerceIn(0, ny - 1) * nx + i.coerceIn(0, nx - 1)].toFloat()

    /**
     * A smooth height at any place: Catmull-Rom through the nodes, so a drawn surface has no creases where the
     * cells meet. Passes through every node. The 3D map draws this one; [at] is the plain reading for rules.
     */
    fun smooth(e: Double, n: Double): Float {
        val gx = (e - e0) / stepM
        val gy = (n - n0) / stepM
        val i = floor(gx).toInt()
        val j = floor(gy).toInt()
        val tx = (gx - i).toFloat()
        val ty = (gy - j).toFloat()
        return cr(row(i, j - 1, tx), row(i, j, tx), row(i, j + 1, tx), row(i, j + 2, tx), ty)
    }

    private fun row(i: Int, j: Int, t: Float): Float = cr(node(i - 1, j), node(i, j), node(i + 1, j), node(i + 2, j), t)

    private fun cr(p0: Float, p1: Float, p2: Float, p3: Float, t: Float): Float =
        p1 + 0.5f * t * (p2 - p0 + t * (2f * p0 - 5f * p1 + 4f * p2 - p3 + t * (3f * (p1 - p2) + p3 - p0)))

    /** Whether a place lies inside the grid. Outside it [at] only repeats the edge. */
    fun covers(e: Double, n: Double): Boolean = e >= e0 && n >= n0 && e <= e0 + (nx - 1) * stepM && n <= n0 + (ny - 1) * stepM

    companion object {
        /** More nodes than any site has (a 200 km square at 100 m): a file that claims more is refused before memory is asked for. */
        private const val MAX_NODES = 4_000_000L

        /** A flat grid, for tests and for a site whose heights are not on the phone. */
        fun flat(height: Int = 0): Heights = Heights("", 100_000, -100_000, -100_000, 3, 3, ShortArray(9) { height.toShort() })

        /** A grid computed from a formula, for tests. */
        fun of(stepM: Int, e0: Int, n0: Int, nx: Int, ny: Int, f: (Int, Int) -> Double): Heights =
            Heights("", stepM, e0, n0, nx, ny, ShortArray(nx * ny) { f(e0 + (it % nx) * stepM, n0 + (it / nx) * stepM).toInt().toShort() })

        fun parse(text: String): Heights {
            val o = try {
                Json.parseToJsonElement(text) as? JsonObject
            } catch (e: Exception) {
                null
            } ?: throw HeightsError("heights: not a JSON object")
            fun str(k: String) = (o[k] as? JsonPrimitive)?.takeIf { it.isString }?.content
            fun int(k: String) = (o[k] as? JsonPrimitive)?.intOrNull ?: throw HeightsError("heights: missing $k")
            if (str("heights") != "sitedoc-heights/1") throw HeightsError("heights: unknown format ${str("heights")}")
            val nx = int("nx")
            val ny = int("ny")
            val step = int("step_m")
            if (nx < 2 || ny < 2 || step <= 0 || nx.toLong() * ny > MAX_NODES) throw HeightsError("heights: bad grid $nx x $ny step $step")
            val raw = try {
                Base64.getDecoder().decode(str("i16le_b64") ?: throw HeightsError("heights: missing i16le_b64"))
            } catch (e: IllegalArgumentException) {
                throw HeightsError("heights: bad base64")
            }
            if (raw.size.toLong() != nx.toLong() * ny * 2) throw HeightsError("heights: ${raw.size} bytes for $nx x $ny nodes")
            val h = ShortArray(nx * ny) { ((raw[it * 2].toInt() and 0xFF) or (raw[it * 2 + 1].toInt() shl 8)).toShort() }
            return Heights(str("site") ?: "", step, int("e0"), int("n0"), nx, ny, h)
        }
    }
}
