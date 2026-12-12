package app.skiin.viewer

import app.skiin.resorts.Grade
import app.skiin.resorts.ResortLift
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt

/** The recorded pistes as the terrain builder knows them: fields on a raster, not lines. */
internal interface PisteField {
    val x0: Float
    val y0: Float
    val cell: Float
    val w: Int
    val h: Int

    /** Inside a drawn run. */
    fun run(ix: Int, iy: Int): Boolean

    /** Metres from the centre line of the run (0 on it). */
    fun centre(ix: Int, iy: Int): Float

    /** [AmbientWorld.GRADE_BLUE] .. of the run here. */
    fun grade(ix: Int, iy: Int): Int
}

internal fun interface HeightFn {
    fun z(x: Float, y: Float): Float
}

/**
 * Turns the layers of the map into the polylines the ambient skiers travel on ([AmbSource]).
 *
 * The recorded pistes exist only as fields in the piste texture (traffic, distance from the centre
 * line), so their lines are TRACED: starting from the highest point of a centre line that no line
 * covers yet, walk downhill in steps of a few metres, always to the neighbour that is lowest and
 * closest to the centre line, until the run ends or meets a line traced earlier. At every step the
 * edges of the run are probed to the left and to the right: that centres the line and gives the half
 * width the skiers may use. Pure arithmetic, tested on the JVM (AmbientSimTest).
 */
internal object AmbientTrace {

    private const val STEP_M = 6f
    private const val CENTRE_MAX_M = 7f
    private const val MIN_LENGTH_M = 140f
    private const val MIN_DROP_M = 12f
    private const val MAX_HALF_M = 45f
    private const val MAX_PATHS = 260
    private const val LOOP_STEPS = 30
    private const val FLAT_STEPS = 50
    private const val FLAT_DROP_M = 5f
    private val ANGLES = floatArrayOf(0f, 12f, -12f, 25f, -25f, 40f, -40f, 58f, -58f, 78f, -78f)

