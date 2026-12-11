package app.skiin.avatar

import android.annotation.SuppressLint
import android.content.Context
import android.opengl.GLES20
import android.opengl.GLSurfaceView
import android.opengl.Matrix
import android.os.SystemClock
import android.util.AttributeSet
import android.util.Log
import android.view.MotionEvent
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import javax.microedition.khronos.egl.EGLConfig
import javax.microedition.khronos.opengles.GL10
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.sin
import kotlin.math.tan

/**
 * Live 3D preview of one avatar for the editor: the character stands on a little snow mound, turns
 * slowly by itself, can be spun with a horizontal drag (with inertia) and tilted with a vertical drag,
 * and does a small happy hop whenever its look changes.
 *
 * The host activity must forward onResume / onPause.
 */
class AvatarPreviewView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
) : GLSurfaceView(context, attrs), GLSurfaceView.Renderer {

    @Volatile
    private var config: AvatarConfig = AvatarConfig.DEFAULT

    // --- GL thread state
    private val skier = SkierRenderer()
    private val proj = FloatArray(16)
    private val view = FloatArray(16)
    private val viewProj = FloatArray(16)
    private val pos = FloatArray(3)
    private val origin = floatArrayOf(0f, 0f, 0f)
    private val lightDir = floatArrayOf(0.36f, -0.52f, 0.77f)
    private var aspect = 1f
    private var yawDeg = 205f          // 180 = facing the camera
    private var yawVel = AUTO_SPIN     // degrees per second
    private var elevDeg = 14f
    private var dragging = false
    private var hopT = 1f              // 0..1, 1 = idle
    private var lastFrameNs = 0L
    private var bgProgram = 0
    private var bgQuad: FloatBuffer? = null

    // --- UI thread state
    private var lastX = 0f
    private var lastY = 0f
    private var lastMoveMs = 0L
    private var flingVel = 0f
    private var glOk = false

    init {
        try {
            setEGLContextClientVersion(2)
            setEGLConfigChooser(app.skiin.viewer.MsaaConfigChooser())
            preserveEGLContextOnPause = true
            setRenderer(this)
            renderMode = RENDERMODE_CONTINUOUSLY
            glOk = true
        } catch (t: Throwable) {
            Log.w(TAG, "GL setup failed", t)
        }
    }

    /** Shows [newConfig]; with [celebrate] the character does a little hop. Any thread. */
    fun setConfig(newConfig: AvatarConfig, celebrate: Boolean) {
        config = newConfig
        if (celebrate && glOk) {
            try {
                queueEvent { hopT = 0f }
            } catch (_: Throwable) {
            }
        }
    }

    // ---------------------------------------------------------------------- touch

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (!glOk) return false
        val w = max(width, 1).toFloat()
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                lastX = event.x
                lastY = event.y
                lastMoveMs = event.eventTime
                flingVel = 0f
                parent?.requestDisallowInterceptTouchEvent(true)
                queueEvent {
                    dragging = true
                    yawVel = 0f
                }
            }
            MotionEvent.ACTION_MOVE -> {
                val dYaw = -(event.x - lastX) * 220f / w
                val dElev = (event.y - lastY) * 90f / w
                val dt = (event.eventTime - lastMoveMs).coerceAtLeast(1L) / 1000f
                // Low-pass the finger speed so the release velocity is not one noisy sample.
                flingVel = flingVel * 0.6f + (dYaw / dt) * 0.4f
                lastX = event.x
                lastY = event.y
                lastMoveMs = event.eventTime
                queueEvent {
                    yawDeg += dYaw
                    elevDeg = (elevDeg + dElev).coerceIn(MIN_ELEV, MAX_ELEV)
                }
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                val idle = SystemClock.uptimeMillis() - lastMoveMs > 120L
                val v = if (idle) 0f else flingVel.coerceIn(-MAX_FLING, MAX_FLING)
                parent?.requestDisallowInterceptTouchEvent(false)
                queueEvent {
                    dragging = false
                    yawVel = v
                }
            }
        }
        return true
    }

    // ---------------------------------------------------------------------- renderer

    override fun onSurfaceCreated(gl: GL10?, eglConfig: EGLConfig?) {
        try {
            GLES20.glClearColor(0.043f, 0.071f, 0.125f, 1f)
            skier.onSurfaceCreated()
            bgProgram = buildBackground()
            lastFrameNs = 0L
        } catch (t: Throwable) {
            Log.w(TAG, "onSurfaceCreated failed", t)
        }
    }

    override fun onSurfaceChanged(gl: GL10?, width: Int, height: Int) {
        try {
            GLES20.glViewport(0, 0, width, height)
        } catch (_: Throwable) {
        }
        aspect = if (height > 0) width.toFloat() / height else 1f
    }

    override fun onDrawFrame(gl: GL10?) {
        try {
            val now = System.nanoTime()
            val dt = if (lastFrameNs == 0L) 0f else ((now - lastFrameNs) / 1e9f).coerceIn(0f, 0.1f)
            lastFrameNs = now

            if (!dragging) {
                yawDeg += yawVel * dt
                // A fling decays smoothly into the lazy automatic spin (keeping its direction of travel).
                val target = if (yawVel < -AUTO_SPIN * 0.5f) -AUTO_SPIN else AUTO_SPIN
                yawVel += (target - yawVel) * (1f - exp(-dt * 1.8f))
            }
            if (yawDeg > 360f || yawDeg < -360f) yawDeg %= 360f
            if (hopT < 1f) hopT = (hopT + dt / 0.42f).coerceAtMost(1f)

            GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT or GLES20.GL_DEPTH_BUFFER_BIT)
            drawBackground()

            // Camera: orbit height only; the character itself turns so the light stays put.
            val a = if (aspect > 0f) aspect else 1f
            val halfTan = tan(FOV_Y * PI / 360.0).toFloat()
            val dist = max(0.66f / halfTan, 0.74f / (halfTan * a))
            val e = (elevDeg * PI / 180.0)
            val tz = 0.46f
            Matrix.perspectiveM(proj, 0, FOV_Y, a, 0.1f, 60f)
            Matrix.setLookAtM(
                view, 0,
                0f, -dist * cos(e).toFloat(), tz + dist * sin(e).toFloat(),
                0f, 0f, tz,
                0f, 0f, 1f,
            )
            Matrix.multiplyMM(viewProj, 0, proj, 0, view, 0)

            // Entry state of the SkierRenderer contract.
            GLES20.glEnable(GLES20.GL_DEPTH_TEST)
            GLES20.glDepthMask(true)
            GLES20.glDisable(GLES20.GL_BLEND)
            GLES20.glDisable(GLES20.GL_CULL_FACE)

            skier.drawPedestal(viewProj, origin, 0.80f, lightDir)

            val hop = sin(hopT * PI).toFloat()
            pos[0] = 0f
            pos[1] = 0f
            pos[2] = 0.07f * hop
            skier.draw(viewProj, pos, yawDeg, 1f + 0.05f * hop, config, lightDir)
        } catch (t: Throwable) {
            Log.w(TAG, "preview frame failed", t)
        }
    }

    // ---------------------------------------------------------------------- background

    private fun drawBackground() {
        val quad = bgQuad ?: return
        if (bgProgram == 0) return
        GLES20.glDisable(GLES20.GL_DEPTH_TEST)
        GLES20.glDepthMask(false)
        GLES20.glUseProgram(bgProgram)
        GLES20.glBindBuffer(GLES20.GL_ARRAY_BUFFER, 0)
        quad.position(0)
        GLES20.glEnableVertexAttribArray(0)
        GLES20.glVertexAttribPointer(0, 2, GLES20.GL_FLOAT, false, 8, quad)
        GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4)
        GLES20.glDisableVertexAttribArray(0)
        GLES20.glDepthMask(true)
        GLES20.glEnable(GLES20.GL_DEPTH_TEST)
    }

    private fun buildBackground(): Int {
        val quad = floatArrayOf(-1f, -1f, 1f, -1f, -1f, 1f, 1f, 1f)
        bgQuad = ByteBuffer.allocateDirect(quad.size * 4).order(ByteOrder.nativeOrder()).asFloatBuffer().apply {
            put(quad)
            position(0)
        }
        val vs = compile(GLES20.GL_VERTEX_SHADER, BG_VS)
        val fs = compile(GLES20.GL_FRAGMENT_SHADER, BG_FS)
        if (vs == 0 || fs == 0) return 0
        val p = GLES20.glCreateProgram()
        if (p == 0) return 0
        GLES20.glAttachShader(p, vs)
        GLES20.glAttachShader(p, fs)
        GLES20.glBindAttribLocation(p, 0, "a_pos")
        GLES20.glLinkProgram(p)
        val status = IntArray(1)
        GLES20.glGetProgramiv(p, GLES20.GL_LINK_STATUS, status, 0)
        if (status[0] == 0) {
            GLES20.glDeleteProgram(p)
            return 0
        }
        return p
    }

    private fun compile(type: Int, src: String): Int {
        val s = GLES20.glCreateShader(type)
        if (s == 0) return 0
        GLES20.glShaderSource(s, src)
        GLES20.glCompileShader(s)
        val status = IntArray(1)
        GLES20.glGetShaderiv(s, GLES20.GL_COMPILE_STATUS, status, 0)
        if (status[0] == 0) {
            Log.w(TAG, "bg shader: " + GLES20.glGetShaderInfoLog(s))
            GLES20.glDeleteShader(s)
            return 0
        }
        return s
    }

    override fun onResume() {
        if (glOk) try { super.onResume() } catch (_: Throwable) { }
    }

    override fun onPause() {
        if (glOk) try { super.onPause() } catch (_: Throwable) { }
    }

    private companion object {
        const val TAG = "AvatarPreview"
        const val FOV_Y = 28f
        const val AUTO_SPIN = 22f
        const val MAX_FLING = 720f
        const val MIN_ELEV = 2f
        const val MAX_ELEV = 60f

        const val BG_VS = """
attribute vec2 a_pos;
varying vec2 v_uv;
void main() {
    v_uv = a_pos * 0.5 + 0.5;
    gl_Position = vec4(a_pos, 0.0, 1.0);
}
"""

        const val BG_FS = """
precision mediump float;
varying vec2 v_uv;
void main() {
    vec3 c = mix(vec3(0.043, 0.071, 0.125), vec3(0.105, 0.160, 0.270), v_uv.y);
    vec2 p = v_uv - vec2(0.5, 0.50);
    c += vec3(0.10, 0.17, 0.28) * exp(-dot(p, p) * 5.0);
    gl_FragColor = vec4(c, 1.0);
}
"""
    }
}
