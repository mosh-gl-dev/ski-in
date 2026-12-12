package app.skiin.viewer

import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.hypot
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToLong
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.math.tan

/**
 * Map-style orbit camera. Works in "render space": x east, y north (metres), z = (altitude - z0) * exaggeration.
 *
 * Parameters: pivot point ("target"), distance, heading (compass direction of screen-up, degrees)
 * and tilt (0 = straight down, [MAX_TILT] = near the horizon).
 *
 * Gestures are ANCHORED, the way map apps do it: when a finger (or the midpoint of two fingers) lands,
 * the point of the drawn terrain under it is picked once, and every following touch event re-solves the
 * camera so that this very world point is under the finger again:
 *  - pan: the camera slides over the terrain and keeps its height above the ground in the middle of
 *    the screen (so dragging travels up a mountain instead of flying into it), while the grabbed point
 *    stays under the finger - exact on any slope, tilt and heading;
 *  - pinch / twist: the camera height above the anchor is divided by the pinch factor and the heading
 *    turns by the twist, the anchor stays under the midpoint;
 *  - tilt: orbit around the ground point in the middle of the screen.
 * Touch gestures are applied without lag (goal == current). Only programmatic moves ([flyTo],
 * [northUp]) are damped, double-tap zoom is an anchored eased animation and a released pan keeps
 * gliding with a decaying ground velocity.
 *
 * Near the horizon the exact "ray meets the anchor's plane" solution explodes, so below a grazing
 * angle of about 6 degrees it is continued linearly ([MIN_SLOPE]): the map still follows the finger,
 * only slower, and never jumps away.
 *
 * The camera never goes below the drawn terrain: pan / zoom / fling lift it, a tilt gesture stops.
 *
 * Thread-safe: the UI thread feeds gestures, the GL thread calls [update].
 */
internal class ViewerCamera {

    private var viewW = 1
    private var viewH = 1

    private var gX = 0.0
    private var gY = 0.0
    private var gZ = 0.0
    private var gDist = 1500.0
    private var gHead = 0.0
    private var gTilt = 50.0

    private var cX = 0.0
    private var cY = 0.0
    private var cZ = 0.0
    private var cDist = 1500.0
    private var cHead = 0.0
    private var cTilt = 50.0

    /** Slowly following copy of the distance: fog, clip planes and grid must not pop when the pivot is re-seated. */
    private var sDist = 1500.0
    private var maxDist = MAX_DIST

    private var tau = TAU_FLY
    private var touching = false
    private var repivotPending = false

    // ---- ground (set by the renderer every frame)
    private var height: HeightField? = null
    private var z0 = 0f
    private var exag = 1f

    // ---- the running gesture
    private var gesture = G_NONE
    private val anchor = DoubleArray(3)
    private var anchorReal = false
    /** Height of the eye above the anchor (pan: now; pinch: when the pinch began). */
    private var anchorH = 1.0
    private var anchorPx = 0f
    private var anchorPy = 0f
    private var startDist = 1.0
    private var startHead = 0.0
    private var startTilt = 0.0
    private var startRange = 1.0

    // ---- terrain following of a pan (and of the glide after it)
    /** Pivot height above the (smoothed) ground under it, latched when the pan began; NaN = no ground there. */
    private var followOff = Double.NaN
    /** Extra eye height on top of the following one: what clearing a slope behind the camera needed. */
    private var panLift = 0.0
    private var lastPanPx = 0f
    private var lastPanPy = 0f
    /** Furthest the grabbed point may be pushed away from the eye (horizontal metres) in this gesture. */
    private var reachCap = Double.MAX_VALUE
    private var flingOff = Double.NaN

    // ---- where the pivot may go: the box of the data plus a margin (set by the scene)
    private var hasBounds = false
    private var bMinX = 0.0
    private var bMaxX = 0.0
    private var bMinY = 0.0
    private var bMaxY = 0.0
    private var boxOn = false
    private var boxMinX = 0.0
    private var boxMaxX = 0.0
    private var boxMinY = 0.0
    private var boxMaxY = 0.0

    // ---- animated zoom (double tap, two-finger tap)
    private var zooming = false
    private var zoomLog = 0.0
    private var zoomT = 0.0

    /**
     * An animation was just started: its first step must not use the time since the last drawn frame
     * (render-on-demand: that frame may be old), or it would open with a jerk.
     */
    private var freshStart = false

    // ---- inertia after a pan: ground velocity of the camera, metres / second
    private var flinging = false
    private var flingVx = 0.0
    private var flingVy = 0.0
    /** Metres of camera travel per pixel of finger travel at the moment of release. */
    private var flingMPerPx = 1.0

    private val eye = DoubleArray(3)
    private val dir = DoubleArray(3)
    private val hit = DoubleArray(3)
    private val off = DoubleArray(2)
    private val rayO = DoubleArray(3)
    private val rayD = DoubleArray(3)

    @Synchronized
    fun setViewport(w: Int, h: Int) {
        viewW = max(1, w)
        viewH = max(1, h)
    }

    /** The surface the gestures pick against and the camera stays above. Cheap; called every frame. */
    @Synchronized
    fun setGround(field: HeightField?, zRef: Float, exaggeration: Float) {
        height = field
        z0 = zRef
        exag = exaggeration
    }

    /** Furthest zoom-out (metres from the pivot); the scene decides, so the limit is never hit "too early". */
    @Synchronized
    fun setMaxDistance(d: Double) {
        maxDist = d.coerceIn(600.0, MAX_DIST)
    }

    /**
     * The box (render-space x / y) that holds everything worth looking at (the drawn surface and a
     * margin for suggestions next to it). A pan or a glide keeps the middle of the screen inside it, so
     * the map can never be thrown out of sight - see [latchBox].
     */
    @Synchronized
    fun setBounds(minX: Double, minY: Double, maxX: Double, maxY: Double) {
        if (minX.isNaN() || minY.isNaN() || maxX.isNaN() || maxY.isNaN() || maxX < minX || maxY < minY) {
            hasBounds = false
            return
        }
        hasBounds = true
        bMinX = minX; bMaxX = maxX; bMinY = minY; bMaxY = maxY
    }

