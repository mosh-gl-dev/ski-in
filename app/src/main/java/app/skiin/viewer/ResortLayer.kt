package app.skiin.viewer

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.opengl.GLES20
import android.opengl.GLUtils
import android.util.Log
import app.skiin.resorts.Grade
import app.skiin.resorts.Resort
import app.skiin.resorts.ResortDetail
import app.skiin.resorts.ResortLine
import java.nio.FloatBuffer
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/**
 * The official map of one ski resort (OpenSkiMap.org / OpenStreetMap contributors, ODbL) in the
 * coordinate frame of the viewer: runs coloured by their official difficulty, lifts, the outline,
 * and the small name labels. It is a REFERENCE layer under what the phones recorded:
 *
 *  - thin, calm lines (the recorded pistes are bands of full colour; these are pencil strokes);
 *  - where a recorded piste already covers the ground, the official line is left out;
 *  - where nobody recorded anything, the elevations of the run and lift vertices become seeds of
 *    the snow surface ([seeds], see [TerrainBuilder.build]), so a resort without a single GPS fix
 *    still stands there as a light 3D skeleton.
 *
 * Built once per load on the loader thread; [geometry] runs on the terrain thread after every
 * surface build (the lines are draped over the surface that was just built).
 */
internal class ResortScene(val resort: Resort, val detail: ResortDetail, frame: Enu) {

    class Line(
        /** x, y (frame metres), official elevation (NaN = unknown). */
        val xyz: FloatArray,
        val n: Int,
        val kind: Int,
        val closed: Boolean,
        val label: String,
        val lengthM: Float,
        /** For a lift: its [app.skiin.resorts.ResortLift] type. */
        val liftType: Int = 0,
    )

    class Geometry(val ribbons: FloatArray, val floats: Int, val labels: List<ResortLabelGl.Spec>)

    val lines: List<Line>

    /** x, y, elevation triples: where the official data knows the height of the ground. */
    val seeds: FloatArray
    var minX = 0f; var maxX = 0f; var minY = 0f; var maxY = 0f
    var zLo = Float.NaN; var zHi = Float.NaN
    val signature: Long = resort.id.hashCode().toLong() * 31L + detail.runs.size * 7L + detail.lifts.size

    /**
     * Piste AREAS (polygons) are drawn as outlines only where the resort is mapped mostly that way.
     * Normally every run also has its centre line, and an outline next to it is just a second and a
     * third line for the same run.
     */
    private val drawAreas: Boolean

