package app.skiin.map3d

import kotlin.math.floor
import kotlin.math.max
import kotlin.math.sqrt

/**
 * What rides the lifts of a site, by the kind each lift really is and by its seats: chairs and cabins going
 * round, the two cabins of a tram passing each other, skiers pulled up a drag lift, people standing on a
 * carpet, a rider flying down a zip line. A closed lift carries nothing: it is a cable and its pylons.
 *
 * [modelVertices] holds the models in use, one after the other ([modelFirst], [modelCount] in vertices).
 * [place] works out where every rider is at a moment in time and fills [instances]: x, y, z, size, and the
 * direction of travel (x, y), six floats per rider, grouped by model ([first], [count]). It allocates nothing;
 * it tests a whole lift against the view before it moves anything on it (on the phone the processor is the limit).
 */
class Rides(lines: List<LiftLine>) {
    val modelVertices: FloatArray
    val modelFirst: IntArray
    val modelCount: IntArray
    val models: Int get() = modelFirst.size
    val instances = FloatArray(Map3dRules.RIDE_MAX * INSTANCE_FLOATS)
    val first: IntArray
    val count: IntArray
    /** Riders placed by the last [place]. */
    var total = 0; private set
    /**
     * True when the last [place] found a lift that carries riders in view and near enough to show them, even if
     * none of them was in the picture at that moment (the camera close to a stretch of cable between two cabins):
     * the next one is on its way, so the map has to keep drawing.
     */
    var moving = false; private set

    private class Spec(
        val line: LiftLine, val mode: Int, val gap: Float, val speed: Float, val maxGrow: Float,
        /** Model per variant, loaded or not, fine or plain: variant * 4 + loaded * 2 + plain. */
        val model: IntArray,
        val phase: Float,
    ) {
        val variants: Int get() = model.size / 4
    }

    private val specs = ArrayList<Spec>()
    private val reach: FloatArray
    private val frustum = Frustum()
    private val p = FloatArray(6)
    private val loose = FloatArray(Map3dRules.RIDE_MAX * INSTANCE_FLOATS)
    private val looseModel = IntArray(Map3dRules.RIDE_MAX)
    private var placed = 0

    init {
        val names = HashMap<String, Int>()
        val built = ArrayList<FloatArray>()
        fun model(name: String, make: () -> FloatArray): Int = names.getOrPut(name) { built.add(make()); built.size - 1 }
        // a model in its four forms: empty fine, empty plain, loaded fine, loaded plain
        fun four(name: String, make: (loaded: Boolean, plain: Boolean) -> FloatArray): IntArray =
            IntArray(4) { k -> model("$name/${k / 2}/${k % 2}") { make(k / 2 == 1, k % 2 == 1) } }
        for ((index, line) in lines.withIndex()) {
            if (!line.open || line.length < MIN_LENGTH_M) continue
            val phase = (index % 7) * 0.13f
            val grow = Map3dRules.RIDE_MAX_GROW
            val spec = when (line.kind) {
                LiftKind.CHAIR, LiftKind.BUBBLE -> {
                    val seats = when { line.seats >= 8 -> 8; line.seats >= 5 -> 6; line.seats in 1..2 -> 2; else -> 4 }
                    val bubble = line.kind == LiftKind.BUBBLE
                    Spec(
                        line, LOOP, Map3dRules.CHAIR_GAP_M, Map3dRules.CHAIR_SPEED, grow,
                        four("chair$seats$bubble") { loaded, plain -> RideModels.chair(seats, bubble, loaded, plain) }, phase,
                    )
                }
                LiftKind.GONDOLA -> Spec(line, LOOP, Map3dRules.GONDOLA_GAP_M, Map3dRules.GONDOLA_SPEED, grow, four("gondola") { _, plain -> RideModels.gondola(plain) }, phase)
                LiftKind.BIG -> Spec(line, LOOP, Map3dRules.BIG_GAP_M, Map3dRules.BIG_SPEED, grow, four("big") { _, plain -> RideModels.big(plain) }, phase)
                LiftKind.TRAM -> Spec(line, SHUTTLE, 0f, Map3dRules.TRAM_SPEED, grow, four("tram") { _, plain -> RideModels.tram(1, plain) }, phase)
                LiftKind.DOUBLE -> Spec(line, SHUTTLE, 0f, Map3dRules.TRAM_SPEED, grow, four("double") { _, plain -> RideModels.tram(2, plain) }, phase)
                LiftKind.DRAG, LiftKind.CARPET -> {
                    val bar = line.kind == LiftKind.DRAG
                    val all = IntArray(4 * PEOPLE) { k -> four("person${k / 4}$bar") { _, plain -> RideModels.person(k / 4, bar, plain) }[k % 4] }
                    Spec(
                        line, GROUND, if (bar) Map3dRules.DRAG_GAP_M else Map3dRules.CARPET_GAP_M,
                        if (bar) Map3dRules.DRAG_SPEED else Map3dRules.CARPET_SPEED, Map3dRules.RIDE_MAX_GROW_LOW, all, phase,
                    )
                }
                LiftKind.ZIP -> Spec(line, ZIP, Map3dRules.ZIP_GAP_M, Map3dRules.ZIP_SPEED, grow, four("zip") { _, plain -> RideModels.zip(plain) }, phase)
            }
            specs.add(spec)
        }
        modelFirst = IntArray(built.size)
        modelCount = IntArray(built.size)
        reach = FloatArray(built.size)
        val all = FloatList(4096)
        for ((k, m) in built.withIndex()) {
            modelFirst[k] = all.size / RideModels.FLOATS
            modelCount[k] = m.size / RideModels.FLOATS
            reach[k] = RideModels.reach(m)
            for (x in m) all.add(x)
        }
        modelVertices = all.toArray()
        first = IntArray(built.size)
        count = IntArray(built.size)
    }

