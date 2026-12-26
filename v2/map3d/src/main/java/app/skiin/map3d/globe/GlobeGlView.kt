package app.skiin.map3d.globe

import android.annotation.SuppressLint
import android.app.ActivityManager
import android.content.Context
import android.graphics.Bitmap
import android.graphics.PixelFormat
import android.opengl.GLSurfaceView
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.view.GestureDetector
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import android.view.SurfaceHolder
import android.view.VelocityTracker
import android.view.ViewConfiguration
import app.skiin.core.globe.GlobeCamera
import app.skiin.core.globe.GlobeMotion
import app.skiin.core.globe.GlobeRules
import app.skiin.map3d.GlUtil
import javax.microedition.khronos.egl.EGL10
import javax.microedition.khronos.egl.EGLConfig
import javax.microedition.khronos.egl.EGLDisplay
import kotlin.math.hypot

/**
 * "הגלובוס" as an Android view: the GL surface, its camera and the gestures. One finger turns the globe (what is
 * under the finger goes with it), two fingers bring it closer or step back with the place between them held, a
 * throw keeps it turning for a moment, and a tap is handed to [onTap]. Any touch stops a flight or a throw.
 * It draws only when the camera changed, and ticks frame by frame only while [motion] is moving.
 *
 * Nothing is drawn before [start]. The hosting code calls [onPause] and [onResume] with its lifecycle, and keeps
 * the picture given to [start] alive (not recycled) for as long as the view lives: a lost GL context uploads it again.
 */
@SuppressLint("ViewConstructor")
class GlobeGlView(context: Context) : GLSurfaceView(context) {
    /** Where the globe is turned to. Written on the UI thread, read by the GL thread. */
    val cam = GlobeCamera()
    val motion = GlobeMotion(cam)

    /** Called on the UI thread after every change of the camera (drag, pinch, each frame of a flight or a throw). */
    var onMoved: (() -> Unit)? = null
    /** A tap at these view pixels. */
    var onTap: ((x: Float, y: Float) -> Unit)? = null
    /** The globe cannot be drawn on this phone (no GLES 3, a program that failed). Posted to the UI thread. */
    var onFailed: (() -> Unit)? = null

    private val ui = Handler(Looper.getMainLooper())
    private var started = false
    /** The surface exists: [start] may come after it was made, and then hands it to the GL thread itself. */
    private var surfaceUp = false
    private var ticking = false

    // gesture state
    private var lastX = 0f
    private var lastY = 0f
    private var pinched = false
    private var tracker: VelocityTracker? = null

    private val taps = GestureDetector(context, object : GestureDetector.SimpleOnGestureListener() {
        override fun onSingleTapUp(e: MotionEvent): Boolean {
            onTap?.invoke(e.x, e.y)
            return true
        }
    }).apply {
        // SimpleOnGestureListener is also a double-tap listener, and with one set the detector swallows the second
        // tap of a quick pair: the screen's own double tap ("לחיצה כפולה מקרבת") and a quick second tap on another
        // mark would never arrive. Every tap goes to [onTap]; the screen tells a double tap itself.
        setOnDoubleTapListener(null)
    }

    /** Further than this from where it went down, the finger drags: only a drag may end in a throw. */
    private val slop = ViewConfiguration.get(context).scaledTouchSlop.toFloat()
    private var downX = 0f
    private var downY = 0f
    private var dragged = false

