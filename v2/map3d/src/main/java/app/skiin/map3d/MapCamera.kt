package app.skiin.map3d

import kotlin.math.cos
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.math.tan

/**
 * The camera of the 3D map. It looks at a point on the ground ([targetX], [targetY]) from [distance] metres,
 * heading [yaw] (compass, radians: 0 looks north). The tilt grows by itself as the camera comes closer, from a
 * map-like view of the whole site to a view along the slope; two fingers can add to it or take from it
 * ([tiltBias]); and it gives way whenever the eye would come too near the ground or lose sight of the point it
 * looks at.
 *
 * Gestures hold the ground: [beginGesture] remembers the ground point under the fingers and every [gesture]
 * moves the camera so that this point stays under them, whatever was zoomed or turned.
 *
 * Plain maths, no Android: used on the touch thread, tested on the PC.
 */
class MapCamera {
    var targetX = 0.0; private set
    var targetY = 0.0; private set
    var distance = 5_000.0; private set
    var yaw = 0.0; private set
    var width = 1; private set
    var height = 1; private set

    // ---- derived by update()
    /**
     * Height of the point the camera turns about. It is the ground at the target, except while a gesture moves the
     * map: then it follows the ground a share per move ([Map3dRules.TARGET_HEIGHT_EASE]), which keeps "hold this
     * ground point under the fingers" a problem with an exact answer on any slope.
     */
    var targetZ = 0.0; private set
    /**
     * Tilt in use, radians from straight down: what the zoom asks for ([wantedTilt]) less what the ground took away.
     * A state, not a formula: during a gesture it only goes down inside one move, so the search for the camera
     * that holds the ground under the fingers cannot swing between two tilts.
     */
    var tilt = 0.0; private set
    /** What the user's two fingers added to the tilt the zoom asks for, radians (negative: took away). */
    var tiltBias = 0.0; private set
    val eye = DoubleArray(3)
    private val fwd = DoubleArray(3)
    private val right = DoubleArray(3)
    private val up = DoubleArray(3)
    var near = 1.0; private set
    var far = 2.0; private set
    var maxDistance = 40_000.0; private set
    private val proj = DoubleArray(16)
    private val view = DoubleArray(16)
    private val viewProj = DoubleArray(16)

    private var ground: Ground? = null
    /** The rectangle of the site's lines (minE, minN, maxE, maxN): what the farthest view holds. */
    private var site = intArrayOf(-1000, -1000, 1000, 1000)
    /** The rectangle the target may move in: [site] and [reachM] around it. */
    private var limits = intArrayOf(-1000, -1000, 1000, 1000)
    /** How far outside the lines of the site the camera may look, metres. See [setReach]. */
    var reachM = 0; private set
    private var anchor: DoubleArray? = null
    private val holdRay = DoubleArray(3)
    private val hit = DoubleArray(3)
    private val tanHalf = tan(Math.toRadians(Map3dRules.FOV_DEG) / 2)

    val hasGround: Boolean get() = ground != null

    /** The surface to stand on and the rectangle (minE, minN, maxE, maxN) the target may move in. */
    fun setGround(g: Ground, bounds: IntArray) {
        ground = g
        site = bounds.copyOf()
        spread()
        fitDistance()
        clampTarget()
        settle()
    }

    /**
     * Lets the target go [marginM] metres outside the lines of the site (0: it stays inside them). The point picker
     * asks for it: a point up to that far outside the lines can be chosen. Out there the ground goes on as the edge
     * of the drawn surface ([Ground.heightAt]), and a finger on it holds it as it holds the mountain. The farthest
     * view is still the one that holds the lines.
     */
    fun setReach(marginM: Int) {
        val m = max(marginM, 0)
        if (m == reachM) return
        reachM = m
        spread()
        anchor = null
        clampTarget()
        settle()
    }

    private fun spread() {
        limits[0] = site[0] - reachM; limits[1] = site[1] - reachM
        limits[2] = site[2] + reachM; limits[3] = site[3] + reachM
    }

    fun setViewport(w: Int, h: Int) {
        // a camera that showed the whole site still shows it on the new screen shape
        val whole = distance >= maxDistance
        width = max(w, 1)
        height = max(h, 1)
        fitDistance()
        if (whole) distance = maxDistance
        if (anchor == null) tilt = wantedTilt()
        update()
    }

    /** The whole site in view, north up. */
    fun fit() {
        targetX = (site[0] + site[2]) / 2.0
        targetY = (site[1] + site[3]) / 2.0
        yaw = 0.0
        distance = maxDistance
        tiltBias = 0.0
        anchor = null
        settle()
    }

