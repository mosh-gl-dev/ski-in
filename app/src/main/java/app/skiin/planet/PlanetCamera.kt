package app.skiin.planet

import kotlin.math.abs
import kotlin.math.acos
import kotlin.math.atan
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.hypot
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.math.tan

/** What one frame is drawn with; filled by [PlanetCamera.frame]. */
internal class PlanetView {
    val mvp = FloatArray(16)
    val eye = FloatArray(3)
    /** Up at the point the camera looks at, and the right / up / back axes of the camera. */
    val focus = FloatArray(3)
    val right = FloatArray(3)
    val up = FloatArray(3)
    val back = FloatArray(3)
    var dist = 0f
    var kmPerPx = 0f
    var tilt = 0f
    var near = 0f
    var far = 0f
    var width = 1
    var height = 1
    var tanX = 0f
    var tanY = 0f
    /** A direction is over the horizon when its dot with the direction of the eye is below this. */
    var horizonCos = 0f
    /** This phone rides a lift: then [cabin] is the middle of the cabin it is in, and [cabinPx] how big that is drawn (0 = only a cable). */
    var riding = false
    val cabin = FloatArray(3)
    var cabinPx = 0f

    fun copyFrom(o: PlanetView) {
        System.arraycopy(o.mvp, 0, mvp, 0, 16)
        System.arraycopy(o.eye, 0, eye, 0, 3); System.arraycopy(o.focus, 0, focus, 0, 3)
        System.arraycopy(o.right, 0, right, 0, 3); System.arraycopy(o.up, 0, up, 0, 3); System.arraycopy(o.back, 0, back, 0, 3)
        dist = o.dist; kmPerPx = o.kmPerPx; tilt = o.tilt; near = o.near; far = o.far
        width = o.width; height = o.height; tanX = o.tanX; tanY = o.tanY; horizonCos = o.horizonCos
        riding = o.riding; cabinPx = o.cabinPx
        System.arraycopy(o.cabin, 0, cabin, 0, 3)
    }

    /** Pixel of a world point; false when it is behind the camera. */
    fun project(x: Float, y: Float, z: Float, out: FloatArray): Boolean {
        val w = mvp[3] * x + mvp[7] * y + mvp[11] * z + mvp[15]
        if (w <= 1e-4f) return false
        out[0] = ((mvp[0] * x + mvp[4] * y + mvp[8] * z + mvp[12]) / w * 0.5f + 0.5f) * width
        out[1] = (0.5f - (mvp[1] * x + mvp[5] * y + mvp[9] * z + mvp[13]) / w * 0.5f) * height
        return true
    }
}

/**
 * The camera of a planet. It looks at a point of the ground from a distance; from far it looks
 * straight down and the whole planet is in view, and the closer it comes the more it leans over,
 * so that close up the mountains stand against the sky. The planet has no north: the camera keeps
 * its own frame (up at the point it looks at, and "screen up" along the ground) and carries it
 * along as it moves, so every place of the planet can be reached and turned.
 *
 * All methods may be called from the UI thread and the GL thread.
 */
internal class PlanetCamera(private val planet: Planet) {

    private val R = planet.radiusKm.toDouble()
    private val f = doubleArrayOf(0.0, 0.0, 1.0)
    private val n = doubleArrayOf(0.0, 1.0, 0.0)
    private val e = doubleArrayOf(1.0, 0.0, 0.0)
    private var d = 0.0
    private var hF = -1.0
    private var w = 1
    private var h = 1
    private var tanX = TAN_HALF
    private var tanY = TAN_HALF

    val maxDist: Double = (R + 1.2) / sin(atan(TAN_HALF * FIT)) - R
    val minDist: Double = MIN_SPAN_KM / 2.0 / TAN_HALF

