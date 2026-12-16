package app.skiin.nav

import android.opengl.GLES30
import android.util.Log
import app.skiin.planet.Planet
import app.skiin.planet.PlanetView
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.ceil
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sqrt

/**
 * The route on the mountain: a violet ribbon with a white edge that lies on the snow, with arrows
 * that run the way one goes; dashes along the cable of a lift, dots where one walks. Where a
 * mountain stands in front it shines through faintly, so that the way never just ends. What is
 * already behind the skier goes pale.
 *
 * [show] and [done] may be called from any thread, the rest belongs to the GL thread.
 */
internal class RouteGl(private val planet: Planet, private val dp: Float) {

    private class Mesh(val verts: ByteBuffer, val count: Int)

    @Volatile private var next: Mesh? = null
    @Volatile private var fresh = false
    /** Km of the route that are behind the skier. */
    @Volatile var done = 0f

    private var prog = 0
    private var vao = 0
    private var vbo = 0
    private var count = 0
    private var uMvp = 0; private var uEye = 0; private var uWide = 0; private var uPeriod = 0; private var uTime = 0; private var uDone = 0; private var uAlpha = 0; private var uR = 0

    fun show(route: SkiRoute?) {
        next = route?.let { build(it) }
        done = 0f
        fresh = true
    }

    /** Triangles, not a strip: a step never runs into the next one, each has a look of its own. */
    private fun build(r: SkiRoute): Mesh? {
        var segs = 0
        for (l in r.legs) segs += max(0, l.last - l.first)
        if (segs == 0) return null
        val b = ByteBuffer.allocateDirect(segs * 6 * BYTES).order(ByteOrder.nativeOrder())
        val sideA = FloatArray(3); val sideB = FloatArray(3)
        for (l in r.legs) {
            val kind = l.kind.ordinal.toFloat()
            for (i in l.first until l.last) {
                side(r, i, l.first, l.last, l.kind, sideA); side(r, i + 1, l.first, l.last, l.kind, sideB)
                fun put(k: Int, s: FloatArray, sign: Float) {
                    b.putFloat(r.pts[k * 3]).putFloat(r.pts[k * 3 + 1]).putFloat(r.pts[k * 3 + 2])
                    b.putFloat(s[0] * sign).putFloat(s[1] * sign).putFloat(s[2] * sign)
                    b.putFloat(sign).putFloat(r.cum[k]).putFloat(kind)
                }
                put(i, sideA, -1f); put(i, sideA, 1f); put(i + 1, sideB, -1f)
                put(i, sideA, 1f); put(i + 1, sideB, 1f); put(i + 1, sideB, -1f)
            }
        }
        b.position(0)
        return Mesh(b, segs * 6)
    }

    /** Across the way and along the slope, like the pistes of the planet. */
    private fun side(r: SkiRoute, i: Int, first: Int, last: Int, kind: LegKind, out: FloatArray) {
        val p = r.pts
        // the direction over a few metres: two points of a change may lie on one another
        var a = i; var b = i
        while (a > first && r.cum[i] - r.cum[a] < 0.006f) a--
        while (b < last && r.cum[b] - r.cum[i] < 0.006f) b++
        val dx = p[b * 3] - p[a * 3]; val dy = p[b * 3 + 1] - p[a * 3 + 1]; val dz = p[b * 3 + 2] - p[a * 3 + 2]
        val o = i * 3
        val l = sqrt(p[o] * p[o] + p[o + 1] * p[o + 1] + p[o + 2] * p[o + 2])
        var nx = p[o] / l; var ny = p[o + 1] / l; var nz = p[o + 2] / l
        if (kind != LegKind.LIFT) {
            val v = planet.nearestVertex(nx, ny, nz) * Planet.VERT_BYTES + 12
            nx = planet.verts.get(v) / 127f; ny = planet.verts.get(v + 1) / 127f; nz = planet.verts.get(v + 2) / 127f
        }
        out[0] = dy * nz - dz * ny; out[1] = dz * nx - dx * nz; out[2] = dx * ny - dy * nx
        val k = sqrt(out[0] * out[0] + out[1] * out[1] + out[2] * out[2])
        for (q in 0..2) out[q] = if (k > 1e-9f) out[q] / k else 0f
    }

