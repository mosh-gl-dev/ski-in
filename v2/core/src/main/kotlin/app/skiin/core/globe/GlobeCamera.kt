package app.skiin.core.globe

import kotlin.math.asin
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.math.tan

/**
 * Where "הגלובוס" is turned to and how close it is looked at, ported from the first app's GlobeView.
 * No twist: the place in the middle of the screen moves east-west and north-south, north stays up.
 * [zoom] narrows the lens (1 = the whole globe is [GlobeRules.FIT] of the width); the eye stays where it is,
 * [dist] radii from the middle of the globe. Written on the UI thread, read on the GL thread too, so every
 * field is volatile and every method reads them once into a [View] before it computes anything.
 */
class GlobeCamera {
    @Volatile var lat = 46.0
    @Volatile var lon = 10.0
    @Volatile var zoom = 1.0
    @Volatile var w = 1
    @Volatile var h = 1

    /** Half the lens, as a tangent, across the width and across the height. */
    val tanX: Double get() = TAN_HALF / zoom
    val tanY: Double get() = tanX * h / max(1, w)

    /** The radius of the globe on the screen, pixels (from the middle of the ball to its rim). */
    val radiusPx: Double get() = w / 2.0 * (1.0 / sqrt(DIST * DIST - 1.0)) / tanX

    /** The eye's distance from the middle of the globe, radii. */
    val dist: Double get() = DIST

    /** East, north and outward at the middle of the screen. */
    fun frame(e: DoubleArray, n: DoubleArray, c: DoubleArray) {
        val v = View(this)
        v.e.copyInto(e); v.n.copyInto(n); v.c.copyInto(c)
    }

    /**
     * Where a place is on the screen; false when it is behind the horizon, or when its outward share
     * (1 in the middle of the ball, 0 at the globe's own edge) is under [rim].
     */
    fun project(latDeg: Double, lonDeg: Double, out: FloatArray, rim: Double = 0.05): Boolean = View(this).project(latDeg, lonDeg, out, rim)

    /** The place under a pixel: out[0] = lat, out[1] = lon, degrees; false in the sky. */
    fun pick(px: Float, py: Float, out: DoubleArray): Boolean = View(this).pick(px, py, out)

    /**
     * The finger moved by these pixels: what is under it goes with it. Exact for the place in the middle of
     * the screen (the first app used the globe's radius there, which lagged the finger by a fifth, and moved
     * longitude by the same angle at any latitude).
     */
    fun turn(dxPx: Double, dyPx: Double) {
        val k = degPerPx()
        val c = cos(Math.toRadians(lat)).coerceAtLeast(MIN_COS)
        lon = wrap(lon - dxPx * k / c)
        lat = (lat + dyPx * k).coerceIn(-GlobeRules.MAX_LAT, GlobeRules.MAX_LAT)
    }

    /** Two fingers: the globe comes closer or steps back, and the place between the fingers stays there. */
    fun zoomAt(x: Float, y: Float, zoom: Double) {
        val z = zoom.coerceIn(1.0, GlobeRules.MAX_ZOOM)
        if (z == this.zoom) return
        val held = DoubleArray(2)
        val now = DoubleArray(2)
        val had = pick(x, y, held)
        this.zoom = z
        if (!had) return
        // turning moves what is under the fingers almost, not exactly, by the same angle: a few rounds converge
        for (i in 0 until ZOOM_ROUNDS) {
            if (!pick(x, y, now)) return
            val dLat = held[0] - now[0]
            val dLon = wrap(held[1] - now[1])
            if (kotlin.math.abs(dLat) + kotlin.math.abs(dLon) < 1e-9) return
            lat = (lat + dLat).coerceIn(-GlobeRules.MAX_LAT, GlobeRules.MAX_LAT)
            lon = wrap(lon + dLon)
        }
    }

    /**
     * The model-view-projection matrix of the ball for GL, column-major 4x4, built as the first app's
     * renderer built it: world axes into (east / tanX, north / tanY, depth, w = dist - outward).
     */
    fun mvp(out: FloatArray) {
        val v = View(this)
        val d = DIST
        val near = d - DEPTH_REACH
        val far = d + DEPTH_REACH
        val a = -(far + near) / (far - near)
        val b = -2.0 * far * near / (far - near)
        for (i in 0..2) {
            out[i * 4] = (v.e[i] / v.tanX).toFloat()
            out[i * 4 + 1] = (v.n[i] / v.tanY).toFloat()
            out[i * 4 + 2] = (a * v.c[i]).toFloat()
            out[i * 4 + 3] = (-v.c[i]).toFloat()
        }
        out[12] = 0f
        out[13] = 0f
        out[14] = (-a * d + b).toFloat()
        out[15] = d.toFloat()
    }