    private val pinch = ScaleGestureDetector(context, object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
        override fun onScale(det: ScaleGestureDetector): Boolean {
            pinched = true
            cam.zoomAt(det.focusX, det.focusY, cam.zoom * det.scaleFactor)
            changed()
            return true
        }
    })

    /** One frame of a flight or a throw; asks for the next while there is still motion. */
    private val step = Runnable {
        ticking = false
        val more = motion.step(System.nanoTime())
        changed()
        if (more) tick()
    }

    /**
     * Starts drawing [picture] (the equirectangular Earth). On a phone without OpenGL ES 3 it calls [onFailed]
     * instead. A second call does nothing.
     */
    fun start(picture: Bitmap) {
        if (started) return
        val gles = (context.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager)?.deviceConfigurationInfo?.reqGlEsVersion ?: 0
        if (gles < GLES3) {
            Log.w(GlUtil.TAG, "no OpenGL ES 3 for the globe: " + Integer.toHexString(gles))
            failed()
            return
        }
        setEGLContextClientVersion(3)
        setEGLConfigChooser(Chooser())
        preserveEGLContextOnPause = true
        val r = GlobeRenderer(picture, cam)
        r.onFailed = { failed() }
        setRenderer(r)
        renderMode = RENDERMODE_WHEN_DIRTY
        started = true
        // started after the surface was made (the picture took a while to read): the GL thread never heard of it
        if (surfaceUp) {
            super.surfaceCreated(holder)
            if (width > 0 && height > 0) super.surfaceChanged(holder, PixelFormat.RGBA_8888, width, height)
        }
        changed()
    }

    private fun failed() {
        ui.post { onFailed?.invoke() }
    }

    /** Flies to a place in [GlobeRules.FLY_S], the short way round, the zoom changing on the way. */
    fun flyTo(lat: Double, lon: Double, zoom: Double) {
        motion.flyTo(lat, lon, zoom, System.nanoTime())
        tick()
    }

    /** Puts the globe at a place at once, with no flight. */
    fun jump(lat: Double, lon: Double, zoom: Double) {
        motion.stop()
        cam.lat = lat.coerceIn(-GlobeRules.MAX_LAT, GlobeRules.MAX_LAT)
        cam.lon = GlobeCamera.wrap(lon)
        cam.zoom = zoom.coerceIn(1.0, GlobeRules.MAX_ZOOM)
        changed()
    }

    private fun changed() {
        requestRender()
        onMoved?.invoke()
    }

    private fun tick() {
        if (ticking) return
        ticking = true
        postOnAnimation(step)
    }

    private fun stopTicking() {
        removeCallbacks(step)
        ticking = false
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(ev: MotionEvent): Boolean {
        taps.onTouchEvent(ev)
        pinch.onTouchEvent(ev)
        when (ev.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                // the globe keeps its gestures even inside something that scrolls
                parent?.requestDisallowInterceptTouchEvent(true)
                motion.stop()
                stopTicking()
                pinched = false
                dragged = false
                lastX = ev.x; lastY = ev.y
                downX = ev.x; downY = ev.y
                tracker?.recycle()
                tracker = VelocityTracker.obtain().also { it.addMovement(ev) }
            }
            MotionEvent.ACTION_MOVE -> {
                tracker?.addMovement(ev)
                if (ev.pointerCount == 1 && !pinch.isInProgress) {
                    if (!dragged && hypot(ev.x - downX, ev.y - downY) > slop) dragged = true
                    val dx = ev.x - lastX
                    val dy = ev.y - lastY
                    lastX = ev.x; lastY = ev.y
                    if (dx != 0f || dy != 0f) {
                        cam.turn(dx.toDouble(), dy.toDouble())
                        changed()
                    }
                }
            }
            MotionEvent.ACTION_POINTER_DOWN, MotionEvent.ACTION_POINTER_UP -> {
                // follow the finger that stays, so lifting one of two does not jump the globe
                val keep = if (ev.actionMasked == MotionEvent.ACTION_POINTER_UP && ev.actionIndex == 0) 1 else 0
                lastX = ev.getX(keep); lastY = ev.getY(keep)
            }
            MotionEvent.ACTION_UP -> {
                tracker?.let { t ->
                    t.addMovement(ev)
                    t.computeCurrentVelocity(1000)
                    // (the last finger of a pinch leaves in any direction: that is not a throw; nor is a tap whose
                    // finger rolled a few pixels fast: it was handed to onTap above, and a throw would cancel the
                    // flight to the mark it hit)
                    if (!pinched && dragged && hypot(t.xVelocity, t.yVelocity) > GlobeRules.FLING_MIN_PX_S) {
                        motion.fling(t.xVelocity, t.yVelocity, System.nanoTime())
                        tick()
                    }
                    t.recycle()
                }
                tracker = null
            }
            MotionEvent.ACTION_CANCEL -> {
                tracker?.recycle()
                tracker = null
            }
        }
        return true
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        // known here before the GL thread hears of it: taps and labels need the size from the first frame
        cam.w = w.coerceAtLeast(1)
        cam.h = h.coerceAtLeast(1)
        changed()
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        if (motion.moving) tick()
    }

    override fun onDetachedFromWindow() {
        stopTicking()
        super.onDetachedFromWindow()
    }

    override fun onPause() {
        stopTicking()
        if (started) super.onPause()
    }

    override fun onResume() {
        if (started) super.onResume()
        requestRender()
        if (motion.moving) tick()
    }

    // GLSurfaceView has no GL thread until a renderer is set: until [start] its own calls would crash
    override fun requestRender() {
        if (started) super.requestRender()
    }

    override fun surfaceCreated(holder: SurfaceHolder) {
        surfaceUp = true
        if (started) super.surfaceCreated(holder)
    }

    override fun surfaceDestroyed(holder: SurfaceHolder) {
        surfaceUp = false
        if (started) super.surfaceDestroyed(holder)
    }

    override fun surfaceChanged(holder: SurfaceHolder, format: Int, w: Int, h: Int) {
        if (started) super.surfaceChanged(holder, format, w, h)
    }

    override fun surfaceRedrawNeededAsync(holder: SurfaceHolder, finishDrawing: Runnable) {
        if (started) super.surfaceRedrawNeededAsync(holder, finishDrawing) else finishDrawing.run()
    }

    @Deprecated("Deprecated in Java")
    override fun surfaceRedrawNeeded(holder: SurfaceHolder) {
        @Suppress("DEPRECATION")
        if (started) super.surfaceRedrawNeeded(holder)
    }

    /** RGBA 8888 with MSAA when the phone has it (the rim of the ball is one long edge), plainer otherwise. No depth. */
    private class Chooser : EGLConfigChooser {
        override fun chooseConfig(egl: EGL10, display: EGLDisplay): EGLConfig {
            for (samples in intArrayOf(GlobeLook.MSAA_SAMPLES, 0)) {
                val spec = intArrayOf(
                    EGL10.EGL_RED_SIZE, 8, EGL10.EGL_GREEN_SIZE, 8, EGL10.EGL_BLUE_SIZE, 8, EGL10.EGL_ALPHA_SIZE, 8,
                    EGL10.EGL_DEPTH_SIZE, 0, EGL10.EGL_RENDERABLE_TYPE, EGL_OPENGL_ES3_BIT,
                    EGL10.EGL_SAMPLE_BUFFERS, if (samples > 0) 1 else 0, EGL10.EGL_SAMPLES, samples,
                    EGL10.EGL_NONE,
                )
                val count = IntArray(1)
                val out = arrayOfNulls<EGLConfig>(1)
                if (egl.eglChooseConfig(display, spec, out, 1, count) && count[0] > 0) return out[0]!!
            }
            throw IllegalStateException("no OpenGL ES 3 configuration for the globe")
        }
    }

    private companion object {
        /** ActivityManager's reqGlEsVersion of OpenGL ES 3.0. */
        const val GLES3 = 0x30000
        const val EGL_OPENGL_ES3_BIT = 0x40
    }
}