    fun onSurfaceCreated() {
        vao = 0; count = 0
        try {
            prog = program()
            uMvp = GLES30.glGetUniformLocation(prog, "uMvp"); uEye = GLES30.glGetUniformLocation(prog, "uEye"); uWide = GLES30.glGetUniformLocation(prog, "uWide")
            uPeriod = GLES30.glGetUniformLocation(prog, "uPeriod"); uTime = GLES30.glGetUniformLocation(prog, "uTime"); uDone = GLES30.glGetUniformLocation(prog, "uDone")
            uAlpha = GLES30.glGetUniformLocation(prog, "uAlpha"); uR = GLES30.glGetUniformLocation(prog, "uR")
            val one = IntArray(1)
            GLES30.glGenVertexArrays(1, one, 0); vao = one[0]
            GLES30.glGenBuffers(1, one, 0); vbo = one[0]
            GLES30.glBindVertexArray(vao)
            GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, vbo)
            GLES30.glEnableVertexAttribArray(0); GLES30.glVertexAttribPointer(0, 3, GLES30.GL_FLOAT, false, BYTES, 0)
            GLES30.glEnableVertexAttribArray(1); GLES30.glVertexAttribPointer(1, 3, GLES30.GL_FLOAT, false, BYTES, 12)
            GLES30.glEnableVertexAttribArray(2); GLES30.glVertexAttribPointer(2, 3, GLES30.GL_FLOAT, false, BYTES, 24)
            GLES30.glBindVertexArray(0)
            fresh = true
        } catch (t: Throwable) {
            // the map works without it
            Log.e(TAG, "cannot set the route up", t)
            vao = 0
        }
    }

    /**
     * After the ground and the pistes, before anything that stands on them. [liftKm] = how high the
     * pistes float over the ground at this zoom. Leaves blending off and the depth buffer as usual.
     */
    fun draw(v: PlanetView, liftKm: Float, time: Float) {
        if (vao == 0) return
        if (fresh) {
            fresh = false
            val m = next
            count = m?.count ?: 0
            if (m != null) {
                GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, vbo)
                m.verts.position(0)
                GLES30.glBufferData(GLES30.GL_ARRAY_BUFFER, m.verts.capacity(), m.verts, GLES30.GL_DYNAMIC_DRAW)
            }
        }
        if (count == 0) return
        GLES30.glUseProgram(prog)
        GLES30.glUniformMatrix4fv(uMvp, 1, false, v.mvp, 0)
        GLES30.glUniform3fv(uEye, 1, v.eye, 0)
        GLES30.glUniform2f(uWide, max(0.0045f, 2.7f * dp * v.kmPerPx), liftKm * 1.35f)
        // the arrows keep about the same size on the screen; their spacing jumps by halves, so it does not crawl while zooming
        val want = 24f * dp * v.kmPerPx
        val period = 2.0.pow(ceil(ln(want.toDouble()) / ln(2.0))).toFloat()
        GLES30.glUniform1f(uPeriod, period)
        GLES30.glUniform1f(uTime, (time * 0.8f) % 1024f)
        GLES30.glUniform1f(uDone, done)
        GLES30.glUniform1f(uR, planet.radiusKm)
        GLES30.glBindVertexArray(vao)
        GLES30.glDisable(GLES30.GL_CULL_FACE)
        GLES30.glEnable(GLES30.GL_DEPTH_TEST)
        GLES30.glEnable(GLES30.GL_BLEND); GLES30.glBlendFunc(GLES30.GL_SRC_ALPHA, GLES30.GL_ONE_MINUS_SRC_ALPHA)
        GLES30.glDepthMask(false)
        GLES30.glEnable(GLES30.GL_POLYGON_OFFSET_FILL); GLES30.glPolygonOffset(-4f, -14f)
        GLES30.glDepthFunc(GLES30.GL_GREATER)
        GLES30.glUniform1f(uAlpha, 0.3f)
        GLES30.glDrawArrays(GLES30.GL_TRIANGLES, 0, count)
        GLES30.glDepthFunc(GLES30.GL_LEQUAL)
        GLES30.glUniform1f(uAlpha, 1f)
        GLES30.glDrawArrays(GLES30.GL_TRIANGLES, 0, count)
        GLES30.glDisable(GLES30.GL_POLYGON_OFFSET_FILL)
        GLES30.glDisable(GLES30.GL_BLEND)
        GLES30.glDepthMask(true)
        GLES30.glBindVertexArray(0)
    }

    private fun program(): Int {
        val p = GLES30.glCreateProgram()
        for ((type, src) in listOf(GLES30.GL_VERTEX_SHADER to VS, GLES30.GL_FRAGMENT_SHADER to FS)) {
            val s = GLES30.glCreateShader(type)
            GLES30.glShaderSource(s, src)
            GLES30.glCompileShader(s)
            val ok = IntArray(1)
            GLES30.glGetShaderiv(s, GLES30.GL_COMPILE_STATUS, ok, 0)
            if (ok[0] == 0) throw IllegalStateException("shader: " + GLES30.glGetShaderInfoLog(s))
            GLES30.glAttachShader(p, s)
        }
        GLES30.glLinkProgram(p)
        val ok = IntArray(1)
        GLES30.glGetProgramiv(p, GLES30.GL_LINK_STATUS, ok, 0)
        if (ok[0] == 0) throw IllegalStateException("program: " + GLES30.glGetProgramInfoLog(p))
        return p
    }

    companion object {
        private const val TAG = "SkiInNav"
        private const val BYTES = 36

        const val VS = """#version 300 es
layout(location=0) in vec3 aPos;
layout(location=1) in vec3 aSide;
layout(location=2) in vec3 aAttr;
uniform mat4 uMvp;
uniform vec3 uEye;
uniform vec2 uWide;
uniform float uR;
out vec2 vUv;
out float vFront;
flat out float vKind;
void main() {
  float lift = aAttr.z > 0.5 && aAttr.z < 1.5 ? 1.0 : 0.0;
  vec3 up = normalize(aPos);
  vec3 p = aPos + aSide * uWide.x * mix(1.0, 0.8, lift) + up * uWide.y * (1.0 - 0.7 * lift);
  vUv = aAttr.xy;
  vKind = aAttr.z;
  // on the far side of the planet nothing shines through
  vFront = dot(up, uEye) - uR * 0.998;
  gl_Position = uMvp * vec4(p, 1.0);
}"""

        const val FS = """#version 300 es
precision highp float;
in vec2 vUv;
in float vFront;
flat in float vKind;
uniform float uPeriod;
uniform float uTime;
uniform float uDone;
uniform float uAlpha;
out vec4 o;
void main() {
  if (vFront < 0.0) discard;
  float x = abs(vUv.x);
  float u = vUv.y / uPeriod;
  vec3 core = vec3(0.47, 0.16, 0.93);
  vec3 c = core;
  float a = 1.0 - smoothstep(0.88, 1.0, x);
  if (vKind < 0.5) {
    float s = fract(u - uTime + x * 0.32);
    float arrow = smoothstep(0.0, 0.06, s) * (1.0 - smoothstep(0.24, 0.30, s)) * (1.0 - smoothstep(0.52, 0.62, x));
    c = mix(c, vec3(0.93, 0.86, 1.0), arrow * 0.95);
    c = mix(c, vec3(1.0), smoothstep(0.64, 0.74, x));
  } else if (vKind < 1.5) {
    // the cable of a lift: long dashes that travel with the cabins
    float s = fract(u * 1.5 - uTime * 0.7);
    float dash = smoothstep(0.0, 0.05, s) * (1.0 - smoothstep(0.62, 0.67, s));
    c = mix(vec3(1.0), mix(core, vec3(1.0), smoothstep(0.58, 0.70, x)), dash);
    a *= mix(0.55, 1.0, dash);
  } else {
    // on foot, or by bus: dots
    float s = fract(u * 2.6) - 0.5;
    float q = length(vec2(s * 2.0, x * 0.95));
    a = 1.0 - smoothstep(0.78, 0.92, q);
    c = mix(vKind < 2.5 ? core : vec3(0.36, 0.40, 0.50), vec3(1.0), smoothstep(0.50, 0.62, q));
  }
  if (vUv.y < uDone) {
    c = mix(c, vec3(0.62, 0.66, 0.74), 0.8);
    a *= 0.55;
  }
  o = vec4(c, a * uAlpha);
}"""
    }
}
