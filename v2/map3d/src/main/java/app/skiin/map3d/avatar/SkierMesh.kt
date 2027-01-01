package app.skiin.map3d.avatar

import app.skiin.core.avatar.Age
import app.skiin.core.avatar.Who
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * What each part of the figure is painted with. The GL program and the flat drawing look the colour up by this
 * number; [HEAD] is the one ellipsoid that is helmet, face and goggles at once, told apart by where on it a point is
 * ([SkierPaint.head]).
 */
object Slot {
    const val JACKET = 0
    const val PANTS = 1
    const val GLOVES = 2
    const val SKIS = 3
    const val BOOT = 4
    const val DARK = 5
    const val POLE = 6
    const val HAIR = 7
    const val HEAD = 8
    const val SHADOW = 9
    const val COUNT = 10
}

/**
 * The app's little skier standing on its skis (spec 05, "הדמות התלת-ממדית הקיימת של האפליקציה, עומדת על
 * המגלשיים"), as one low-poly mesh: rounded boxes, capsules and ellipsoids at the places and sizes of the design
 * canvas (Avatar.dc.html, `figure`). Unit = the adult's height, x right, y forward (the way the skis point), z up,
 * feet on z = 0. Plain Kotlin, so it is tested on the PC.
 *
 * Only [who] and [age] change the shape; every colour comes later, per [Slot]. "גיל" scales everything under the head
 * by [Age.body] and the head by [Age.head] (spec 05); "אישה" narrows the shoulders and the waist and lets hair out of
 * the helmet.
 *
 * [vertices] holds 7 floats per vertex: position, normal, slot. [indices] are triangles; the first [shadowCount]
 * indices are the shadow on the snow, drawn before the figure without writing depth.
 */
class SkierMesh(val who: Who, val age: Age) {
    val vertices: FloatArray
    val indices: ShortArray
    val shadowCount: Int
    /** The head ellipsoid: centre and radii, for painting the face and the goggles on it. */
    val headCentre = FloatArray(3)
    val headRadii = FloatArray(3)
    /** Height of the top of the neck: the "body" of spec 05's proportions is everything below it. */
    val neckZ: Float

    private val v = ArrayList<Float>(40_000)
    private val ix = ArrayList<Short>(60_000)