    // what carries the camera on after the fingers left
    private var ve = 0.0
    private var vn = 0.0
    private var flying = false
    private var flyT = 0.0
    private var flyLen = 0.6
    private val fly0 = DoubleArray(3)
    private val fly1 = DoubleArray(3)
    private val flyTo3 = DoubleArray(3)
    private var flyD0 = 0.0
    private var flyD1 = 0.0
    /** How far the picture still turns on this flight, and how much of the flight has turned it. */
    private var flyTurn = 0.0
    private var flyTurned = 0.0
    private var dirty = true

    init {
        d = maxDist
    }

    @Synchronized
    fun setViewport(width: Int, height: Int) {
        w = max(1, width); h = max(1, height)
        val m = min(w, h).toDouble()
        tanX = TAN_HALF * w / m; tanY = TAN_HALF * h / m
        dirty = true
    }

    @Synchronized fun distance(): Double = d

    private fun kmPerPx(dist: Double = d): Double = 2.0 * dist * TAN_HALF / min(w, h)

    private fun tiltFor(dist: Double): Double {
        val x = ((ln(dist / R) - ln(TILT_NEAR)) / (ln(TILT_FAR) - ln(TILT_NEAR))).coerceIn(0.0, 1.0)
        return TILT_MAX * (1.0 - x).pow(1.3)
    }

    private fun shift(se: Double, sn: Double) {
        val k = 1.0 / (R + max(0.0, hF))
        for (a in 0..2) f[a] += (e[a] * se + n[a] * sn) * k
        reframe()
    }

    private fun reframe() {
        var l = sqrt(f[0] * f[0] + f[1] * f[1] + f[2] * f[2])
        for (a in 0..2) f[a] /= l
        val dot = n[0] * f[0] + n[1] * f[1] + n[2] * f[2]
        for (a in 0..2) n[a] -= f[a] * dot
        l = sqrt(n[0] * n[0] + n[1] * n[1] + n[2] * n[2])
        if (l < 1e-9) {
            // the frame collapsed (a jump to the far side): any direction along the ground will do
            val ax = if (abs(f[1]) < 0.9) doubleArrayOf(0.0, 1.0, 0.0) else doubleArrayOf(1.0, 0.0, 0.0)
            val dd = ax[0] * f[0] + ax[1] * f[1] + ax[2] * f[2]
            for (a in 0..2) n[a] = ax[a] - f[a] * dd
            l = sqrt(n[0] * n[0] + n[1] * n[1] + n[2] * n[2])
        }
        for (a in 0..2) n[a] /= l
        e[0] = n[1] * f[2] - n[2] * f[1]; e[1] = n[2] * f[0] - n[0] * f[2]; e[2] = n[0] * f[1] - n[1] * f[0]
    }

    // ------------------------------------------------------------------ gestures

    @Synchronized
    fun stop() {
        ve = 0.0; vn = 0.0; flying = false
    }

    private val scratch = PlanetView()
    private val gA = DoubleArray(3)
    private val gB = DoubleArray(3)
    private val gF = FloatArray(3)

    private var heldRad = 0.0

    /** The direction of the ground under a pixel as the camera stands now; [heldRad] is how far out it is. */
    private fun ground(px: Float, py: Float, out: DoubleArray): Boolean {
        if (!pick(px, py, gF)) return false
        out[0] = gF[0].toDouble(); out[1] = gF[1].toDouble(); out[2] = gF[2].toDouble()
        heldRad = R + planet.heightKm(gF[0], gF[1], gF[2])
        return true
    }