    /** Look at a point of the site from [dist] metres (or from where the camera is now). */
    fun lookAt(e: Double, n: Double, dist: Double = distance) {
        targetX = e
        targetY = n
        distance = dist.coerceIn(Map3dRules.MIN_DISTANCE_M, maxDistance)
        anchor = null
        clampTarget()
        settle()
    }

    /**
     * A whole view at once, for scripted views: look at ([e], [n]) from [dist] metres (0: the whole site), tilted
     * [tiltDeg] degrees from straight down (not a number: what the zoom asks for), heading [headingDeg] by compass.
     */
    fun look(e: Double, n: Double, dist: Double, tiltDeg: Double, headingDeg: Double) {
        targetX = e
        targetY = n
        distance = (if (dist > 0.0) dist else maxDistance).coerceIn(Map3dRules.MIN_DISTANCE_M, maxDistance)
        yaw = wrap(Math.toRadians(headingDeg))
        tiltBias = if (tiltDeg.isNaN()) 0.0 else Math.toRadians(tiltDeg).coerceIn(TILT_MIN, TILT_MAX) - zoomTilt()
        anchor = null
        clampTarget()
        settle()
    }

    /** Fingers went down or their number changed; ([x], [y]) is their centre in pixels. */
    fun beginGesture(x: Float, y: Float) {
        anchor = pick(x, y)
    }

    /**
     * The fingers are now centred at ([x], [y]), have spread by [zoom] (above 1 = apart) and turned by [turn]
     * radians clockwise on the screen since the last call; [tiltBy] radians are added to the tilt (two fingers
     * sliding up). A centre that is not a number holds no ground: the camera turns about the point it looks at.
     */
    fun gesture(x: Float, y: Float, zoom: Float, turn: Float, tiltBy: Float = 0f) {
        if (zoom > 0f && zoom.isFinite()) distance = (distance / zoom).coerceIn(Map3dRules.MIN_DISTANCE_M, maxDistance)
        if (tiltBy.isFinite() && tiltBy != 0f) {
            // kept inside the limits, so a slide past the end is not owed back before the tilt moves again
            val byZoom = zoomTilt()
            tiltBias = (byZoom + tiltBias + tiltBy).coerceIn(TILT_MIN, TILT_MAX) - byZoom
        }
        // the map turns with the fingers, so the heading turns against them
        if (turn.isFinite()) yaw = wrap(yaw - turn)
        val g = ground
        if (g != null) targetZ += (g.heightAt(targetX, targetY) - targetZ) * Map3dRules.TARGET_HEIGHT_EASE
        val a = if (x.isFinite() && y.isFinite()) anchor else null
        var t = minOf(wantedTilt(), tilt + Math.toRadians(Map3dRules.TILT_RECOVER_DEG))
        while (true) {
            place(t)
            if (a != null) hold(a, x, y)
            clampTarget()
            place(t)
            if (g == null || t <= 0.0 || clear(g)) break
            t = max(0.0, t - Math.toRadians(Map3dRules.TILT_STEP_DEG))
        }
        tilt = t
        matrices()
    }

    /** Puts the turning point on the ground under the target and recomputes the view. */
    private fun settle() {
        targetZ = ground?.heightAt(targetX, targetY)?.toDouble() ?: 0.0
        tilt = wantedTilt()
        update()
    }

    fun endGesture() {
        anchor = null
    }

    /**
     * Moves the target so that ground point [a] is seen at pixel ([x], [y]), for the tilt the camera was just
     * placed with. Exact: moving the target moves the eye by the same amount and leaves the sight line alone.
     */
    private fun hold(a: DoubleArray, x: Float, y: Float) {
        ray(x, y, holdRay)
        if (holdRay[2] > -0.03) return // the fingers are on the sky: nothing to hold
        val t = (a[2] - eye[2]) / holdRay[2]
        targetX += a[0] - t * holdRay[0] - eye[0]
        targetY += a[1] - t * holdRay[1] - eye[1]
    }

    private fun clampTarget() {
        targetX = targetX.coerceIn(limits[0].toDouble(), limits[2].toDouble())
        targetY = targetY.coerceIn(limits[1].toDouble(), limits[3].toDouble())
    }

    private fun fitDistance() {
        val aspect = width.toDouble() / height
        val w = (site[2] - site[0]).coerceAtLeast(500).toDouble()
        val h = (site[3] - site[1]).coerceAtLeast(500).toDouble()
        maxDistance = max(max(w / (2 * tanHalf * aspect), h / (2 * tanHalf)) * Map3dRules.FIT_ROOM, Map3dRules.MIN_DISTANCE_M * 2)
        distance = distance.coerceIn(Map3dRules.MIN_DISTANCE_M, maxDistance)
    }

