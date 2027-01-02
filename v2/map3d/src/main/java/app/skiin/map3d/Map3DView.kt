package app.skiin.map3d

import app.skiin.core.sitedoc.Heights
import android.annotation.SuppressLint
import android.content.Context
import android.opengl.GLSurfaceView
import android.util.Log
import android.view.MotionEvent
import app.skiin.core.sitedoc.SiteDoc
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import javax.microedition.khronos.egl.EGL10
import javax.microedition.khronos.egl.EGLConfig
import javax.microedition.khronos.egl.EGLDisplay
import kotlin.math.atan2
import kotlin.math.hypot

/**
 * The 3D map as an Android view: a GL surface, the camera, the touch gestures and the building of the scene.
 * One finger moves the map, two fingers zoom and turn it, and two fingers sliding up or down together tilt it;
 * while it is moved, zoomed or turned the ground point under the fingers stays under them.
 * It draws only when something changed. Compose uses it through [Map3D].
 */
@SuppressLint("ViewConstructor")
class Map3DView(context: Context) : GLSurfaceView(context) {
    /** Touch-thread only. The 2D layer reads it to place labels. */
    val camera = MapCamera()
    /** The labels of the document on screen, most important first. Replaced whole when the document changes. */
    var labels: List<MapLabel> = emptyList()
        private set
    /** Called on the main thread whenever the picture changed (camera or scene). */
    var onChanged: (() -> Unit)? = null
    /** How far outside the lines of the site the camera may look, metres ([MapCamera.setReach]). Main thread. */
    var reachM: Int = 0
        set(v) {
            if (v == field) return
            field = v
            camera.setReach(v)
            // it is set while Compose lays the view out: the picture is told of afterwards, and before there is a
            // ground there is no picture to change
            if (camera.hasGround) post { changed() }
        }

    private val renderer = MapRenderer(resources.displayMetrics.density)
    /** One build at a time, in order; the thread goes away when there is nothing to build. */
    private val builder = ThreadPoolExecutor(0, 1, 10L, TimeUnit.SECONDS, LinkedBlockingQueue()) { r ->
        Thread(r, "map3d-build").apply { priority = Thread.NORM_PRIORITY - 1; isDaemon = true }
    }
    private var doc: SiteDoc? = null
    private var heights: Heights? = null
    private var ground: Ground? = null
    private var groundHeights: Heights? = null
    private var generation = 0
    /** A new site was given and the camera has not been put over the whole of it yet. */
    private var fitPending = false
    /** A place asked for through [centreOn] before there was ground to look at: e, n, distance (NaN = as it is). */
    private var lookPending: DoubleArray? = null
    private var debugLook: Map3dDebug.Look? = null

    // gesture baseline
    private var lastSpan = 0f
    private var lastAngle = 0f
    private var lastTiltY = 0f
    private val density = resources.displayMetrics.density
    private val minSpanPx = Map3dRules.PINCH_MIN_SPAN_DP * density
    private val twoFingers = TwoFingers(Map3dRules.TILT_SLOP_DP * density)

    init {
        setEGLContextClientVersion(3)
        setEGLConfigChooser(Chooser())
        preserveEGLContextOnPause = true
        setRenderer(renderer)
        renderMode = RENDERMODE_WHEN_DIRTY
        // chairs and cabins move by themselves: while some are in view each frame asks for the next
        renderer.onMoving = { requestRender() }
    }

    /** Milliseconds of CPU the last frame took, and the triangles and terrain chunks it drew. For a bench display. */
    val lastFrameMs: Float get() = renderer.lastFrameMs
    val lastTriangles: Int get() = renderer.lastTriangles
    val lastChunks: Int get() = renderer.lastChunks
    val lastRiders: Int get() = renderer.lastRiders

    /**
     * True draws frame after frame and measures: [fps] frames shown per second and [frameMs] the milliseconds
     * spent drawing one.
     */
    var measuring: Boolean
        get() = renderer.measuring
        set(v) { renderer.measuring = v; requestRender() }
    val fps: Float get() = renderer.fps
    val frameMs: Float get() = renderer.frameMs