    /** Sets goal and current state at once (no animation). */
    @Synchronized
    fun jump(x: Double, y: Double, z: Double, dist: Double, headingDeg: Double, tiltDeg: Double) {
        if (dist > maxDist) maxDist = min(MAX_DIST, dist)
        gX = x; gY = y; gZ = z
        gDist = dist.coerceIn(MIN_DIST, MAX_DIST)
        gHead = headingDeg
        gTilt = tiltDeg.coerceIn(0.0, MAX_TILT)
        steepenGoal(true)
        cX = gX; cY = gY; cZ = gZ; cDist = gDist; cHead = gHead; cTilt = gTilt
        sDist = cDist
        stopMotion()
        gesture = G_NONE
        // seat the pivot on the drawn terrain right away (nothing moves on screen): the first touch
        // then finds the camera exactly as it left it
        repivotPending = true
    }

    /**
     * Animated move. [dist] <= 0 keeps the distance, NaN [headingDeg] / [tiltDeg] keep the angle.
     */
    @Synchronized
    fun flyTo(x: Double, y: Double, z: Double, dist: Double, headingDeg: Double, tiltDeg: Double) {
        if (dist > maxDist) maxDist = min(MAX_DIST, dist)
        gX = x; gY = y; gZ = z
        if (dist > 0) gDist = dist.coerceIn(MIN_DIST, MAX_DIST)
        if (!headingDeg.isNaN()) gHead = nearestTurn(headingDeg, gHead)
        if (!tiltDeg.isNaN()) gTilt = tiltDeg.coerceIn(0.0, MAX_TILT)
        steepenGoal(true)
        tau = TAU_FLY
        stopMotion()
        repivotPending = false
        freshStart = true
    }

    /**
     * Chases a moving target (the replay of a run): only the goal moves, every frame, and the picture
     * follows it softly. Distance and tilt stay what they are, so a pinch during the replay keeps working.
     * NaN [headingDeg] keeps the heading. End the chase with a [flyTo] (it restores the normal pace).
     */
    @Synchronized
    fun follow(x: Double, y: Double, z: Double, headingDeg: Double) {
        gX = x; gY = y; gZ = z
        if (!headingDeg.isNaN()) gHead = nearestTurn(headingDeg, gHead)
        tau = TAU_FOLLOW
        stopMotion()
        repivotPending = false
    }

    /** Before an animated [flyTo]: start the picture from further away / flatter for a swoop-in. */
    @Synchronized
    fun offsetCurrent(distFactor: Double, tiltDeg: Double) {
        cDist = (cDist * distFactor).coerceIn(MIN_DIST, MAX_DIST)
        cTilt = tiltDeg.coerceIn(0.0, MAX_TILT)
        sDist = cDist
    }

    @Synchronized
    fun northUp() {
        stopMotion()
        gHead = (gHead / 360.0).roundToLong() * 360.0
        tau = TAU_FLY
        freshStart = true
    }

    /** Exaggeration changed by [factor]: render-space z of everything scales, keep looking at the same spot. */
    @Synchronized
    fun rescaleZ(factor: Double) {
        gZ *= factor
        cZ *= factor
        anchor[2] *= factor
        exag *= factor.toFloat()
        gesture = G_NONE
        zooming = false
    }

    // ------------------------------------------------------------------ touch gestures (UI thread)

    /**
     * First finger down: a glide stops right where the picture is. A running tap-zoom is NOT cut short
     * (quick taps would lose most of their zoom): it finishes on its own, is carried into the next
     * tap-zoom, or ends where it is when the finger starts a gesture of its own.
     */
    @Synchronized
    fun touchDown() {
        touching = true
        flinging = false
        if (zooming) return
        freeze()
        repivot()
    }

    /** Last finger up without inertia. */
    @Synchronized
    fun touchUp() {
        touching = false
        gesture = G_NONE
        repivotPending = true
    }

    /** One-finger pan starts (or restarts) with the finger at view pixel (px, py). */
    @Synchronized
    fun beginPan(px: Float, py: Float) {
        zooming = false
        freeze()
        beginAnchor(px, py)
        gesture = G_PAN
        val g = groundSmooth(cX, cY, footprint(cDist))
        followOff = if (g.isNaN()) Double.NaN else cZ - g
        latchBox()
        panLift = 0.0
        lastPanPx = px; lastPanPy = py
        // near the horizon a few pixels of finger are kilometres of ground: the grabbed point is never
        // pushed further away than this, the map simply stops following there
        eyeOf(cX, cY, cZ, cDist, cHead, cTilt, eye)
        val rh = hypot(anchor[0] - eye[0], anchor[1] - eye[1])
        reachCap = max(rh * 1.02, cDist * PAN_REACH)
    }

    /** The finger of the running pan is now at (px, py). */
    @Synchronized
    fun panTo(px: Float, py: Float) {
        if (gesture != G_PAN) return
        anchorPx = px; anchorPy = py
        val travel = hypot((px - lastPanPx).toDouble(), (py - lastPanPy).toDouble())
        lastPanPx = px; lastPanPy = py
        solvePan(px, py, travel)
    }

    /** Two-finger zoom / rotate / pan (or a one-finger "quick scale") starts with its focal point at (px, py). */
    @Synchronized
    fun beginPinch(px: Float, py: Float) {
        zooming = false
        freeze()
        beginAnchor(px, py)
        gesture = G_PINCH
    }

    /**
     * The focal point of the running pinch is now at (px, py); since [beginPinch] the fingers spread by
     * [scale] (>1 = zoom in) and turned by [rotDeg] (clockwise on screen).
     */
    @Synchronized
    fun pinchTo(px: Float, py: Float, scale: Float, rotDeg: Float) {
        if (gesture != G_PINCH) return
        if (scale.isNaN() || rotDeg.isNaN() || scale <= 0f) return
        anchorPx = px; anchorPy = py
        solvePinch(px, py, scale.toDouble(), rotDeg.toDouble())
    }

    /** Two-finger tilt starts: orbit around the ground in the middle of the screen. */
    @Synchronized
    fun beginTilt() {
        zooming = false
        freeze()
        repivot()
        startTilt = cTilt
        gesture = G_TILT
    }