    /** The tilt the zoom alone asks for, radians from straight down. */
    private fun zoomTilt(): Double {
        val t = (ln(maxDistance / distance) / ln(maxDistance / Map3dRules.MIN_DISTANCE_M)).coerceIn(0.0, 1.0)
        return Math.toRadians(Map3dRules.TILT_FAR_DEG + (Map3dRules.TILT_NEAR_DEG - Map3dRules.TILT_FAR_DEG) * t)
    }

    /** The tilt asked for, radians from straight down: what the zoom asks and what the user's fingers added. */
    fun wantedTilt(): Double = (zoomTilt() + tiltBias).coerceIn(TILT_MIN, TILT_MAX)

    /** Recomputes the eye and the matrices where the camera stands, giving up tilt if the ground is in the way. */
    fun update() {
        val g = ground
        var t = minOf(tilt, wantedTilt())
        while (true) {
            place(t)
            if (g == null || t <= 0.0 || clear(g)) break
            t = max(0.0, t - Math.toRadians(Map3dRules.TILT_STEP_DEG))
        }
        tilt = t
        matrices()
    }

    private fun matrices() {
        val g = ground
        near = max(Map3dRules.NEAR_MIN_M, distance * Map3dRules.NEAR_SHARE)
        val reach = if (g == null) 20_000.0 else sqrt(sq((g.x1 - g.x0).toDouble()) + sq((g.y1 - g.y0).toDouble())) + (g.maxZ - g.minZ)
        far = distance + reach
        Mat.perspective(proj, tanHalf, width.toDouble() / height, near, far)
        Mat.view(view, eye, right, up, fwd)
        Mat.mul(viewProj, proj, view)
    }

    private fun place(t: Double) {
        val hx = sin(yaw)
        val hy = cos(yaw)
        fwd[0] = hx * sin(t); fwd[1] = hy * sin(t); fwd[2] = -cos(t)
        right[0] = hy; right[1] = -hx; right[2] = 0.0
        up[0] = hx * cos(t); up[1] = hy * cos(t); up[2] = sin(t)
        eye[0] = targetX - fwd[0] * distance
        eye[1] = targetY - fwd[1] * distance
        eye[2] = targetZ - fwd[2] * distance
    }

    /** True when the eye is high enough over the ground and nothing stands between it and the target. */
    private fun clear(g: Ground): Boolean {
        val room = max(Map3dRules.EYE_CLEAR_M, distance * Map3dRules.EYE_CLEAR_SHARE)
        for (k in 0 until SIGHT_SAMPLES) {
            // not the last stretch: the turning point itself may be a little under the ground while the map moves
            val s = k.toDouble() / SIGHT_SAMPLES * 0.8
            val x = eye[0] + (targetX - eye[0]) * s
            val y = eye[1] + (targetY - eye[1]) * s
            val z = eye[2] + (targetZ - eye[2]) * s
            if (z - g.heightAt(x, y) < room * (1.0 - s)) return false
        }
        return true
    }

    /** Height of the ground at a point of the site; 0 before there is a ground. */
    fun groundHeight(e: Double, n: Double): Double = ground?.heightAt(e, n)?.toDouble() ?: 0.0

    /** Height of the eye over the ground right under it. */
    fun eyeClearance(): Double = eye[2] - (ground?.heightAt(eye[0], eye[1]) ?: 0f)

    /** Direction of the sight line through pixel ([x], [y]), unit length, into [out]. */
    fun ray(x: Float, y: Float, out: DoubleArray) {
        val nx = (2.0 * x / width - 1.0) * tanHalf * width / height
        val ny = (1.0 - 2.0 * y / height) * tanHalf
        for (k in 0..2) out[k] = fwd[k] + right[k] * nx + up[k] * ny
        Mat.normalize(out)
    }

    /** The ground point seen at pixel ([x], [y]): x, y, z. Null when the pixel shows sky or ground outside the map. */
    fun pick(x: Float, y: Float): DoubleArray? {
        val g = ground ?: return null
        val r = DoubleArray(3)
        ray(x, y, r)
        if (!cast(g, r, hit)) return null
        // the drawn ground, and around it what the target may reach (setReach)
        val on = g.inside(hit[0], hit[1]) ||
            (hit[0] >= limits[0] && hit[0] <= limits[2] && hit[1] >= limits[1] && hit[1] <= limits[3])
        return if (on) hit.copyOf() else null
    }

