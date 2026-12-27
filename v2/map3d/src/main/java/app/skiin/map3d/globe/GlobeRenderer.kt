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
 * Close up, the one picture of the Earth (4096 x 2048) is soft: from [GlobeLook.DETAIL_FROM_ZOOM] on the shader
 * draws the coasts crisp again and adds made-up relief to the land (never to the sea or a border), from a small
 * noise texture made here at start ([GlobeNoise]), so the close look is sharp without a bigger picture.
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
    private var noiseTex = 0
    private var picW = 1
    private var picH = 1
    private var uMvp = -1
    private var uLight = -1
    private var uOut = -1
    private var uPic = -1
    private var uTan = -1
    private var uNoise = -1
    private var uDetail = -1
    private var uPicSize = -1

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
        uNoise = GLES30.glGetUniformLocation(ballProg, "uNoise")
        uDetail = GLES30.glGetUniformLocation(ballProg, "uDetail")
        uPicSize = GLES30.glGetUniformLocation(ballProg, "uPicSize")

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
            noiseTex = uploadNoise()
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
        picW = bmp.width
        picH = bmp.height
        if (bmp !== picture) bmp.recycle()
        GLES30.glGenerateMipmap(GLES30.GL_TEXTURE_2D)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MIN_FILTER, GLES30.GL_LINEAR_MIPMAP_LINEAR)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MAG_FILTER, GLES30.GL_LINEAR)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_S, GLES30.GL_REPEAT)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_T, GLES30.GL_CLAMP_TO_EDGE)
        return ids[0]
    }

    /** The relief noise as a small single-channel 3D texture that repeats every way, mipmapped so it fades out far off. */
    private fun uploadNoise(): Int {
        val ids = IntArray(1)
        GLES30.glGenTextures(1, ids, 0)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_3D, ids[0])
        val bytes = GlobeNoise.bytes()
        val buf = java.nio.ByteBuffer.allocateDirect(bytes.size).put(bytes)
        buf.position(0)
        val n = GlobeNoise.SIZE
        GLES30.glPixelStorei(GLES30.GL_UNPACK_ALIGNMENT, 1)
        GLES30.glTexImage3D(GLES30.GL_TEXTURE_3D, 0, GLES30.GL_R8, n, n, n, 0, GLES30.GL_RED, GLES30.GL_UNSIGNED_BYTE, buf)
        GLES30.glGenerateMipmap(GLES30.GL_TEXTURE_3D)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_3D, GLES30.GL_TEXTURE_MIN_FILTER, GLES30.GL_LINEAR_MIPMAP_LINEAR)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_3D, GLES30.GL_TEXTURE_MAG_FILTER, GLES30.GL_LINEAR)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_3D, GLES30.GL_TEXTURE_WRAP_S, GLES30.GL_REPEAT)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_3D, GLES30.GL_TEXTURE_WRAP_T, GLES30.GL_REPEAT)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_3D, GLES30.GL_TEXTURE_WRAP_R, GLES30.GL_REPEAT)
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
        GLES30.glActiveTexture(GLES30.GL_TEXTURE1)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_3D, noiseTex)
        GLES30.glUniform1i(uNoise, 1)
        GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
        GLES30.glUniform1f(uDetail, GlobeLook.detail(cam.zoom))
        GLES30.glUniform2f(uPicSize, picW.toFloat(), picH.toFloat())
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

    /**
     * The close-up detail fades in between these zooms: at 6 a texel of the picture is about 6 pixels on a phone,
     * where its softness starts to show; from 24 (about 22 pixels a texel) it is all there.
     */
    const val DETAIL_FROM_ZOOM = 6.0
    const val DETAIL_FULL_ZOOM = 24.0

    /**
     * The picture's sea is blue over green, its land is not: blue minus green from [SEA_LO] (land) to [SEA_HI] (sea).
     * [COAST_LO]..[COAST_HI] is the wider range a texel blended of both falls in, which marks the coast.
     */
    const val SEA_LO = 0.03f
    const val SEA_HI = 0.08f
    const val COAST_LO = -0.11f
    const val COAST_HI = 0.09f
    /** The coast: how far either side the pure land and sea colours are read, in texels, and how much the relief bends it. */
    const val COAST_REACH = 2.5f
    const val COAST_WIGGLE = 0.8f
    /**
     * The picture's borders are soft dark bands about two texels wide: land darker than the land [BAND_REACH] texels
     * round it by [BAND_LO]..[BAND_HI] in luminance. The relief keeps off them, so a border is never broken up.
     */
    const val BAND_REACH = 1.5f
    const val BAND_LO = 0.012f
    const val BAND_HI = 0.03f
    /**
     * The noise is read at two scales, in noise cubes per Earth radius. A cube is [GlobeNoise.SIZE] texels, so at
     * the fine scale a texel is about 500 m: a few pixels at the closest look, where a texel of the picture is 60.
     */
    const val NOISE_COARSE = 27.0f
    const val NOISE_FINE = 197.0f
    /**
     * How much the relief brightens or darkens the land, and how much its slope towards the sun shades it (per
     * radian of the ball: the same hills look the same steepness at every zoom).
     */
    const val LAND_TONE = 0.08f
    const val LAND_RELIEF = 0.0003f

    /** The share of the close-up detail at [zoom]: 0 far off, 1 close. */
    fun detail(zoom: Double): Float {
        val t = ((zoom - DETAIL_FROM_ZOOM) / (DETAIL_FULL_ZOOM - DETAIL_FROM_ZOOM)).coerceIn(0.0, 1.0)
        return (t * t * (3 - 2 * t)).toFloat()
    }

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

    /**
     * The painted Earth in sunlight, and the air towards the rim where it is seen edge-on. Close up ([uDetail] above
     * 0) the coast is drawn crisp and the land gets relief; the sea and the borders get no noise.
     */
    val BALL_FS = HEAD + """
in vec2 vUv;
in vec3 vN;
uniform sampler2D uPic;
uniform highp sampler3D uNoise;
uniform vec3 uLight;
uniform vec3 uOut;
uniform float uDetail;
uniform vec2 uPicSize;
out vec4 o;

float seaOf(vec3 c) { return smoothstep(${GlobeLook.glsl(GlobeLook.SEA_LO)}, ${GlobeLook.glsl(GlobeLook.SEA_HI)}, c.b - c.g); }
float coastOf(vec3 c) { return smoothstep(${GlobeLook.glsl(GlobeLook.COAST_LO)}, ${GlobeLook.glsl(GlobeLook.COAST_HI)}, c.b - c.g); }
float lum(vec3 c) { return dot(c, vec3(0.3, 0.59, 0.11)); }
vec3 pic(vec2 uv) { return textureLod(uPic, uv, 0.0).rgb; }

// made-up relief, about -0.75..0.75: the noise cube read at the point of the ball, at two scales
float relief(vec3 n) {
  return texture(uNoise, n * ${GlobeLook.glsl(GlobeLook.NOISE_COARSE)}).r
    + 0.5 * texture(uNoise, n * ${GlobeLook.glsl(GlobeLook.NOISE_FINE)} + 0.37).r - 0.75;
}

vec3 detail(vec3 col, vec3 n) {
  float h = relief(n);
  float px = length(fwidth(n));   // radians of the ball per pixel
  float slope = (dFdx(h) - dFdy(h)) / max(px, 1e-7);
  vec2 t = 1.0 / uPicSize;
  vec2 tp = fwidth(vUv) * uPicSize;
  float tpp = max(tp.x, tp.y);    // texels of the picture per pixel
  vec3 out0 = col;

  // the coast: a texel blended of land and sea is split again, crisp, between the land and the sea read a little
  // way off either side, at a line bent by the relief; towards either end of the blend it goes back to the picture
  float m = seaOf(col);
  float c0 = coastOf(col);
  if (c0 > 0.005 && c0 < 0.995) {
    vec2 g = vec2(coastOf(pic(vUv + vec2(t.x, 0.0))) - coastOf(pic(vUv - vec2(t.x, 0.0))),
                  coastOf(pic(vUv + vec2(0.0, t.y))) - coastOf(pic(vUv - vec2(0.0, t.y))));
    float gl = length(g);
    if (gl > 0.02) {
      vec2 dir = g / gl;
      vec3 seaCol = pic(vUv + dir * t * ${GlobeLook.glsl(GlobeLook.COAST_REACH)});
      vec3 landCol = pic(vUv - dir * t * ${GlobeLook.glsl(GlobeLook.COAST_REACH)});
      if (seaOf(seaCol) > 0.5 && seaOf(landCol) < 0.5) {
        vec3 span = seaCol - landCol;
        float a = clamp(dot(col - landCol, span) / max(dot(span, span), 1e-4), 0.0, 1.0);
        float w = max(0.6 * tpp, 0.002);
        float edge = smoothstep(0.5 - w, 0.5 + w, a + h * ${GlobeLook.glsl(GlobeLook.COAST_WIGGLE)} * (1.0 - abs(a * 2.0 - 1.0)));
        vec3 landSide = mix(landCol, col, 1.0 - smoothstep(0.0, 0.5, a));
        vec3 seaSide = mix(seaCol, col, smoothstep(0.5, 1.0, a));
        out0 = mix(landSide, seaSide, edge);
        m = edge;
      }
    }
  }

  // the picture's borders: the relief keeps off a soft band darker than the land round it (open sea skips this)
  float band = 0.0;
  if (m < 0.99) {
    float r = ${GlobeLook.glsl(GlobeLook.BAND_REACH)};
    float round4 = 0.25 * (lum(pic(vUv + vec2(t.x * r, 0.0))) + lum(pic(vUv - vec2(t.x * r, 0.0)))
                         + lum(pic(vUv + vec2(0.0, t.y * r))) + lum(pic(vUv - vec2(0.0, t.y * r))));
    band = smoothstep(${GlobeLook.glsl(GlobeLook.BAND_LO)}, ${GlobeLook.glsl(GlobeLook.BAND_HI)}, round4 - lum(col));
  }

  // the land, never the sea or a border: brighter and darker patches, and their slopes lit from the upper left
  float shade = 1.0 + ${GlobeLook.glsl(GlobeLook.LAND_TONE)} * h + ${GlobeLook.glsl(GlobeLook.LAND_RELIEF)} * slope;
  out0 = mix(out0, out0 * shade, (1.0 - m) * (1.0 - band));
  return mix(col, out0, uDetail);
}

void main() {
  vec3 n = normalize(vN);
  vec3 col = texture(uPic, vUv).rgb;
  if (uDetail > 0.0) col = detail(col, n);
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