    init {
        val b = age.body
        val k = age.head
        val man = who == Who.Man
        // the design's measures for an adult (legK = torK = 1): the spec scales the whole body instead
        val kneeZ = 0.17f + 0.115f
        val hipZ = kneeZ + 0.1f
        val torC = hipZ + 0.125f
        val shZ = hipZ + 0.215f
        val shW = if (man) 0.2f else 0.178f
        val waW = if (man) 0.178f else 0.148f
        val pelW = if (man) 0.172f else 0.184f
        neckZ = (hipZ + 0.2f) * b
        val hx = 0.2f * k
        val hy = 0.21f * k
        val hz = 0.2f * k
        val h = floatArrayOf(0f, 0.04f * b, neckZ + hz)
        h.copyInto(headCentre)
        headRadii[0] = hx; headRadii[1] = hy; headRadii[2] = hz

        // the shadow first: an ellipse on the snow under the skis
        disc(0.04f * b, 0.3f * b, 0.62f * b)
        shadowCount = ix.size

        fun p(x: Float, y: Float, z: Float) = floatArrayOf(x * b, y * b, z * b)
        fun r(x: Float, y: Float = x, z: Float = x) = floatArrayOf(x * b, y * b, z * b)
        for (s in intArrayOf(1, -1)) {
            val x = 0.115f * s
            box(Slot.SKIS, p(x, 0.04f, 0.016f), r(0.05f, 0.46f, 0.014f), 0.05f * b)
            box(Slot.SKIS, p(x, 0.535f, 0.037f), r(0.05f, 0.07f, 0.012f), 0.05f * b, 28f)
            box(Slot.DARK, p(x, -0.005f, 0.04f), r(0.04f, 0.13f, 0.014f), 0.012f * b)
            box(Slot.BOOT, p(x, 0.01f, 0.095f), r(0.062f, 0.09f, 0.06f), 0.035f * b)
            box(Slot.BOOT, p(x, -0.015f, 0.16f), r(0.055f, 0.06f, 0.05f), 0.03f * b, -12f)
            val knee = p(x + 0.01f * s, 0.055f, kneeZ)
            val hip = p(0.095f * s, -0.02f, hipZ)
            limb(Slot.PANTS, p(x, -0.015f, 0.17f), knee, 0.068f * b)
            limb(Slot.PANTS, knee, hip, 0.075f * b)
            val sh = p(s * (shW + 0.005f), 0.01f, shZ)
            val el = p(s * (shW + 0.085f), 0.05f, shZ - 0.13f)
            val hand = p(s * (shW + 0.105f), 0.16f, shZ - 0.2f)
            limb(Slot.JACKET, sh, el, 0.06f * b)
            limb(Slot.JACKET, el, hand, 0.055f * b)
            ball(Slot.GLOVES, floatArrayOf(hand[0], hand[1] + 0.015f * b, hand[2]), r(0.068f, 0.075f, 0.068f))
            ball(Slot.GLOVES, floatArrayOf(hand[0] - 0.045f * s * b, hand[1] + 0.03f * b, hand[2] + 0.03f * b), r(0.03f))
            val top = floatArrayOf(hand[0], hand[1] + 0.012f * b, hand[2] + 0.085f * b)
            // the pole's tip rests on the snow: its end cap, not its axis, touches z = 0
            val tip = p(s * (shW + 0.22f), 0.12f, 0.011f)
            fun along(f: Float) = FloatArray(3) { top[it] + (tip[it] - top[it]) * f }
            limb(Slot.POLE, top, tip, 0.011f * b, rings = 6)
            limb(Slot.DARK, top, along(0.2f), 0.021f * b, rings = 6)
            ball(Slot.SKIS, along(0.9f), r(0.045f, 0.045f, 0.012f))
            if (!man) {
                // hair out of the helmet at the sides, a little behind the ears (spec 05: "שיער שיוצא מהקסדה")
                ball(Slot.HAIR, floatArrayOf(0.15f * s * k, h[1] - 0.03f * k, h[2] - hz * 0.85f), floatArrayOf(0.05f * k, 0.06f * k, 0.1f * k))
            }
        }
        if (!man) ball(Slot.HAIR, floatArrayOf(0f, h[1] - 0.15f * k, h[2] - hz * 0.7f), floatArrayOf(0.13f * k, 0.07f * k, 0.11f * k))
        box(Slot.PANTS, p(0f, -0.02f, hipZ + 0.005f), r(pelW, 0.12f, 0.075f), 0.07f * b)
        box(Slot.JACKET, p(0f, 0f, torC + 0.05f), r(shW, 0.13f, 0.085f), 0.08f * b, -8f)
        box(Slot.JACKET, p(0f, -0.01f, torC - 0.06f), r(waW, 0.12f, 0.075f), 0.07f * b)
        ball(Slot.HEAD, h, floatArrayOf(hx, hy, hz), rings = 14, segs = 24)

        vertices = v.toFloatArray()
        indices = ix.toShortArray()
        check(vertices.size / STRIDE < 65_536) { "too many vertices for short indices" }
    }

    private fun put(slot: Int, px: Float, py: Float, pz: Float, nx: Float, ny: Float, nz: Float) {
        val l = sqrt(nx * nx + ny * ny + nz * nz).takeIf { it > 0f } ?: 1f
        v.add(px); v.add(py); v.add(pz); v.add(nx / l); v.add(ny / l); v.add(nz / l); v.add(slot.toFloat())
    }

    /**
     * A sphere of [rings] x [segs] quads whose unit point u becomes [place](u), each point's normal [normal](u):
     * every solid of the figure is one of these, bent differently.
     */
    private inline fun sphere(slot: Int, rings: Int, segs: Int, place: (FloatArray, FloatArray) -> Unit) {
        val first = v.size / STRIDE
        val u = FloatArray(3)
        val out = FloatArray(6)
        for (i in 0..rings) for (j in 0..segs) {
            val th = PI * i / rings
            // the seam's last column is the first one again, bit for bit, or a box would open along it
            val ph = 2 * PI * (j % segs) / segs
            u[0] = (sin(th) * cos(ph)).toFloat(); u[1] = (sin(th) * sin(ph)).toFloat(); u[2] = cos(th).toFloat()
            place(u, out)
            put(slot, out[0], out[1], out[2], out[3], out[4], out[5])
        }
        for (i in 0 until rings) for (j in 0 until segs) {
            val a = first + i * (segs + 1) + j
            val c = a + segs + 1
            tri(a, c, a + 1)
            tri(a + 1, c, c + 1)
        }
    }