    /** Tilt of the running tilt gesture, [deltaDeg] relative to its start (positive = towards the horizon). */
    @Synchronized
    fun tiltTo(deltaDeg: Float) {
        if (gesture != G_TILT || deltaDeg.isNaN()) return
        var t = (startTilt + deltaDeg).coerceIn(0.0, MAX_TILT)
        // towards the horizon the eye comes down: stop where it would touch the terrain
        var guard = 0
        while (t > cTilt && guard++ < 400) {
            eyeOf(cX, cY, cZ, cDist, cHead, t, eye)
            val need = clearanceZ(eye[0], eye[1], comfort(cDist))
            if (need.isNaN() || eye[2] >= need) break
            t = max(cTilt, t - 0.25)
        }
        cTilt = t
        gTilt = t
    }

    /**
     * The last finger of a pan left the screen at (px, py) with velocity (vx, vy) in px/s:
     * the map keeps gliding and slows down.
     */
    @Synchronized
    fun release(px: Float, py: Float, vx: Float, vy: Float) {
        val wasPan = gesture == G_PAN
        touching = false
        gesture = G_NONE
        repivotPending = true
        if (!wasPan) return
        val speed = hypot(vx.toDouble(), vy.toDouble())
        if (speed.isNaN() || speed < FLING_MIN_PX) return
        // ground velocity of the camera = how the pan solution changes with the finger position
        val h = 1.0 / 240.0
        val k = min(1.0, FLING_MAX_PX / speed)
        solveEye(px, py, gHead, gTilt, anchorH)
        val ex0 = eye[0]; val ey0 = eye[1]
        solveEye((px + vx * k * h).toFloat(), (py + vy * k * h).toFloat(), gHead, gTilt, anchorH)
        var wx = (eye[0] - ex0) / h
        var wy = (eye[1] - ey0) / h
        var w = hypot(wx, wy)
        if (w.isNaN() || w < 1e-9) return
        val cap = gDist * FLING_MAX_DIST_PER_S
        if (w > cap) {
            wx *= cap / w; wy *= cap / w; w = cap
        }
        flingVx = wx; flingVy = wy
        flingMPerPx = w / (speed * k)
        flingOff = Double.NaN
        flinging = true
        freshStart = true
    }

    /** Animated zoom by [factor] (>1 = in) keeping the ground point under (px, py) in place. */
    @Synchronized
    fun zoomAt(px: Float, py: Float, factor: Float) {
        if (factor.isNaN() || factor <= 0f) return
        // a zoom that is still running is not lost: what is left of it is carried into this one, so
        // every tap counts in full and the picture never jumps
        var carry = 0.0
        if (zooming) {
            val inv = 1.0 - zoomT
            carry = zoomLog * inv * inv
        }
        stopMotion()
        freeze()
        beginAnchor(px, py)
        gesture = G_NONE
        zoomLog = ln(factor.toDouble()) + carry
        zoomT = 0.0
        zooming = true
        freshStart = true
    }

    // ------------------------------------------------------------------ frame (GL thread)

    /**
     * Advances animations by [frameDt] seconds and writes the CURRENT state to [out]:
     * x, y, z, dist, headingDeg, tiltDeg and (when [out] has room) the smoothed distance to use for
     * fog / clip planes / grid. @return true while the camera is still moving.
     */
    @Synchronized
    fun update(frameDt: Float, out: FloatArray): Boolean {
        val dt = if (freshStart) min(frameDt, 1f / 60f) else frameDt
        freshStart = false
        var active = false
        if (zooming) {
            zoomT = min(1.0, zoomT + dt / ZOOM_ANIM_S)
            val inv = 1.0 - zoomT
            val e = 1.0 - inv * inv
            solvePinch(anchorPx, anchorPy, exp(zoomLog * e), 0.0)
            if (zoomT >= 1.0) {
                zooming = false
                repivotPending = true
            }
            active = true
        } else if (flinging) {
            if (touching) {
                flinging = false
            } else {
                var dx = flingVx * dt
                var dy = flingVy * dt
                val bx = clampX(cX + dx)
                val by = clampY(cY + dy)
                if (bx != cX + dx) flingVx = 0.0
                if (by != cY + dy) flingVy = 0.0
                dx = bx - cX; dy = by - cY
                cX = bx; cY = by
                // the glide follows the terrain like the pan did ...
                val g = groundSmooth(cX, cY, footprint(cDist))
                if (g.isNaN()) {
                    flingOff = Double.NaN
                } else if (flingOff.isNaN()) {
                    flingOff = cZ - g
                } else {
                    val step = hypot(dx, dy) * FOLLOW_MAX_SLOPE
                    cZ += (g + flingOff - cZ).coerceIn(-step, step)
                }
                // ... and gliding towards a rise behind the camera climbs over it
                eyeOf(cX, cY, cZ, cDist, cHead, cTilt, eye)
                val need = clearanceZ(eye[0], eye[1], comfort(cDist))
                if (!need.isNaN() && eye[2] < need) {
                    cZ += min(need - eye[2], cDist * SOFT_RISE * 60.0 * dt)
                    if (!g.isNaN() && !flingOff.isNaN()) flingOff = max(flingOff, cZ - g)
                }
                gX = cX; gY = cY; gZ = cZ
                val decay = exp(-FLING_FRICTION * dt)
                flingVx *= decay; flingVy *= decay
                if (hypot(flingVx, flingVy) < FLING_STOP_PX * flingMPerPx) {
                    flinging = false
                    repivotPending = true
                }
                active = true
            }
        }

        if (gesture == G_NONE && !zooming) {
            val k = 1.0 - exp(-dt / tau)
            cX += (gX - cX) * k
            cY += (gY - cY) * k
            cZ += (gZ - cZ) * k
            cDist *= exp(ln(gDist / cDist) * k)
            cHead += (gHead - cHead) * k
            cTilt += (gTilt - cTilt) * k
            val eps = max(0.005, cDist * 1.5e-4)
            val moving = abs(gX - cX) > eps || abs(gY - cY) > eps || abs(gZ - cZ) > eps ||
                abs(ln(gDist / cDist)) > 1.5e-4 || abs(gHead - cHead) > 0.02 || abs(gTilt - cTilt) > 0.02
            if (moving) {
                active = true
            } else {
                cX = gX; cY = gY; cZ = gZ; cDist = gDist; cHead = gHead; cTilt = gTilt
            }
            // never inside the hill: a goal that is, looks from steeper above; the picture on its
            // way there (and the glide) is lifted over whatever is in the way
            steepenGoal(false)
            liftAboveGround()
            if (!active && repivotPending && !touching) {
                repivotPending = false
                repivot()
            }
        }

        // the smoothed distance (zooming in must not lag: the near plane depends on it)
        val ks = 1.0 - exp(-dt / TAU_SCALE)
        sDist *= exp(ln(cDist / sDist) * ks)
        if (sDist > cDist && gesture != G_NONE) sDist = max(cDist, sDist * exp(-dt / 0.05))
        val scaleMoving = abs(ln(cDist / sDist)) > 2e-3
        if (!scaleMoving) sDist = cDist

        if (cX.isNaN() || cY.isNaN() || cZ.isNaN() || cDist.isNaN() || cHead.isNaN() || cTilt.isNaN() || sDist.isNaN()) {
            // must never happen; recover instead of showing a black screen for ever
            cX = 0.0; cY = 0.0; cZ = 0.0; cDist = 1500.0; cHead = 0.0; cTilt = 50.0; sDist = cDist
            gX = cX; gY = cY; gZ = cZ; gDist = cDist; gHead = cHead; gTilt = cTilt
            stopMotion()
            gesture = G_NONE
        }

        out[0] = cX.toFloat(); out[1] = cY.toFloat(); out[2] = cZ.toFloat()
        out[3] = cDist.toFloat(); out[4] = cHead.toFloat(); out[5] = cTilt.toFloat()
        if (out.size > 6) out[6] = sDist.toFloat()
        return active || scaleMoving
    }