    fun trace(f: PisteField, hf: HeightFn): List<AmbLine> {
        val out = ArrayList<AmbLine>()
        val w = f.w
        val h = f.h
        if (w < 2 || h < 2) return out
        // candidates: texels on a centre line (a big texture is scanned every other texel)
        val stride = if (w.toLong() * h > 2_000_000L) 2 else 1
        var idx = IntArray(4096)
        var zs = FloatArray(4096)
        var n = 0
        var iy = 0
        while (iy < h) {
            var ix = 0
            while (ix < w) {
                if (f.run(ix, iy) && f.centre(ix, iy) <= CENTRE_MAX_M) {
                    if (n == idx.size) {
                        idx = idx.copyOf(n * 2)
                        zs = zs.copyOf(n * 2)
                    }
                    idx[n] = iy * w + ix
                    zs[n] = hf.z(f.x0 + (ix + 0.5f) * f.cell, f.y0 + (iy + 0.5f) * f.cell)
                    n++
                }
                ix += stride
            }
            iy += stride
        }
        if (n == 0) return out
        val order = (0 until n).sortedByDescending { zs[it] }
        val owner = IntArray(w * h)
        // (at which step of its line a texel was taken: a line that comes back to its own ground has closed a loop)
        val stepAt = IntArray(w * h)
        var px = FloatArray(512)
        var py = FloatArray(512)
        var pz = FloatArray(512)
        var ph = FloatArray(512)
        val grades = IntArray(3)
        val probe = FloatArray(2)
        var attempts = 0
        for (c in order) {
            if (out.size >= MAX_PATHS) break
            if (owner[idx[c]] != 0) continue
            // (every attempt marks its own ground, also one that is thrown away for being too short)
            val myId = ++attempts
            var x = f.x0 + (idx[c] % w + 0.5f) * f.cell
            var y = f.y0 + (idx[c] / w + 0.5f) * f.cell
            // which way is down: the best of sixteen directions
            var dir = Float.NaN
            var best = Float.MAX_VALUE
            for (k in 0 until 16) {
                val a = (k * Math.PI / 8.0).toFloat()
                val cx = x + cos(a) * STEP_M
                val cy = y + sin(a) * STEP_M
                val t = texel(f, cx, cy)
                if (t < 0 || !f.run(t % w, t / w) || owner[t] != 0) continue
                val sc = hf.z(cx, cy) + 0.45f * centreAt(f, cx, cy)
                if (sc < best) { best = sc; dir = a }
            }
            var m = 0
            var len = 0f
            var zMin = zs[c]
            grades.fill(0)
            mark(f, owner, stepAt, x, y, 8f, myId, 0)
            if (!dir.isNaN()) {
                var guard = 0
                while (guard++ < 4000) {
                    // the edges of the run to the left and to the right of here
                    edges(f, x, y, dir, probe)
                    val shift = ((probe[0] - probe[1]) * 0.25f).coerceIn(-2.5f, 2.5f)
                    x += -sin(dir) * shift
                    y += cos(dir) * shift
                    val half = min(MAX_HALF_M, min(probe[0] - shift, probe[1] + shift))
                    if (m == px.size) {
                        px = px.copyOf(m * 2); py = py.copyOf(m * 2); pz = pz.copyOf(m * 2); ph = ph.copyOf(m * 2)
                    }
                    val z = hf.z(x, y)
                    px[m] = x; py[m] = y; pz[m] = z; ph[m] = max(0f, half)
                    m++
                    if (z < zMin) zMin = z
                    val t0 = texel(f, x, y)
                    if (t0 >= 0) grades[f.grade(t0 % w, t0 / w).coerceIn(0, 2)]++
                    mark(f, owner, stepAt, x, y, half.coerceIn(8f, 40f), myId, m)
                    // the run-out: no real descent over the last 300 m, nobody skis that for fun
                    if (m > FLAT_STEPS && pz[m - 1 - FLAT_STEPS] - z < FLAT_DROP_M) break
                    // the next step
                    var bx = 0f
                    var by = 0f
                    var bd = 0f
                    best = Float.MAX_VALUE
                    var merged = false
                    var looped = false
                    val here = centreAt(f, x, y)
                    for (a in ANGLES) {
                        val d = dir + Math.toRadians(a.toDouble()).toFloat()
                        val cx = x + cos(d) * STEP_M
                        val cy = y + sin(d) * STEP_M
                        val t = texel(f, cx, cy)
                        if (t < 0 || !f.run(t % w, t / w)) continue
                        val cc = centreAt(f, cx, cy)
                        // a sharp turn is a bend of the run only when it stays on the centre line; at
                        // the end of a run it would just creep sideways along the bottom edge
                        if (abs(a) >= 58f && cc > here + 1.5f) continue
                        val sc = hf.z(cx, cy) + 0.45f * cc + 0.012f * abs(a)
                        if (sc < best) {
                            best = sc; bx = cx; by = cy; bd = d
                            merged = owner[t] != 0 && owner[t] != myId
                            looped = owner[t] == myId && m - stepAt[t] > LOOP_STEPS
                        }
                    }
                    if (best == Float.MAX_VALUE || looped) break
                    if (hf.z(bx, by) > zMin + 5f) break
                    len += STEP_M
                    x = bx
                    y = by
                    // (the heading follows the steps with some inertia: no zigzag between two texels)
                    val turn = bd - dir
                    dir += turn * 0.7f
                    if (merged) {
                        // ran into a line traced earlier: one more point, so that the two meet
                        if (m == px.size) {
                            px = px.copyOf(m * 2); py = py.copyOf(m * 2); pz = pz.copyOf(m * 2); ph = ph.copyOf(m * 2)
                        }
                        px[m] = x; py[m] = y; pz[m] = hf.z(x, y); ph[m] = 2f
                        m++
                        break
                    }
                }
            }
            // (without the flat tail that the run-out test let through)
            while (m > FLAT_STEPS / 2 + 2 && pz[m - 1 - FLAT_STEPS / 2] - pz[m - 1] < FLAT_DROP_M / 2f) {
                m -= 5
                len -= 5 * STEP_M
            }
            if (m < 2 || len < MIN_LENGTH_M || pz[0] - pz[m - 1] < MIN_DROP_M) continue
            val xyz = FloatArray(m * 3)
            for (k in 0 until m) {
                xyz[k * 3] = px[k]; xyz[k * 3 + 1] = py[k]; xyz[k * 3 + 2] = pz[k]
            }
            // a calm half width: the smallest of the neighbourhood (one narrow probe must not make a kink)
            val half = FloatArray(m)
            for (k in 0 until m) {
                var v = ph[k]
                for (q in max(0, k - 2)..min(m - 1, k + 2)) v = min(v, ph[q])
                half[k] = v
            }
            val grade = if (grades[2] > grades[1] && grades[2] > grades[0]) 2 else if (grades[1] > grades[0]) 1 else 0
            out.add(AmbLine(xyz, m, half, 0f, grade))
        }
        return out
    }

