package app.skiin.universe

import android.graphics.Bitmap
import android.opengl.GLES30
import android.opengl.GLSurfaceView
import android.opengl.GLUtils
import android.util.Log
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.atomic.AtomicReference
import javax.microedition.khronos.egl.EGLConfig
import javax.microedition.khronos.opengles.GL10
import kotlin.math.hypot

/**
 * Draws the globe (GL thread). Two draw calls per frame:
 *
 *  1. the space behind it: one triangle over the screen - a dark sky, a few stars, and the glow of the
 *     atmosphere around the disc (skipped when the globe fills the screen);
 *  2. the globe: one coarse sphere ([GlobeMesh], 18,000 triangles, positions only). Everything on it
 *     is worked out per pixel from the direction of the pixel on the sphere: where it falls on the
 *     flat map (azimuthal equidistant around the map centre, see [GlobeMath]), the light, the haze
 *     towards the rim. Outside the rectangle of the map there is the plain sea colour of the map, so
 *     the cap that carries the picture has no visible edge. The sea carries a faint grid of meridians
 *     and parallels every 15 degrees: with the land turned out of sight it still shows which way the
 *     globe is turning and where its poles are.
 */
internal class GlobeRenderer(
    private val camera: GlobeCamera,
    private val map: UniverseMap,
    private val density: Float,
    private val host: Host,
) : GLSurfaceView.Renderer {

    interface Host {
        fun requestRender()

        /** Decode the map picture (not on the GL thread) and hand it to [offerMap] (any thread). */
        fun loadMap(maxSide: Int)

        /** GL thread: the globe cannot be drawn at all (the shaders or the picture were refused). */
        fun onFailed()
    }

    /**
     * Average time between frames over the last [RING] frames that were drawn back to back, ms
     * (0 = none yet). The surface draws on demand, so the time between two frames is a frame time only
     * when the next frame was already asked for while the previous one was on its way ([noteRequest]);
     * otherwise it is the time the globe stood still. The first [SETTLE] frames of a run do not count
     * either: the buffer queue is empty then and they leave faster than the display shows them.
     * This is the pace at which frames are drawn, not a measurement of what reached the glass.
     */
    @Volatile var frameMs = 0f
        private set

    /** System.nanoTime() of the last frame that counted for [frameMs] (0 = none yet). */
    @Volatile var lastPacedNs = 0L
        private set
    @Volatile var triangles = 0
        private set
    @Volatile var frameCount = 0L
        private set
    @Volatile var mapReady = false
        private set

    /** Debuggable builds: the average goes to logcat every [RING] frames. */
    var logFrames = false

    /** Refresh rate of the display, for telling back-to-back frames from pauses. */
    var refreshHz = 60f

    @Volatile private var firstRequestNs = 0L

    /** Any thread: a frame was asked for. */
    fun noteRequest() {
        if (firstRequestNs == 0L) firstRequestNs = System.nanoTime()
    }

    /** The decoded picture waiting to be uploaded by the next frame, where the context is current. */
    private val pendingMap = AtomicReference<Bitmap?>(null)

    private val frame = GlobeCamera.Frame()
    private var skyProg = 0
    private var globeProg = 0
    private var uSkyTan = 0
    private var uSkyDisc = 0
    private var uSkyCell = 0
    private var uMvp = 0
    private var uEye = 0
    private var uLight = 0
    private var uSea = 0
    private var uMapScale = 0
    private var uMap = 0
    private var vao = 0
    private var skyVao = 0
    private var texture = 0
    private var indexCount = 0
    private var maxAniso = 0f
    private var ready = false

    private val ring = FloatArray(RING)
    private var ringN = 0
    private var ringI = 0
    private var ringSum = 0.0
    private var lastFrameNs = 0L
    private var sinceLog = 0
    private var run = 0

    override fun onSurfaceCreated(gl: GL10?, config: EGLConfig?) {
        mapReady = false
        ready = false
        // a picture decoded for the context that is gone: create() asks for it again
        pendingMap.getAndSet(null)?.recycle()
        try {
            create()
            ready = true
        } catch (t: Throwable) {
            // nothing can be drawn: the screen says so and closes instead of staying dark
            Log.e(TAG, "globe: GL setup failed", t)
            host.onFailed()
        }
    }

    private fun create() {
        skyProg = program(SKY_VS, SKY_FS)
        globeProg = program(GLOBE_VS, GLOBE_FS)
        uSkyTan = GLES30.glGetUniformLocation(skyProg, "uTan")
        uSkyDisc = GLES30.glGetUniformLocation(skyProg, "uDisc")
        uSkyCell = GLES30.glGetUniformLocation(skyProg, "uCell")
        uMvp = GLES30.glGetUniformLocation(globeProg, "uMvp")
        uEye = GLES30.glGetUniformLocation(globeProg, "uEye")
        uLight = GLES30.glGetUniformLocation(globeProg, "uLight")
        uSea = GLES30.glGetUniformLocation(globeProg, "uSea")
        uMapScale = GLES30.glGetUniformLocation(globeProg, "uMapScale")
        uMap = GLES30.glGetUniformLocation(globeProg, "uMap")

        val mesh = GlobeMesh.geodesic(SUBDIVISION)
        indexCount = mesh.indices.size
        triangles = mesh.triangleCount
        val ids = IntArray(2)
        GLES30.glGenVertexArrays(2, ids, 0)
        vao = ids[0]
        skyVao = ids[1]
        GLES30.glGenBuffers(2, ids, 0)
        GLES30.glBindVertexArray(vao)
        GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, ids[0])
        val vb = ByteBuffer.allocateDirect(mesh.positions.size * 4).order(ByteOrder.nativeOrder()).asFloatBuffer()
        vb.put(mesh.positions).position(0)
        GLES30.glBufferData(GLES30.GL_ARRAY_BUFFER, mesh.positions.size * 4, vb, GLES30.GL_STATIC_DRAW)
        GLES30.glEnableVertexAttribArray(0)
        GLES30.glVertexAttribPointer(0, 3, GLES30.GL_FLOAT, false, 12, 0)
        GLES30.glBindBuffer(GLES30.GL_ELEMENT_ARRAY_BUFFER, ids[1])
        val ib = ByteBuffer.allocateDirect(mesh.indices.size * 2).order(ByteOrder.nativeOrder()).asShortBuffer()
        ib.put(mesh.indices).position(0)
        GLES30.glBufferData(GLES30.GL_ELEMENT_ARRAY_BUFFER, mesh.indices.size * 2, ib, GLES30.GL_STATIC_DRAW)
        GLES30.glBindVertexArray(0)

        // until the picture arrives the whole globe is sea
        GLES30.glGenTextures(1, ids, 0)
        texture = ids[0]
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, texture)
        val px = ByteBuffer.allocateDirect(4)
        px.put((map.sea[0] * 255f + 0.5f).toInt().toByte()).put((map.sea[1] * 255f + 0.5f).toInt().toByte())
            .put((map.sea[2] * 255f + 0.5f).toInt().toByte()).put(0xFF.toByte()).position(0)
        GLES30.glTexImage2D(GLES30.GL_TEXTURE_2D, 0, GLES30.GL_RGBA, 1, 1, 0, GLES30.GL_RGBA, GLES30.GL_UNSIGNED_BYTE, px)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MIN_FILTER, GLES30.GL_LINEAR)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MAG_FILTER, GLES30.GL_LINEAR)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_S, GLES30.GL_CLAMP_TO_EDGE)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_T, GLES30.GL_CLAMP_TO_EDGE)

        val ext = GLES30.glGetString(GLES30.GL_EXTENSIONS) ?: ""
        maxAniso = 0f
        if (ext.contains("GL_EXT_texture_filter_anisotropic")) {
            val f = FloatArray(1)
            GLES30.glGetFloatv(GL_MAX_TEXTURE_MAX_ANISOTROPY_EXT, f, 0)
            maxAniso = f[0]
        }
        val maxTex = IntArray(1)
        GLES30.glGetIntegerv(GLES30.GL_MAX_TEXTURE_SIZE, maxTex, 0)
        Log.i(TAG, "globe: ${mesh.triangleCount} triangles, ${mesh.vertexCount} vertices, max texture ${maxTex[0]}, aniso $maxAniso, " +
            "${GLES30.glGetString(GLES30.GL_RENDERER)}")

        GLES30.glEnable(GLES30.GL_CULL_FACE)
        GLES30.glCullFace(GLES30.GL_BACK)
        GLES30.glFrontFace(GLES30.GL_CCW)
        GLES30.glDisable(GLES30.GL_BLEND)
        GLES30.glClearColor(0.02f, 0.03f, 0.06f, 1f)
        lastFrameNs = 0L
        host.loadMap(maxTex[0].coerceAtMost(4096))
    }

    /**
     * Any thread. Takes the picture over (and recycles it). It is uploaded by the next frame and not
     * from an event queued to the GL thread: queued events also run while the surface is away and no
     * context is current, where the upload would do nothing and still look done.
     */
    fun offerMap(bitmap: Bitmap) {
        pendingMap.getAndSet(bitmap)?.recycle()
        host.requestRender()
    }

    /** Any thread: the screen is closing, a picture that was never uploaded is given back. */
    fun dropPendingMap() {
        pendingMap.getAndSet(null)?.recycle()
    }

    /** GL thread, context current (called from [onDrawFrame] only). */
    private fun uploadMap(bitmap: Bitmap) {
        while (GLES30.glGetError() != GLES30.GL_NO_ERROR) {
            // errors of earlier calls are not this upload's
        }
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, texture)
        GLUtils.texImage2D(GLES30.GL_TEXTURE_2D, 0, bitmap, 0)
        GLES30.glGenerateMipmap(GLES30.GL_TEXTURE_2D)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MIN_FILTER, GLES30.GL_LINEAR_MIPMAP_LINEAR)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MAG_FILTER, GLES30.GL_LINEAR)
        if (maxAniso > 1f) {
            GLES30.glTexParameterf(GLES30.GL_TEXTURE_2D, GL_TEXTURE_MAX_ANISOTROPY_EXT, maxAniso.coerceAtMost(4f))
        }
        val err = GLES30.glGetError()
        Log.i(TAG, "globe map: ${bitmap.width}x${bitmap.height} uploaded, gl error $err")
        bitmap.recycle()
        mapReady = err == GLES30.GL_NO_ERROR
        if (!mapReady) host.onFailed()
    }

    override fun onSurfaceChanged(gl: GL10?, width: Int, height: Int) {
        GLES30.glViewport(0, 0, width, height)
        camera.setViewport(width, height)
    }

    override fun onDrawFrame(gl: GL10?) {
        val now = System.nanoTime()
        val asked = firstRequestNs
        firstRequestNs = 0L
        val ms = (now - lastFrameNs) / 1e6f
        // asked for within a frame and a half of the previous one: drawn back to back
        val backToBack = lastFrameNs != 0L && asked != 0L && (asked - lastFrameNs) / 1e6f < 1500f / refreshHz && ms < PAUSE_MS
        run = if (backToBack) run + 1 else 0
        if (run > SETTLE) {
            if (ringN == RING) ringSum -= ring[ringI] else ringN++
            ring[ringI] = ms
            ringSum += ms
            ringI = (ringI + 1) % RING
            frameMs = (ringSum / ringN).toFloat()
            lastPacedNs = now
            if (logFrames && ++sinceLog >= RING) {
                sinceLog = 0
                var worst = 0f
                for (i in 0 until ringN) if (ring[i] > worst) worst = ring[i]
                Log.i(TAG, "globe frames: avg %.2f ms, worst %.2f ms over %d, %d triangles, span %.0f km".format(
                    frameMs, worst, ringN, triangles, camera.spanKm()))
            }
        }
        lastFrameNs = now
        frameCount++

        val moving = camera.advance(now)
        camera.frame(frame)

        GLES30.glClear(GLES30.GL_COLOR_BUFFER_BIT or GLES30.GL_DEPTH_BUFFER_BIT)
        if (!ready) {
            pendingMap.getAndSet(null)?.recycle()
            return
        }
        pendingMap.getAndSet(null)?.let { uploadMap(it) }
        if (frame.discTan < hypot(frame.tanX, frame.tanY)) {
            GLES30.glDisable(GLES30.GL_DEPTH_TEST)
            GLES30.glDepthMask(false)
            GLES30.glUseProgram(skyProg)
            GLES30.glUniform2f(uSkyTan, frame.tanX, frame.tanY)
            GLES30.glUniform1f(uSkyDisc, frame.discTan)
            GLES30.glUniform1f(uSkyCell, 46f * density)
            GLES30.glBindVertexArray(skyVao)
            GLES30.glDrawArrays(GLES30.GL_TRIANGLES, 0, 3)
            GLES30.glDepthMask(true)
        }
        GLES30.glEnable(GLES30.GL_DEPTH_TEST)
        GLES30.glUseProgram(globeProg)
        GLES30.glUniformMatrix4fv(uMvp, 1, false, frame.mvp, 0)
        GLES30.glUniform3f(uEye, frame.eye[0], frame.eye[1], frame.eye[2])
        GLES30.glUniform3f(uLight, frame.light[0], frame.light[1], frame.light[2])
        GLES30.glUniform3f(uSea, map.sea[0], map.sea[1], map.sea[2])
        GLES30.glUniform2f(uMapScale, (map.radiusKm / map.widthKm).toFloat(), (map.radiusKm / map.heightKm).toFloat())
        GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, texture)
        GLES30.glUniform1i(uMap, 0)
        GLES30.glBindVertexArray(vao)
        GLES30.glDrawElements(GLES30.GL_TRIANGLES, indexCount, GLES30.GL_UNSIGNED_SHORT, 0)
        GLES30.glBindVertexArray(0)

        if (moving) {
            noteRequest()
            host.requestRender()
        }
    }

    private fun program(vs: String, fs: String): Int {
        val p = GLES30.glCreateProgram()
        val v = shader(GLES30.GL_VERTEX_SHADER, vs)
        val f = shader(GLES30.GL_FRAGMENT_SHADER, fs)
        GLES30.glAttachShader(p, v)
        GLES30.glAttachShader(p, f)
        GLES30.glBindAttribLocation(p, 0, "aPos")
        GLES30.glLinkProgram(p)
        val ok = IntArray(1)
        GLES30.glGetProgramiv(p, GLES30.GL_LINK_STATUS, ok, 0)
        if (ok[0] == 0) {
            val log = GLES30.glGetProgramInfoLog(p)
            throw IllegalStateException("globe program: $log")
        }
        GLES30.glDeleteShader(v)
        GLES30.glDeleteShader(f)
        return p
    }

    private fun shader(type: Int, src: String): Int {
        val s = GLES30.glCreateShader(type)
        GLES30.glShaderSource(s, src)
        GLES30.glCompileShader(s)
        val ok = IntArray(1)
        GLES30.glGetShaderiv(s, GLES30.GL_COMPILE_STATUS, ok, 0)
        if (ok[0] == 0) {
            val log = GLES30.glGetShaderInfoLog(s)
            throw IllegalStateException("globe shader: $log")
        }
        return s
    }

    companion object {
        const val TAG = "SkiInUniverse"

        /** Cuts per edge of the icosahedron: 20 x 30 x 30 = 18,000 triangles. */
        const val SUBDIVISION = 30
        const val RING = 120

        /** Frames at the start of a run that are left out of [frameMs]. */
        const val SETTLE = 4

        /** A gap longer than this is the surface coming back from a pause, not a frame. */
        const val PAUSE_MS = 1000f

        private const val GL_TEXTURE_MAX_ANISOTROPY_EXT = 0x84FE
        private const val GL_MAX_TEXTURE_MAX_ANISOTROPY_EXT = 0x84FF

        private const val SKY_VS = """#version 300 es
uniform vec2 uTan;
out vec2 vTan;
void main() {
    vec2 p = vec2(gl_VertexID == 1 ? 3.0 : -1.0, gl_VertexID == 2 ? 3.0 : -1.0);
    vTan = p * uTan;
    gl_Position = vec4(p, 0.0, 1.0);
}
"""

        // r = distance from the centre of the disc in disc radii: 1 on the rim of the globe
        private const val SKY_FS = """#version 300 es
precision highp float;
uniform float uDisc;
uniform float uCell;
in vec2 vTan;
out vec4 o;
void main() {
    float r = length(vTan) / uDisc;
    vec3 col = mix(vec3(0.030, 0.050, 0.100), vec3(0.008, 0.012, 0.028), clamp((r - 1.0) * 0.9, 0.0, 1.0));
    vec2 g = gl_FragCoord.xy / uCell;
    vec2 id = floor(g);
    float h = fract(sin(dot(id, vec2(127.1, 311.7))) * 43758.5453);
    vec2 p = vec2(fract(h * 13.7), fract(h * 71.3)) * 0.8 + 0.1;
    float d = length(fract(g) - p) * uCell;
    float star = step(0.55, h) * smoothstep(uCell * 0.035, 0.0, d) * (0.25 + 0.75 * fract(h * 7.1));
    col += vec3(0.80, 0.88, 1.0) * star * smoothstep(1.02, 1.25, r);
    float out1 = max(r - 1.0, 0.0);
    float glow = 0.62 * exp(-out1 * 16.0) + 0.16 * exp(-out1 * 3.5);
    col += vec3(0.38, 0.60, 0.95) * glow;
    o = vec4(col, 1.0);
}
"""

        private const val GLOBE_VS = """#version 300 es
uniform mat4 uMvp;
in vec3 aPos;
out highp vec3 vPos;
void main() {
    vPos = aPos;
    gl_Position = uMvp * vec4(aPos, 1.0);
}
"""

        // n = direction of the pixel on the sphere. +Z is the map centre, X east, Y north.
        // az = the map plane in radians of arc: the angle from +Z, laid out along the bearing.
        private const val GLOBE_FS = """#version 300 es
precision highp float;
uniform sampler2D uMap;
uniform vec2 uMapScale;
uniform vec3 uSea;
uniform vec3 uEye;
uniform vec3 uLight;
in highp vec3 vPos;
out vec4 o;
void main() {
    vec3 n = normalize(vPos);
    float s = length(n.xy);
    float c = atan(s, n.z);
    vec2 az = n.xy * (s > 1e-5 ? c / s : 1.0);
    vec2 uv = vec2(0.5 + az.x * uMapScale.x, 0.5 - az.y * uMapScale.y);
    vec2 e = min(uv, 1.0 - uv);
    float inside = smoothstep(0.0, 0.004, min(e.x, e.y));
    vec3 tex = texture(uMap, uv).rgb;
    vec3 col = mix(uSea, tex, inside);
    // the grid on the sea: 15 degree cells, lines about a pixel and a half wide whatever the zoom.
    // The longitude is taken twice, half a turn apart, so that its width in pixels can be read where
    // atan() does not wrap; towards the poles the meridians crowd together and fade out.
    float glat = asin(clamp(n.y, -1.0, 1.0));
    float glonA = atan(n.x, n.z);
    float glonB = atan(-n.x, -n.z);
    float wLon = min(fwidth(glonA), fwidth(glonB));
    float wLat = fwidth(glat);
    const float CELL = 0.2617993878;
    float dLon = abs(fract(glonA / CELL + 0.5) - 0.5) * CELL;
    float dLat = abs(fract(glat / CELL + 0.5) - 0.5) * CELL;
    float cosLat = sqrt(max(1.0 - n.y * n.y, 0.0));
    float meridian = (1.0 - smoothstep(0.6 * wLon, 1.4 * wLon, dLon)) * smoothstep(0.10, 0.30, cosLat);
    float parallel = (1.0 - smoothstep(0.6 * wLat, 1.4 * wLat, dLat)) * step(abs(glat), 1.40);
    vec3 fromSea = tex - uSea;
    float sea = mix(1.0, 1.0 - smoothstep(0.03, 0.12, length(fromSea)), inside);
    col = mix(col, vec3(0.62, 0.80, 1.0), 0.30 * sea * max(meridian, parallel));
    float diffuse = max(dot(n, uLight), 0.0);
    col *= 0.80 + 0.22 * diffuse;
    float facing = max(dot(n, normalize(uEye - n)), 0.0);
    float rim = 1.0 - facing;
    col = mix(col, vec3(0.62, 0.80, 1.0), rim * rim * rim * 0.55);
    o = vec4(col, 1.0);
}
"""
    }
}
