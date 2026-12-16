package app.skiin.nav

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/**
 * Follows somebody along a [SkiRoute]: how far they are, which step they are in, and whether they
 * have left the way. A route often passes the same place twice (up with the lift, down under it),
 * so the place nearest to where they were the last time counts, not simply the nearest one.
 */
internal class RouteTracker(val route: SkiRoute, private val radiusKm: Float) {

    /** Km from the start. */
    var along = 0f
        private set
    var offKm = 0f
        private set
    var leg = 0
        private set
    var arrived = false
        private set

    /** Fixes in a row that were too far from the way. */
    private var strays = 0
    val strayed: Boolean get() = strays >= STRAY_FIXES

    val legLeftKm: Float get() = max(0f, route.cum[route.legs[leg].last] - along)
    val kmLeft: Float get() = max(0f, route.km - along)
    val secondsLeft: Float get() = route.secondsLeft(along)

    /** A new position (unit direction). Call it once for every new fix, not for a repeated one. */
    fun move(dir: FloatArray) {
        val n = route.cum.size
        val x = dir[0] * radiusKm; val y = dir[1] * radiusKm; val z = dir[2] * radiusKm
        var near = Float.MAX_VALUE
        val d = FloatArray(max(1, n - 1)); val s = FloatArray(max(1, n - 1))
        for (i in 0 until n - 1) {
            d[i] = toSegment(i, x, y, z)
            s[i] = route.cum[i] + (route.cum[i + 1] - route.cum[i]) * share
            near = min(near, d[i])
        }
        if (n < 2) {
            arrived = true
            return
        }
        var best = -1
        var bestC = Float.MAX_VALUE
        for (i in 0 until n - 1) {
            if (d[i] > near + SLACK_KM) continue
            val ds = s[i] - along
            // going back is less likely than going on, and a long jump needs a reason
            val c = d[i] + (if (ds < 0f) abs(ds) * 0.5f else ds * 0.12f)
            if (c < bestC) {
                bestC = c; best = i
            }
        }
        offKm = near
        if (near > OFF_KM) {
            strays++
            return                       // where they are along the way means nothing now
        }
        strays = 0
        along = s[best]
        leg = route.legs.indexOfFirst { along < route.cum[it.last] - 0.004f }.let { if (it < 0) route.legs.size - 1 else it }
        if (route.km - along < ARRIVE_KM) arrived = true
    }

    private var share = 0f

    private fun toSegment(i: Int, x: Float, y: Float, z: Float): Float {
        val p = route.pts
        val o = i * 3
        val la = radiusKm / sqrt(p[o] * p[o] + p[o + 1] * p[o + 1] + p[o + 2] * p[o + 2])
        val lb = radiusKm / sqrt(p[o + 3] * p[o + 3] + p[o + 4] * p[o + 4] + p[o + 5] * p[o + 5])
        val ax = p[o] * la; val ay = p[o + 1] * la; val az = p[o + 2] * la
        val dx = p[o + 3] * lb - ax; val dy = p[o + 4] * lb - ay; val dz = p[o + 5] * lb - az
        val ll = dx * dx + dy * dy + dz * dz
        val t = if (ll > 0f) (((x - ax) * dx + (y - ay) * dy + (z - az) * dz) / ll).coerceIn(0f, 1f) else 0f
        share = t
        return SkiNet.dist(x, y, z, ax + dx * t, ay + dy * t, az + dz * t)
    }

    companion object {
        /** Further than this from the line one is not on the way any more (a run is wide, and a fix is not exact). */
        const val OFF_KM = 0.075f
        private const val SLACK_KM = 0.03f
        private const val STRAY_FIXES = 3
        private const val ARRIVE_KM = 0.045f
    }
}