    /** Degrees of the globe per screen pixel at the middle of the screen. */
    internal fun degPerPx(): Double {
        val pxPerRad = max(1, w) / 2.0 / (tanX * (DIST - 1.0))
        return Math.toDegrees(1.0 / pxPerRad)
    }

    /**
     * One reading of the camera with its frame worked out: the marks project thousands of sites per frame
     * with one of these instead of re-reading the volatile fields and re-building the frame for each.
     */
    internal class View(cam: GlobeCamera) {
        val w: Int = max(1, cam.w)
        val h: Int = max(1, cam.h)
        val tanX: Double = TAN_HALF / cam.zoom
        val tanY: Double = tanX * h / w
        val e = DoubleArray(3)
        val n = DoubleArray(3)
        val c = DoubleArray(3)

        init {
            val la = Math.toRadians(cam.lat)
            val lo = Math.toRadians(cam.lon)
            e[0] = -sin(lo); e[1] = cos(lo); e[2] = 0.0
            n[0] = -sin(la) * cos(lo); n[1] = -sin(la) * sin(lo); n[2] = cos(la)
            c[0] = cos(la) * cos(lo); c[1] = cos(la) * sin(lo); c[2] = sin(la)
        }

        fun project(latDeg: Double, lonDeg: Double, out: FloatArray, rim: Double): Boolean {
            val la = Math.toRadians(latDeg)
            val lo = Math.toRadians(lonDeg)
            val px = cos(la) * cos(lo)
            val py = cos(la) * sin(lo)
            val pz = sin(la)
            val z = px * c[0] + py * c[1] + pz * c[2]
            // [rim] is the first app's: the least outward share (z) a place needs. The horizon seen from the eye
            // is at z = 1 / DIST (0.19), so a place behind it is refused whatever [rim] says.
            if (z < max(rim, HORIZON_Z)) return false
            val x = px * e[0] + py * e[1] + pz * e[2]
            val y = px * n[0] + py * n[1] + pz * n[2]
            val d = DIST - z
            out[0] = (w / 2.0 + x / d / tanX * w / 2.0).toFloat()
            out[1] = (h / 2.0 - y / d / tanY * h / 2.0).toFloat()
            return true
        }

        fun pick(px: Float, py: Float, out: DoubleArray): Boolean {
            val dx = (px.toDouble() / w * 2.0 - 1.0) * tanX
            val dy = (1.0 - py.toDouble() / h * 2.0) * tanY
            val dz = -1.0
            val l = sqrt(dx * dx + dy * dy + dz * dz)
            val ux = dx / l
            val uy = dy / l
            val uz = dz / l
            val b = DIST * uz
            val disc = b * b - (DIST * DIST - 1.0)
            if (disc < 0.0) return false
            val t = -b - sqrt(disc)
            val x = ux * t
            val y = uy * t
            val z = DIST + uz * t
            val wx = e[0] * x + n[0] * y + c[0] * z
            val wy = e[1] * x + n[1] * y + c[1] * z
            val wz = e[2] * x + n[2] * y + c[2] * z
            out[0] = Math.toDegrees(asin(wz.coerceIn(-1.0, 1.0)))
            out[1] = Math.toDegrees(atan2(wy, wx))
            return true
        }
    }

    companion object {
        val TAN_HALF: Double = tan(Math.toRadians(GlobeRules.TAN_HALF_DEG))

        /** The eye stands this many radii from the middle of the globe, so that at zoom 1 the ball is FIT of the width. */
        val DIST: Double = sqrt(1.0 + 1.0 / (GlobeRules.FIT * TAN_HALF) / (GlobeRules.FIT * TAN_HALF))

        /** The outward share of the horizon as the eye sees it: anything less is behind the ball. */
        private val HORIZON_Z: Double = 1.0 / DIST

        /** Near and far planes sit this many radii in front of and behind the middle of the globe. */
        private const val DEPTH_REACH = 1.3

        /** Rounds of the pinch correction; each one shrinks the error by about the square of the last. */
        private const val ZOOM_ROUNDS = 5

        /** The cosine of the latitude a drag divides by never goes under this (MAX_LAT keeps it at 0.31 anyway). */
        private const val MIN_COS = 0.05

        /** A longitude into -180..180. */
        fun wrap(lon: Double): Double {
            var l = lon % 360.0
            if (l > 180.0) l -= 360.0
            if (l < -180.0) l += 360.0
            return l
        }
    }
}