    private fun texel(f: PisteField, x: Float, y: Float): Int {
        val ix = floor((x - f.x0) / f.cell).toInt()
        val iy = floor((y - f.y0) / f.cell).toInt()
        return if (ix < 0 || iy < 0 || ix >= f.w || iy >= f.h) -1 else iy * f.w + ix
    }

    private fun centreAt(f: PisteField, x: Float, y: Float): Float {
        val fx = ((x - f.x0) / f.cell - 0.5f).coerceIn(0f, f.w - 1.001f)
        val fy = ((y - f.y0) / f.cell - 0.5f).coerceIn(0f, f.h - 1.001f)
        val ix = fx.toInt()
        val iy = fy.toInt()
        val tx = fx - ix
        val ty = fy - iy
        val a = f.centre(ix, iy) + (f.centre(ix + 1, iy) - f.centre(ix, iy)) * tx
        val b = f.centre(ix, iy + 1) + (f.centre(ix + 1, iy + 1) - f.centre(ix, iy + 1)) * tx
        return a + (b - a) * ty
    }

    /** Distance to the edge of the run to the left (out[0]) and to the right (out[1]) of the direction [dir]. */
    private fun edges(f: PisteField, x: Float, y: Float, dir: Float, out: FloatArray) {
        val lx = -sin(dir)
        val ly = cos(dir)
        val step = max(2f, f.cell * 0.5f)
        for (side in 0 until 2) {
            val sgn = if (side == 0) 1f else -1f
            var d = step
            while (d <= MAX_HALF_M + step) {
                val t = texel(f, x + lx * d * sgn, y + ly * d * sgn)
                if (t < 0 || !f.run(t % f.w, t / f.w)) break
                d += step
            }
            out[side] = d - step * 0.5f
        }
    }

    private fun mark(f: PisteField, owner: IntArray, stepAt: IntArray, x: Float, y: Float, radius: Float, id: Int, step: Int) {
        val r = (radius / f.cell).toInt() + 1
        val cx = floor((x - f.x0) / f.cell).toInt()
        val cy = floor((y - f.y0) / f.cell).toInt()
        val r2 = (radius / f.cell) * (radius / f.cell) + 0.5f
        for (iy in max(0, cy - r)..min(f.h - 1, cy + r)) {
            for (ix in max(0, cx - r)..min(f.w - 1, cx + r)) {
                val dx = ix - cx
                val dy = iy - cy
                if (dx * dx + dy * dy > r2) continue
                val o = iy * f.w + ix
                if (owner[o] == 0) {
                    owner[o] = id
                    stepAt[o] = step
                }
            }
        }
    }

