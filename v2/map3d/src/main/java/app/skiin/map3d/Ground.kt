package app.skiin.map3d

import app.skiin.core.sitedoc.Heights
import kotlin.math.floor

/**
 * The ground as it is drawn: the height grid smoothed onto a fine grid ([step] metres) over the rectangle the
 * map shows. The terrain mesh, the draping of the lines, the camera and the picking all ask this one surface,
 * so a ribbon lies on exactly the triangles that are on screen. x = east, y = north, z = up, in site metres.
 */
class Ground(
    grid: Heights, val x0: Int, val y0: Int, val cols: Int, val rows: Int, val step: Int,
    /**
     * minX, minY, maxX, maxY of the part that is shown. The mesh reaches further (whole chunks), but out there the
     * shader paints it as sky, and its heights repeat the edge of this rectangle instead of following the file.
     */
    val shown: IntArray = intArrayOf(x0, y0, x0 + cols * step, y0 + rows * step),
) {
    /** (cols + 1) x (rows + 1) heights, rows going north. */
    val z = FloatArray((cols + 1) * (rows + 1))
    val x1: Int get() = x0 + cols * step
    val y1: Int get() = y0 + rows * step
    var minZ = Float.MAX_VALUE; private set
    var maxZ = -Float.MAX_VALUE; private set

    init {
        for (j in 0..rows) for (i in 0..cols) {
            val x = (x0 + i * step).coerceIn(shown[0], shown[2])
            val y = (y0 + j * step).coerceIn(shown[1], shown[3])
            val v = grid.smooth(x.toDouble(), y.toDouble()) * Map3dRules.VERTICAL_SCALE
            z[j * (cols + 1) + i] = v
            if (v < minZ) minZ = v
            if (v > maxZ) maxZ = v
        }
    }

    fun inside(x: Double, y: Double): Boolean = x >= x0 && x <= x1 && y >= y0 && y <= y1

    /** Height of fine node ([i], [j]); outside the rectangle the edge repeats. */
    fun node(i: Int, j: Int): Float = z[j.coerceIn(0, rows) * (cols + 1) + i.coerceIn(0, cols)]

    /**
     * Height of the drawn surface at a point: each fine quad is two flat triangles split along the diagonal from
     * its east corner to its north corner, exactly as [TerrainMesh] draws it. Outside the rectangle the edge repeats.
     */
    fun heightAt(x: Double, y: Double): Float {
        val gx = ((x - x0) / step).coerceIn(0.0, cols.toDouble())
        val gy = ((y - y0) / step).coerceIn(0.0, rows.toDouble())
        val i = floor(gx).toInt().coerceAtMost(cols - 1)
        val j = floor(gy).toInt().coerceAtMost(rows - 1)
        val fx = (gx - i).toFloat()
        val fy = (gy - j).toFloat()
        val b = j * (cols + 1) + i
        val z00 = z[b]; val z10 = z[b + 1]; val z01 = z[b + cols + 1]; val z11 = z[b + cols + 2]
        return if (fx + fy <= 1f) z00 + fx * (z10 - z00) + fy * (z01 - z00)
        else z11 + (1f - fx) * (z01 - z11) + (1f - fy) * (z10 - z11)
    }

    companion object {
        /**
         * The ground rectangle for lines inside [bounds] (minE, minN, maxE, maxN): the bounds and a margin, grown
         * to whole terrain chunks. The fine step is [Map3dRules.FINE_STEP_M], doubled while the site is wider than
         * [Map3dRules.MAX_GROUND_QUADS] fine quads.
         */
        fun around(grid: Heights, bounds: IntArray): Ground {
            val m = Map3dRules.GROUND_MARGIN_M
            var step = Map3dRules.FINE_STEP_M
            var x0: Int; var y0: Int; var x1: Int; var y1: Int
            while (true) {
                val chunk = Map3dRules.CHUNK_QUADS * step
                x0 = Math.floorDiv(bounds[0] - m, chunk) * chunk
                y0 = Math.floorDiv(bounds[1] - m, chunk) * chunk
                x1 = -Math.floorDiv(-(bounds[2] + m), chunk) * chunk
                y1 = -Math.floorDiv(-(bounds[3] + m), chunk) * chunk
                // a site too wide for the ground texture gets a coarser fine grid
                if ((x1 - x0) / step <= Map3dRules.MAX_GROUND_QUADS && (y1 - y0) / step <= Map3dRules.MAX_GROUND_QUADS) break
                step *= 2
            }
            val shown = intArrayOf(bounds[0] - m, bounds[1] - m, bounds[2] + m, bounds[3] + m)
            return Ground(grid, x0, y0, (x1 - x0) / step, (y1 - y0) / step, step, shown)
        }
    }
}