    init {
        val out = ArrayList<Line>()
        val sb = SeedBuilder()
        var first = true
        var lineCount = 0
        var areaCount = 0
        for (r in detail.runs) for (l in r.lines) if (l.closed) areaCount++ else lineCount++
        drawAreas = areaCount > lineCount * 2
        fun convert(l: ResortLine, kind: Int, label: String, seedAlong: Boolean, liftType: Int = 0) {
            val n = l.size
            val a = FloatArray(n * 3)
            var len = 0f
            for (i in 0 until n) {
                val x = frame.east(l.lon[i]).toFloat()
                val y = frame.north(l.lat[i]).toFloat()
                a[i * 3] = x; a[i * 3 + 1] = y; a[i * 3 + 2] = l.ele[i]
                if (first) { minX = x; maxX = x; minY = y; maxY = y; first = false }
                if (x < minX) minX = x else if (x > maxX) maxX = x
                if (y < minY) minY = y else if (y > maxY) maxY = y
                if (i > 0) len += dist(a, i - 1, i)
            }
            out.add(Line(a, n, kind, l.closed, label, len, liftType))
            // the ground is known at every vertex; along a run also between them (a run follows the
            // ground, a cable does not)
            for (i in 0 until n) {
                sb.add(a[i * 3], a[i * 3 + 1], a[i * 3 + 2])
                if (seedAlong && (i > 0 || l.closed)) {
                    val j = if (i > 0) i - 1 else n - 1
                    val d = dist(a, j, i)
                    val steps = (d / SEED_STEP_M).toInt()
                    for (s in 1..steps) {
                        val t = s / (steps + 1f)
                        val za = a[j * 3 + 2]; val zb = a[i * 3 + 2]
                        if (za.isNaN() || zb.isNaN()) continue
                        sb.add(a[j * 3] + (a[i * 3] - a[j * 3]) * t, a[j * 3 + 1] + (a[i * 3 + 1] - a[j * 3 + 1]) * t, za + (zb - za) * t)
                    }
                }
            }
        }
        for (r in detail.runs) {
            if (!r.isDownhill && r.uses and app.skiin.resorts.ResortRun.USE_CONNECTION == 0) continue
            val kind = r.grade.ordinal
            for (l in r.lines) convert(l, if (l.closed) KIND_AREA + kind else kind, r.label, true)
        }
        for (f in detail.lifts) {
            if (!f.isOperating) continue
            for (l in f.lines) convert(l, KIND_LIFT, f.name, f.isSurface, f.type)
        }
        for (ring in resort.rings) {
            val n = ring.size / 2
            val a = FloatArray(n * 3)
            for (i in 0 until n) {
                a[i * 3] = frame.east(ring[i * 2]).toFloat()
                a[i * 3 + 1] = frame.north(ring[i * 2 + 1]).toFloat()
                a[i * 3 + 2] = Float.NaN
            }
            out.add(Line(a, n, KIND_OUTLINE, true, "", 0f))
        }
        lines = out
        seeds = sb.result()
        var lo = Float.MAX_VALUE
        var hi = -Float.MAX_VALUE
        var k = 2
        while (k < seeds.size) {
            val z = seeds[k]
            if (z < lo) lo = z
            if (z > hi) hi = z
            k += 3
        }
        if (lo <= hi) { zLo = lo; zHi = hi }
        // What "the whole resort" means for the camera: the box of nearly all of it. One practice lift
        // a kilometre away from everything else must not shrink the mountain on screen (it is still
        // drawn, just not what the view is fitted to).
        val n = seeds.size / 3
        if (n >= 400) {
            val xs = FloatArray(n) { seeds[it * 3] }
            val ys = FloatArray(n) { seeds[it * 3 + 1] }
            xs.sort()
            ys.sort()
            val a = (n * 0.012f).toInt()
            val b = n - 1 - a
            minX = xs[a] - FIT_MARGIN_M; maxX = xs[b] + FIT_MARGIN_M
            minY = ys[a] - FIT_MARGIN_M; maxY = ys[b] + FIT_MARGIN_M
        }
    }

    val hasSeeds: Boolean get() = seeds.size >= 9

    private class SeedBuilder {
        private var a = FloatArray(3 * 4096)
        private var n = 0
        fun add(x: Float, y: Float, z: Float) {
            if (z.isNaN() || n >= MAX_SEEDS * 3) return
            if (n + 3 > a.size) a = a.copyOf(a.size * 2)
            a[n++] = x; a[n++] = y; a[n++] = z
        }
        fun result(): FloatArray = a.copyOf(n)
    }

    private fun dist(a: FloatArray, i: Int, j: Int): Float {
        val dx = a[j * 3] - a[i * 3]
        val dy = a[j * 3 + 1] - a[i * 3 + 1]
        return sqrt(dx * dx + dy * dy)
    }

