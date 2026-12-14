package app.skiin.universe

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.asin
import kotlin.math.atan
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.floor
import kotlin.math.hypot
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Where a flat map point sits on the globe, and back (pure math, no Android).
 *
 * The globe is the unit sphere: +Y is north, +Z is the centre of the map, +X is east there.
 * The map is laid on it azimuthal-equidistant around its centre: a map point at distance d km and
 * bearing b from the centre lies d / R radians of arc from +Z, in the direction b. The same formula
 * is written once more in the fragment shader of [GlobeRenderer].
 */
internal object GlobeMath {

    /** Map plane (km east, km north of the map centre) -> unit vector on the globe. */
    fun mapToUnit(xKm: Double, yKm: Double, radiusKm: Double, out: DoubleArray) {
        val c = hypot(xKm, yKm) / radiusKm
        if (c < 1e-12) {
            out[0] = 0.0; out[1] = 0.0; out[2] = 1.0
            return
        }
        val k = sin(c) / (c * radiusKm)
        out[0] = xKm * k
        out[1] = yKm * k
        out[2] = cos(c)
    }

    /** Unit vector on the globe -> map plane in km (undefined at the antipode of the centre). */
    fun unitToMap(x: Double, y: Double, z: Double, radiusKm: Double, out: DoubleArray) {
        val s = hypot(x, y)
        val c = atan2(s, z)
        val k = if (s > 1e-12) c / s * radiusKm else radiusKm
        out[0] = x * k
        out[1] = y * k
    }

    fun wrapPi(a: Double): Double = a - 2.0 * PI * floor((a + PI) / (2.0 * PI))
}

/**
 * Camera of the globe: it orbits the unit sphere, always looks at its centre and keeps north up, so
 * the whole state is three numbers - longitude and latitude of the point under the camera, and the
 * distance from the centre in globe radii. There is no roll and no tilt.
 *
 * Gestures do not turn the camera by "so many degrees per pixel": [grab] remembers the surface point
 * under the finger and [dragTo] solves longitude and latitude so that this very point is under the
 * finger again (the two unknowns against the two screen coordinates). A pinch changes the altitude
 * and the same solve keeps the point between the fingers in place.
 *
 * The equations have two answers (the held point on the near side of the pole or beyond it); the one
 * for the side the held point is on gets taken, so nothing ever flips. Where that answer would
 * carry the camera past [LAT_MAX] the latitude stays at the limit and only the sideways part of the
 * finger's way turns the globe. And the camera never travels more than [MAX_GAIN] times the way of
 * the finger: where keeping a point exactly under the finger would take a swing of the whole globe
 * (a point next to a pole, a point dragged to where it cannot be), the globe follows as fast as that
 * and no faster. Whenever the held point is not under the finger after all, the hold slips to the
 * point that is, so the next move starts from a camera that agrees with the finger.
 *
 * Touch thread writes, GL thread reads: every public member is synchronized.
 */