    /**
     * Where the ray of a pixel meets the ball of this radius: the place a point that far out has
     * to be at to be seen in that pixel. No mountains in this, so it never jumps.
     */
    private fun onBall(px: Float, py: Float, rad: Double, out: DoubleArray): Boolean {
        val v = scratch
        fill(v)
        val x = (px / w * 2f - 1f) * v.tanX; val y = (1f - py / h * 2f) * v.tanY
        var dx = (v.right[0] * x + v.up[0] * y - v.back[0]).toDouble()
        var dy = (v.right[1] * x + v.up[1] * y - v.back[1]).toDouble()
        var dz = (v.right[2] * x + v.up[2] * y - v.back[2]).toDouble()
        val l = sqrt(dx * dx + dy * dy + dz * dz); dx /= l; dy /= l; dz /= l
        val ex = v.eye[0].toDouble(); val ey = v.eye[1].toDouble(); val ez = v.eye[2].toDouble()
        val b = ex * dx + ey * dy + ez * dz
        val disc = b * b - (ex * ex + ey * ey + ez * ez - rad * rad)
        if (disc < 0.0) return false
        val t = -b - sqrt(disc)
        if (t <= 0.0) return false
        out[0] = ex + dx * t; out[1] = ey + dy * t; out[2] = ez + dz * t
        val k = sqrt(out[0] * out[0] + out[1] * out[1] + out[2] * out[2])
        out[0] /= k; out[1] /= k; out[2] /= k
        return true
    }

    private fun standOnGround() {
        hF = planet.heightKm(f[0].toFloat(), f[1].toFloat(), f[2].toFloat()).toDouble()
    }

    /**
     * Turns the whole camera round the planet so that the ground at [to] comes to where the ground
     * at [from] is seen now, by [most] radians at the most. False when there is nothing to turn.
     */
    private fun carry(from: DoubleArray, to: DoubleArray, most: Double): Boolean {
        var ax = from[1] * to[2] - from[2] * to[1]; var ay = from[2] * to[0] - from[0] * to[2]; var az = from[0] * to[1] - from[1] * to[0]
        val l = sqrt(ax * ax + ay * ay + az * az)
        if (l < 1e-12) return false
        ax /= l; ay /= l; az /= l
        val ang = min(most, atan2(l, from[0] * to[0] + from[1] * to[1] + from[2] * to[2]))
        val c = cos(ang); val s = sin(ang)
        for (v in arrayOf(f, n)) {
            val d = ax * v[0] + ay * v[1] + az * v[2]
            val x = v[0] * c + (ay * v[2] - az * v[1]) * s + ax * d * (1 - c)
            val y = v[1] * c + (az * v[0] - ax * v[2]) * s + ay * d * (1 - c)
            val z = v[2] * c + (ax * v[1] - ay * v[0]) * s + az * d * (1 - c)
            v[0] = x; v[1] = y; v[2] = z
        }
        reframe()
        return true
    }

    /**
     * The fingers moved by this many pixels and are now at this pixel: the ground they hold goes
     * with them - also far away near the horizon, where a pixel is a long way.
     */
    @Synchronized
    fun pan(dxPx: Float, dyPx: Float, xPx: Float, yPx: Float) {
        val k = kmPerPx()
        val c = max(0.45, cos(tiltFor(d)))
        val flat = hypot(dxPx * k, dyPx * k / c) / R
        // the ground now under the new place has to give way to the ground that was under the old one
        if (flat > 0.0 && ground(xPx - dxPx, yPx - dyPx, gA) && onBall(xPx, yPx, heldRad, gB)) carry(gB, gA, flat * 6.0)
        else shift(-dxPx * k, dyPx * k / c)
        dirty = true
    }

    /** Two fingers moved apart by [factor] around this pixel: the ground under it stays under it. */
    @Synchronized
    fun pinch(factor: Float, cx: Float, cy: Float) {
        if (!(factor > 0f) || factor.isNaN() || factor.isInfinite()) return
        val held = ground(cx, cy, gA)
        val k0 = kmPerPx()
        val d0 = d
        d = (d / factor).coerceIn(minDist, maxDist)
        if (d == d0) return
        if (held) {
            // a few times: the camera leans differently at its new distance, and stands on other ground
            // (near the horizon a point cannot stay where it is while the camera leans further: there
            // the ground only goes towards it, a few times as fast as it would on a flat map)
            val rad = heldRad
            val most = 3.0 * hypot((cx - w / 2.0), (cy - h / 2.0) / max(0.45, cos(tiltFor(d)))) * abs(k0 - kmPerPx()) / R + 0.0004
            for (pass in 0..3) {
                standOnGround()
                if (!onBall(cx, cy, rad, gB) || !carry(gB, gA, most)) break
            }
            standOnGround()
        } else {
            val dk = k0 - kmPerPx()
            val c = max(0.45, cos(tiltFor(d)))
            shift((cx - w / 2f) * dk, -(cy - h / 2f) * dk / c)
        }
        dirty = true
    }

