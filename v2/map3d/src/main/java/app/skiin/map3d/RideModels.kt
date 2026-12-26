package app.skiin.map3d

import kotlin.math.max
import kotlin.math.sqrt

/**
 * The small models of what rides a lift, built from boxes: chairs by their seats, with or without a bubble and
 * with or without people; cabins of a gondola, of a big gondola, of a tram and of a double-deck tram; a skier
 * on a T-bar, a person on a carpet, a rider of a zip line. Every model comes fine and plain (a few boxes, for
 * riders that are small on the screen).
 *
 * A vertex is: x, y, z in metres (x along the direction of travel, y to its left, z up) | normal | r, g, b.
 * A model that hangs has its origin at the grip on the cable; one that stands has it at its feet.
 */
internal object RideModels {
    const val FLOATS = 9

    /** Adds a box with its centre at ([cx], [cy], [cz]) and sides [sx], [sy], [sz]. */
    private fun FloatList.box(cx: Float, cy: Float, cz: Float, sx: Float, sy: Float, sz: Float, colour: FloatArray) {
        val hx = sx / 2; val hy = sy / 2; val hz = sz / 2
        // per face: the normal, and the two axes that span the face
        for (face in 0 until 6) {
            val axis = face / 2
            val sign = if (face % 2 == 0) 1f else -1f
            val n = FloatArray(3); n[axis] = sign
            val u = (axis + 1) % 3
            val w = (axis + 2) % 3
            val h = floatArrayOf(hx, hy, hz)
            val c = floatArrayOf(cx, cy, cz)
            for (k in CORNERS) {
                val p = FloatArray(3)
                p[axis] = c[axis] + sign * h[axis]
                p[u] = c[u] + (if (k and 1 == 0) -1f else 1f) * h[u]
                p[w] = c[w] + (if (k and 2 == 0) -1f else 1f) * h[w]
                add(p[0]); add(p[1]); add(p[2]); add(n[0]); add(n[1]); add(n[2]); add(colour[0]); add(colour[1]); add(colour[2])
            }
        }
    }

    private val CORNERS = intArrayOf(0, 1, 3, 0, 3, 2)
    private val STEEL = MapColors.RIDE_STEEL
    private val SEAT = MapColors.RIDE_SEAT
    private val LEGS = MapColors.RIDE_LEGS
    private val SKIN = MapColors.RIDE_SKIN
    private val GLASS = MapColors.RIDE_GLASS
    private val CABIN = MapColors.RIDE_CABIN
    private fun jacket(i: Int): FloatArray = MapColors.RIDE_JACKETS[Math.floorMod(i, MapColors.RIDE_JACKETS.size)]

    /** A chair of [seats] seats, 0.6 m a seat. */
    fun chair(seats: Int, bubble: Boolean, loaded: Boolean, plain: Boolean): FloatArray {
        val v = FloatList(512)
        val wide = SEAT_M * seats + 0.3f
        v.box(0f, 0f, -1.55f, 0.14f, 0.14f, 3.1f, STEEL)
        if (plain) {
            v.box(0f, 0f, -2.95f, 0.8f, wide, 0.9f, if (bubble) MapColors.RIDE_BUBBLE else SEAT)
            if (loaded && !bubble) for (k in 0 until 3) v.box(0.1f, (k - 1) * wide / 3f, -2.7f, 0.5f, wide / 3f - 0.1f, 0.6f, jacket(k + seats))
            return v.toArray()
        }
        v.box(0f, 0f, -0.05f, 0.9f, 0.25f, 0.2f, STEEL)
        v.box(0.05f, 0f, -3.25f, 0.62f, wide, 0.12f, SEAT)
        v.box(-0.28f, 0f, -2.85f, 0.1f, wide, 0.75f, SEAT)
        v.box(0.7f, 0f, -3.75f, 0.06f, wide, 0.06f, STEEL)
        if (bubble) {
            v.box(0f, 0f, -2.45f, 1.05f, wide + 0.1f, 0.9f, MapColors.RIDE_BUBBLE)
            if (loaded) {
                v.box(0.42f, 0f, -3.42f, 0.5f, wide - 0.3f, 0.22f, LEGS)
                v.box(0.78f, 0f, -3.7f, 1.3f, wide - 0.3f, 0.05f, LEGS)
            }
        } else if (loaded) {
            for (i in 0 until seats) {
                val y = (i - (seats - 1) / 2f) * SEAT_M
                v.box(0f, y, -2.85f, 0.32f, 0.44f, 0.7f, jacket(i + seats))
                v.box(0.02f, y, -2.38f, 0.24f, 0.24f, 0.24f, SKIN)
                v.box(0.38f, y, -3.3f, 0.5f, 0.36f, 0.2f, LEGS)
            }
        }
        return v.toArray()
    }