internal class GlobeCamera(
    val radiusKm: Double,
    /**
     * How far the middle of the screen may leave the middle of the map, radians north / south and
     * east / west. The land sits on one face of the planet: the camera stays over it, so the empty
     * ocean of the far side never fills the screen.
     */
    private val latLimit: Double = LAT_MAX,
    private val lonLimit: Double = PI,
) {

    /** What the renderer needs for one frame. */
    class Frame {
        val mvp = FloatArray(16)
        /** Camera position in globe space (globe radii). */
        val eye = FloatArray(3)
        /** Unit vector towards the light, in globe space (it travels with the camera). */
        val light = FloatArray(3)
        var tanX = 0f
        var tanY = 0f
        /** Radius of the globe's disc on screen, as the tangent of the angle from the view axis. */
        var discTan = 0f
    }

    private var w = 1
    private var h = 1
    private var tanX = TAN_HALF_MIN
    private var tanY = TAN_HALF_MIN

    private var lon = 0.0
    private var lat = 0.0
    private var dist = 0.0

    /** Farthest: the whole disc fits into the narrow side of the screen with a margin. */
    val maxDist: Double = 1.0 / sin(atan(FIT * TAN_HALF_MIN))

    /** Nearest: [MIN_SPAN_KM] across the narrow side of the screen; never closer than 1 % of the radius. */
    val minDist: Double = 1.0 + max(0.01, MIN_SPAN_KM / 2.0 / radiusKm / TAN_HALF_MIN)

    // the surface point held by the gesture (unit vector)
    private var ax = 0.0
    private var ay = 0.0
    private var az = 1.0
    private var held = false

    // recent drag samples for the fling: time (ms), lon, lat
    private val histT = LongArray(HIST)
    private val histLon = DoubleArray(HIST)
    private val histLat = DoubleArray(HIST)
    private var histN = 0

    private var vLon = 0.0
    private var vLat = 0.0
    private var coasting = false

    // tap zoom (double tap = in, two-finger tap = out)
    private var zoomOn = false
    private var zoomStartNs = 0L
    private var zoomFromLn = 0.0
    private var zoomToLn = 0.0
    private var zoomPx = 0f
    private var zoomPy = 0f

    // flight back to the opening view
    private var flyOn = false
    private var flyStartNs = 0L
    private var flyLon0 = 0.0
    private var flyLonBy = 0.0
    private var flyLat0 = 0.0
    private var flyLn0 = 0.0
    private var flyLn1 = 0.0

    /** Debug: steady rotation in rad/s (0 = off). */
    private var spin = 0.0

    // scratch for the gesture math (all of it runs under the lock), so a moving finger allocates nothing
    private val tmpHit = DoubleArray(3)
    private val tmpPoint = DoubleArray(3)

    private var lastAdvanceNs = 0L

    init {
        dist = maxDist
    }

    // ------------------------------------------------------------------ state

    @Synchronized
    fun setViewport(width: Int, height: Int) {
        w = max(1, width)
        h = max(1, height)
        val m = min(w, h).toDouble()
        tanX = TAN_HALF_MIN * w / m
        tanY = TAN_HALF_MIN * h / m
    }

    @Synchronized fun lonRad(): Double = lon
    @Synchronized fun latRad(): Double = lat
    @Synchronized fun distance(): Double = dist

    /** Kilometres across the narrow side of the screen, measured on the ground under the camera. */
    @Synchronized
    fun spanKm(): Double = 2.0 * (dist - 1.0) * TAN_HALF_MIN * radiusKm

    @Synchronized
    fun setSpanKm(km: Double) {
        dist = (1.0 + km / 2.0 / radiusKm / TAN_HALF_MIN).coerceIn(minDist, maxDist)
    }

    /** Puts the camera straight above a map point (km east / north of the map centre). */
    @Synchronized
    fun lookAtMap(xKm: Double, yKm: Double) {
        val p = DoubleArray(3)
        GlobeMath.mapToUnit(xKm, yKm, radiusKm, p)
        lat = asin(p[1].coerceIn(-1.0, 1.0)).coerceIn(-LAT_MAX, LAT_MAX)
        lon = atan2(p[0], p[2])
        stopMotion()
        keepOverLand()
    }

    /** Brings the camera back inside [latLimit] / [lonLimit]; whatever was carrying it out stops. */
    private fun keepOverLand() {
        // From far the whole land is in view anyway and the camera hardly needs to leave its middle;
        // close up it must reach the very edge of the map. So the room shrinks by the ground the
        // screen already shows (but a third of it is always there, for the feel of a globe).
        val seen = min(PI / 2.0, (dist - 1.0) * TAN_HALF_MIN)
        val latMost = if (latLimit >= LAT_MAX) latLimit else (latLimit - LIMIT_VIEW_SHARE * seen).coerceIn(latLimit * LIMIT_FLOOR, latLimit)
        if (lat > latMost || lat < -latMost) {
            lat = lat.coerceIn(-latMost, latMost)
            vLat = 0.0
        }
        if (lonLimit < PI) {
            val lonMost = (lonLimit - LIMIT_VIEW_SHARE * seen).coerceIn(lonLimit * LIMIT_FLOOR, lonLimit)
            val l = GlobeMath.wrapPi(lon)
            if (l > lonMost || l < -lonMost) {
                lon = l.coerceIn(-lonMost, lonMost)
                vLon = 0.0
            }
        }
    }

    @Synchronized
    fun setSpin(radPerSec: Double) {
        spin = radPerSec
    }

    // ------------------------------------------------------------------ gestures

    /** A finger (or the middle of several) landed at this pixel: hold the surface point under it. */
    @Synchronized
    fun grab(px: Float, py: Float) {
        stopMotion()
        val p = tmpPoint
        surfaceAt(px, py, p)
        ax = p[0]; ay = p[1]; az = p[2]
        held = true
        histN = 0
    }

    /** The held point goes to this pixel. */
    @Synchronized
    fun dragTo(px: Float, py: Float, timeMs: Long) {
        if (!held) return
        solve(px, py)
        keepOverLand()
        if (histN == HIST) {
            System.arraycopy(histT, 1, histT, 0, HIST - 1)
            System.arraycopy(histLon, 1, histLon, 0, HIST - 1)
            System.arraycopy(histLat, 1, histLat, 0, HIST - 1)
            histN--
        }
        histT[histN] = timeMs
        histLon[histN] = lon
        histLat[histN] = lat
        histN++
    }

    /** Two fingers moved apart by [factor] (> 1) or together (< 1): the ground follows them. */
    @Synchronized
    fun pinch(factor: Float) {
        if (!(factor > 0f) || factor.isNaN() || factor.isInfinite()) return
        dist = (1.0 + (dist - 1.0) / factor).coerceIn(minDist, maxDist)
    }

    /** The last finger left. With [fling] the globe keeps turning and slows down. */
    @Synchronized
    fun release(timeMs: Long, fling: Boolean) {
        held = false
        coasting = false
        if (!fling || histN < 2) return
        val last = histN - 1
        if (timeMs - histT[last] > 60L) return          // the finger rested before it left
        var first = last
        while (first > 0 && histT[last] - histT[first - 1] <= 100L) first--
        val dt = (histT[last] - histT[first]) / 1000.0
        if (dt < 0.015) return
        vLon = (histLon[last] - histLon[first]) / dt
        vLat = (histLat[last] - histLat[first]) / dt
        if (hypot(vLon * cos(lat), vLat) * pxPerRad() < MIN_FLING_PX_S) return
        // next to a pole a short way of the finger is a long way in longitude: the globe may coast,
        // it must not be sent spinning
        val v = hypot(vLon, vLat)
        if (v > MAX_FLING_RAD_S) {
            vLon *= MAX_FLING_RAD_S / v
            vLat *= MAX_FLING_RAD_S / v
        }
        coasting = true
    }

    /** Zooms in on the tapped point; it stays under the finger while the ground comes closer. */
    @Synchronized
    fun doubleTap(px: Float, py: Float) = tapZoom(px, py, 1.0 / DOUBLE_TAP_ZOOM)

    /** Two fingers tapped: one step back out, the point between them stays where it is. */
    @Synchronized
    fun twoFingerTap(px: Float, py: Float) = tapZoom(px, py, DOUBLE_TAP_ZOOM)

    private fun tapZoom(px: Float, py: Float, factor: Double) {
        stopMotion()
        val p = tmpPoint
        surfaceAt(px, py, p)
        ax = p[0]; ay = p[1]; az = p[2]
        held = false
        val target = (1.0 + (dist - 1.0) * factor).coerceIn(minDist, maxDist)
        zoomFromLn = ln(dist - 1.0)
        zoomToLn = ln(target - 1.0)
        zoomPx = px
        zoomPy = py
        zoomStartNs = 0L
        zoomOn = zoomToLn != zoomFromLn
    }

    /** Flies back to the opening view: the whole globe with the map in the middle. */
    @Synchronized
    fun goHome() {
        stopMotion()
        held = false
        flyLon0 = lon
        flyLonBy = GlobeMath.wrapPi(-lon)
        flyLat0 = lat
        flyLn0 = ln(dist - 1.0)
        flyLn1 = ln(maxDist - 1.0)
        flyStartNs = 0L
        flyOn = flyLonBy != 0.0 || flyLat0 != 0.0 || flyLn0 != flyLn1
    }

    /** True in the opening view (and not on the way anywhere). */
    @Synchronized
    fun isHome(): Boolean = !flyOn && !zoomOn && !coasting && lat == 0.0 && dist == maxDist && GlobeMath.wrapPi(lon) == 0.0

    /** Moves whatever is in motion to [nowNs]; true while another frame is wanted. */
    @Synchronized
    fun advance(nowNs: Long): Boolean {
        val dt = if (lastAdvanceNs == 0L) 0.0 else min(0.1, (nowNs - lastAdvanceNs) / 1e9)
        lastAdvanceNs = nowNs
        var moving = false
        if (zoomOn) {
            if (zoomStartNs == 0L) zoomStartNs = nowNs
            val t = ((nowNs - zoomStartNs) / 1e9 / ZOOM_SECONDS).coerceIn(0.0, 1.0)
            val e = 1.0 - (1.0 - t) * (1.0 - t) * (1.0 - t)
            dist = 1.0 + exp(zoomFromLn + (zoomToLn - zoomFromLn) * e)
            solve(zoomPx, zoomPy)
            if (t >= 1.0) zoomOn = false else moving = true
        }
        if (flyOn) {
            if (flyStartNs == 0L) flyStartNs = nowNs
            val t = ((nowNs - flyStartNs) / 1e9 / FLY_SECONDS).coerceIn(0.0, 1.0)
            val e = t * t * (3.0 - 2.0 * t)
            if (t >= 1.0) {
                // exactly the opening view, whatever the rounding on the way
                lon = 0.0
                lat = 0.0
                dist = maxDist
                flyOn = false
            } else {
                lon = flyLon0 + flyLonBy * e
                lat = flyLat0 * (1.0 - e)
                dist = 1.0 + exp(flyLn0 + (flyLn1 - flyLn0) * e)
                moving = true
            }
        }
        if (coasting && !held) {
            lon += vLon * dt
            lat += vLat * dt
            if (lat > LAT_MAX || lat < -LAT_MAX) {
                lat = lat.coerceIn(-LAT_MAX, LAT_MAX)
                vLat = 0.0
            }
            val k = exp(-dt / FLING_TAU)
            vLon *= k
            vLat *= k
            if (hypot(vLon * cos(lat), vLat) * pxPerRad() < STOP_PX_S) coasting = false else moving = true
        }
        if (spin != 0.0 && !held) {
            lon += spin * dt
            moving = true
        }
        if (!flyOn) keepOverLand()
        return moving
    }

    private fun stopMotion() {
        coasting = false
        zoomOn = false
        flyOn = false
        vLon = 0.0
        vLat = 0.0
    }

    // ------------------------------------------------------------------ geometry

    /** Screen pixels a surface point under the camera moves when the camera turns by one radian. */
    private fun pxPerRad(): Double = min(w, h) / 2.0 / (TAN_HALF_MIN * (dist - 1.0))

    /**
     * The view ray through a pixel meets the sphere; the hit is returned relative to the centre of the
     * globe in camera axes (a = right, b = up, c = towards the camera). A pixel beyond [GRAB_LIMIT] of
     * the disc is pulled back onto it, so there is always a hit and never one on the very rim, where a
     * millimetre of finger would be a quarter turn.
     */
    private fun hit(px: Float, py: Float, out: DoubleArray) {
        var tx = (2.0 * px / w - 1.0) * tanX
        var ty = (1.0 - 2.0 * py / h) * tanY
        val lim = GRAB_LIMIT / sqrt(dist * dist - 1.0)
        val r = hypot(tx, ty)
        if (r > lim) {
            tx *= lim / r
            ty *= lim / r
        }
        val k2 = tx * tx + ty * ty + 1.0
        val t = (dist - sqrt(max(0.0, dist * dist - k2 * (dist * dist - 1.0)))) / k2
        out[0] = t * tx
        out[1] = t * ty
        out[2] = dist - t
    }

    /** Unit vector (globe space) of the surface point under a pixel. */
    private fun surfaceAt(px: Float, py: Float, out: DoubleArray) {
        hit(px, py, out)
        val a = out[0]
        val b = out[1]
        val c = out[2]
        val sl = sin(lon); val cl = cos(lon)
        val sp = sin(lat); val cp = cos(lat)
        // a * east + b * north + c * up
        out[0] = a * cl + (c * cp - b * sp) * sl
        out[1] = b * cp + c * sp
        out[2] = -a * sl + (c * cp - b * sp) * cl
    }

    /**
     * Longitude and latitude that put the held point under the pixel.
     *
     * North component of the held point: b cos(lat) + c sin(lat) = ay, that is
     * m sin(lat + beta) = ay with m = |(b, c)| and beta = atan2(b, c). It has two answers:
     * lat + beta = asin(ay / m), the held point on the near side of the pole, and
     * lat + beta = PI - asin(ay / m), the held point beyond the pole. Each gives its own longitude,
     * half a turn apart when the finger is on the meridian of the camera. The held point is on one
     * side or the other right now, and the answer for that side is the one that continues from
     * here (the two only meet where the point is on the rim of its circle of latitude). Always
     * taking the first one is what used to turn the globe over when a point beyond the pole was
     * touched.
     *
     * An answer past [LAT_MAX] is not taken as it is: the latitude stops at the limit and the
     * longitude only follows the finger sideways ([lonForX]).
     *
     * Then the way is measured. Before the solve the held point is some way off the finger on the
     * screen (the finger moved, or the zoom changed); the point under the middle of the screen may
     * travel [MAX_GAIN] times that way and no more. Exact answers stay well inside it nearly
     * everywhere (the most is 2.3, at the rim of the disc); it bites where the exact answer swings:
     * next to a pole, and where the held point comes to the edge of what the finger can reach.
     *
     * If the held point did not end up under the finger - latitude limit, the brake, or no answer at
     * all - the hold moves to the point that is under the finger now: the next move starts from a
     * camera that agrees with the finger, and a finger coming back is followed at once.
     */
    private fun solve(px: Float, py: Float) {
        val q = tmpHit
        hit(px, py, q)
        val a = q[0]
        val b = q[1]
        val c = q[2]
        // the finger (pulled onto the disc) as tangents from the view axis
        val fx = a / (dist - c)
        val fy = b / (dist - c)
        val m = hypot(b, c)
        val beta = atan2(b, c)
        val s = asin((ay / m).coerceIn(-1.0, 1.0))
        val rho = hypot(ax, az)
        val alpha = atan2(ax, az)
        // the side of the pole the held point is on, seen from the camera
        val beyond = ax * sin(lon) + az * cos(lon) < 0.0
        // the answer for that side, as the way from the present latitude (so that "past the limit"
        // means past the limit on this side, not half a turn away)
        val t = lat + GlobeMath.wrapPi((if (beyond) PI - s - beta else s - beta) - lat)
        val bestLat = t.coerceIn(-LAT_MAX, LAT_MAX)
        val bestLon = when {
            // next to a pole the longitude of the held point means nothing: leave the longitude alone
            rho < POLE_EPS -> lon
            bestLat != t -> lonForX(bestLat, fx, rho, alpha)
            else -> lon + GlobeMath.wrapPi(alpha - atan2(a, c * cos(t) - b * sin(t)) - lon)
        }
        // how far the held point is from the finger now, as an angle on the ground under the camera
        val off = heldOffset(fx, fy) * (dist - 1.0)
        val dLat = bestLat - lat
        val dLon = bestLon - lon
        val way = turn(dLat, dLon)
        val most = MAX_GAIN * off
        if (way > most && way > 1e-12) {
            // part of the way; measured once more, because latitude and longitude are not a flat sheet
            var k = most / way
            val part = turn(dLat * k, dLon * k)
            if (part > 1e-12) k *= most / part
            lat += dLat * k
            lon += dLon * k
        } else {
            lat = bestLat
            lon = bestLon
        }
        if (heldOffset(fx, fy) > 1e-9) {
            val p = tmpPoint
            surfaceAt(px, py, p)
            ax = p[0]; ay = p[1]; az = p[2]
        }
    }

    /** The angle the camera travels round the globe when it goes this far in latitude and longitude (haversine). */
    private fun turn(dLat: Double, dLon: Double): Double {
        val hLat = sin(dLat / 2.0)
        val hLon = sin(dLon / 2.0)
        return 2.0 * asin(sqrt(hLat * hLat + cos(lat) * cos(lat + dLat) * hLon * hLon).coerceAtMost(1.0))
    }

    /**
     * How far the held point is drawn from a point of the screen, both as tangents from the view axis
     * (multiplied by dist - 1 it is the angle on the ground under the camera). Infinite when the
     * held point is behind the globe.
     */
    private fun heldOffset(fx: Double, fy: Double): Double {
        val sl = sin(lon); val cl = cos(lon)
        val sp = sin(lat); val cp = cos(lat)
        val e = ax * cl - az * sl
        val n = -ax * sp * sl + ay * cp - az * sp * cl
        val u = ax * cp * sl + ay * sp + az * cp * cl
        if (u <= 1.0 / dist - 1e-9) return Double.POSITIVE_INFINITY
        return hypot(e / (dist - u) - fx, n / (dist - u) - fy)
    }

    /**
     * At a fixed latitude: the longitude that puts the held point on the vertical through the finger
     * ([tx] = the finger's tangent to the right of the view axis). Turning the globe about its axis
     * carries the held point round a circle; the vertical meets it twice (front and back) and the
     * crossing next to the present longitude is taken. A finger outside the circle gets its rim.
     *
     * With theta = alpha - lon the point is rho sin(theta) to the right and
     * rho cos(theta) cos(lat) + ay sin(lat) towards the camera, so
     * rho sin(theta) = tx (dist - ay sin(lat) - rho cos(lat) cos(theta)).
     */
    private fun lonForX(atLat: Double, tx: Double, rho: Double, alpha: Double): Double {
        val k = tx * cos(atLat)
        val r = (tx * (dist - ay * sin(atLat)) / (rho * hypot(1.0, k))).coerceIn(-1.0, 1.0)
        val delta = atan(k)
        val front = lon + GlobeMath.wrapPi(alpha - (asin(r) - delta) - lon)
        val back = lon + GlobeMath.wrapPi(alpha - (PI - asin(r) - delta) - lon)
        return if (abs(front - lon) <= abs(back - lon)) front else back
    }

    /** Unit vector (globe space) of the surface point under a pixel; for tests and debugging. */
    @Synchronized
    fun pick(px: Float, py: Float, out: DoubleArray) = surfaceAt(px, py, out)

    /** Pixel of a point of the globe (unit vector); false when it is on the far side. */
    @Synchronized
    fun project(x: Double, y: Double, z: Double, out: FloatArray): Boolean {
        val sl = sin(lon); val cl = cos(lon)
        val sp = sin(lat); val cp = cos(lat)
        val e = x * cl - z * sl
        val n = -x * sp * sl + y * cp - z * sp * cl
        val u = x * cp * sl + y * sp + z * cp * cl
        val depth = dist - u
        out[0] = ((e / depth / tanX + 1.0) * 0.5 * w).toFloat()
        out[1] = ((1.0 - n / depth / tanY) * 0.5 * h).toFloat()
        return u > 1.0 / dist
    }

    @Synchronized
    fun frame(out: Frame) {
        val sl = sin(lon); val cl = cos(lon)
        val sp = sin(lat); val cp = cos(lat)
        val ex = cl; val ey = 0.0; val ez = -sl                 // east = screen right
        val nx = -sp * sl; val ny = cp; val nz = -sp * cl       // north = screen up
        val ux = cp * sl; val uy = sp; val uz = cp * cl         // up = towards the camera
        val near = (dist - 1.0) * 0.5
        val far = dist + 0.05
        val p10 = -(far + near) / (far - near)
        val p14 = -2.0 * far * near / (far - near)
        val m = out.mvp
        m[0] = (ex / tanX).toFloat(); m[1] = (nx / tanY).toFloat(); m[2] = (p10 * ux).toFloat(); m[3] = (-ux).toFloat()
        m[4] = (ey / tanX).toFloat(); m[5] = (ny / tanY).toFloat(); m[6] = (p10 * uy).toFloat(); m[7] = (-uy).toFloat()
        m[8] = (ez / tanX).toFloat(); m[9] = (nz / tanY).toFloat(); m[10] = (p10 * uz).toFloat(); m[11] = (-uz).toFloat()
        m[12] = 0f; m[13] = 0f; m[14] = (-p10 * dist + p14).toFloat(); m[15] = dist.toFloat()
        out.eye[0] = (ux * dist).toFloat(); out.eye[1] = (uy * dist).toFloat(); out.eye[2] = (uz * dist).toFloat()
        // the light sits behind the left shoulder of the viewer, so the visible face is always lit
        var lx = LIGHT_UP * ux + LIGHT_RIGHT * ex + LIGHT_NORTH * nx
        var ly = LIGHT_UP * uy + LIGHT_RIGHT * ey + LIGHT_NORTH * ny
        var lz = LIGHT_UP * uz + LIGHT_RIGHT * ez + LIGHT_NORTH * nz
        val ll = sqrt(lx * lx + ly * ly + lz * lz)
        lx /= ll; ly /= ll; lz /= ll
        out.light[0] = lx.toFloat(); out.light[1] = ly.toFloat(); out.light[2] = lz.toFloat()
        out.tanX = tanX.toFloat()
        out.tanY = tanY.toFloat()
        out.discTan = (1.0 / sqrt(dist * dist - 1.0)).toFloat()
    }

    companion object {
        /** Half of the field of view across the narrow side of the screen: 8 degrees (a long lens, the globe looks round, not bulging). */
        val TAN_HALF_MIN: Double = kotlin.math.tan(Math.toRadians(8.0))

        /** Zoomed out, the disc takes this share of the narrow side of the screen. */
        const val FIT = 0.86

        /** See [keepOverLand]: how much of the visible ground comes off the camera's room, and the least room left. */
        const val LIMIT_VIEW_SHARE = 1.0
        const val LIMIT_FLOOR = 0.3

        /**
         * Zoomed in all the way, the narrow side of the screen shows this many kilometres. The one
         * picture of v0 has 0.58 km to the texel, so closer than this it is only blur; the limit goes
         * down when there are tiles to show.
         */
        const val MIN_SPAN_KM = 12.0

        /** The camera never goes closer to a pole than this (north stays up, and "up" must exist). */
        val LAT_MAX: Double = Math.toRadians(80.0)

        /** A finger outside this share of the disc radius holds the point at this share. */
        const val GRAB_LIMIT = 0.9

        const val DOUBLE_TAP_ZOOM = 2.5
        const val ZOOM_SECONDS = 0.30

        /** Time constant of the fling: the globe travels (speed at release) x this far. */
        const val FLING_TAU = 0.40
        const val MIN_FLING_PX_S = 120.0
        const val STOP_PX_S = 6.0

        /** Fastest a fling may turn the camera, rad/s: with [FLING_TAU] it coasts half a turn at most. */
        const val MAX_FLING_RAD_S = 8.0

        const val FLY_SECONDS = 0.55

        /** A held point closer to a pole than this (sine of the angle) has no longitude to speak of. */
        const val POLE_EPS = 0.03

        /**
         * The point under the middle of the screen travels at most this many times the way the finger
         * went (both as angles on the ground). Following a finger exactly needs 1 in the middle of
         * the disc and 2.3 at [GRAB_LIMIT] of it.
         */
        const val MAX_GAIN = 4.0

        private const val HIST = 16
        private const val LIGHT_UP = 0.78
        private const val LIGHT_RIGHT = -0.34
        private const val LIGHT_NORTH = 0.42
    }
}