    // ------------------------------------------------------------------ the layers of the map

    /** The piste fields of a built surface. */
    private class MeshField(val m: TerrainMesh) : PisteField {
        override val x0 = m.texX0
        override val y0 = m.texY0
        override val cell = m.texCell
        override val w = m.texW
        override val h = m.texH

        override fun run(ix: Int, iy: Int): Boolean = (m.tex.get((iy * w + ix) * 4).toInt() and 0xFF) >= 128

        override fun centre(ix: Int, iy: Int): Float =
            (m.tex.get((iy * w + ix) * 4 + 3).toInt() and 0xFF) * (TerrainBuilder.CENTRE_RANGE_M / 255f)

        override fun grade(ix: Int, iy: Int): Int {
            val g = (m.tex.get((iy * w + ix) * 4 + 1).toInt() and 0xFF) / 255f
            return if (g >= TerrainBuilder.GRADE_CODE_BLACK) 2 else if (g >= TerrainBuilder.GRADE_CODE_RED) 1 else 0
        }
    }

    /** Recorded pistes (traced) and the lifts that were detected in the recordings. */
    fun fromTerrain(mesh: TerrainMesh): AmbSource {
        val surface = mesh.surface
        val pistes = trace(MeshField(mesh)) { x, y -> surface.sampleAny(x, y) }
        val lifts = ArrayList<AmbLine>(mesh.liftLines.size)
        for (l in mesh.liftLines) lifts.add(AmbLine(l, l.size / 3, null, 0f, AmbientWorld.LIFT_CHAIR, TerrainBuilder.CABLE_HALF_GAP))
        return AmbSource(pistes, lifts)
    }

    /**
     * The official runs and lifts of the resort, on the surface they are drawn on. A run that mostly
     * lies on a recorded piste is left out (that piste has its own skiers).
     */
    fun fromResort(scene: ResortScene, surface: TerrainSurface?, bias: Float, mesh: TerrainMesh?): AmbSource {
        val pistes = ArrayList<AmbLine>()
        val lifts = ArrayList<AmbLine>()
        val field = if (mesh != null) MeshField(mesh) else null
        for (l in scene.lines) {
            if (l.closed || l.n < 2) continue
            val lift = l.kind == ResortScene.KIND_LIFT
            if (!lift && (l.kind >= ResortScene.KIND_AREA || l.kind == Grade.FREERIDE.ordinal)) continue
            val xyz = FloatArray(l.n * 3)
            var ok = true
            var covered = 0
            for (i in 0 until l.n) {
                val x = l.xyz[i * 3]
                val y = l.xyz[i * 3 + 1]
                var z = surface?.sample(x, y) ?: Float.NaN
                if (z.isNaN() && !bias.isNaN() && !l.xyz[i * 3 + 2].isNaN()) z = l.xyz[i * 3 + 2] + bias
                if (z.isNaN()) { ok = false; break }
                xyz[i * 3] = x; xyz[i * 3 + 1] = y
                xyz[i * 3 + 2] = if (lift) z + ResortScene.CABLE_M else z
                if (field != null) {
                    val t = texel(field, x, y)
                    if (t >= 0 && field.run(t % field.w, t / field.w)) covered++
                }
            }
            if (!ok) continue
            if (!lift && covered * 2 > l.n) continue
            // a piste runs from its top, a lift from its base
            val down = xyz[2] >= xyz[(l.n - 1) * 3 + 2]
            if (down == lift) reverse(xyz, l.n)
            if (lift) {
                val type = when (l.liftType) {
                    ResortLift.TYPE_GONDOLA, ResortLift.TYPE_CABLE_CAR, ResortLift.TYPE_FUNICULAR, ResortLift.TYPE_MIXED -> AmbientWorld.LIFT_GONDOLA
                    ResortLift.TYPE_CARPET -> AmbientWorld.LIFT_CARPET
                    ResortLift.TYPE_TBAR, ResortLift.TYPE_PLATTER, ResortLift.TYPE_DRAG, ResortLift.TYPE_ROPE, ResortLift.TYPE_JBAR -> AmbientWorld.LIFT_TBAR
                    else -> AmbientWorld.LIFT_CHAIR
                }
                lifts.add(AmbLine(xyz, l.n, null, 0f, type, if (type == AmbientWorld.LIFT_CHAIR || type == AmbientWorld.LIFT_GONDOLA) OFFICIAL_GAP_M else 0f))
            } else {
                val grade = when (l.kind) {
                    Grade.INTERMEDIATE.ordinal -> AmbientWorld.GRADE_RED
                    Grade.ADVANCED.ordinal -> AmbientWorld.GRADE_BLACK
                    else -> AmbientWorld.GRADE_BLUE
                }
                pistes.add(AmbLine(xyz, l.n, null, OFFICIAL_HALF_M, grade))
            }
        }
        return AmbSource(pistes, lifts)
    }

