package app.skiin.map3d

import app.skiin.core.sitedoc.Lift
import app.skiin.core.sitedoc.SiteDoc
import kotlin.math.hypot
import kotlin.math.max

/**
 * The lifts of a site: cables hanging over the ground with pylons under them, and a small house at each end
 * of every section.
 *
 * [cables] holds screen-facing line segments, four vertices each: this end x, y, z | other end x, y, z |
 * side (-1, 1; -2, 2 at the far end), half width in metres, smallest half width in dp | r, g, b.
 * [stations] holds boxes, as triangles: centre x, y, z | offset from the centre in metres | normal | r, g, b.
 */
class Lifts(doc: SiteDoc, ground: Ground) {
    val cables: FloatArray
    val cableIndices: IntArray
    val stations: FloatArray
    /** Cable heights of the last lift line built, for tests: x, y, z per sample. */
    internal val samples = ArrayList<FloatArray>()

    init {
        val c = FloatList()
        val ci = IntList()
        val s = FloatList()
        for (lift in doc.lifts) for (line in lift.lines) {
            val p = Polyline.resample(Polyline.clean(line), Map3dRules.CABLE_STEP_M)
            if (p.size >= 4) add(c, ci, s, p, lift, ground)
        }
        cables = c.toArray()
        cableIndices = ci.toArray()
        stations = s.toArray()
    }

    private fun add(c: FloatList, ci: IntList, s: FloatList, p: DoubleArray, lift: Lift, ground: Ground) {
        val n = p.size / 2
        val low = lift.liftKind == "drag" || lift.liftKind == "carpet" || lift.liftKind == "zip"
        val height = if (low) Map3dRules.CABLE_LOW_HEIGHT_M else Map3dRules.CABLE_HEIGHT_M
        val z = FloatArray(n) { ground.heightAt(p[it * 2], p[it * 2 + 1]) + height }
        // a cable does not dip into every hollow: lift each sample to the chord of its neighbours until it hangs
        // like a rope over the high points, never lower than its height over the ground
        if (!low) repeat(Map3dRules.CABLE_RELAX_PASSES) {
            for (i in 1 until n - 1) z[i] = max(z[i], (z[i - 1] + z[i + 1]) / 2f)
        }
        val xyz = FloatArray(n * 3)
        for (i in 0 until n) { xyz[i * 3] = p[i * 2].toFloat(); xyz[i * 3 + 1] = p[i * 2 + 1].toFloat(); xyz[i * 3 + 2] = z[i] }
        samples.add(xyz)
        val colour = if (lift.open) MapColors.LIFT else MapColors.DIM
        for (i in 0 until n - 1) {
            segment(
                c, ci, xyz[i * 3], xyz[i * 3 + 1], xyz[i * 3 + 2], xyz[i * 3 + 3], xyz[i * 3 + 4], xyz[i * 3 + 5],
                Map3dRules.CABLE_HALF_WIDTH_M, Map3dRules.CABLE_MIN_HALF_DP, colour,
            )
        }
        if (!low) {
            var i = Map3dRules.PYLON_EVERY
            while (i < n - 2) {
                val g = ground.heightAt(p[i * 2], p[i * 2 + 1])
                segment(
                    c, ci, xyz[i * 3], xyz[i * 3 + 1], g, xyz[i * 3], xyz[i * 3 + 1], xyz[i * 3 + 2],
                    // no smallest width: from far away the pylons fade out and leave the cable alone
                    Map3dRules.CABLE_HALF_WIDTH_M * Map3dRules.PYLON_WIDTH_SHARE, 0f, MapColors.DIM,
                )
                i += Map3dRules.PYLON_EVERY
            }
        }
        val shrink = if (low) Map3dRules.STATION_LOW_SHARE else 1f
        station(s, p, 0, 1, ground, shrink, colour)
        station(s, p, n - 1, n - 2, ground, shrink, colour)
    }