    /** Two fingers turned clockwise by this angle: the ground turns with them. */
    @Synchronized
    fun twist(angle: Float) {
        val c = cos(angle.toDouble()); val s = sin(angle.toDouble())
        for (a in 0..2) n[a] = n[a] * c - e[a] * s
        reframe()
        dirty = true
    }

    /** The finger left at this speed (pixels a second): the planet keeps turning and slows down. */
    @Synchronized
    fun fling(vxPx: Float, vyPx: Float) {
        val k = kmPerPx()
        ve = -vxPx * k; vn = vyPx * k / max(0.45, cos(tiltFor(d)))
        dirty = true
    }

    /** With [north] (along the ground where it lands) the flight ends with that direction at the top of the screen: the map of the country. */
    @Synchronized
    fun flyTo(x: Float, y: Float, z: Float, dist: Double, seconds: Double = 0.75, north: FloatArray? = null) {
        stop()
        System.arraycopy(f, 0, fly0, 0, 3)
        val l = sqrt((x * x + y * y + z * z).toDouble())
        fly1[0] = x / l; fly1[1] = y / l; fly1[2] = z / l
        flyD0 = d; flyD1 = dist.coerceIn(minDist, maxDist)
        flyT = 0.0; flyLen = seconds; flying = true
        flyTurn = if (north != null) turnTo(north) else 0.0; flyTurned = 0.0
        dirty = true
    }