    /**
     * The lines draped over [surface], and the labels. [bias] = what to add to an official elevation
     * to get the altitude datum of the recorded data (0 when there is none); NaN = the official
     * elevations do not describe this ground at all (demo data), then only what lies on the drawn
     * surface is shown. [mesh] supplies the recorded-piste field: official runs are left out where
     * a recorded piste already shows.
     */
    fun geometry(surface: TerrainSurface?, bias: Float, mesh: TerrainMesh?): Geometry {
        val rb = RibbonBuilder(1 shl 16)
        val labels = ArrayList<ResortLabelGl.Spec>()
        val seen = HashSet<Long>()
        val p = FloatArray(3)
        val q = FloatArray(3)

        fun ground(x: Float, y: Float, ele: Float): Float {
            val s = surface?.sample(x, y) ?: Float.NaN
            if (!s.isNaN()) return s
            if (!bias.isNaN() && !ele.isNaN()) return ele + bias
            return Float.NaN
        }

        fun recorded(x: Float, y: Float): Boolean {
            val m = mesh ?: return false
            val tx = floor((x - m.texX0) / m.texCell).toInt()
            val ty = floor((y - m.texY0) / m.texCell).toInt()
            if (tx < 0 || ty < 0 || tx >= m.texW || ty >= m.texH) return false
            return (m.tex.get((ty * m.texW + tx) * 4).toInt() and 0xFF) >= 128
        }

        for (l in lines) {
            val kind = l.kind
            val area = kind >= KIND_AREA && kind < KIND_LIFT
            if (area && !drawAreas) continue
            val grade = if (area) kind - KIND_AREA else kind
            val c = when {
                kind == KIND_LIFT -> COL_LIFT
                kind == KIND_OUTLINE -> COL_OUTLINE
                else -> COLORS[grade.coerceIn(0, COLORS.size - 1)]
            }
            val width = when {
                kind == KIND_LIFT -> 0.8f
                kind == KIND_OUTLINE -> 0.55f
                area -> 0.5f
                else -> 1f
            }
            val dashed = kind == Grade.FREERIDE.ordinal || kind == KIND_OUTLINE
            val dashOn = if (kind == KIND_OUTLINE) 90f else 26f
            val dashOff = if (kind == KIND_OUTLINE) 70f else 18f
            val lift = kind == KIND_LIFT
            val raise = if (lift) CABLE_M else LINE_RAISE_M
            val segs = if (l.closed) l.n else l.n - 1
            var along = 0f
            var midDone = false
            for (i in 0 until segs) {
                val j = (i + 1) % l.n
                val ax = l.xyz[i * 3]; val ay = l.xyz[i * 3 + 1]
                val bx = l.xyz[j * 3]; val by = l.xyz[j * 3 + 1]
                val d = sqrt((bx - ax) * (bx - ax) + (by - ay) * (by - ay))
                if (d < 0.5f) continue
                if (lift) {
                    // a cable: straight in space from tower to tower
                    val za = ground(ax, ay, l.xyz[i * 3 + 2])
                    val zb = ground(bx, by, l.xyz[j * 3 + 2])
                    if (!za.isNaN() && !zb.isNaN()) {
                        val steps = max(1, ceil(d / 120f).toInt())
                        for (s in 0 until steps) {
                            val t0 = s.toFloat() / steps
                            val t1 = (s + 1f) / steps
                            rb.seg(
                                ax + (bx - ax) * t0, ay + (by - ay) * t0, za + (zb - za) * t0 + raise,
                                ax + (bx - ax) * t1, ay + (by - ay) * t1, za + (zb - za) * t1 + raise,
                                width, c[0], c[1], c[2],
                            )
                        }
                        // the stations: a short fat stroke at either end of the line
                        if (i == 0) dot(rb, ax, ay, za + raise, bx - ax, by - ay, d, COL_STATION)
                        if (i == segs - 1) dot(rb, bx, by, zb + raise, bx - ax, by - ay, d, COL_STATION)
                    }
                    if (!midDone && along + d >= l.lengthM / 2f && l.label.isNotEmpty() && !za.isNaN() && !zb.isNaN()) {
                        midDone = true
                        val t = ((l.lengthM / 2f - along) / d).coerceIn(0f, 1f)
                        labels.add(
                            ResortLabelGl.Spec(
                                l.label, KIND_LIFT, ax + (bx - ax) * t, ay + (by - ay) * t, za + (zb - za) * t + raise + 4f,
                                -100_000f - l.lengthM,
                            )
                        )
                    }
                    along += d
                    continue
                }
                val step = if (dashed) 8f else DRAPE_STEP_M
                val steps = max(1, ceil(d / step).toInt())
                var px = ax; var py = ay
                var pz = ground(ax, ay, l.xyz[i * 3 + 2])
                for (s in 1..steps) {
                    val t = s.toFloat() / steps
                    val x = ax + (bx - ax) * t
                    val y = ay + (by - ay) * t
                    val ea = l.xyz[i * 3 + 2]; val eb = l.xyz[j * 3 + 2]
                    val z = ground(x, y, if (ea.isNaN() || eb.isNaN()) Float.NaN else ea + (eb - ea) * t)
                    val a0 = along + d * (s - 1f) / steps
                    val on = !dashed || (a0 % (dashOn + dashOff)) < dashOn
                    if (on && !pz.isNaN() && !z.isNaN()) {
                        val mx = (px + x) / 2f; val my = (py + y) / 2f
                        // under the crowd-sourced map: no pencil line where a recorded piste is painted
                        if (kind == KIND_OUTLINE || !recorded(mx, my)) {
                            rb.seg(px, py, pz + raise, x, y, z + raise, width, c[0], c[1], c[2])
                        }
                    }
                    if (!area && kind != KIND_OUTLINE && !midDone && l.label.isNotEmpty() && l.lengthM >= MIN_LABEL_LEN_M &&
                        a0 >= l.lengthM / 2f && !z.isNaN()
                    ) {
                        midDone = true
                        // the same number on the next piece of the same run: one label per 500 m square
                        val key = (l.label.hashCode().toLong() shl 24) xor (floor(x / 500f).toLong() shl 12) xor (floor(y / 500f).toLong() and 0xFFF)
                        if (seen.add(key)) {
                            val isRef = l.label.length <= 5
                            labels.add(ResortLabelGl.Spec(l.label, grade, x, y, z + 6f, (if (isRef) -50_000f else 0f) - l.lengthM))
                        }
                    }
                    px = x; py = y; pz = z
                }
                along += d
            }
        }
        labels.sortBy { it.priority }
        val kept = if (labels.size > ResortLabelGl.MAX_SPECS) labels.subList(0, ResortLabelGl.MAX_SPECS) else labels
        return Geometry(rb.data, rb.size, kept)
    }