    @Synchronized
    fun currentHeading(): Float = cHead.toFloat()

    @Synchronized
    fun goalDistance(): Double = gDist

    @Synchronized
    fun goalTilt(): Double = gTilt

    /** Goal target in render space. */
    @Synchronized
    fun goalTarget(out: DoubleArray) {
        out[0] = gX; out[1] = gY; out[2] = gZ
    }

    /**
     * Screen pixel of a render-space point for the CURRENT camera (the inverse of the pick ray): [out] =
     * px, py and, when it has room, the depth along the view axis. False when the point is behind the eye.
     */
    @Synchronized
    fun project(x: Double, y: Double, z: Double, out: FloatArray): Boolean {
        val h = Math.toRadians(cHead)
        val t = Math.toRadians(cTilt)
        val fx = sin(h)
        val fy = cos(h)
        val st = sin(t)
        val ct = cos(t)
        val dx = x - (cX - fx * st * cDist)
        val dy = y - (cY - fy * st * cDist)
        val dz = z - (cZ + ct * cDist)
        val depth = dx * fx * st + dy * fy * st - dz * ct
        if (depth <= 1e-3 || viewW <= 0 || viewH <= 0) return false
        val nx = (dx * fy - dy * fx) / depth
        val ny = (dx * fx * ct + dy * fy * ct + dz * st) / depth
        val th = tan(Math.toRadians(FOV_DEG / 2.0))
        out[0] = ((nx / (th * viewW / viewH) + 1.0) / 2.0 * viewW).toFloat()
        out[1] = ((1.0 - ny / th) / 2.0 * viewH).toFloat()
        if (out.size > 2) out[2] = depth.toFloat()
        return true
    }

    /** Ray through screen pixel (px, py) for the GOAL camera, render space; direction is not normalised. */
    @Synchronized
    fun pickRay(px: Float, py: Float, origin: DoubleArray, dir: DoubleArray) {
        val h = Math.toRadians(gHead)
        val t = Math.toRadians(gTilt)
        val fx = sin(h)
        val fy = cos(h)
        val st = sin(t)
        val ct = cos(t)
        // view direction, right, up
        val vx = fx * st; val vy = fy * st; val vz = -ct
        val rx = fy; val ry = -fx
        val ux = fx * ct; val uy = fy * ct; val uz = st
        val th = tan(Math.toRadians(FOV_DEG / 2.0))
        val nx = (2.0 * px / viewW - 1.0) * th * viewW / viewH
        val ny = (1.0 - 2.0 * py / viewH) * th
        origin[0] = gX - vx * gDist; origin[1] = gY - vy * gDist; origin[2] = gZ - vz * gDist
        dir[0] = vx + rx * nx + ux * ny
        dir[1] = vy + ry * nx + uy * ny
        dir[2] = vz + uz * ny
    }

    /**
     * The point of the DRAWN terrain under screen pixel (px, py) for the goal camera, render space
     * (marched and bisected, the same pick the gestures use). False when the ray meets no drawn terrain.
     */
    @Synchronized
    fun pickGoal(px: Float, py: Float, out: DoubleArray): Boolean {
        eyeOf(gX, gY, gZ, gDist, gHead, gTilt, rayO)
        rayDir(px, py, gHead, gTilt, rayD)
        return pickTerrain(rayO, rayD, gDist * 45.0 + 200.0, out)
    }

    /**
     * Diagnostics for the gesture test harness. [out] (at least 24 values):
     * 0..5 current x, y, z, dist, heading, tilt; 6..11 goal; 12 view width, 13 view height,
     * 14 gesture (0 none, 1 pan, 2 pinch, 3 tilt), 15 gliding, 16 zoom animation, 17 touching,
     * 18..20 anchor, 21 anchor is a real terrain point (1) or a clamped virtual one (0),
     * 22 smoothed distance, 23 furthest zoom-out.
     */
    @Synchronized
    fun debugState(out: DoubleArray) {
        out[0] = cX; out[1] = cY; out[2] = cZ; out[3] = cDist; out[4] = cHead; out[5] = cTilt
        out[6] = gX; out[7] = gY; out[8] = gZ; out[9] = gDist; out[10] = gHead; out[11] = gTilt
        out[12] = viewW.toDouble(); out[13] = viewH.toDouble()
        out[14] = gesture.toDouble()
        out[15] = if (flinging) 1.0 else 0.0
        out[16] = if (zooming) 1.0 else 0.0
        out[17] = if (touching) 1.0 else 0.0
        out[18] = anchor[0]; out[19] = anchor[1]; out[20] = anchor[2]
        out[21] = if (anchorReal) 1.0 else 0.0
        out[22] = sDist
        out[23] = maxDist
    }

