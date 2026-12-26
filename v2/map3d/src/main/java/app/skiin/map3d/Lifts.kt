package app.skiin.map3d

import app.skiin.core.sitedoc.Lift
import app.skiin.core.sitedoc.SiteDoc
import kotlin.math.ceil
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min

/**
 * The lifts of a site, drawn after the runs and over them: cables that hang between pylons standing on the
 * ground, sagging in every span and never lower than their kind allows, and a small house at each end of every
 * section. A lift with cabins or chairs has two cables, one for each direction.
 *
 * [cables] holds screen-facing line segments, four vertices each: this end x, y, z | other end x, y, z |
 * side (-1, 1; -2, 2 at the far end), half width in metres, smallest half width in dp | r, g, b.
 * [stations] holds boxes, as triangles: centre x, y, z | offset from the centre in metres | normal | r, g, b.
 * [lines] is what moves along them: one entry per section, for [Rides].
 */
class Lifts(doc: SiteDoc, ground: Ground) {
    val cables: FloatArray
    val cableIndices: IntArray
    val stations: FloatArray
    val lines: List<LiftLine>
    /** How many pylons stand under the cables. */
    var pylons = 0; private set

    init {
        val c = FloatList()
        val ci = IntList()
        val s = FloatList()
        val out = ArrayList<LiftLine>()
        for (lift in doc.lifts) for (line in lift.lines) {
            val p = Polyline.clean(line)
            if (p.size >= 4) out.add(add(c, ci, s, p, lift, ground))
        }
        cables = c.toArray()
        cableIndices = ci.toArray()
        stations = s.toArray()
        lines = out
    }

