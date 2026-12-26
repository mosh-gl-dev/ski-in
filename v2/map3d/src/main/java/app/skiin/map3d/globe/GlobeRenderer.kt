package app.skiin.map3d.globe

import android.graphics.Bitmap
import android.opengl.GLES30
import android.opengl.GLSurfaceView
import android.opengl.GLUtils
import android.util.Log
import app.skiin.core.globe.GlobeCamera
import app.skiin.map3d.GlUtil
import javax.microedition.khronos.egl.EGLConfig
import javax.microedition.khronos.opengles.GL10
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Draws "הגלובוס": space with a halo of air round the Earth, the painted ball lit by a sun over the viewer's left
 * shoulder, and the air thickening towards its rim. Nothing on it is chosen or lit up: the sites are drawn over it
 * by the 2D layer, from [GlobeCamera.project]. Ported from the first app's region globe without the region map.
 *
 * Draws only when asked ([GLSurfaceView.RENDERMODE_WHEN_DIRTY]); every number of the look is in [GlobeLook].
 */
class GlobeRenderer(private val picture: Bitmap, private val cam: GlobeCamera) : GLSurfaceView.Renderer {

    /** Called on the GL thread when a program does not compile or link, or the picture cannot be uploaded. */
    @Volatile var onFailed: (() -> Unit)? = null

    private var failed = false
    private var ballProg = 0
    private var skyProg = 0
    private var ballVao = 0
    private var skyVao = 0
    private var indexCount = 0
    private var tex = 0
    private var uMvp = -1
    private var uLight = -1
    private var uOut = -1
    private var uPic = -1
    private var uTan = -1

    private val mvp = FloatArray(16)
    private val e = DoubleArray(3)
    private val n = DoubleArray(3)
    private val c = DoubleArray(3)

    override fun onSurfaceCreated(gl: GL10?, config: EGLConfig?) {
        // a new context: every GL object of the old one is gone, so everything is made again
        failed = false
        ballProg = GlUtil.program("globe ball", GlobeShaders.BALL_VS, GlobeShaders.BALL_FS)
        skyProg = GlUtil.program("globe sky", GlobeShaders.SKY_VS, GlobeShaders.SKY_FS)
        if (ballProg == 0 || skyProg == 0) {
            fail("a globe program failed", null)
            return
        }
        uMvp = GLES30.glGetUniformLocation(ballProg, "uMvp")
        uLight = GLES30.glGetUniformLocation(ballProg, "uLight")
        uOut = GLES30.glGetUniformLocation(ballProg, "uOut")
        uPic = GLES30.glGetUniformLocation(ballProg, "uPic")
        uTan = GLES30.glGetUniformLocation(skyProg, "uTan")

        val vertices = GlobeBall.vertices(GlobeLook.BALL_COLS, GlobeLook.BALL_ROWS)
        val indices = GlobeBall.indices(GlobeLook.BALL_COLS, GlobeLook.BALL_ROWS)
        indexCount = indices.size
        ballVao = GlUtil.newVertexArray()
        skyVao = GlUtil.newVertexArray()
        val vb = GlUtil.newBuffer()
        val ib = GlUtil.newBuffer()
        GLES30.glBindVertexArray(ballVao)
        GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, vb)
        GLES30.glBufferData(GLES30.GL_ARRAY_BUFFER, vertices.size * 4, GlUtil.floats(vertices), GLES30.GL_STATIC_DRAW)
        GLES30.glEnableVertexAttribArray(0)
        GLES30.glVertexAttribPointer(0, 3, GLES30.GL_FLOAT, false, GlobeBall.STRIDE_BYTES, 0)
        GLES30.glEnableVertexAttribArray(1)
        GLES30.glVertexAttribPointer(1, 2, GLES30.GL_FLOAT, false, GlobeBall.STRIDE_BYTES, 12)
        GLES30.glBindBuffer(GLES30.GL_ELEMENT_ARRAY_BUFFER, ib)
        GLES30.glBufferData(GLES30.GL_ELEMENT_ARRAY_BUFFER, indices.size * 2, GlUtil.shorts(indices), GLES30.GL_STATIC_DRAW)
        GLES30.glBindVertexArray(0)