    private fun tri(a: Int, b: Int, c: Int) {
        ix.add(a.toShort()); ix.add(b.toShort()); ix.add(c.toShort())
    }

    private fun ball(slot: Int, c: FloatArray, r: FloatArray, rings: Int = 8, segs: Int = 12) =
        sphere(slot, rings, segs) { u, o ->
            o[0] = c[0] + r[0] * u[0]; o[1] = c[1] + r[1] * u[1]; o[2] = c[2] + r[2] * u[2]
            o[3] = u[0] / r[0]; o[4] = u[1] / r[1]; o[5] = u[2] / r[2]
        }

    /**
     * A box of half sizes [h] with its edges rounded by [round] (never more than a half size), turned [tilt] degrees
     * about x: the sphere is pulled out to the faces, so its flat sides are the long quads between two rings.
     */
    private fun box(slot: Int, c: FloatArray, h: FloatArray, round: Float, tilt: Float = 0f) {
        val r = FloatArray(3) { min(round, h[it]) }
        val ct = cos(Math.toRadians(tilt.toDouble())).toFloat()
        val st = sin(Math.toRadians(tilt.toDouble())).toFloat()
        // 16 segments put a ring of points on each of the four side faces' edges, so the faces come out flat
        sphere(slot, 8, 16) { u, o ->
            val x = (if (u[0] < 0f) -1f else 1f) * (h[0] - r[0]) + r[0] * u[0]
            val y = (if (u[1] < 0f) -1f else 1f) * (h[1] - r[1]) + r[1] * u[1]
            val z = (if (u[2] < 0f) -1f else 1f) * (h[2] - r[2]) + r[2] * u[2]
            o[0] = c[0] + x; o[1] = c[1] + y * ct - z * st; o[2] = c[2] + y * st + z * ct
            val ny = u[1] / r[1]
            val nz = u[2] / r[2]
            o[3] = u[0] / r[0]; o[4] = ny * ct - nz * st; o[5] = ny * st + nz * ct
        }
    }

    /** A capsule of radius [w] from [a] to [b]: a sphere whose two halves are pulled apart along the line. */
    private fun limb(slot: Int, a: FloatArray, b: FloatArray, w: Float, rings: Int = 8, segs: Int = 10) {
        val ax = floatArrayOf(b[0] - a[0], b[1] - a[1], b[2] - a[2])
        norm(ax)
        // any two directions square to the axis and to each other
        val e1 = if (kotlin.math.abs(ax[2]) < 0.9f) cross(ax, floatArrayOf(0f, 0f, 1f)) else cross(ax, floatArrayOf(1f, 0f, 0f))
        norm(e1)
        val e2 = cross(ax, e1)
        sphere(slot, rings, segs) { u, o ->
            val end = if (u[2] >= 0f) b else a
            for (i in 0..2) {
                val d = e1[i] * u[0] + e2[i] * u[1] + ax[i] * u[2]
                o[i] = end[i] + w * d
                o[3 + i] = d
            }
        }
    }

    /** A flat ellipse on the snow, a hair above it, facing up. */
    private fun disc(cy: Float, rx: Float, ry: Float, segs: Int = 32) {
        val first = v.size / STRIDE
        put(Slot.SHADOW, 0f, cy, SHADOW_Z, 0f, 0f, 1f)
        for (j in 0..segs) {
            val a = 2 * PI * j / segs
            put(Slot.SHADOW, (rx * cos(a)).toFloat(), cy + (ry * sin(a)).toFloat(), SHADOW_Z, 0f, 0f, 1f)
        }
        for (j in 0 until segs) tri(first, first + 1 + j, first + 2 + j)
    }

    private fun cross(a: FloatArray, b: FloatArray) =
        floatArrayOf(a[1] * b[2] - a[2] * b[1], a[2] * b[0] - a[0] * b[2], a[0] * b[1] - a[1] * b[0])

    private fun norm(a: FloatArray) {
        val l = sqrt(a[0] * a[0] + a[1] * a[1] + a[2] * a[2])
        if (l > 0f) for (i in 0..2) a[i] /= l
    }

    /** The highest point of the figure (top of the helmet). */
    val top: Float get() = headCentre[2] + headRadii[2]

    companion object {
        /** Floats per vertex: position, normal, slot. */
        const val STRIDE = 7
        private const val SHADOW_Z = 0.001f
    }
}