    private fun add(c: FloatList, ci: IntList, s: FloatList, p: DoubleArray, lift: Lift, ground: Ground): LiftLine {
        val kind = LiftKind.of(lift.liftKind)
        // the supports: both ends, every corner of the line, and the pylons between them
        val sup = if (kind.pylonEveryM > 0f) Polyline.resample(p, kind.pylonEveryM) else p
        val ns = sup.size / 2
        val top = FloatArray(ns) { k ->
            val end = k == 0 || k == ns - 1
            ground.heightAt(sup[k * 2], sup[k * 2 + 1]) + if (end && !kind.low) min(Map3dRules.STATION_CABLE_M, kind.clearM) else kind.clearM
        }
        // samples along the cable: which span each is in and how far along it
        val xs = ArrayList<Double>(); val ys = ArrayList<Double>()
        val spanOf = IntList(64); val share = FloatList(64)
        val spanLen = FloatArray(ns - 1)
        for (k in 0 until ns - 1) {
            val ax = sup[k * 2]; val ay = sup[k * 2 + 1]; val bx = sup[k * 2 + 2]; val by = sup[k * 2 + 3]
            spanLen[k] = hypot(bx - ax, by - ay).toFloat()
            val parts = ceil(spanLen[k] / Map3dRules.CABLE_STEP_M).toInt().coerceAtLeast(1)
            for (j in (if (k == 0) 0 else 1)..parts) {
                val t = j.toDouble() / parts
                xs.add(ax + (bx - ax) * t); ys.add(ay + (by - ay) * t)
                spanOf.add(k); share.add(t.toFloat())
            }
        }
        val n = xs.size
        val span = spanOf.toArray()
        val t = share.toArray()
        val gz = FloatArray(n) { ground.heightAt(xs[it], ys[it]) }
        val cum = FloatArray(n)
        for (i in 1 until n) cum[i] = cum[i - 1] + hypot(xs[i] - xs[i - 1], ys[i] - ys[i - 1]).toFloat()
        val length = cum[n - 1]
        // the least height at a sample: the kind's, but the cable comes down to its stations. In the span next to
        // a station it is on its way from the roof of the station to the top of the first pylon, and only has to
        // stay off the snow: asking for the whole height a few metres from the station would need a mast there
        fun required(i: Int): Float = when {
            kind.low -> kind.clearM
            kind.pylonEveryM > 0f && ns > 2 && (span[i] == 0 || span[i] == ns - 2) -> min(kind.clearM, Map3dRules.STATION_SPAN_CLEAR_M)
            else -> min(kind.clearM, Map3dRules.STATION_CABLE_M + Map3dRules.STATION_CLIMB * min(cum[i], length - cum[i]))
        }
        fun hang(i: Int): Float {
            val k = span[i]
            return top[k] + (top[k + 1] - top[k]) * t[i] - 4f * kind.sag * spanLen[k] * t[i] * (1f - t[i])
        }
        if (!kind.low) {
            // the tops follow each other like a rope pulled over the high points, not every small hollow of the
            // ground; but only as far as a pylon may grow: over a wide bowl the cable goes down into it, held by
            // its pylons, as a real one does, and does not cross it on masts as high as the bowl is deep
            val cap = FloatArray(ns) { k -> ground.heightAt(sup[k * 2], sup[k * 2 + 1]) + kind.clearM * Map3dRules.PYLON_MAX_SHARE }
            repeat(Map3dRules.CABLE_ROPE_PASSES) {
                for (k in 1 until ns - 1) top[k] = max(top[k], min((top[k - 1] + top[k + 1]) / 2f, cap[k]))
            }
            // a span that sags into the ground, or passes over a rise in it: its pylons grow until it is clear
            val raise = FloatArray(ns)
            repeat(Map3dRules.CABLE_RAISE_PASSES) {
                raise.fill(0f)
                for (i in 0 until n) {
                    val need = gz[i] + required(i) - hang(i)
                    if (need <= 0f) continue
                    val k = span[i]
                    val a = k > 0
                    val b = k + 1 < ns - 1
                    if (a && b) { raise[k] = max(raise[k], need); raise[k + 1] = max(raise[k + 1], need) }
                    else if (a && 1f - t[i] > END_SHARE) raise[k] = max(raise[k], need / (1f - t[i]))
                    else if (b && t[i] > END_SHARE) raise[k + 1] = max(raise[k + 1], need / t[i])
                }
                for (k in 0 until ns) top[k] += raise[k]
            }
        }
        val xyz = FloatArray(n * 3)
        for (i in 0 until n) {
            xyz[i * 3] = xs[i].toFloat(); xyz[i * 3 + 1] = ys[i].toFloat()
            // what no pylon could fix (a lift of one span, a zip line): the cable itself gives way
            xyz[i * 3 + 2] = if (kind.low) gz[i] + kind.clearM else max(hang(i), gz[i] + required(i))
        }
        val line = LiftLine(kind, lift.seats ?: 0, lift.open, xyz, gz, cum, kind.gaugeM)

        val colour = if (lift.open) MapColors.LIFT else MapColors.DIM
        val half = if (kind == LiftKind.CARPET) Map3dRules.CARPET_HALF_WIDTH_M else Map3dRules.CABLE_HALF_WIDTH_M
        val cableColour = if (kind == LiftKind.CARPET && lift.open) MapColors.BELT else colour
        val sides = if (kind.gaugeM > 0f) floatArrayOf(-0.5f, 0.5f) else floatArrayOf(0f)
        for (side in sides) {
            val off = side * kind.gaugeM
            for (i in 0 until n - 1) {
                segment(
                    c, ci,
                    xyz[i * 3] + line.leftX(i) * off, xyz[i * 3 + 1] + line.leftY(i) * off, xyz[i * 3 + 2],
                    xyz[i * 3 + 3] + line.leftX(i + 1) * off, xyz[i * 3 + 4] + line.leftY(i + 1) * off, xyz[i * 3 + 5],
                    half, Map3dRules.CABLE_MIN_HALF_DP, cableColour,
                )
            }
        }
        if (kind.pylonEveryM > 0f) {
            val thick = if (kind.low) Map3dRules.PYLON_LOW_SHARE else if (kind == LiftKind.TRAM || kind == LiftKind.DOUBLE || kind == LiftKind.BIG) TRAM_PYLON_SHARE else 1f
            for (i in 1 until n - 1) {
                if (t[i] != 1f) continue // a support is the last sample of its span
                val x = xyz[i * 3]; val y = xyz[i * 3 + 1]; val z = xyz[i * 3 + 2]
                // from the ground to the cable. No smallest width: from far away the pylons fade and leave the cable alone
                segment(c, ci, x, y, gz[i] - PYLON_FOOT_M, x, y, z, Map3dRules.PYLON_HALF_WIDTH_M * thick, 0f, MapColors.PYLON)
                if (kind.gaugeM > 0f) {
                    val o = kind.gaugeM * ARM_REACH
                    segment(
                        c, ci, x - line.leftX(i) * o, y - line.leftY(i) * o, z, x + line.leftX(i) * o, y + line.leftY(i) * o, z,
                        Map3dRules.PYLON_ARM_HALF_WIDTH_M * thick, 0f, MapColors.PYLON,
                    )
                }
                pylons++
            }
        }
        val shrink = if (kind.low || kind == LiftKind.ZIP) Map3dRules.STATION_LOW_SHARE else 1f
        station(s, p, 0, 1, ground, shrink, colour)
        station(s, p, p.size / 2 - 1, p.size / 2 - 2, ground, shrink, colour)
        return line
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
        /** Triangle corners of one station: a roof and four walls. */
        const val STATION_VERTICES = 30
        /** A pylon at the very end of a span cannot lift a point nearer to the other end than this share. */
        private const val END_SHARE = 0.15f
        /** A pylon starts this far under the ground, so it never floats on a slope. */
        private const val PYLON_FOOT_M = 1.5f
        /** The crossarm of a pylon reaches this share of the gauge to each side: a little past the cables. */
        private const val ARM_REACH = 0.62f
        /** The pylons of a tram and of a big gondola are this many times as thick. */
        private const val TRAM_PYLON_SHARE = 2.2f
    }
}