    private fun segment(
        c: FloatList, ci: IntList,
        ax: Float, ay: Float, az: Float, bx: Float, by: Float, bz: Float, half: Float, minDp: Float, colour: Int,
    ) {
        val first = c.size / CABLE_FLOATS
        fun vertex(x: Float, y: Float, z: Float, ox: Float, oy: Float, oz: Float, side: Float) {
            c.add(x); c.add(y); c.add(z); c.add(ox); c.add(oy); c.add(oz)
            c.add(side); c.add(half); c.add(minDp)
            c.add(MapColors.r(colour)); c.add(MapColors.g(colour)); c.add(MapColors.b(colour))
        }
        // side: -1 and 1 are the two edges of the line at this end, -2 and 2 the same two edges at the far end
        // (there the shader, which works from the direction to the other end, has to turn the other way)
        vertex(ax, ay, az, bx, by, bz, -1f); vertex(ax, ay, az, bx, by, bz, 1f)
        vertex(bx, by, bz, ax, ay, az, -2f); vertex(bx, by, bz, ax, ay, az, 2f)
        ci.add(first); ci.add(first + 1); ci.add(first + 2)
        ci.add(first + 1); ci.add(first + 3); ci.add(first + 2)
    }

    /** A box at point [at] of the line, its long side along the direction to point [towards]. */
    private fun station(s: FloatList, p: DoubleArray, at: Int, towards: Int, ground: Ground, shrink: Float, roof: Int) {
        val x = p[at * 2]
        val y = p[at * 2 + 1]
        var dx = p[towards * 2] - x
        var dy = p[towards * 2 + 1] - y
        val dl = hypot(dx, dy)
        if (dl > 0.0) { dx /= dl; dy /= dl } else { dx = 1.0; dy = 0.0 }
        val hl = Map3dRules.STATION_LENGTH_M / 2f * shrink
        val hw = Map3dRules.STATION_WIDTH_M / 2f * shrink
        val top = Map3dRules.STATION_HEIGHT_M * shrink
        val bottom = -Map3dRules.STATION_SINK_M
        val cz = ground.heightAt(x, y)
        fun corner(u: Float, w: Float, h: Float, nx: Float, ny: Float, nz: Float, colour: Int) {
            s.add(x.toFloat()); s.add(y.toFloat()); s.add(cz)
            s.add((dx * u - dy * w).toFloat()); s.add((dy * u + dx * w).toFloat()); s.add(h)
            s.add(nx); s.add(ny); s.add(nz)
            s.add(MapColors.r(colour)); s.add(MapColors.g(colour)); s.add(MapColors.b(colour))
        }
        fun quad(u: FloatArray, w: FloatArray, h: FloatArray, nu: Float, nw: Float, nz: Float, colour: Int) {
            val nx = (dx * nu - dy * nw).toFloat()
            val ny = (dy * nu + dx * nw).toFloat()
            for (k in intArrayOf(0, 1, 2, 0, 2, 3)) corner(u[k], w[k], h[k], nx, ny, nz, colour)
        }
        val wall = MapColors.STATION_WALL
        quad(floatArrayOf(-hl, hl, hl, -hl), floatArrayOf(-hw, -hw, hw, hw), floatArrayOf(top, top, top, top), 0f, 0f, 1f, roof)
        quad(floatArrayOf(hl, hl, hl, hl), floatArrayOf(-hw, hw, hw, -hw), floatArrayOf(bottom, bottom, top, top), 1f, 0f, 0f, wall)
        quad(floatArrayOf(-hl, -hl, -hl, -hl), floatArrayOf(hw, -hw, -hw, hw), floatArrayOf(bottom, bottom, top, top), -1f, 0f, 0f, wall)
        quad(floatArrayOf(-hl, hl, hl, -hl), floatArrayOf(-hw, -hw, -hw, -hw), floatArrayOf(bottom, bottom, top, top), 0f, -1f, 0f, wall)
        quad(floatArrayOf(hl, -hl, -hl, hl), floatArrayOf(hw, hw, hw, hw), floatArrayOf(bottom, bottom, top, top), 0f, 1f, 0f, wall)
    }

    companion object {
        const val CABLE_FLOATS = 12
        const val STATION_FLOATS = 12
    }
}
