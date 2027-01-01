package app.skiin.map3d.avatar

import android.annotation.SuppressLint
import android.app.ActivityManager
import android.content.Context
import android.opengl.GLSurfaceView
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import android.view.MotionEvent
import app.skiin.core.avatar.Avatar
import app.skiin.map3d.GlUtil
import javax.microedition.khronos.egl.EGL10
import javax.microedition.khronos.egl.EGLConfig
import javax.microedition.khronos.egl.EGLDisplay

/**
 * The turning figure of "הדמות שלי" (spec 05) as an Android view. It turns slowly by itself; a horizontal drag turns
 * it by hand and the slow turn comes back a moment after; a tap does nothing (spec 05). It draws 30 frames a second
 * while it is resumed and nothing while paused.
 *
 * [onReady] comes once, after the first frame shows the figure; [onFailed] when this phone cannot draw it (no
 * OpenGL ES 3, a program that failed), so the screen shows the flat figure instead. Both on the UI thread. The host
 * calls [onResume] and [onPause] with its lifecycle.
 */
@SuppressLint("ViewConstructor")
class AvatarView(context: Context) : GLSurfaceView(context) {
    var onReady: (() -> Unit)? = null
    var onFailed: (() -> Unit)? = null

    private val renderer = AvatarRenderer()
    private val ui = Handler(Looper.getMainLooper())
    private val density = resources.displayMetrics.density
    private var running = false
    private var started = false
    private var lastTick = 0L
    private var dragX = Float.NaN
    private var downX = 0f
    private var downY = 0f
    private var claimed = false
    private var touchedAt = 0L

    private val tick = object : Runnable {
        override fun run() {
            if (!running) return
            val now = SystemClock.uptimeMillis()
            val dt = (now - lastTick).coerceIn(0, 200)
            lastTick = now
            if (dragX.isNaN() && now - touchedAt > AvatarViewRules.RESUME_AFTER_MS) {
                renderer.yawDeg = (renderer.yawDeg + AvatarViewRules.AUTO_DEG_PER_S * dt / 1000f) % 360f
            }
            requestRender()
            ui.postDelayed(this, AvatarViewRules.FRAME_MS)
        }
    }

    init {
        if (!supported(context)) {
            // The host should not have made this view ([supported]): without a renderer it must not be put on a screen.
            Log.w(GlUtil.TAG, "no OpenGL ES 3 for the avatar")
            ui.post { onFailed?.invoke() }
        } else {
            setEGLContextClientVersion(3)
            setEGLConfigChooser(Chooser())
            preserveEGLContextOnPause = true
            renderer.onFirstFrame = { ui.post { onReady?.invoke() } }
            renderer.onFailed = { ui.post { onFailed?.invoke() } }
            setRenderer(renderer)
            renderMode = RENDERMODE_WHEN_DIRTY
            started = true
        }
    }

    /** Shows [avatar] from the next frame on. */
    fun show(avatar: Avatar) {
        renderer.avatar = avatar
        if (started) requestRender()
    }

    /** The backdrop's colours, ARGB, from the app's theme: sky top, sky at the snow line, far snow, near snow. */
    fun backdrop(skyTop: Int, skyLow: Int, snowFar: Int, snowNear: Int) {
        renderer.backdrop = intArrayOf(skyTop, skyLow, snowFar, snowNear)
        if (started) requestRender()
    }

    override fun onResume() {
        if (!started) return
        super.onResume()
        running = true
        lastTick = SystemClock.uptimeMillis()
        ui.removeCallbacks(tick)
        ui.post(tick)
    }

    override fun onPause() {
        running = false
        ui.removeCallbacks(tick)
        if (started) super.onPause()
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(e: MotionEvent): Boolean {
        // the screen scrolls up and down: a drag that goes sideways first is ours, one that goes up or down is the page's
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                dragX = e.x
                downX = e.x
                downY = e.y
                claimed = false
            }
            MotionEvent.ACTION_MOVE -> if (!dragX.isNaN()) {
                val slop = AvatarViewRules.DRAG_SLOP_DP * density
                if (!claimed) {
                    val ax = kotlin.math.abs(e.x - downX)
                    val ay = kotlin.math.abs(e.y - downY)
                    if (ay > slop && ay > ax) {
                        dragX = Float.NaN
                        touchedAt = SystemClock.uptimeMillis()
                        return false
                    }
                    if (ax > slop) {
                        claimed = true
                        parent?.requestDisallowInterceptTouchEvent(true)
                    }
                }
                if (claimed) {
                    renderer.yawDeg = (renderer.yawDeg + (e.x - dragX) / density * AvatarViewRules.DRAG_DEG_PER_DP) % 360f
                    dragX = e.x
                    touchedAt = SystemClock.uptimeMillis()
                    if (started) requestRender()
                }
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                dragX = Float.NaN
                touchedAt = SystemClock.uptimeMillis()
            }
        }
        return true
    }

    override fun onDetachedFromWindow() {
        running = false
        ui.removeCallbacks(tick)
        super.onDetachedFromWindow()
    }

    private class Chooser : EGLConfigChooser {
        override fun chooseConfig(egl: EGL10, display: EGLDisplay): EGLConfig {
            for (samples in intArrayOf(AvatarViewRules.MSAA_SAMPLES, 0)) for (depth in intArrayOf(24, 16)) {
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

    companion object {
        private const val GLES3 = 0x30000
        private const val EGL_OPENGL_ES3_BIT = 0x40

        /**
         * Whether this phone can draw the figure in 3D (OpenGL ES 3). Ask before making the view: a GLSurfaceView
         * without a renderer fails when it is attached to a window, so on a phone without ES 3 the host draws the
         * flat figure and never creates this view.
         */
        fun supported(context: Context): Boolean {
            val am = context.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager
            return (am?.deviceConfigurationInfo?.reqGlEsVersion ?: 0) >= GLES3
        }
    }
}