    /**
     * Flies to where all of [pts] (x, y, z in km, on the ground) is seen inside this part of the
     * screen (pixels), as close as that goes but not closer than [least] km.
     */
    @Synchronized
    fun flyToSee(pts: FloatArray, left: Float, top: Float, right: Float, bottom: Float, least: Double, seconds: Double) {
        if (pts.size < 3 || right - left < 8f || bottom - top < 8f) return
        stop()
        val f0 = f.copyOf(); val n0 = n.copyOf(); val d0 = d; val h0 = hF
        val to = DoubleArray(3)
        for (a in 0..2) {
            var lo = Float.MAX_VALUE; var hi = -Float.MAX_VALUE
            for (i in a until pts.size step 3) {
                lo = min(lo, pts[i]); hi = max(hi, pts[i])
            }
            to[a] = (lo + hi) / 2.0
        }
        var l = sqrt(to[0] * to[0] + to[1] * to[1] + to[2] * to[2])
        for (a in 0..2) to[a] /= l
        // how far out the way itself is, to turn the planet by it
        var rad = 0.0
        for (i in 0 until pts.size / 3) rad += sqrt((pts[i * 3] * pts[i * 3] + pts[i * 3 + 1] * pts[i * 3 + 1] + pts[i * 3 + 2] * pts[i * 3 + 2]).toDouble())
        rad /= pts.size / 3
        var dist = max(least, 6.0).coerceIn(minDist, maxDist)
        // the best of what was tried: next to steep mountains the camera leans in steps and may never settle
        val best = to.copyOf(); var bestDist = dist; var bestOff = Double.MAX_VALUE
        val v = PlanetView()
        val p = FloatArray(2)
        val a = DoubleArray(3); val b = DoubleArray(3)
        for (pass in 0 until 40) {
            // the camera as it will stand there: the flight carries the frame along the same arc
            System.arraycopy(f0, 0, f, 0, 3); System.arraycopy(n0, 0, n, 0, 3)
            reframe()
            carry(f0, to, Math.PI)
            d = dist
            standOnGround()
            fill(v)
            var x0 = Float.MAX_VALUE; var x1 = -Float.MAX_VALUE; var y0 = Float.MAX_VALUE; var y1 = -Float.MAX_VALUE
            var all = true
            for (i in 0 until pts.size / 3) {
                val x = pts[i * 3]; val y = pts[i * 3 + 1]; val z = pts[i * 3 + 2]
                if (!v.project(x, y, z, p)) {
                    all = false
                    break
                }
                x0 = min(x0, p[0]); x1 = max(x1, p[0]); y0 = min(y0, p[1]); y1 = max(y1, p[1])
            }
            if (!all) {
                dist = min(maxDist, dist * 1.6)
                if (d >= maxDist) break
                continue
            }
            val big = max((x1 - x0) / (right - left), (y1 - y0) / (bottom - top)).toDouble()
            // the ground in the middle of the way comes to the middle of the free part
            val moved = onBall((left + right) / 2f, (top + bottom) / 2f, rad, a) && onBall((x0 + x1) / 2f, (y0 + y1) / 2f, rad, b)
            val off = max(abs(x0 + x1 - left - right), abs(y0 + y1 - top - bottom)) / 2f
            // pixels outside of the free part count, then how much smaller than it the way is
            val out = maxOf(left - x0, x1 - right, top - y0, y1 - bottom, 0f)
            val score = out * 10.0 + if (d <= least * 1.001) off * 0.1 else (1.0 - big).coerceAtLeast(0.0) * 400.0
            if (score < bestOff) {
                bestOff = score; bestDist = dist
                System.arraycopy(to, 0, best, 0, 3)
            }
            if (off < 4f && (big in 0.94..1.0 || (big <= 1.0 && dist <= least * 1.001) || (dist >= maxDist * 0.999))) break
            if (moved) {
                val ang = acos((a[0] * b[0] + a[1] * b[1] + a[2] * b[2]).coerceIn(-1.0, 1.0))
                carry(a, b, min(0.5, if (pass < 10) ang else ang * 0.5))
                System.arraycopy(f, 0, to, 0, 3)
            } else dist *= 1.3
            dist = (dist * (big / 0.97).coerceIn(0.5, 2.0)).coerceIn(max(minDist, min(least, maxDist)), maxDist)
            // it does not settle here: try from further and further away
            if (pass >= 14) dist = min(maxDist, dist * (1.0 + (pass - 13) * 0.03))
        }
        val x = best[0].toFloat(); val y = best[1].toFloat(); val z = best[2].toFloat()
        System.arraycopy(f0, 0, f, 0, 3); System.arraycopy(n0, 0, n, 0, 3)
        d = d0; hF = h0
        reframe()
        flyTo(x, y, z, bestDist, seconds)
    }

    @Synchronized
    fun zoomBy(factor: Double) {
        flyTo(f[0].toFloat(), f[1].toFloat(), f[2].toFloat(), d / factor, 0.35)
    }

    @Synchronized
    fun goHome() {
        flyTo(0f, 0f, 1f, maxDist, 0.9, floatArrayOf(0f, 1f, 0f))
    }

    /** By how much the screen has to turn after it was carried to where the flight lands, so that [north] is up there. */
    private fun turnTo(north: FloatArray): Double {
        if (abs(north[0]) + abs(north[1]) + abs(north[2]) < 0.1f) return 0.0
        val f0 = f.copyOf(); val n0 = n.copyOf()
        carry(f0, fly1, Math.PI)
        val a = kotlin.math.atan2(north[0] * e[0] + north[1] * e[1] + north[2] * e[2], north[0] * n[0] + north[1] * n[1] + north[2] * n[2])
        System.arraycopy(f0, 0, f, 0, 3); System.arraycopy(n0, 0, n, 0, 3)
        reframe()
        return a
    }