        try {
            tex = uploadPicture()
        } catch (t: Throwable) {
            fail("the globe picture cannot be uploaded", t)
        }
    }

    /**
     * The picture as a mipmapped texture that repeats east-west. A phone whose textures are smaller than the
     * picture (ES 3.0 promises only 2,048) gets it scaled down rather than nothing.
     */
    private fun uploadPicture(): Int {
        val ids = IntArray(1)
        GLES30.glGenTextures(1, ids, 0)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, ids[0])
        val max = IntArray(1)
        GLES30.glGetIntegerv(GLES30.GL_MAX_TEXTURE_SIZE, max, 0)
        val fits = max[0] <= 0 || (picture.width <= max[0] && picture.height <= max[0])
        val bmp = if (fits) picture else {
            val s = max[0].toFloat() / maxOf(picture.width, picture.height)
            Bitmap.createScaledBitmap(picture, (picture.width * s).toInt().coerceAtLeast(1), (picture.height * s).toInt().coerceAtLeast(1), true)
        }
        GLUtils.texImage2D(GLES30.GL_TEXTURE_2D, 0, bmp, 0)
        if (bmp !== picture) bmp.recycle()
        GLES30.glGenerateMipmap(GLES30.GL_TEXTURE_2D)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MIN_FILTER, GLES30.GL_LINEAR_MIPMAP_LINEAR)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MAG_FILTER, GLES30.GL_LINEAR)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_S, GLES30.GL_REPEAT)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_T, GLES30.GL_CLAMP_TO_EDGE)
        return ids[0]
    }

    private fun fail(why: String, t: Throwable?) {
        Log.e(GlUtil.TAG, why, t)
        failed = true
        onFailed?.invoke()
    }

    override fun onSurfaceChanged(gl: GL10?, width: Int, height: Int) {
        GLES30.glViewport(0, 0, width, height)
        cam.w = width.coerceAtLeast(1)
        cam.h = height.coerceAtLeast(1)
    }

    override fun onDrawFrame(gl: GL10?) {
        val space = GlobeLook.SPACE
        GLES30.glClearColor(space[0], space[1], space[2], 1f)
        GLES30.glClear(GLES30.GL_COLOR_BUFFER_BIT)
        if (failed) return
        cam.frame(e, n, c)
        cam.mvp(mvp)
        val d = cam.dist

        // the sky: one triangle over the whole screen, the halo hugging the ball's outline
        GLES30.glDisable(GLES30.GL_DEPTH_TEST)
        GLES30.glDisable(GLES30.GL_CULL_FACE)
        GLES30.glUseProgram(skyProg)
        GLES30.glUniform3f(uTan, cam.tanX.toFloat(), cam.tanY.toFloat(), (1.0 / sqrt(d * d - 1.0)).toFloat())
        GLES30.glBindVertexArray(skyVao)
        GLES30.glDrawArrays(GLES30.GL_TRIANGLES, 0, 3)

        // the ball: convex, so dropping the far side is all the depth it needs
        GLES30.glEnable(GLES30.GL_CULL_FACE)
        GLES30.glCullFace(GLES30.GL_BACK)
        GLES30.glFrontFace(GLES30.GL_CCW)
        GLES30.glUseProgram(ballProg)
        GLES30.glUniformMatrix4fv(uMvp, 1, false, mvp, 0)
        // the sun over the left shoulder of whoever looks at the globe: towards the viewer, to the left, above
        val lx = c[0] * GlobeLook.SUN_OUT - e[0] * GlobeLook.SUN_LEFT + n[0] * GlobeLook.SUN_UP
        val ly = c[1] * GlobeLook.SUN_OUT - e[1] * GlobeLook.SUN_LEFT + n[1] * GlobeLook.SUN_UP
        val lz = c[2] * GlobeLook.SUN_OUT - e[2] * GlobeLook.SUN_LEFT + n[2] * GlobeLook.SUN_UP
        val ll = sqrt(lx * lx + ly * ly + lz * lz)
        GLES30.glUniform3f(uLight, (lx / ll).toFloat(), (ly / ll).toFloat(), (lz / ll).toFloat())
        GLES30.glUniform3f(uOut, c[0].toFloat(), c[1].toFloat(), c[2].toFloat())
        GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, tex)
        GLES30.glUniform1i(uPic, 0)
        GLES30.glBindVertexArray(ballVao)
        GLES30.glDrawElements(GLES30.GL_TRIANGLES, indexCount, GLES30.GL_UNSIGNED_SHORT, 0)
        GLES30.glBindVertexArray(0)
    }
}