    private fun dot(rb: RibbonBuilder, x: Float, y: Float, z: Float, dx: Float, dy: Float, d: Float, c: FloatArray) {
        val ux = dx / d * 1.5f
        val uy = dy / d * 1.5f
        rb.seg(x - ux, y - uy, z, x + ux, y + uy, z, 2.6f, c[0], c[1], c[2])
    }

    companion object {
        const val KIND_AREA = 16
        const val KIND_LIFT = 32
        const val KIND_OUTLINE = 33
        private const val SEED_STEP_M = 30f
        private const val DRAPE_STEP_M = 18f
        private const val LINE_RAISE_M = 1.2f
        const val CABLE_M = 7f
        private const val MIN_LABEL_LEN_M = 180f
        private const val MAX_SEEDS = 90_000
        private const val FIT_MARGIN_M = 120f

        /** Official difficulty, European convention, in calmer versions of the map's own piste colours. */
        val COLORS: Array<FloatArray> = arrayOf(
            mix(MapPalette.BLUE, 0.18f),             // novice / easy
            mix(MapPalette.RED, 0.14f),              // intermediate
            floatArrayOf(0.10f, 0.11f, 0.15f),       // advanced / expert
            floatArrayOf(0.62f, 0.36f, 0.62f),       // freeride (dashed; not amber: that is a lift)
            floatArrayOf(0.45f, 0.50f, 0.58f),       // not graded
        )
        /** Lifts: the amber of the colour key (a little deeper, it lies on white), with dark station marks. */
        val COL_LIFT = floatArrayOf(MapPalette.LIFT[0] * 0.95f, MapPalette.LIFT[1] * 0.90f, MapPalette.LIFT[2] * 0.55f)
        val COL_STATION = floatArrayOf(0.24f, 0.26f, 0.33f)
        val COL_OUTLINE = floatArrayOf(0.48f, 0.66f, 0.84f)

        private fun mix(c: FloatArray, white: Float): FloatArray =
            floatArrayOf(c[0] + (1f - c[0]) * white, c[1] + (1f - c[1]) * white, c[2] + (1f - c[2]) * white)
    }
}

/**
 * The small labels of the official layer: run numbers as badges in the colour of the run, lift
 * names as dark chips. All painted once into one bitmap (Canvas text) when the resort changes;
 * every frame the anchors are projected, and the labels that fit the zoom are placed in order of
 * importance without overlapping each other (lifts first, then numbered runs, then named ones).
 */