    // ------------------------------------------------------------------ internals

    private fun stopMotion() {
        flinging = false
        zooming = false
    }

    /** Radius (metres) over which the ground under the pivot is averaged for terrain following. */
    private fun footprint(dist: Double): Double = (dist * 0.06).coerceIn(4.0, 400.0)

    /** Render-space ground height around (x, y), averaged over [r] metres; NaN where nothing is drawn at the spot. */
    private fun groundSmooth(x: Double, y: Double, r: Double): Double {
        val c = groundZ(x, y)
        if (c.isNaN()) return Double.NaN
        var sum = c * 2.0
        var w = 2.0
        for (i in 0 until 4) {
            val ox = if (i == 0) r else if (i == 1) -r else 0.0
            val oy = if (i == 2) r else if (i == 3) -r else 0.0
            val s = groundZ(x + ox, y + oy)
            if (!s.isNaN()) {
                sum += s
                w += 1.0
            }
        }
        return sum / w
    }

    /**
     * The box the pivot of the pan that begins now (and of its glide) stays in. Up close it is the
     * whole box of the map, so every corner can be brought to the middle of the screen; the further
     * out the view, the more it is drawn in (up to [BOUNDS_INSET_MAX] of its size from each side), so
     * that with the whole resort in view the resort cannot be pushed off the screen. It is widened to
     * where the pivot already is: a view that was sent outside on purpose (a flight to a far
     * suggestion) is not pulled back, it just cannot go further out.
     */
    private fun latchBox() {
        boxOn = hasBounds
        if (!boxOn) return
        val ix = min((bMaxX - bMinX) * BOUNDS_INSET_MAX, cDist * BOUNDS_INSET)
        val iy = min((bMaxY - bMinY) * BOUNDS_INSET_MAX, cDist * BOUNDS_INSET)
        boxMinX = min(bMinX + ix, cX); boxMaxX = max(bMaxX - ix, cX)
        boxMinY = min(bMinY + iy, cY); boxMaxY = max(bMaxY - iy, cY)
    }

    private fun clampX(x: Double): Double = if (boxOn) x.coerceIn(boxMinX, boxMaxX) else x

    private fun clampY(y: Double): Double = if (boxOn) y.coerceIn(boxMinY, boxMaxY) else y

    /** Whatever animation was running ends where the picture is now. */
    private fun freeze() {
        gX = cX; gY = cY; gZ = cZ; gDist = cDist; gHead = cHead; gTilt = cTilt
    }

    private fun eyeOf(x: Double, y: Double, z: Double, dist: Double, headDeg: Double, tiltDeg: Double, out: DoubleArray) {
        val h = Math.toRadians(headDeg)
        val t = Math.toRadians(tiltDeg)
        val st = sin(t)
        out[0] = x - sin(h) * st * dist
        out[1] = y - cos(h) * st * dist
        out[2] = z + cos(t) * dist
    }

    /** Unit direction of the ray through pixel (px, py) for a camera with this heading and tilt. */
    private fun rayDir(px: Float, py: Float, headDeg: Double, tiltDeg: Double, out: DoubleArray) {
        val h = Math.toRadians(headDeg)
        val t = Math.toRadians(tiltDeg)
        val fx = sin(h)
        val fy = cos(h)
        val st = sin(t)
        val ct = cos(t)
        val th = tan(Math.toRadians(FOV_DEG / 2.0))
        val nx = (2.0 * px / viewW - 1.0) * th * viewW / viewH
        val ny = (1.0 - 2.0 * py / viewH) * th
        val dx = fx * st + fy * nx + fx * ct * ny
        val dy = fy * st - fx * nx + fy * ct * ny
        val dz = -ct + st * ny
        val len = sqrt(dx * dx + dy * dy + dz * dz)
        out[0] = dx / len; out[1] = dy / len; out[2] = dz / len
    }

    /** Render-space z of the DRAWN surface at (x, y); NaN where nothing is drawn. */
    private fun groundZ(x: Double, y: Double): Double {
        val f = height ?: return Double.NaN
        val g = f.ground(x.toFloat(), y.toFloat(), 0)
        return if (g.isNaN()) Double.NaN else (g - z0).toDouble() * exag
    }

    /**
     * Lowest allowed eye altitude around (ex, ey); NaN where no terrain is drawn. A fixed height on
     * purpose: anything that depends on the pivot distance would make the camera hop when the pivot
     * is re-seated. (The renderer pulls its near plane in when the eye is this low.)
     */
    private fun clearanceZ(ex: Double, ey: Double, margin: Double = CLEAR_MIN): Double {
        var g = groundZ(ex, ey)
        for (i in 0 until 4) {
            val ox = if (i == 0) CLEAR_PROBE else if (i == 1) -CLEAR_PROBE else 0.0
            val oy = if (i == 2) CLEAR_PROBE else if (i == 3) -CLEAR_PROBE else 0.0
            val s = groundZ(ex + ox, ey + oy)
            if (!s.isNaN() && (g.isNaN() || s > g)) g = s
        }
        return if (g.isNaN()) Double.NaN else g + margin
    }

    /**
     * Height above the terrain the camera prefers at viewing distance [dist]: gestures rise towards it
     * gently (never in one step), so that pulling the map into a slope ends with a view of the slope
     * and not with the lens pressed against white snow.
     */
    private fun comfort(dist: Double): Double = max(CLEAR_MIN, dist * COMFORT_FRAC)