    /** The cabin of a gondola. */
    fun gondola(plain: Boolean): FloatArray {
        val v = FloatList(256)
        v.box(0f, 0f, -3.3f, 2.1f, 2.0f, 2.2f, CABIN)
        v.box(0f, 0f, -3.0f, 2.14f, 2.04f, 0.9f, GLASS)
        v.box(0f, 0f, -1.1f, 0.16f, 0.16f, 2.2f, STEEL)
        if (!plain) v.box(0f, 0f, -0.05f, 1.2f, 0.3f, 0.25f, STEEL)
        return v.toArray()
    }

    /** The cabin of a big gondola (two dozen people, on two carrying cables). */
    fun big(plain: Boolean): FloatArray {
        val v = FloatList(256)
        v.box(0f, 0f, -3.9f, 4.4f, 2.9f, 2.8f, CABIN)
        v.box(0f, 0f, -3.5f, 4.44f, 2.94f, 1.2f, GLASS)
        v.box(0f, 0f, -1.3f, 0.3f, 0.3f, 2.4f, STEEL)
        if (!plain) v.box(0f, 0f, -0.1f, 3.2f, 1.2f, 0.4f, STEEL)
        return v.toArray()
    }

    /** The cabin of a tram; [decks] 2 for the double-deck one. */
    fun tram(decks: Int, plain: Boolean): FloatArray {
        val v = FloatList(256)
        val tall = if (decks == 2) 5.4f else 3.0f
        val roof = -3.5f
        v.box(0f, 0f, roof - tall / 2, 7.0f, 3.4f, tall, if (decks == 2) CABIN else MapColors.RIDE_TRAM)
        v.box(0f, 0f, roof - 1.1f, 7.04f, 3.44f, 1.2f, GLASS)
        if (decks == 2) {
            v.box(0f, 0f, roof - 3.8f, 7.04f, 3.44f, 1.2f, GLASS)
            v.box(0f, 0f, roof - 2.45f, 7.06f, 3.46f, 0.4f, MapColors.RIDE_TRAM)
        }
        v.box(0f, 0f, roof / 2, 0.4f, 0.4f, -roof, STEEL)
        if (!plain) v.box(0f, 0f, -0.1f, 4f, 1f, 0.5f, STEEL)
        return v.toArray()
    }

    /** A person standing on skis, feet at the origin; with the bar of a drag lift when [bar]. */
    fun person(colour: Int, bar: Boolean, plain: Boolean): FloatArray {
        val v = FloatList(256)
        if (plain) {
            v.box(0f, 0f, 0.95f, 0.36f, 0.46f, 1.9f, jacket(colour))
        } else {
            v.box(0.15f, 0f, 0.04f, 1.7f, 0.36f, 0.06f, LEGS)
            v.box(0f, 0f, 0.5f, 0.3f, 0.36f, 0.9f, LEGS)
            v.box(0f, 0f, 1.3f, 0.32f, 0.46f, 0.7f, jacket(colour))
            v.box(0f, 0f, 1.8f, 0.24f, 0.24f, 0.24f, SKIN)
        }
        if (bar) {
            v.box(-0.45f, 0f, 2.1f, 0.07f, 0.07f, 2.4f, STEEL)
            if (!plain) v.box(-0.45f, 0f, 0.95f, 0.07f, 1.1f, 0.07f, STEEL)
        }
        return v.toArray()
    }

    /** Somebody flying down a zip line, hanging flat under the cable. */
    fun zip(plain: Boolean): FloatArray {
        val v = FloatList(128)
        v.box(0f, 0f, -1.6f, 1.7f, 0.5f, 0.4f, jacket(0))
        v.box(0f, 0f, -0.7f, 0.06f, 0.06f, 1.4f, STEEL)
        if (!plain) v.box(0.95f, 0f, -1.55f, 0.24f, 0.24f, 0.24f, SKIN)
        return v.toArray()
    }

    /** How far the farthest vertex of a model is from its origin, metres. */
    fun reach(model: FloatArray): Float {
        var r = 0f
        var k = 0
        while (k < model.size) {
            r = max(r, model[k] * model[k] + model[k + 1] * model[k + 1] + model[k + 2] * model[k + 2])
            k += FLOATS
        }
        return sqrt(r)
    }

    private const val SEAT_M = 0.6f
}