    /** Where every rider in view is [seconds] after the lifts started. Returns how many there are. */
    fun place(f: FrameState, seconds: Float): Int {
        placed = 0
        moving = false
        frustum.set(f.vp)
        val hide = Map3dRules.RIDE_HIDE_MPP
        for (spec in specs) {
            val line = spec.line
            val b = line.ball
            // the whole lift first: out of view, or all of it too far to show anything
            if (!frustum.holds(b[0], b[1], b[2], b[3])) continue
            val dx = b[0] - f.eye[0]; val dy = b[1] - f.eye[1]; val dz = b[2] - f.eye[2]
            if ((sqrt(dx * dx + dy * dy + dz * dz) - b[3]) * f.metresPerPixelAtOne >= hide) continue
            moving = true
            val len = line.length
            when (spec.mode) {
                LOOP -> {
                    val n = max(1, (len / spec.gap + 0.5f).toInt())
                    for (way in 0..1) {
                        val dir = if (way == 0) 1f else -1f
                        for (j in 0 until n) {
                            var s = j.toFloat() / n + dir * spec.speed * seconds / len + spec.phase
                            s = (s - floor(s)) * len
                            line.at(s, p)
                            put(f, spec, 0, (dir > 0f) == line.rises, dir, dir * line.gauge / 2f, p[2])
                        }
                    }
                }
                SHUTTLE -> {
                    // two cabins: when one is at the top the other is at the bottom, and both wait a little
                    val period = len / spec.speed + Map3dRules.TRAM_WAIT_S
                    var ph = seconds / period + spec.phase * 3f
                    ph = (ph * 0.5f - floor(ph * 0.5f)) * 2f
                    val going = if (ph < 1f) 1f else -1f
                    var t = ((if (ph < 1f) ph else 2f - ph) * 1.16f - 0.08f).coerceIn(0f, 1f)
                    t = t * t * (3f - 2f * t)
                    line.at(t * len, p)
                    put(f, spec, 0, true, going, line.gauge / 2f, p[2])
                    line.at((1f - t) * len, p)
                    put(f, spec, 0, true, -going, -line.gauge / 2f, p[2])
                }
                GROUND -> {
                    val n = max(1, (len / spec.gap + 0.5f).toInt())
                    val dir = if (line.rises) 1f else -1f
                    for (j in 0 until n) {
                        var s = j.toFloat() / n + spec.speed * seconds / len + spec.phase
                        s = (s - floor(s)) * len
                        line.at(if (line.rises) s else len - s, p)
                        put(f, spec, j % spec.variants, true, dir, 0f, p[5] + FEET_M)
                    }
                }
                else -> {
                    // a zip line is ridden downwards
                    val n = max(1, (len / spec.gap + 0.5f).toInt())
                    val dir = if (line.rises) -1f else 1f
                    for (j in 0 until n) {
                        var s = j.toFloat() / n + spec.speed * seconds / len + spec.phase
                        s = (s - floor(s)) * len
                        line.at(if (line.rises) len - s else s, p)
                        put(f, spec, 0, true, dir, 0f, p[2])
                    }
                }
            }
        }
        // grouped by model, so each model is drawn in one call
        count.fill(0)
        for (k in 0 until placed) count[looseModel[k]]++
        var at = 0
        for (m in first.indices) { first[m] = at; at += count[m] }
        count.fill(0)
        for (k in 0 until placed) {
            val m = looseModel[k]
            System.arraycopy(loose, k * INSTANCE_FLOATS, instances, (first[m] + count[m]) * INSTANCE_FLOATS, INSTANCE_FLOATS)
            count[m]++
        }
        total = placed
        return placed
    }