    /**
     * First point where the ray (unit direction [d]) from [o] dips below the drawn surface.
     * Marches with steps growing with the range, then bisects.
     */
    private fun pickTerrain(o: DoubleArray, d: DoubleArray, maxRange: Double, out: DoubleArray): Boolean {
        if (height == null) return false
        var sPrev = 0.0
        var fPrev = o[2] - groundZ(o[0], o[1])
        var s = 0.0
        var guard = 0
        while (s < maxRange && guard++ < 20000) {
            s += max(1.0, s * 0.004)
            val g = groundZ(o[0] + d[0] * s, o[1] + d[1] * s)
            if (g.isNaN()) {
                fPrev = Double.NaN
                sPrev = s
                continue
            }
            val f = o[2] + d[2] * s - g
            if (f <= 0.0 && !fPrev.isNaN() && fPrev > 0.0) {
                var lo = sPrev
                var hi = s
                for (i in 0 until 24) {
                    val mid = (lo + hi) * 0.5
                    val gm = groundZ(o[0] + d[0] * mid, o[1] + d[1] * mid)
                    if (gm.isNaN() || o[2] + d[2] * mid - gm <= 0.0) hi = mid else lo = mid
                }
                val sm = (lo + hi) * 0.5
                out[0] = o[0] + d[0] * sm
                out[1] = o[1] + d[1] * sm
                val gz = groundZ(out[0], out[1])
                out[2] = if (gz.isNaN()) o[2] + d[2] * sm else gz
                return true
            }
            fPrev = f
            sPrev = s
        }
        return false
    }

    /**
     * Horizontal offset (eye -> point) of a ray with unit direction [d] meeting the horizontal plane
     * that lies [h] below the eye (negative [h]: above it - a summit seen from further down).
     * Exact while the ray approaches the plane at more than the grazing slope [MIN_SLOPE]; flatter rays
     * and rays pointing away are continued linearly, so the result is finite, continuous and smooth
     * for every pixel of the screen.
     */
    private fun hitOffset(d: DoubleArray, h: Double, out: DoubleArray) {
        val dh = hypot(d[0], d[1])
        if (dh < 1e-12) {
            out[0] = 0.0; out[1] = 0.0
            return
        }
        val a = abs(h)
        val slope = (if (h >= 0.0) -d[2] else d[2]) / dh
        val r = if (slope >= MIN_SLOPE) a / slope else a / MIN_SLOPE * (2.0 - slope / MIN_SLOPE)
        out[0] = d[0] / dh * r
        out[1] = d[1] / dh * r
    }

    /** Picks the anchor of a gesture under pixel (px, py) of the current picture. */
    private fun beginAnchor(px: Float, py: Float) {
        reachCap = Double.MAX_VALUE
        eyeOf(cX, cY, cZ, cDist, cHead, cTilt, eye)
        rayDir(px, py, cHead, cTilt, dir)
        val far = cDist * 45.0 + 200.0
        var have = pickTerrain(eye, dir, far, hit)
        if (!have && dir[2] < -1e-6 && eye[2] > cZ) {
            // no drawn terrain under the finger: the horizontal plane through the pivot
            val s = (cZ - eye[2]) / dir[2]
            hit[0] = eye[0] + dir[0] * s; hit[1] = eye[1] + dir[1] * s; hit[2] = cZ
            have = true
        }
        var real = false
        if (have) {
            val drop = eye[2] - hit[2]
            val rh = hypot(hit[0] - eye[0], hit[1] - eye[1])
            if (abs(drop) >= MIN_SLOPE * 1.0005 * rh) {
                // the point itself, also when it is higher than the eye (then pulling it down the
                // screen makes the camera back away from it, which is what keeps it under the finger)
                real = true
                anchor[0] = hit[0]; anchor[1] = hit[1]; anchor[2] = hit[2]
                anchorH = drop
            } else {
                // seen at a grazing angle (about level with the eye): exact gluing would throw the
                // camera around for every pixel, so anchor the same spot of the map on a plane a
                // little below (or above) the eye - same direction of travel, tame speed
                val a = rh * MIN_SLOPE / (2.0 - abs(drop) / (rh * MIN_SLOPE))
                anchorH = if (drop >= 0.0) a else -a
                anchor[0] = hit[0]; anchor[1] = hit[1]; anchor[2] = eye[2] - anchorH
            }
        } else {
            // sky: a virtual anchor on a plane safely below the eye
            val h = max(eye[2] - cZ, cDist * VIRTUAL_H_FRAC)
            hitOffset(dir, h, off)
            anchor[0] = eye[0] + off[0]; anchor[1] = eye[1] + off[1]; anchor[2] = eye[2] - h
            anchorH = h
        }
        anchorReal = real
        anchorPx = px; anchorPy = py
        startDist = cDist
        startHead = cHead
        startTilt = cTilt
        val ax = anchor[0] - eye[0]; val ay = anchor[1] - eye[1]; val az = anchor[2] - eye[2]
        startRange = sqrt(ax * ax + ay * ay + az * az)
    }

    /** Eye position ([eye]) that puts the anchor under pixel (px, py) from [h] above the anchor. */
    private fun solveEye(px: Float, py: Float, headDeg: Double, tiltDeg: Double, h: Double) {
        rayDir(px, py, headDeg, tiltDeg, dir)
        hitOffset(dir, h, off)
        val r = hypot(off[0], off[1])
        if (r > reachCap) {
            off[0] *= reachCap / r
            off[1] *= reachCap / r
        }
        eye[0] = anchor[0] - off[0]
        eye[1] = anchor[1] - off[1]
        eye[2] = anchor[2] + h
    }

    /**
     * Pan solve. The grabbed point goes under (px, py), and of all the eyes that show it there the one
     * is taken whose view axis meets the ground at the distance the pan started with: the camera
     * travels over the terrain at a constant height above what is in the middle of the screen. Where a
     * slope is in the way the eye is raised (or the view made steeper) as far as that takes.
     * [travelPx] = how far the finger moved since the last event (rise and fall are paced by it, never
     * by the number of events).
     */
    private fun solvePan(px: Float, py: Float, travelPx: Double) {
        val head = gHead
        val tilt0 = gTilt
        val dist = gDist
        val base = anchorH - panLift
        val h = followHeight(px, py, head, tilt0, dist, base, travelPx)
        val budget = travelPx / viewH * dist * RISE_PER_SCREEN
        val tilt = fitClear(px, py, head, tilt0, h + panLift, comfort(dist), budget)
        anchorH = fitH
        var lift = max(0.0, fitH - h)
        if (lift > 0.0) {
            // more air than the terrain asks for: give the extra height back, as gently as it came
            val need = clearanceZ(eye[0], eye[1], comfort(dist))
            val spare = if (need.isNaN()) lift else eye[2] - need
            if (spare > 0.0) lift = max(0.0, lift - min(spare, budget))
        }
        panLift = lift
        setFromEye(head, tilt, dist)
        // keep the middle of the screen near the data
        val bx = clampX(cX)
        val by = clampY(cY)
        if (bx != cX || by != cY) {
            cX = bx; cY = by
            freeze()
        }
    }