    /**
     * Shows [doc] on [heights]. A new document on the same heights rebuilds only the lines (the quick edit loop);
     * the terrain is rebuilt when the heights change or the lines leave the ground that was built. The work is
     * done on a background thread; the last picture stays until the new one is ready.
     */
    fun setScene(doc: SiteDoc, heights: Heights) {
        if (doc === this.doc && heights === this.heights) return
        if (doc.site != this.doc?.site) fitPending = true
        this.doc = doc
        this.heights = heights
        val gen = ++generation
        val old = ground
        val keep = old != null && groundHeights === heights && covers(old, doc.bounds)
        builder.execute {
            try {
                val g = if (keep) old!! else Ground.around(heights, doc.bounds)
                val mesh = if (keep) null else TerrainMesh(g)
                val lines = SceneLines(doc, g)
                post {
                    if (gen != generation) return@post
                    ground = g
                    groundHeights = heights
                    labels = lines.labels
                    camera.setGround(g, doc.bounds)
                    // kept until a build really arrives: the build that saw the new site may have been overtaken
                    if (fitPending) { fitPending = false; camera.fit() }
                    lookPending?.let { camera.lookAt(it[0], it[1], if (it[2].isNaN()) camera.distance else it[2]) }
                    lookPending = null
                    debugLook?.let { camera.look(it.e, it.n, it.distanceM, it.tiltDeg, it.headingDeg) }
                    debugLook = null
                    // not queueEvent: while the view is off its window there is no GL thread to run it
                    if (mesh != null) renderer.setTerrain(mesh)
                    renderer.setLines(lines)
                    changed()
                }
            } catch (e: Exception) {
                Log.e(GlUtil.TAG, "scene build failed", e)
                // forget what failed, so that being given the same scene again tries again
                post { if (gen == generation) { this.doc = null; this.heights = null } }
            }
        }
    }

    /** The whole site, north up. */
    fun fit() {
        lookPending = null
        camera.fit()
        changed()
    }

    /** Look at a point of the site, from [distance] metres or from where the camera is. */
    fun centreOn(e: Double, n: Double, distance: Double? = null) {
        if (!camera.hasGround) {
            // the scene is still being built: looked at as soon as it arrives
            lookPending = doubleArrayOf(e, n, distance ?: Double.NaN)
            return
        }
        camera.lookAt(e, n, distance ?: camera.distance)
        changed()
    }

    /** A scripted view ([Map3dDebug.look]); kept until there is ground to look at. */
    fun look(l: Map3dDebug.Look) {
        lookPending = null
        debugLook = l
        if (!camera.hasGround) return
        debugLook = null
        camera.look(l.e, l.n, l.distanceM, l.tiltDeg, l.headingDeg)
        changed()
    }

    /** True while lines inside [b] still lie on ground that [g] shows, with half the usual margin around them. */
    private fun covers(g: Ground, b: IntArray): Boolean {
        val m = Map3dRules.GROUND_MARGIN_M / 2
        val s = g.shown
        return b[0] - m >= s[0] && b[1] - m >= s[1] && b[2] + m <= s[2] && b[3] + m <= s[3]
    }