/** Every number of the globe's look, once, by name. Numbers of drawing only: the behaviour is in core `GlobeRules`. */
internal object GlobeLook {
    /** The ball is cut into this many longitudes and latitudes; at most 255 x 127 (16-bit indices). */
    const val BALL_COLS = 128
    const val BALL_ROWS = 64
    /** MSAA samples asked for first (the rim of the ball is one long edge); without them the globe still draws. */
    const val MSAA_SAMPLES = 4
    /** The direction of the sun, in shares of: out of the screen, to the viewer's left, up the screen. */
    const val SUN_OUT = 0.72
    const val SUN_LEFT = 0.5
    const val SUN_UP = 0.48
    /** The ball's colour in full shade, and what the sun adds where it shines straight down. */
    const val SHADE = 0.50f
    const val SUN = 0.62f
    /** The air at the rim: its colour, how much of it at the very edge, and how fast it thins inwards (a power). */
    val AIR = floatArrayOf(0.45f, 0.70f, 1.0f)
    const val AIR_STRENGTH = 0.55f
    const val AIR_POWER = 3.0f
    /** Empty space, dark at the bottom of the screen and a little lighter at the top. */
    val SPACE = floatArrayOf(0.025f, 0.045f, 0.115f)
    val SPACE_TOP = floatArrayOf(0.05f, 0.09f, 0.22f)
    /** The halo of air round the ball in space: its colour, strength and how fast it fades out (per ball radius). */
    val HALO = floatArrayOf(0.32f, 0.60f, 1.0f)
    const val HALO_STRENGTH = 0.85f
    const val HALO_FADE = 9.0f
    /** Stars: cells across and up the screen, and the share of cells that hold one (as a threshold on a hash). */
    const val STAR_CELLS_X = 260.0f
    const val STAR_CELLS_Y = 520.0f
    const val STAR_THRESHOLD = 0.9982f

    fun glsl(v: Float): String = String.format(java.util.Locale.ROOT, "%.4f", v)
    fun glsl(v: FloatArray): String = v.joinToString(", ") { glsl(it) }
}

/**
 * The ball as a grid of latitudes and longitudes on the unit sphere (x towards lon 0, z north). The seam at
 * lon ±180 has its own column of vertices, so the picture's u runs 0..1 without wrapping back inside a triangle.
 * Plain maths: no Android.
 */
internal object GlobeBall {
    /** Position xyz and picture uv per vertex. */
    const val STRIDE_BYTES = 20

    fun vertices(cols: Int, rows: Int): FloatArray {
        val out = FloatArray((cols + 1) * (rows + 1) * 5)
        var k = 0
        for (j in 0..rows) for (i in 0..cols) {
            val u = i / cols.toFloat()
            val v = j / rows.toFloat()
            val lo = (u * 2.0 - 1.0) * Math.PI
            val la = (0.5 - v) * Math.PI
            out[k++] = (cos(la) * cos(lo)).toFloat()
            out[k++] = (cos(la) * sin(lo)).toFloat()
            out[k++] = sin(la).toFloat()
            out[k++] = u
            out[k++] = v
        }
        return out
    }