    /**
     * Eye height above the anchor at which the pivot of the pan camera lies [followOff] above the
     * ground under it. Starts from [h0] (the height of the previous event) and never moves away from it
     * faster than a steep slope would explain - nor, when the eye is low above the ground it is over,
     * faster than suits a camera that close to the snow (in a flat view the middle of the screen is far
     * away: its ups and downs must not toss a camera that skims the ground). Returns [h0] where there
     * is no ground to follow.
     */
    private fun followHeight(px: Float, py: Float, headDeg: Double, tiltDeg: Double, dist: Double, h0: Double, travelPx: Double): Double {
        val hr = Math.toRadians(headDeg)
        val tr = Math.toRadians(tiltDeg)
        val fx = sin(hr) * sin(tr) * dist
        val fy = cos(hr) * sin(tr) * dist
        val up = cos(tr) * dist
        val foot = footprint(dist)
        solveEye(px, py, headDeg, tiltDeg, h0)
        val g0 = groundSmooth(eye[0] + fx, eye[1] + fy, foot)
        if (g0.isNaN()) {
            // off the drawn terrain: keep the altitude, and pick the ground up again without a step
            followOff = Double.NaN
            return h0
        }
        if (followOff.isNaN()) {
            followOff = eye[2] - up - g0
            return h0
        }
        // how far the pivot went since the last event if the height stayed: the pace of any change
        val moved = hypot(eye[0] + fx - cX, eye[1] + fy - cY)
        val under = groundZ(eye[0], eye[1])
        val air = if (under.isNaN()) abs(h0) else max(1.0, eye[2] - under)
        val maxStep = min(moved * FOLLOW_MAX_SLOPE, air * travelPx / viewH * FOLLOW_PER_SCREEN)
        if (maxStep < 1e-6) return h0
        val lo = h0 - maxStep
        val hi = h0 + maxStep
        val tol = 0.01 + dist * 2e-5
        var ha = h0
        var ea = g0 + followOff + up - eye[2]
        if (abs(ea) <= tol) return h0
        var best = ha
        var bestErr = abs(ea)
        var hb = keepSide(ha + ea * 0.6, h0).coerceIn(lo, hi)
        for (i in 0 until 6) {
            if (hb == ha) break
            solveEye(px, py, headDeg, tiltDeg, hb)
            val g = groundSmooth(eye[0] + fx, eye[1] + fy, foot)
            if (g.isNaN()) break
            val eb = g + followOff + up - eye[2]
            if (abs(eb) < bestErr) {
                bestErr = abs(eb)
                best = hb
            }
            if (abs(eb) <= tol) break
            val slope = (eb - ea) / (hb - ha)
            // (usually about -1: raising the eye closes the gap. Looking along a slope it can have any
            // sign - the secant step finds the height either way; only where the gap does not react to
            // the height at all is there nothing to solve: stay with the best one found)
            if (abs(slope) < 0.05) break
            val hn = keepSide(hb - eb / slope, h0).coerceIn(lo, hi)
            ha = hb; ea = eb
            hb = hn
        }
        return best
    }

    /** The eye stays on the side of the anchor (above / below) it started on, at least a metre away. */
    private fun keepSide(h: Double, h0: Double): Double = if (h0 >= 0.0) max(h, 1.0) else min(h, -1.0)

    private fun solvePinch(px: Float, py: Float, scale: Double, rotDeg: Double) {
        val sMax = max(1.0, min(startDist / MIN_DIST, startRange / MIN_RANGE))
        val sMin = min(1.0, startDist / maxDist)
        val s = scale.coerceIn(sMin, sMax)
        val head = startHead - rotDeg
        startTilt = fitClear(px, py, head, startTilt, anchorH / s, CLEAR_MIN, 0.0)
        val ratio = fitH / anchorH
        setFromEye(head, startTilt, (if (ratio > 0.0) startDist * ratio else startDist / s).coerceIn(MIN_DIST, MAX_DIST))
    }

    private var fitH = 1.0

    /**
     * Leaves in [eye] the eye that shows the anchor under (px, py) from at least [h] above it without
     * being inside the terrain, and in [fitH] its height above the anchor. First the eye is raised;
     * when that does not help (a slope rising behind the camera: backing off only digs in deeper) the
     * view is made steeper. Below the comfortable height [comfortM] it also rises by up to [riseMax]
     * metres towards it. @return the tilt used.
     */
    private fun fitClear(px: Float, py: Float, headDeg: Double, tiltDeg: Double, h: Double, comfortM: Double, riseMax: Double): Double {
        var t = tiltDeg
        while (true) {
            var got = raiseClear(px, py, headDeg, t, h)
            if (!got.isNaN() && t < tiltDeg) {
                // found by stepping down: close in on the flattest view that still works, so the
                // tilt gives way smoothly and not in visible half-degree steps
                var lo = t
                var hi = min(tiltDeg, t + 0.5)
                for (i in 0 until 7) {
                    val mid = (lo + hi) * 0.5
                    if (raiseClear(px, py, headDeg, mid, h).isNaN()) hi = mid else lo = mid
                }
                t = lo
                got = raiseClear(px, py, headDeg, t, h)
            }
            if (!got.isNaN()) {
                // clear of the terrain; now a small step towards the comfortable height
                val need = clearanceZ(eye[0], eye[1], comfortM)
                if (riseMax > 0.0 && !need.isNaN() && eye[2] < need) {
                    val more = raiseClear(px, py, headDeg, t, min(need - anchor[2], got + riseMax))
                    if (!more.isNaN()) got = more else raiseClear(px, py, headDeg, t, got)
                }
                fitH = got
                return t
            }
            if (t <= 0.0) break
            t = max(0.0, t - 0.5)
        }
        // cannot happen with a sane surface (straight down always works); keep the unraised solution
        solveEye(px, py, headDeg, tiltDeg, h)
        fitH = h
        return tiltDeg
    }