    /** The direction of the ground under a pixel, or false when the pixel shows the sky. */
    @Synchronized
    fun pick(px: Float, py: Float, out: FloatArray): Boolean {
        val v = scratch
        fill(v)
        val x = (px / w * 2f - 1f) * v.tanX; val y = (1f - py / h * 2f) * v.tanY
        var dx = v.right[0] * x + v.up[0] * y - v.back[0]
        var dy = v.right[1] * x + v.up[1] * y - v.back[1]
        var dz = v.right[2] * x + v.up[2] * y - v.back[2]
        val l = sqrt(dx * dx + dy * dy + dz * dz); dx /= l; dy /= l; dz /= l
        // along the ray from where it comes under the highest summit, in steps that grow with the
        // distance, until it is under the ground; then halve the last step a few times
        val ex = v.eye[0].toDouble(); val ey = v.eye[1].toDouble(); val ez = v.eye[2].toDouble()
        val ddx = dx.toDouble(); val ddy = dy.toDouble(); val ddz = dz.toDouble()
        val be = ex * ddx + ey * ddy + ez * ddz
        val ee = ex * ex + ey * ey + ez * ez
        val top = R + planet.highestKm + 0.05
        val discTop = be * be - (ee - top * top)
        if (discTop < 0.0) return false
        var t = max(0.0, -be - sqrt(discTop))
        val tEnd = -be + sqrt(discTop)
        fun above(tt: Double): Double {
            val x = ex + ddx * tt; val y = ey + ddy * tt; val z = ez + ddz * tt
            val l = sqrt(x * x + y * y + z * z)
            return l - R - planet.heightKm((x / l).toFloat(), (y / l).toFloat(), (z / l).toFloat())
        }
        if (above(t) <= 0.0) return false
        var lo = t
        var found = false
        while (t < tEnd) {
            t = min(tEnd, t + max(0.04, 0.025 * t))
            if (above(t) <= 0.0) {
                found = true
                break
            }
            lo = t
        }
        if (!found) return false
        var hi = t
        for (i in 0..9) {
            val mid = (lo + hi) / 2
            if (above(mid) <= 0.0) hi = mid else lo = mid
        }
        out[0] = (ex + ddx * hi).toFloat(); out[1] = (ey + ddy * hi).toFloat(); out[2] = (ez + ddz * hi).toFloat()
        norm3(out)
        return true
    }

    // ------------------------------------------------------------------ frames

    /**
     * Moves whatever is still moving by [dt] seconds and fills [out]. Returns true while the
     * camera is on its way somewhere (another frame is needed).
     */
    @Synchronized
    fun frame(dt: Float, out: PlanetView): Boolean {
        var moving = dirty
        dirty = false
        val step = dt.coerceIn(0f, 0.05f).toDouble()
        if (flying) {
            flyT = min(1.0, flyT + step / flyLen)
            val s = flyT * flyT * (3.0 - 2.0 * flyT)
            val dot = (fly0[0] * fly1[0] + fly0[1] * fly1[1] + fly0[2] * fly1[2]).coerceIn(-1.0, 1.0)
            val ang = acos(dot)
            if (ang > 1e-5) {
                val a = sin((1.0 - s) * ang) / sin(ang); val b = sin(s * ang) / sin(ang)
                for (i in 0..2) flyTo3[i] = fly0[i] * a + fly1[i] * b
                // turned along the arc, not only moved: else the picture twists a little on a long flight
                carry(f, flyTo3, Math.PI)
            }
            if (flyTurn != 0.0) {
                val q = flyTurn * (s - flyTurned); flyTurned = s
                for (i in 0..2) n[i] = n[i] * cos(q) + e[i] * sin(q)
                reframe()
            }
            d = exp(ln(flyD0) + (ln(flyD1) - ln(flyD0)) * s)
            if (flyT >= 1.0) flying = false
            moving = true
        } else if (ve != 0.0 || vn != 0.0) {
            shift(ve * step, vn * step)
            val k = exp(-step * FLING_DECAY)
            ve *= k; vn *= k
            if (sqrt(ve * ve + vn * vn) < kmPerPx() * 6.0) {
                ve = 0.0; vn = 0.0
            }
            moving = true
        }
        // the camera rides the ground it looks at, softly
        val target = planet.heightKm(f[0].toFloat(), f[1].toFloat(), f[2].toFloat()).toDouble()
        if (hF < 0.0) hF = target
        else if (abs(target - hF) > 0.002) {
            hF += (target - hF) * min(1.0, step * 7.0)
            moving = true
        }
        fill(out)
        return moving
    }