    fun reverse(xyz: FloatArray, n: Int) {
        var i = 0
        var j = n - 1
        while (i < j) {
            for (k in 0 until 3) {
                val t = xyz[i * 3 + k]
                xyz[i * 3 + k] = xyz[j * 3 + k]
                xyz[j * 3 + k] = t
            }
            i++
            j--
        }
    }

    /** An official run has no width in the data: the skiers keep to a modest band around its line. */
    const val OFFICIAL_HALF_M = 11f
    /** The official cable is one line: the carriers pass each other this far to either side of it. */
    const val OFFICIAL_GAP_M = 1.7f
}

/**
 * Collects what the layers of the map contribute (each from its own thread, whenever it changes) and
 * keeps the [AmbientWorld] built from all of them up to date on a small worker thread. The renderer
 * just reads [world] every frame.
 */
internal class AmbientHub(private val onChanged: () -> Unit) {
    @Volatile
    var world: AmbientWorld? = null
        private set

    private var terrain = AmbSource.EMPTY
    private var resort = AmbSource.EMPTY
    private var edits = AmbSource.EMPTY
    private var pending = false
    private var exec: ExecutorService? = Executors.newSingleThreadExecutor { r ->
        Thread(r, "skiin-viewer-ambient").apply { isDaemon = true; priority = Thread.NORM_PRIORITY - 2 }
    }

    fun setTerrain(src: AmbSource) = set { if (terrain.signature == src.signature) false else { terrain = src; true } }

    fun setResort(src: AmbSource) = set { if (resort.signature == src.signature) false else { resort = src; true } }

    fun setEdits(src: AmbSource) = set { if (edits.signature == src.signature) false else { edits = src; true } }

    @Synchronized
    private fun set(change: () -> Boolean) {
        if (!change() || pending) return
        val e = exec ?: return
        pending = true
        try {
            e.execute { rebuild() }
        } catch (_: Throwable) {
            pending = false
        }
    }

    private fun rebuild() {
        val list: List<AmbSource>
        synchronized(this) {
            pending = false
            list = listOf(terrain, resort, edits)
        }
        try {
            val t0 = System.nanoTime()
            val w = AmbientWorld.build(list)
            world = w
            android.util.Log.i(
                GlUtil.TAG,
                "ambient: ${w.skierCount} skiers on ${(w.pisteLengthM / 1000f * 10f).toInt() / 10f} km of piste " +
                    "(${w.paths.size - w.liftCount} lines), ${w.liftCount} lifts, built in ${(System.nanoTime() - t0) / 1_000_000} ms",
            )
            onChanged()
        } catch (t: Throwable) {
            android.util.Log.w(GlUtil.TAG, "ambient world failed: $t")
        }
    }

    @Synchronized
    fun shutdown() {
        try {
            exec?.shutdownNow()
        } catch (_: Throwable) {
        }
        exec = null
    }
}