    /**
     * One rider at the point [p] holds, [side] metres to the left of the line, at height [z], travelling [dir]
     * (1 along the line, -1 against it): kept when it is in view and big enough to see.
     */
    private fun put(f: FrameState, spec: Spec, variant: Int, loaded: Boolean, dir: Float, side: Float, z: Float) {
        if (placed >= Map3dRules.RIDE_MAX) return
        val x = p[0] - p[4] * side
        val y = p[1] + p[3] * side
        val depth = (x - f.eye[0]) * f.forward[0] + (y - f.eye[1]) * f.forward[1] + (z - f.eye[2]) * f.forward[2]
        if (depth < 1f) return
        val mpp = depth * f.metresPerPixelAtOne
        if (mpp >= Map3dRules.RIDE_HIDE_MPP) return
        val plain = mpp > Map3dRules.RIDE_SIMPLE_MPP
        val model = spec.model[variant * 4 + (if (loaded) 2 else 0) + (if (plain) 1 else 0)]
        // real size from near; farther it grows with the distance, to stay a thing one can see, then shrinks away
        val size = (mpp / Map3dRules.RIDE_REAL_MPP).coerceIn(1f, spec.maxGrow) *
            (1f - Uniforms.smooth(Map3dRules.RIDE_HIDE_MPP * Map3dRules.RIDE_FADE_SHARE, Map3dRules.RIDE_HIDE_MPP, mpp))
        if (!frustum.holds(x, y, z, reach[model] * size)) return
        val o = placed * INSTANCE_FLOATS
        loose[o] = x; loose[o + 1] = y; loose[o + 2] = z; loose[o + 3] = size
        loose[o + 4] = p[3] * dir; loose[o + 5] = p[4] * dir
        looseModel[placed] = model
        placed++
    }

    companion object {
        const val INSTANCE_FLOATS = 6
        private const val LOOP = 0
        private const val SHUTTLE = 1
        private const val GROUND = 2
        private const val ZIP = 3
        /** Jacket colours of the people on drag lifts and carpets. */
        private const val PEOPLE = 3
        /** A lift shorter than this carries nothing. */
        private const val MIN_LENGTH_M = 15f
        /** People on the snow stand this far over the ground that was measured, so their skis are not buried. */
        private const val FEET_M = 0.5f
    }
}

/** The six planes of a view, for asking whether a ball is in it. */
internal class Frustum {
    private val planes = FloatArray(24)

    fun set(vp: FloatArray) {
        // rows of the matrix: clip.x = r0 . p, ...; a point is inside when -w <= x, y, z <= w
        for (k in 0 until 6) {
            val row = k / 2
            val sign = if (k % 2 == 0) 1f else -1f
            var len = 0f
            for (c in 0..3) {
                planes[k * 4 + c] = vp[c * 4 + 3] + sign * vp[c * 4 + row]
                if (c < 3) len += planes[k * 4 + c] * planes[k * 4 + c]
            }
            len = sqrt(len).coerceAtLeast(1e-9f)
            for (c in 0..3) planes[k * 4 + c] /= len
        }
    }

    /** False only when the ball of radius [r] round ([x], [y], [z]) is wholly outside. */
    fun holds(x: Float, y: Float, z: Float, r: Float): Boolean {
        for (k in 0 until 6) {
            if (planes[k * 4] * x + planes[k * 4 + 1] * y + planes[k * 4 + 2] * z + planes[k * 4 + 3] < -r) return false
        }
        return true
    }
}