internal class ResortLabelGl {

    class Spec(val text: String, val kind: Int, val x: Float, val y: Float, val z: Float, val priority: Float)

    private class Atlas(val bmp: Bitmap, val specs: List<Spec>, val rect: IntArray)

    @Volatile
    private var pending: Atlas? = null
    private var atlas: Atlas? = null
    private var specs: List<Spec> = emptyList()
    private var rect = IntArray(0)
    private var atlasW = 1
    private var atlasH = 1

    private var prog = 0
    private var aPos = -1
    private var aUv = -1
    private var uTex = -1
    private var uAlpha = -1
    private var texId = 0
    private val quad = FloatArray(MAX_DRAWN * 6 * 4)
    private val buf: FloatBuffer = GlUtil.floatBuffer(MAX_DRAWN * 6 * 4)
    private val placed = FloatArray(MAX_DRAWN * 4)

    /** Any thread. An empty list removes the labels. */
    fun prepare(list: List<Spec>, density: Float) {
        if (list.isEmpty()) {
            pending = Atlas(Bitmap.createBitmap(2, 2, Bitmap.Config.ARGB_8888), emptyList(), IntArray(0))
            return
        }
        try {
            val h = ceil(CHIP_H_DP * density).toInt()
            val text = Paint(Paint.ANTI_ALIAS_FLAG or Paint.SUBPIXEL_TEXT_FLAG).apply {
                textSize = TEXT_DP * density
                typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            }
            val maxText = MAX_TEXT_DP * density
            val names = ArrayList<String>(list.size)
            val widths = IntArray(list.size)
            for ((i, s) in list.withIndex()) {
                var n = s.text.trim()
                if (text.measureText(n) > maxText) {
                    while (n.length > 1 && text.measureText("$n…") > maxText) n = n.substring(0, n.length - 1)
                    n = "$n…"
                }
                names.add(n)
                val pad = (if (s.kind == ResortScene.KIND_LIFT) 7f else 5.5f) * density
                widths[i] = max(h, ceil(text.measureText(n) + 2 * pad).toInt() + 2)
            }
            // shelves
            val rect = IntArray(list.size * 4)
            var x = 0
            var y = 0
            var kept = 0
            for (i in list.indices) {
                if (x + widths[i] > ATLAS_W) { x = 0; y += h + 2 }
                if (y + h > ATLAS_MAX_H) break
                rect[i * 4] = x; rect[i * 4 + 1] = y; rect[i * 4 + 2] = widths[i]; rect[i * 4 + 3] = h
                x += widths[i] + 2
                kept = i + 1
            }
            val bmp = Bitmap.createBitmap(ATLAS_W, y + h + 2, Bitmap.Config.ARGB_8888)
            val c = Canvas(bmp)
            val fill = Paint(Paint.ANTI_ALIAS_FLAG)
            val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = density }
            val r = RectF()
            val fm = text.fontMetrics
            for (i in 0 until kept) {
                val s = list[i]
                val l = rect[i * 4].toFloat()
                val t = rect[i * 4 + 1].toFloat()
                val w = rect[i * 4 + 2].toFloat()
                val inset = density * 0.75f
                r.set(l + inset, t + inset, l + w - inset, t + h - inset)
                val lift = s.kind == ResortScene.KIND_LIFT
                val radius = if (lift) h / 2f else 4.5f * density
                when {
                    lift -> { fill.color = 0xE60C1424.toInt(); stroke.color = 0x59FFFFFF; text.color = 0xFFE6ECF5.toInt() }
                    s.kind == Grade.EASY.ordinal -> { fill.color = 0xF21F63C8.toInt(); stroke.color = 0x66FFFFFF; text.color = 0xFFFFFFFF.toInt() }
                    s.kind == Grade.INTERMEDIATE.ordinal -> { fill.color = 0xF2C82B33.toInt(); stroke.color = 0x66FFFFFF; text.color = 0xFFFFFFFF.toInt() }
                    s.kind == Grade.ADVANCED.ordinal -> { fill.color = 0xF2161A22.toInt(); stroke.color = 0x99FFFFFF.toInt(); text.color = 0xFFFFFFFF.toInt() }
                    s.kind == Grade.FREERIDE.ordinal -> { fill.color = 0xF2C8861F.toInt(); stroke.color = 0x66FFFFFF; text.color = 0xFF141821.toInt() }
                    else -> { fill.color = 0xF2667080.toInt(); stroke.color = 0x66FFFFFF; text.color = 0xFFFFFFFF.toInt() }
                }
                c.drawRoundRect(r, radius, radius, fill)
                c.drawRoundRect(r, radius, radius, stroke)
                val tw = text.measureText(names[i])
                c.drawText(names[i], l + (w - tw) / 2f, t + h / 2f - (fm.ascent + fm.descent) / 2f, text)
            }
            pending = Atlas(bmp, if (kept < list.size) list.subList(0, kept) else list, rect)
        } catch (t: Throwable) {
            Log.w(GlUtil.TAG, "resort label atlas failed: $t")
        }
    }

    fun onSurfaceCreated() {
        prog = GlUtil.program(VS, FS)
        if (prog != 0) {
            aPos = GLES20.glGetAttribLocation(prog, "aPos")
            aUv = GLES20.glGetAttribLocation(prog, "aUv")
            uTex = GLES20.glGetUniformLocation(prog, "uTex")
            uAlpha = GLES20.glGetUniformLocation(prog, "uAlpha")
        }
        texId = 0
        if (pending == null) pending = atlas
    }

    private fun upload() {
        val p = pending ?: return
        pending = null
        atlas = p
        specs = p.specs
        rect = p.rect
        atlasW = p.bmp.width
        atlasH = p.bmp.height
        try {
            if (texId == 0) {
                val t = IntArray(1)
                GLES20.glGenTextures(1, t, 0)
                texId = t[0]
            }
            if (texId == 0) return
            GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, texId)
            GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR)
            GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR)
            GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE)
            GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE)
            GLUtils.texImage2D(GLES20.GL_TEXTURE_2D, 0, p.bmp, 0)
            GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, 0)
        } catch (t: Throwable) {
            Log.w(GlUtil.TAG, "resort label upload failed: $t")
        }
    }

    /**
     * GL thread. [vp] = the absolute view-projection matrix (render space: z = (altitude - zRef) * exag).
     * Expects blending off; restores depth test on, depth writes on, blending off.
     */
    fun draw(
        vp: FloatArray, zRef: Float, exag: Float, viewW: Int, viewH: Int, pxPerM: Float, density: Float, viewDist: Float,
        safeTop: Float, safeBottom: Float, liftScale: Float = LIFT_SCALE,
    ) {
        upload()
        val list = specs
        if (list.isEmpty() || prog == 0 || texId == 0 || aPos < 0 || aUv < 0) return
        val margin = 5f * density
        var np = 0
        var q = 0
        // (the list is ordered by importance: the first that fits wins its place)
        for (i in list.indices) {
            if (np >= MAX_DRAWN) break
            val s = list[i]
            val z = (s.z - zRef) * exag
            val cw = vp[3] * s.x + vp[7] * s.y + vp[11] * z + vp[15]
            if (cw < 1f) continue
            // far behind what the camera looks at: background, no names there
            if (cw > viewDist * 2.6f + 300f) continue
            // zoom: lifts are named from the medium zoom on, run numbers a little closer, run names closer still
            val scale = pxPerM / cw
            val need = if (s.kind == ResortScene.KIND_LIFT) liftScale else if (s.text.length <= 5) REF_SCALE else NAME_SCALE
            if (scale < need) continue
            val cx = vp[0] * s.x + vp[4] * s.y + vp[8] * z + vp[12]
            val cy = vp[1] * s.x + vp[5] * s.y + vp[9] * z + vp[13]
            val px = (cx / cw * 0.5f + 0.5f) * viewW
            val py = (0.5f - cy / cw * 0.5f) * viewH
            val w = rect[i * 4 + 2].toFloat()
            val h = rect[i * 4 + 3].toFloat()
            val l = Math.round(px - w / 2f).toFloat()
            val t = Math.round(py - h / 2f).toFloat()
            val r = l + w
            val b = t + h
            // whole on screen, and clear of the controls at the top and at the bottom (a name half hidden
            // under a button is noise)
            if (l < margin || r > viewW - margin || t < safeTop || b > viewH - safeBottom) continue
            var free = true
            for (p in 0 until np) {
                val o = p * 4
                if (l < placed[o + 2] + margin && r > placed[o] - margin && t < placed[o + 3] + margin && b > placed[o + 1] - margin) {
                    free = false
                    break
                }
            }
            if (!free) continue
            placed[np * 4] = l; placed[np * 4 + 1] = t; placed[np * 4 + 2] = r; placed[np * 4 + 3] = b
            np++
            val x0 = l / viewW * 2f - 1f
            val x1 = r / viewW * 2f - 1f
            val y0 = 1f - t / viewH * 2f
            val y1 = 1f - b / viewH * 2f
            val u0 = rect[i * 4].toFloat() / atlasW
            val u1 = (rect[i * 4] + w) / atlasW
            val v0 = rect[i * 4 + 1].toFloat() / atlasH
            val v1 = (rect[i * 4 + 1] + h) / atlasH
            q = put(q, x0, y0, u0, v0)
            q = put(q, x1, y0, u1, v0)
            q = put(q, x1, y1, u1, v1)
            q = put(q, x0, y0, u0, v0)
            q = put(q, x1, y1, u1, v1)
            q = put(q, x0, y1, u0, v1)
        }
        if (q == 0) return
        buf.clear()
        buf.put(quad, 0, q)
        buf.position(0)
        GLES20.glUseProgram(prog)
        GLES20.glBindBuffer(GLES20.GL_ARRAY_BUFFER, 0)
        GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, texId)
        GLES20.glUniform1i(uTex, 0)
        GLES20.glUniform1f(uAlpha, 0.94f)
        GLES20.glDisable(GLES20.GL_DEPTH_TEST)
        GLES20.glDepthMask(false)
        GLES20.glEnable(GLES20.GL_BLEND)
        GLES20.glBlendFunc(GLES20.GL_ONE, GLES20.GL_ONE_MINUS_SRC_ALPHA)
        GLES20.glEnableVertexAttribArray(aPos)
        GLES20.glEnableVertexAttribArray(aUv)
        buf.position(0)
        GLES20.glVertexAttribPointer(aPos, 2, GLES20.GL_FLOAT, false, 16, buf)
        buf.position(2)
        GLES20.glVertexAttribPointer(aUv, 2, GLES20.GL_FLOAT, false, 16, buf)
        GLES20.glDrawArrays(GLES20.GL_TRIANGLES, 0, q / 4)
        GLES20.glDisableVertexAttribArray(aPos)
        GLES20.glDisableVertexAttribArray(aUv)
        GLES20.glDisable(GLES20.GL_BLEND)
        GLES20.glDepthMask(true)
        GLES20.glEnable(GLES20.GL_DEPTH_TEST)
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, 0)
    }

    private fun put(q: Int, x: Float, y: Float, u: Float, v: Float): Int {
        quad[q] = x; quad[q + 1] = y; quad[q + 2] = u; quad[q + 3] = v
        return q + 4
    }

    companion object {
        const val MAX_SPECS = 260
        private const val MAX_DRAWN = 30
        private const val ATLAS_W = 1024
        private const val ATLAS_MAX_H = 1400
        private const val CHIP_H_DP = 17f
        private const val TEXT_DP = 10.5f
        private const val MAX_TEXT_DP = 110f

        /** Pixels per metre of ground at the label from which it is shown. */
        private const val LIFT_SCALE = 0.14f
        private const val REF_SCALE = 0.24f
        private const val NAME_SCALE = 0.42f

        private const val VS = """
attribute vec2 aPos;
attribute vec2 aUv;
varying vec2 vUv;
void main() {
    vUv = aUv;
    gl_Position = vec4(aPos, 0.0, 1.0);
}
"""

        private const val FS = """
precision mediump float;
uniform sampler2D uTex;
uniform float uAlpha;
varying vec2 vUv;
void main() {
    gl_FragColor = texture2D(uTex, vUv) * uAlpha;
}
"""
    }
}