    private fun changed() {
        if (camera.hasGround) renderer.frame = camera.frame()
        requestRender()
        onChanged?.invoke()
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        camera.setViewport(w, h)
        changed()
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(e: MotionEvent): Boolean {
        if (!camera.hasGround) return true
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                // the map keeps its gestures even inside something that scrolls
                parent?.requestDisallowInterceptTouchEvent(true)
                rebase(e, -1)
            }
            MotionEvent.ACTION_POINTER_DOWN -> rebase(e, -1)
            MotionEvent.ACTION_POINTER_UP -> rebase(e, e.actionIndex)
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> { camera.endGesture(); twoFingers.end() }
            MotionEvent.ACTION_MOVE -> {
                val n = e.pointerCount
                var cx = 0f
                var cy = 0f
                for (i in 0 until n) { cx += e.getX(i); cy += e.getY(i) }
                cx /= n; cy /= n
                var zoom = 1f
                var turn = 0f
                if (n == 2) {
                    val was = twoFingers.kind
                    val now = twoFingers.update(e.getX(0), e.getY(0), e.getX(1), e.getY(1))
                    if (now == TwoFingers.Kind.TILT) {
                        // fingers going up tilt the view towards the horizon; the map turns about what it looks at
                        val by = if (was == now) (lastTiltY - cy) / height.coerceAtLeast(1) * TILT_PER_SCREEN else 0f
                        lastTiltY = cy
                        lastSpan = span(e, -1)
                        lastAngle = angle(e, -1)
                        camera.gesture(Float.NaN, Float.NaN, 1f, 0f, by)
                        changed()
                        return true
                    }
                }
                if (n >= 2) {
                    val span = span(e, -1)
                    val angle = angle(e, -1)
                    if (lastSpan > minSpanPx && span > minSpanPx) {
                        zoom = span / lastSpan
                        turn = angle - lastAngle
                        if (turn > Math.PI) turn -= (2 * Math.PI).toFloat()
                        if (turn < -Math.PI) turn += (2 * Math.PI).toFloat()
                    }
                    lastSpan = span
                    lastAngle = angle
                }
                camera.gesture(cx, cy, zoom, turn)
                changed()
            }
        }
        return true
    }

    /** The fingers on the glass changed: hold the ground under their new centre. [gone] is a finger being lifted. */
    private fun rebase(e: MotionEvent, gone: Int) {
        var cx = 0f
        var cy = 0f
        var n = 0
        for (i in 0 until e.pointerCount) if (i != gone) { cx += e.getX(i); cy += e.getY(i); n++ }
        if (n == 0) return
        camera.beginGesture(cx / n, cy / n)
        lastSpan = if (n >= 2) span(e, gone) else 0f
        lastAngle = if (n >= 2) angle(e, gone) else 0f
        if (n == 2) {
            val a = first(e, gone, 0)
            val b = first(e, gone, 1)
            twoFingers.begin(e.getX(a), e.getY(a), e.getX(b), e.getY(b))
        } else twoFingers.end()
    }

    /** Distance between the first two fingers that are still down. */
    private fun span(e: MotionEvent, gone: Int): Float {
        val a = first(e, gone, 0)
        val b = first(e, gone, 1)
        return hypot(e.getX(b) - e.getX(a), e.getY(b) - e.getY(a))
    }

    /** Direction from the first finger to the second, radians, growing clockwise on the screen. */
    private fun angle(e: MotionEvent, gone: Int): Float {
        val a = first(e, gone, 0)
        val b = first(e, gone, 1)
        return atan2(e.getY(b) - e.getY(a), e.getX(b) - e.getX(a))
    }

    private fun first(e: MotionEvent, gone: Int, nth: Int): Int {
        var k = 0
        for (i in 0 until e.pointerCount) if (i != gone) { if (k == nth) return i; k++ }
        return 0
    }

    /** RGBA 8888 with a 24-bit depth buffer and MSAA when the phone has it; plainer configurations otherwise. */
    private class Chooser : EGLConfigChooser {
        override fun chooseConfig(egl: EGL10, display: EGLDisplay): EGLConfig {
            for (samples in intArrayOf(Map3dRules.MSAA_SAMPLES, 0)) for (depth in intArrayOf(24, 16)) {
                val spec = intArrayOf(
                    EGL10.EGL_RED_SIZE, 8, EGL10.EGL_GREEN_SIZE, 8, EGL10.EGL_BLUE_SIZE, 8, EGL10.EGL_ALPHA_SIZE, 8,
                    EGL10.EGL_DEPTH_SIZE, depth, EGL10.EGL_RENDERABLE_TYPE, EGL_OPENGL_ES3_BIT,
                    EGL10.EGL_SAMPLE_BUFFERS, if (samples > 0) 1 else 0, EGL10.EGL_SAMPLES, samples,
                    EGL10.EGL_NONE,
                )
                val count = IntArray(1)
                val out = arrayOfNulls<EGLConfig>(1)
                if (egl.eglChooseConfig(display, spec, out, 1, count) && count[0] > 0) return out[0]!!
            }
            throw IllegalStateException("no OpenGL ES 3 configuration")
        }
    }

    private companion object {
        const val EGL_OPENGL_ES3_BIT = 0x40
        /** Radians of tilt for a slide of two fingers as long as the view is high. */
        val TILT_PER_SCREEN = Math.toRadians(Map3dRules.TILT_PER_SCREEN_DEG).toFloat()
    }
}