    /** Raises the eye until it clears the terrain; NaN when a quarter more height is still not enough. */
    private fun raiseClear(px: Float, py: Float, headDeg: Double, tiltDeg: Double, h0: Double): Double {
        var h = h0
        val hMax = h0 + abs(h0) * 0.25 + 4.0
        for (i in 0 until 24) {
            solveEye(px, py, headDeg, tiltDeg, h)
            val need = clearanceZ(eye[0], eye[1])
            if (need.isNaN() || eye[2] >= need - 1e-6) return h
            h = (need - anchor[2]) + abs(need - anchor[2]) * 2e-4 + 1e-3
            if (h > hMax) return Double.NaN
        }
        return Double.NaN
    }

    /** Current = goal = the camera with its eye at [eye], looking along heading / tilt, pivot [dist] ahead. */
    private fun setFromEye(headDeg: Double, tiltDeg: Double, dist: Double) {
        if (eye[0].isNaN() || eye[1].isNaN() || eye[2].isNaN() || dist.isNaN()) return
        val h = Math.toRadians(headDeg)
        val t = Math.toRadians(tiltDeg)
        val st = sin(t)
        cX = eye[0] + sin(h) * st * dist
        cY = eye[1] + cos(h) * st * dist
        cZ = eye[2] - cos(t) * dist
        cDist = dist; cHead = headDeg; cTilt = tiltDeg
        freeze()
    }

    /**
     * Moves the orbit pivot onto the terrain along the view axis. Eye position and view direction do
     * not change, so nothing moves on screen; the next tilt orbits around the ground the user looks at.
     */
    private fun repivot() {
        eyeOf(cX, cY, cZ, cDist, cHead, cTilt, eye)
        val h = Math.toRadians(cHead)
        val t = Math.toRadians(cTilt)
        dir[0] = sin(h) * sin(t); dir[1] = cos(h) * sin(t); dir[2] = -cos(t)
        if (!pickTerrain(eye, dir, cDist * 45.0 + 200.0, hit)) return
        val dx = hit[0] - eye[0]; val dy = hit[1] - eye[1]; val dz = hit[2] - eye[2]
        val s = sqrt(dx * dx + dy * dy + dz * dz).coerceIn(MIN_DIST, maxDist)
        if (s.isNaN()) return
        cX = eye[0] + dir[0] * s; cY = eye[1] + dir[1] * s; cZ = eye[2] + dir[2] * s
        cDist = s
        freeze()
    }

    /** Raises the current picture so that its eye clears the terrain (the goal follows when it is the same spot). */
    private fun liftAboveGround() {
        eyeOf(cX, cY, cZ, cDist, cHead, cTilt, eye)
        val need = clearanceZ(eye[0], eye[1])
        if (!need.isNaN() && eye[2] < need) {
            cZ += need - eye[2]
            if (gZ < cZ && abs(gX - cX) < 1e-6 && abs(gY - cY) < 1e-6 && abs(gTilt - cTilt) < 1e-6 &&
                abs(gHead - cHead) < 1e-6 && abs(gDist - cDist) < 1e-6
            ) {
                gZ = cZ
            }
        }
    }

    /**
     * A goal whose eye would be inside the hill (flat view of a spot on a slope that rises behind the
     * camera) looks from steeper above instead; the spot stays in the middle of the screen.
     * [comfortable] = with the preferred margin (for a fresh destination), else only the hard minimum.
     */
    private fun steepenGoal(comfortable: Boolean) {
        if (height == null) return
        var guard = 0
        while (guard++ < 200 && gTilt > 0.0) {
            eyeOf(gX, gY, gZ, gDist, gHead, gTilt, eye)
            val need = clearanceZ(eye[0], eye[1], if (comfortable) comfort(gDist) else CLEAR_MIN)
            if (need.isNaN() || eye[2] >= need) return
            gTilt = max(0.0, gTilt - 0.5)
        }
    }

    private fun nearestTurn(target: Double, reference: Double): Double =
        target + ((reference - target) / 360.0).roundToLong() * 360.0

    companion object {
        const val FOV_DEG = 45.0
        const val MIN_DIST = 8.0
        const val MAX_DIST = 600_000.0
        const val MAX_TILT = 82.0

        /** Closest a zoom brings the eye to the point it zooms at, metres. */
        private const val MIN_RANGE = 5.0

        /** Grazing slope (rise over run, about 5.7 degrees) below which pan sensitivity stops growing. */
        private const val MIN_SLOPE = 0.10
        private const val VIRTUAL_H_FRAC = 0.12

        /** The eye stays at least this far (metres) above the terrain, also [CLEAR_PROBE] metres around it. */
        const val CLEAR_MIN = 2.0
        private const val CLEAR_PROBE = 3.0

        /** Preferred height above the terrain as a fraction of the viewing distance, see [comfort]. */
        private const val COMFORT_FRAC = 0.05

        /** Rise towards the comfortable height while gliding, per frame at 60 Hz, as a fraction of the distance. */
        private const val SOFT_RISE = 0.015

        /** Rise towards the comfortable height in a pan: fraction of the distance per screen height of finger travel. */
        private const val RISE_PER_SCREEN = 0.6

        /** Steepest climb / descent (metres up per metre along) with which the camera follows the terrain. */
        private const val FOLLOW_MAX_SLOPE = 1.2

        /** Largest change of the eye height per screen height of finger travel, as a multiple of its height above the ground below it. */
        private const val FOLLOW_PER_SCREEN = 4.0

        /** A pan never pushes the grabbed point further from the eye than this many viewing distances. */
        private const val PAN_REACH = 1.6

        /** How far the pan box is drawn in from the sides of the map box: this many viewing distances ... */
        private const val BOUNDS_INSET = 0.12

        /** ... but never more than this fraction of the size of the map box. */
        private const val BOUNDS_INSET_MAX = 0.30

        private const val TAU_FLY = 0.22
        private const val TAU_FOLLOW = 0.32
        private const val TAU_SCALE = 0.20
        private const val ZOOM_ANIM_S = 0.30
        private const val FLING_FRICTION = 4.2
        private const val FLING_MIN_PX = 250.0
        private const val FLING_MAX_PX = 9000.0
        private const val FLING_STOP_PX = 35.0
        private const val FLING_MAX_DIST_PER_S = 6.0

        private const val G_NONE = 0
        private const val G_PAN = 1
        private const val G_PINCH = 2
        private const val G_TILT = 3
    }
}