    /** Two triangles per cell, counter-clockwise seen from outside the ball. */
    fun indices(cols: Int, rows: Int): ShortArray {
        val out = ShortArray(cols * rows * 6)
        var k = 0
        for (j in 0 until rows) for (i in 0 until cols) {
            val a = j * (cols + 1) + i
            val b = a + 1
            val c = a + cols + 1
            val d = c + 1
            out[k++] = a.toShort(); out[k++] = c.toShort(); out[k++] = b.toShort()
            out[k++] = b.toShort(); out[k++] = c.toShort(); out[k++] = d.toShort()
        }
        return out
    }
}

/** The GLSL ES 3.00 programs of the globe, as text: free of Android, so a WebGL2 browser can compile the same sources. */
internal object GlobeShaders {
    private const val HEAD = "#version 300 es\nprecision highp float;\n"

    val BALL_VS = """#version 300 es
layout(location=0) in vec3 aPos;
layout(location=1) in vec2 aUv;
uniform mat4 uMvp;
out vec2 vUv;
out vec3 vN;
void main() {
  vUv = aUv;
  vN = aPos;
  gl_Position = uMvp * vec4(aPos, 1.0);
}
"""

    /** The painted Earth in sunlight, and the air towards the rim where it is seen edge-on. */
    val BALL_FS = HEAD + """
in vec2 vUv;
in vec3 vN;
uniform sampler2D uPic;
uniform vec3 uLight;
uniform vec3 uOut;
out vec4 o;
void main() {
  vec3 n = normalize(vN);
  vec3 col = texture(uPic, vUv).rgb;
  float dif = max(dot(n, uLight), 0.0);
  float face = max(dot(n, uOut), 0.0);
  col *= ${GlobeLook.glsl(GlobeLook.SHADE)} + ${GlobeLook.glsl(GlobeLook.SUN)} * dif;
  col = mix(col, vec3(${GlobeLook.glsl(GlobeLook.AIR)}), ${GlobeLook.glsl(GlobeLook.AIR_STRENGTH)} * pow(1.0 - face, ${GlobeLook.glsl(GlobeLook.AIR_POWER)}));
  o = vec4(col, 1.0);
}
"""

    /** One triangle that covers the screen; vNdc is the screen position in -1..1. */
    val SKY_VS = """#version 300 es
out vec2 vNdc;
void main() {
  vec2 p = vec2(gl_VertexID == 1 ? 3.0 : -1.0, gl_VertexID == 2 ? 3.0 : -1.0);
  vNdc = p;
  gl_Position = vec4(p, 0.0, 1.0);
}
"""

    /**
     * Space with the halo. uTan is the tangent of half the view across and up, and the tangent of the angle the
     * ball's radius takes from the eye: r below is the distance from the centre of the screen in ball radii.
     */
    val SKY_FS = HEAD + """
in vec2 vNdc;
uniform vec3 uTan;
out vec4 o;
void main() {
  vec2 p = vNdc * uTan.xy;
  float r = length(p) / uTan.z;
  float halo = exp(-max(r - 1.0, 0.0) * ${GlobeLook.glsl(GlobeLook.HALO_FADE)});
  vec3 space = mix(vec3(${GlobeLook.glsl(GlobeLook.SPACE)}), vec3(${GlobeLook.glsl(GlobeLook.SPACE_TOP)}), vNdc.y * 0.5 + 0.5);
  vec3 c = mix(space, vec3(${GlobeLook.glsl(GlobeLook.HALO)}), halo * ${GlobeLook.glsl(GlobeLook.HALO_STRENGTH)});
  vec2 g = floor(vNdc * vec2(${GlobeLook.glsl(GlobeLook.STAR_CELLS_X)}, ${GlobeLook.glsl(GlobeLook.STAR_CELLS_Y)}));
  float h = fract(sin(dot(g, vec2(12.9898, 78.233))) * 43758.5453);
  c += vec3(step(${GlobeLook.glsl(GlobeLook.STAR_THRESHOLD)}, h) * (0.3 + 0.7 * fract(h * 917.0)) * (1.0 - halo));
  o = vec4(c, 1.0);
}
"""
}