    /**
     * The ground point under the middle of the view: east, north and height into [out]. It is not the target: the
     * target is where the camera turns about, and its height runs behind the ground while the map is dragged
     * ([targetZ]), so on a slope the sight line through the middle of a tilted view meets the ground somewhere
     * else. The surface goes on past the drawn ground as its edge, so there is a point wherever the view looks
     * down. False before there is a ground, and when the sight line meets none within the far distance. Nothing
     * is allocated.
     */
    fun centreGround(out: DoubleArray): Boolean {
        val g = ground ?: return false
        // the sight line through the middle of the view is the camera's forward direction itself
        return cast(g, fwd, out)
    }

    /**
     * Follows the sight line from the eye along [r] (unit length) to the surface of [g]: steps until the line is
     * under the surface, then halves the last step. The point into [out]; false when the line stays over the surface.
     */
    private fun cast(g: Ground, r: DoubleArray, out: DoubleArray): Boolean {
        var t0 = 0.0
        var t = 0.0
        while (t < far * 1.5) {
            val px = eye[0] + r[0] * t
            val py = eye[1] + r[1] * t
            val below = eye[2] + r[2] * t <= g.heightAt(px, py)
            if (below) {
                var lo = t0
                var hi = t
                repeat(24) {
                    val m = (lo + hi) / 2
                    if (eye[2] + r[2] * m <= g.heightAt(eye[0] + r[0] * m, eye[1] + r[1] * m)) hi = m else lo = m
                }
                out[0] = eye[0] + r[0] * hi
                out[1] = eye[1] + r[1] * hi
                out[2] = eye[2] + r[2] * hi
                return true
            }
            t0 = t
            t += max(PICK_STEP_M, t * 0.01)
        }
        return false
    }

    /**
     * Where a point of the world is on the screen: pixel x, pixel y and its depth along the view in metres, into
     * [out]. False when it is behind the near plane.
     */
    fun project(x: Double, y: Double, z: Double, out: DoubleArray): Boolean {
        val vx = x - eye[0]
        val vy = y - eye[1]
        val vz = z - eye[2]
        val depth = vx * fwd[0] + vy * fwd[1] + vz * fwd[2]
        out[2] = depth
        if (depth <= near) return false
        val aspect = width.toDouble() / height
        out[0] = (1.0 + (vx * right[0] + vy * right[1] + vz * right[2]) / (depth * tanHalf * aspect)) * width / 2
        out[1] = (1.0 - (vx * up[0] + vy * up[1] + vz * up[2]) / (depth * tanHalf)) * height / 2
        return true
    }

    /** True when no ground hides the point from the eye. */
    fun sees(x: Double, y: Double, z: Double): Boolean {
        val g = ground ?: return true
        for (k in 1 until SIGHT_SAMPLES * 2) {
            val s = k.toDouble() / (SIGHT_SAMPLES * 2)
            val px = eye[0] + (x - eye[0]) * s
            val py = eye[1] + (y - eye[1]) * s
            val pz = eye[2] + (z - eye[2]) * s
            if (g.heightAt(px, py) - pz > Map3dRules.LABEL_HIDE_M) return false
        }
        return true
    }

    /** Metres of ground per pixel at [depth] metres from the eye. */
    fun metresPerPixel(depth: Double = distance): Double = 2 * tanHalf * depth / height

    /** A snapshot for the renderer. */
    fun frame(): FrameState = FrameState(
        FloatArray(16) { viewProj[it].toFloat() },
        floatArrayOf(eye[0].toFloat(), eye[1].toFloat(), eye[2].toFloat()),
        yaw.toFloat(), distance.toFloat(), width, height, (2 * tanHalf / height).toFloat(),
        tilt.toFloat(), FloatArray(3) { right[it].toFloat() }, FloatArray(3) { up[it].toFloat() }, FloatArray(3) { fwd[it].toFloat() },
        (tanHalf * width / height).toFloat(), tanHalf.toFloat(),
    )

    /** The combined matrix applied to a point: clip x, y, z, w into [out]. For tests of the shaders' arithmetic. */
    internal fun clip(x: Double, y: Double, z: Double, out: DoubleArray) {
        for (r in 0..3) out[r] = viewProj[r] * x + viewProj[4 + r] * y + viewProj[8 + r] * z + viewProj[12 + r]
    }

    private fun sq(v: Double) = v * v

    private fun wrap(a: Double): Double {
        var v = a % (2 * Math.PI)
        if (v < 0) v += 2 * Math.PI
        return v
    }

    private companion object {
        val TILT_MIN = Math.toRadians(Map3dRules.TILT_MIN_DEG)
        val TILT_MAX = Math.toRadians(Map3dRules.TILT_MAX_DEG)
        const val SIGHT_SAMPLES = 24
        const val PICK_STEP_M = 8.0
    }
}