    private fun fill(o: PlanetView) {
        val hf = max(0.0, hF)
        var tau = tiltFor(d)
        val eye = DoubleArray(3)
        var guard = 0
        while (true) {
            val c = cos(tau); val s = sin(tau)
            for (a in 0..2) eye[a] = f[a] * (R + hf) + d * (c * f[a] - s * n[a])
            val l = sqrt(eye[0] * eye[0] + eye[1] * eye[1] + eye[2] * eye[2])
            val ground = R + planet.heightKm((eye[0] / l).toFloat(), (eye[1] / l).toFloat(), (eye[2] / l).toFloat())
            // never inside a mountain, and never skimming one
            if (l >= ground + 0.1 + 0.14 * d || guard++ >= 8) break
            tau *= 0.8
        }
        val c = cos(tau); val s = sin(tau)
        val eyeLen = sqrt(eye[0] * eye[0] + eye[1] * eye[1] + eye[2] * eye[2])
        val near = max(0.02, 0.08 * d)
        val far = (sqrt(max(0.0, eyeLen * eyeLen - R * R)) + sqrt((R + planet.highestKm + 1.0).pow(2) - R * R)) * 1.05 + 1.0
        val A = -(far + near) / (far - near); val B = -2.0 * far * near / (far - near)
        var re = 0.0; var ue = 0.0; var be = 0.0
        for (a in 0..2) {
            val u = n[a] * c + f[a] * s
            val b = f[a] * c - n[a] * s
            o.right[a] = e[a].toFloat(); o.up[a] = u.toFloat(); o.back[a] = b.toFloat()
            o.eye[a] = eye[a].toFloat(); o.focus[a] = f[a].toFloat()
            re += e[a] * eye[a]; ue += u * eye[a]; be += b * eye[a]
            o.mvp[a * 4] = (e[a] / tanX).toFloat()
            o.mvp[a * 4 + 1] = (u / tanY).toFloat()
            o.mvp[a * 4 + 2] = (A * b).toFloat()
            o.mvp[a * 4 + 3] = (-b).toFloat()
        }
        o.mvp[12] = (-re / tanX).toFloat()
        o.mvp[13] = (-ue / tanY).toFloat()
        o.mvp[14] = (-A * be + B).toFloat()
        o.mvp[15] = be.toFloat()
        o.dist = d.toFloat(); o.kmPerPx = kmPerPx().toFloat(); o.tilt = tau.toFloat()
        o.near = near.toFloat(); o.far = far.toFloat()
        o.width = w; o.height = h; o.tanX = tanX.toFloat(); o.tanY = tanY.toFloat()
        // how far round the planet the eye sees, with room for the mountains that stand beyond
        val limb = acos((R / eyeLen).coerceIn(-1.0, 1.0)) + acos(R / (R + planet.highestKm + 0.5))
        o.horizonCos = cos(min(Math.PI, limb)).toFloat()
    }

    companion object {
        /** Half the field of view across the narrow side of the screen. */
        val TAN_HALF = tan(Math.toRadians(15.0))
        /** The planet fills this share of the narrow side when the camera is all the way out. */
        const val FIT = 0.92
        const val MIN_SPAN_KM = 0.16
        val TILT_MAX = Math.toRadians(58.0)
        /** Distance (in radii of the planet) below which the camera leans all the way, and above which not at all. */
        const val TILT_NEAR = 0.2
        const val TILT_FAR = 2.4
        const val FLING_DECAY = 3.6
    }
}
