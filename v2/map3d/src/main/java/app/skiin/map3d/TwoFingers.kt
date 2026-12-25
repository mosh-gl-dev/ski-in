package app.skiin.map3d

import kotlin.math.abs
import kotlin.math.hypot

/**
 * Tells what two fingers on the map mean: both sliding up or down together tilt it, anything else (apart,
 * together, round each other, sideways) zooms, turns and moves it. Decided once per touch of two fingers, when
 * one of them has moved [slopPx]; until then the fingers move the map as a pinch would.
 * Plain maths, no Android: tested on the PC.
 */
internal class TwoFingers(private val slopPx: Float) {
    enum class Kind { UNDECIDED, PINCH, TILT }

    var kind = Kind.PINCH
        private set
    private val start = FloatArray(4)

    /** Two fingers are down at (x0, y0) and (x1, y1). */
    fun begin(x0: Float, y0: Float, x1: Float, y1: Float) {
        start[0] = x0; start[1] = y0; start[2] = x1; start[3] = y1
        kind = Kind.UNDECIDED
    }

    /** Fewer or more than two fingers: never a tilt. */
    fun end() {
        kind = Kind.PINCH
    }

    /** The two fingers are now here; returns what they mean. */
    fun update(x0: Float, y0: Float, x1: Float, y1: Float): Kind {
        if (kind != Kind.UNDECIDED) return kind
        val ax = x0 - start[0]; val ay = y0 - start[1]
        val bx = x1 - start[2]; val by = y1 - start[3]
        if (!(ax + ay + bx + by).isFinite()) return kind
        if (hypot(ax, ay) < slopPx && hypot(bx, by) < slopPx) return kind
        val spread = abs(hypot(x1 - x0, y1 - y0) - hypot(start[2] - start[0], start[3] - start[1]))
        val together = ay * by > 0f && abs(ay) >= slopPx * HALF && abs(by) >= slopPx * HALF
        val upright = abs(ay) > STEEP * abs(ax) && abs(by) > STEEP * abs(bx)
        kind = if (together && upright && spread < slopPx) Kind.TILT else Kind.PINCH
        return kind
    }

    private companion object {
        /** A slide counts as up or down when it is at least this many times longer that way than sideways. */
        const val STEEP = 2f
        /** The slower finger must have gone at least this share of the slop the same way. */
        const val HALF = 0.5f
    }
}
