package app.skiin.map3d

import app.skiin.core.sitedoc.Grade
import app.skiin.core.sitedoc.Run
import app.skiin.core.sitedoc.SiteDoc
import kotlin.math.hypot

/**
 * The runs of a site as ribbons lying on the ground. Every cross-section has three vertices (left edge, centre,
 * right edge) whose heights are read from [Ground], so a ribbon follows the slope along and across.
 *
 * A vertex is: centre x, y, z | side x, y, z (what one metre of half width adds; zero for the centre vertex) |
 * across (-1, 0, 1), metres along the line, half width in metres, smallest half width in dp | r, g, b, style |
 * the slope of the ground under the centre (dz/dx, dz/dy), by which the shader lights the ribbon like the snow
 * it lies on. The shader widens a ribbon that would get thinner than its smallest width on screen.
 */
class Ribbons(doc: SiteDoc, ground: Ground) {
    val vertices: FloatArray
    /** Triangle indices of each level of detail: every cross-section, every 3rd, every 9th. */
    val indices: Array<IntArray>
    val vertexCount: Int get() = vertices.size / FLOATS

    init {
        val v = FloatList()
        val idx = Array(LEVELS) { IntList() }
        // painted in this order: what matters most is drawn last and stays on top where runs cross
        val order = doc.runs.sortedBy { rank(it) }
        for (run in order) for (line in run.lines) {
            val pts = Polyline.smooth(Polyline.clean(line), Map3dRules.RIBBON_STEP_M)
            if (pts.size >= 4) add(v, idx, pts, run, ground)
        }
        vertices = v.toArray()
        indices = Array(LEVELS) { idx[it].toArray() }
    }

    private fun rank(r: Run): Int = when {
        !r.open -> 0
        r.grade == Grade.OTHER -> 1
        r.grade == Grade.LINK -> 2
        r.grade == Grade.GREEN -> 3
        r.grade == Grade.BLUE -> 4
        r.grade == Grade.RED -> 5
        else -> 6
    }

    private fun add(v: FloatList, idx: Array<IntList>, p: DoubleArray, run: Run, ground: Ground) {
        val n = p.size / 2
        val thin = run.grade == Grade.LINK || run.grade == Grade.OTHER
        val half = if (thin) Map3dRules.LINK_HALF_WIDTH_M else Map3dRules.RUN_HALF_WIDTH_M
        val minDp = if (thin) Map3dRules.LINK_MIN_HALF_DP else Map3dRules.RUN_MIN_HALF_DP
        val colour = when (run.grade) {
            Grade.GREEN -> MapColors.PISTE_GREEN
            Grade.BLUE -> MapColors.PISTE_BLUE
            Grade.RED -> MapColors.PISTE_RED
            Grade.BLACK -> MapColors.PISTE_BLACK_CORE
            else -> MapColors.LINK
        }
        val style = when {
            !run.open -> STYLE_CLOSED
            run.grade == Grade.RED -> STYLE_RED
            run.grade == Grade.BLACK -> STYLE_BLACK
            thin -> STYLE_FAINT
            else -> STYLE_PLAIN
        }
        val first = v.size / FLOATS
        var along = 0.0
        for (i in 0 until n) {
            val x = p[i * 2]
            val y = p[i * 2 + 1]
            val a = (i - 1).coerceAtLeast(0)
            val b = (i + 1).coerceAtMost(n - 1)
            var tx = p[b * 2] - p[a * 2]
            var ty = p[b * 2 + 1] - p[a * 2 + 1]
            val tl = hypot(tx, ty)
            if (tl > 0.0) { tx /= tl; ty /= tl } else { tx = 1.0; ty = 0.0 }
            if (i > 0) along += hypot(x - p[i * 2 - 2], y - p[i * 2 - 1])
            // left of the direction of travel
            val sx = -ty
            val sy = tx
            val zc = ground.heightAt(x, y) + Map3dRules.RIBBON_LIFT_M
            val gx = (ground.heightAt(x + SLOPE_REACH_M, y) - ground.heightAt(x - SLOPE_REACH_M, y)) / (2 * SLOPE_REACH_M).toFloat()
            val gy = (ground.heightAt(x, y + SLOPE_REACH_M) - ground.heightAt(x, y - SLOPE_REACH_M)) / (2 * SLOPE_REACH_M).toFloat()
            for (side in -1..1) {
                val ze = ground.heightAt(x - side * sx * half, y - side * sy * half) + Map3dRules.RIBBON_LIFT_M
                v.add(x.toFloat()); v.add(y.toFloat()); v.add(zc)
                v.add((-side * sx).toFloat()); v.add((-side * sy).toFloat()); v.add(if (side == 0) 0f else (ze - zc) / half)
                v.add(side.toFloat()); v.add(along.toFloat()); v.add(half); v.add(minDp)
                v.add(MapColors.r(colour)); v.add(MapColors.g(colour)); v.add(MapColors.b(colour)); v.add(style)
                v.add(gx); v.add(gy)
            }
        }
        var stride = 1
        for (l in 0 until LEVELS) {
            var i = 0
            while (i < n - 1) {
                val j = (i + stride).coerceAtMost(n - 1)
                val a = first + i * 3
                val b = first + j * 3
                val out = idx[l]
                out.add(a); out.add(a + 1); out.add(b)
                out.add(a + 1); out.add(b + 1); out.add(b)
                out.add(a + 1); out.add(a + 2); out.add(b + 1)
                out.add(a + 2); out.add(b + 2); out.add(b + 1)
                i = j
            }
            stride *= Map3dRules.RIBBON_LOD_STEP
        }
    }

    /** The level to draw when the ground the camera looks at is [metresPerPixel] big on screen. */
    fun levelFor(metresPerPixel: Float): Int {
        var l = 0
        var spacing = Map3dRules.RIBBON_STEP_M
        while (l < LEVELS - 1 && spacing / metresPerPixel < Map3dRules.RIBBON_LOD_MIN_PX) {
            l++
            spacing *= Map3dRules.RIBBON_LOD_STEP
        }
        return l
    }

    companion object {
        const val FLOATS = 16
        /** The slope a ribbon is lit by is measured over this many metres to each side of its centre. */
        private const val SLOPE_REACH_M = 12.0
        const val LEVELS = 3
        const val STYLE_PLAIN = 0f
        /** Red: a white hairline down the middle (the design's double red line), so grade is not colour alone. */
        const val STYLE_RED = 1f
        /** Black: dark core, near-white outline. */
        const val STYLE_BLACK = 2f
        /** Closed: dashed and dim. */
        const val STYLE_CLOSED = 3f
        /** The faint classes, ungraded ski routes and links: thin and half transparent. */
        const val STYLE_FAINT = 4f
    }
}

/** A growing float array without boxing. */
internal class FloatList(capacity: Int = 4096) {
    private var a = FloatArray(capacity)
    var size = 0; private set
    fun add(x: Float) {
        if (size == a.size) a = a.copyOf(size * 2)
        a[size++] = x
    }
    fun toArray(): FloatArray = a.copyOf(size)
}

/** A growing int array without boxing. */
internal class IntList(capacity: Int = 4096) {
    private var a = IntArray(capacity)
    var size = 0; private set
    fun add(x: Int) {
        if (size == a.size) a = a.copyOf(size * 2)
        a[size++] = x
    }
    fun toArray(): IntArray = a.copyOf(size)
}