/**
 * One section of a lift as its riders see it: the middle of the cable (or of the two cables) sampled along the
 * line, the ground under every sample, and how far along the line each sample is.
 */
class LiftLine(
    val kind: LiftKind,
    /** Seats of a chair or a cabin; 0 when the document does not say. */
    val seats: Int,
    val open: Boolean,
    /** x, y, z per sample. */
    val xyz: FloatArray,
    val groundZ: FloatArray,
    /** Metres along the line per sample. */
    val along: FloatArray,
    /** Distance between the two cables; 0 for a single line. */
    val gauge: Float,
) {
    val size: Int get() = groundZ.size
    val length: Float get() = along[size - 1]
    /** True when the last point stands higher than the first: the loaded side travels that way. */
    val rises: Boolean = groundZ[size - 1] >= groundZ[0]
    /** A ball that holds the whole line: centre x, y, z and radius. */
    val ball = FloatArray(4)

    init {
        var lx = Float.MAX_VALUE; var ly = Float.MAX_VALUE; var lz = Float.MAX_VALUE
        var hx = -Float.MAX_VALUE; var hy = -Float.MAX_VALUE; var hz = -Float.MAX_VALUE
        for (i in 0 until size) {
            lx = min(lx, xyz[i * 3]); hx = max(hx, xyz[i * 3])
            ly = min(ly, xyz[i * 3 + 1]); hy = max(hy, xyz[i * 3 + 1])
            lz = min(lz, groundZ[i]); hz = max(hz, xyz[i * 3 + 2])
        }
        ball[0] = (lx + hx) / 2; ball[1] = (ly + hy) / 2; ball[2] = (lz + hz) / 2
        ball[3] = hypot(hypot(hx - lx, hy - ly), hz - lz) / 2 + gauge
    }

    private fun dirX(i: Int): Float = xyz[min(i + 1, size - 1) * 3] - xyz[max(i - 1, 0) * 3]
    private fun dirY(i: Int): Float = xyz[min(i + 1, size - 1) * 3 + 1] - xyz[max(i - 1, 0) * 3 + 1]

    /** The unit vector to the left of the direction of the line at sample [i]. */
    fun leftX(i: Int): Float = -dirY(i) / max(hypot(dirX(i), dirY(i)), 1e-6f)
    fun leftY(i: Int): Float = dirX(i) / max(hypot(dirX(i), dirY(i)), 1e-6f)

    /**
     * The point [s] metres along the line, into [out]: x, y, z of the cable, the unit direction of the line
     * there (x, y), and the height of the ground under it. Allocates nothing.
     */
    fun at(s: Float, out: FloatArray) {
        var lo = 0
        var hi = size - 1
        while (hi - lo > 1) {
            val m = (lo + hi) ushr 1
            if (along[m] <= s) lo = m else hi = m
        }
        val d = along[hi] - along[lo]
        val f = if (d > 0f) ((s - along[lo]) / d).coerceIn(0f, 1f) else 0f
        for (k in 0..2) out[k] = xyz[lo * 3 + k] + (xyz[hi * 3 + k] - xyz[lo * 3 + k]) * f
        val dx = xyz[hi * 3] - xyz[lo * 3]
        val dy = xyz[hi * 3 + 1] - xyz[lo * 3 + 1]
        val dl = max(hypot(dx, dy), 1e-6f)
        out[3] = dx / dl; out[4] = dy / dl
        out[5] = groundZ[lo] + (groundZ[hi] - groundZ[lo]) * f
    }
}
