package app.skiin.viewer

import android.opengl.GLES20
import android.util.Log
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt

internal object GlUtil {
    const val TAG = "SkiInViewer"

    /** @return program id, or 0 on any failure (logged, never throws). */
    fun program(vertexSrc: String, fragmentSrc: String): Int {
        val vs = shader(GLES20.GL_VERTEX_SHADER, vertexSrc)
        val fs = shader(GLES20.GL_FRAGMENT_SHADER, fragmentSrc)
        if (vs == 0 || fs == 0) return 0
        val p = GLES20.glCreateProgram()
        if (p == 0) return 0
        GLES20.glAttachShader(p, vs)
        GLES20.glAttachShader(p, fs)
        GLES20.glLinkProgram(p)
        val status = IntArray(1)
        GLES20.glGetProgramiv(p, GLES20.GL_LINK_STATUS, status, 0)
        GLES20.glDeleteShader(vs)
        GLES20.glDeleteShader(fs)
        if (status[0] == 0) {
            Log.e(TAG, "link failed: " + GLES20.glGetProgramInfoLog(p))
            GLES20.glDeleteProgram(p)
            return 0
        }
        return p
    }

    private fun shader(type: Int, src: String): Int {
        val s = GLES20.glCreateShader(type)
        if (s == 0) return 0
        GLES20.glShaderSource(s, src)
        GLES20.glCompileShader(s)
        val status = IntArray(1)
        GLES20.glGetShaderiv(s, GLES20.GL_COMPILE_STATUS, status, 0)
        if (status[0] == 0) {
            Log.e(TAG, "compile failed: " + GLES20.glGetShaderInfoLog(s))
            GLES20.glDeleteShader(s)
            return 0
        }
        return s
    }

    fun floatBuffer(floats: Int): FloatBuffer =
        ByteBuffer.allocateDirect(floats * 4).order(ByteOrder.nativeOrder()).asFloatBuffer()
}

internal object ViewerShaders {

    /** Point cloud. Vertex = position (east, north, true altitude) + extra (speed m/s, device colour index). */
    const val POINT_VS = """
uniform mat4 uMVP;
uniform vec3 uEye;
uniform float uZ0;
uniform float uExag;
uniform float uPxPerM;
uniform float uSizeM;
uniform float uMinPx;
uniform float uMaxPx;
uniform float uSizeMul;
uniform float uMode;
uniform vec2 uAltRange;
uniform float uSpeedInv;
uniform vec3 uDev[12];
uniform vec3 uFogColor;
uniform vec2 uFog;
uniform float uAlpha;
uniform float uDim;
attribute vec3 aPos;
attribute vec2 aExtra;
varying vec4 vColor;

vec3 altRamp(float t) {
    float s = t * 5.0;
    vec3 c = mix(vec3(0.22, 0.30, 1.00), vec3(0.10, 0.78, 1.00), clamp(s, 0.0, 1.0));
    c = mix(c, vec3(0.24, 1.00, 0.62), clamp(s - 1.0, 0.0, 1.0));
    c = mix(c, vec3(1.00, 0.88, 0.30), clamp(s - 2.0, 0.0, 1.0));
    c = mix(c, vec3(1.00, 0.48, 0.24), clamp(s - 3.0, 0.0, 1.0));
    c = mix(c, vec3(1.00, 0.94, 0.98), clamp(s - 4.0, 0.0, 1.0));
    return c;
}

vec3 speedRamp(float t) {
    float s = t * 3.0;
    vec3 c = mix(vec3(0.25, 0.45, 1.00), vec3(0.20, 0.95, 0.55), clamp(s, 0.0, 1.0));
    c = mix(c, vec3(1.00, 0.90, 0.25), clamp(s - 1.0, 0.0, 1.0));
    c = mix(c, vec3(1.00, 0.25, 0.25), clamp(s - 2.0, 0.0, 1.0));
    return c;
}

void main() {
    vec3 p = vec3(aPos.xy, (aPos.z - uZ0) * uExag);
    gl_Position = uMVP * vec4(p, 1.0);
    float dist = max(distance(p, uEye), 0.001);
    float px = uSizeM * uPxPerM / dist;
    gl_PointSize = clamp(px, uMinPx, uMaxPx) * uSizeMul;
    vec3 c;
    if (uMode < 0.5) {
        c = altRamp(clamp((aPos.z - uAltRange.x) * uAltRange.y, 0.0, 1.0));
    } else if (uMode < 1.5) {
        int i = int(clamp(aExtra.y, 0.0, 11.0) + 0.5);
        c = uDev[i];
    } else {
        c = speedRamp(clamp(aExtra.x * uSpeedInv, 0.0, 1.0));
    }
    float fog = clamp((dist - uFog.x) * uFog.y, 0.0, 0.85);
    c = mix(c, uFogColor, fog);
    float dim = mix(1.0, clamp(px / uMinPx, 0.3, 1.0), uDim);
    vColor = vec4(c, uAlpha * dim);
}
"""

    /** uGlow 0 = solid round core (writes depth), 1 = soft additive halo. */
    const val POINT_FS = """
precision mediump float;
uniform float uGlow;
varying vec4 vColor;
void main() {
    vec2 q = gl_PointCoord * 2.0 - 1.0;
    float r2 = dot(q, q);
    if (r2 > 1.0) discard;
    float f = 1.0 - r2;
    if (uGlow < 0.5) {
        vec3 c = vColor.rgb * (0.62 + 0.38 * f) + vec3(0.22 * f * f);
        gl_FragColor = vec4(c, 1.0);
    } else {
        gl_FragColor = vec4(vColor.rgb * (f * f * vColor.a), 1.0);
    }
}
"""

    /**
     * Coloured lines / triangles: position (x, y, true z) + rgba. Alpha fades with distance (fog).
     * uOff shifts everything on screen (NDC units); used to draw lines several pixels thick.
     * uRel is subtracted from the position: zero with a world matrix, the eye with an eye-relative one.
     */
    const val FLAT_VS = """
uniform mat4 uMVP;
uniform vec3 uEye;
uniform float uZ0;
uniform float uExag;
uniform vec2 uFog;
uniform vec2 uOff;
uniform vec3 uRel;
attribute vec3 aPos;
attribute vec4 aColor;
varying vec4 vColor;
void main() {
    vec3 p = vec3(aPos.xy, (aPos.z - uZ0) * uExag);
    gl_Position = uMVP * vec4(p - uRel, 1.0);
    gl_Position.xy += uOff * gl_Position.w;
    float fog = clamp((distance(p, uEye) - uFog.x) * uFog.y, 0.0, 1.0);
    vColor = vec4(aColor.rgb, aColor.a * (1.0 - fog));
}
"""

    const val FLAT_FS = """
precision mediump float;
varying vec4 vColor;
void main() {
    gl_FragColor = vColor;
}
"""

    const val BG_VS = """
attribute vec2 aPos;
varying vec2 vUv;
void main() {
    vUv = aPos * 0.5 + 0.5;
    // on the far plane: the depth test keeps it off everything that is already drawn
    gl_Position = vec4(aPos, 1.0, 1.0);
}
"""

    /**
     * Backdrop: a blue-hour sky that is deepest at the top, with a wide soft light behind the place
     * where the mountain stands and a darker floor below it. Dithered against banding.
     */
    val BG_FS = """
precision mediump float;
varying vec2 vUv;
void main() {
    vec3 top = ${MapPalette.glsl(MapPalette.SKY_TOP)};
    vec3 mid = ${MapPalette.glsl(MapPalette.SKY_MID)};
    vec3 bot = ${MapPalette.glsl(MapPalette.SKY_BOTTOM)};
    // (plain polynomials: this runs for every pixel of the screen, every frame)
    float t = vUv.y;
    float up = clamp(t * 1.72 - 0.72, 0.0, 1.0);
    float down = clamp(1.0 - t * 1.72, 0.0, 1.0);
    vec3 c = mix(mix(mid, top, up * up), bot, down * down);
    vec2 d = (vUv - vec2(0.5, 0.52)) * vec2(1.0, 1.55);
    float glow = clamp(1.0 - 1.5 * dot(d, d), 0.0, 1.0);
    c = mix(c, ${MapPalette.glsl(MapPalette.SKY_GLOW)}, 0.72 * glow * glow);
    // dither against banding (interleaved gradient noise: no trigonometry)
    float n = fract(52.9829189 * fract(dot(gl_FragCoord.xy, vec2(0.06711056, 0.00583715))));
    c += (n - 0.5) / 255.0;
    gl_FragColor = vec4(c, 1.0);
}
"""

    /** Fog / haze colour = middle of the background gradient. */
    val FOG = MapPalette.SKY_MID

    /** Per-device colours (12), rgb floats; also used by the legend. */
    val DEVICE_COLORS = intArrayOf(
        0xFF4FC3F7.toInt(), 0xFFFF8A65.toInt(), 0xFFAED581.toInt(), 0xFFBA68C8.toInt(),
        0xFFFFD54F.toInt(), 0xFF4DB6AC.toInt(), 0xFFF06292.toInt(), 0xFF7986CB.toInt(),
        0xFFDCE775.toInt(), 0xFFFF5252.toInt(), 0xFF90A4AE.toInt(), 0xFFFFFFFF.toInt(),
    )

    fun deviceColorFloats(): FloatArray {
        val out = FloatArray(DEVICE_COLORS.size * 3)
        for (i in DEVICE_COLORS.indices) {
            val c = DEVICE_COLORS[i]
            out[i * 3] = ((c shr 16) and 0xFF) / 255f
            out[i * 3 + 1] = ((c shr 8) and 0xFF) / 255f
            out[i * 3 + 2] = (c and 0xFF) / 255f
        }
        return out
    }
}

/** Growable interleaved vertex array: x, y, z, r, g, b, a (7 floats per vertex). */
internal class MeshBuilder(initialFloats: Int = 2048) {
    var data = FloatArray(max(7, initialFloats))
        private set
    var size = 0
        private set

    fun reset() {
        size = 0
    }

    fun v(x: Float, y: Float, z: Float, r: Float, g: Float, b: Float, a: Float) {
        if (size + 7 > data.size) data = data.copyOf(max(data.size * 2, size + 7))
        val d = data
        var i = size
        d[i++] = x; d[i++] = y; d[i++] = z
        d[i++] = r; d[i++] = g; d[i++] = b; d[i++] = a
        size = i
    }

    /** Opaque triangle, flat-shaded with a fixed light; the normal is oriented away from (cx, cy, cz). */
    fun shadedTri(
        ax: Float, ay: Float, az: Float,
        bx: Float, by: Float, bz: Float,
        px: Float, py: Float, pz: Float,
        cx: Float, cy: Float, cz: Float,
        r: Float, g: Float, b: Float,
    ) {
        val ux = bx - ax; val uy = by - ay; val uz = bz - az
        val wx = px - ax; val wy = py - ay; val wz = pz - az
        var nx = uy * wz - uz * wy
        var ny = uz * wx - ux * wz
        var nz = ux * wy - uy * wx
        val len = sqrt(nx * nx + ny * ny + nz * nz)
        if (len > 1e-9f) {
            nx /= len; ny /= len; nz /= len
        }
        val mx = (ax + bx + px) / 3f - cx
        val my = (ay + by + py) / 3f - cy
        val mz = (az + bz + pz) / 3f - cz
        if (nx * mx + ny * my + nz * mz < 0f) {
            nx = -nx; ny = -ny; nz = -nz
        }
        val s = 0.52f + 0.48f * max(0f, nx * 0.45f + ny * 0.35f + nz * 0.82f)
        val rr = min(1f, r * s); val gg = min(1f, g * s); val bb = min(1f, b * s)
        v(ax, ay, az, rr, gg, bb, 1f)
        v(bx, by, bz, rr, gg, bb, 1f)
        v(px, py, pz, rr, gg, bb, 1f)
    }
}

/** A small mesh in its own VBO that can be replaced at any time and survives context loss. */
internal class DynMesh {
    private var buf: FloatBuffer? = null
    private var vbo = 0
    private var dirty = false
    var vertexCount = 0
        private set

    /** CPU side only (safe without a GL context); the upload happens in the next [draw]. */
    fun set(data: FloatArray, floats: Int) {
        val n = floats - floats % 7
        var b = buf
        if (b == null || b.capacity() < n) {
            b = GlUtil.floatBuffer(max(n, 7 * 64))
            buf = b
        }
        b.clear()
        b.put(data, 0, n)
        b.position(0)
        vertexCount = n / 7
        dirty = true
    }

    fun onContextLost() {
        vbo = 0
        dirty = true
    }

    /**
     * Caller has the flat program bound and both attribute arrays enabled. Leaves GL_ARRAY_BUFFER bound to 0.
     * [limit] >= 0 draws only that many vertices from the start of the buffer.
     */
    fun draw(mode: Int, aPos: Int, aColor: Int, limit: Int = -1, spans: IntArray? = null, spanCount: Int = 0) {
        val b = buf ?: return
        if (vertexCount == 0) return
        if (vbo == 0) {
            val ids = IntArray(1)
            GLES20.glGenBuffers(1, ids, 0)
            vbo = ids[0]
            dirty = true
            if (vbo == 0) return
        }
        GLES20.glBindBuffer(GLES20.GL_ARRAY_BUFFER, vbo)
        if (dirty) {
            b.position(0)
            GLES20.glBufferData(GLES20.GL_ARRAY_BUFFER, vertexCount * 28, b, GLES20.GL_DYNAMIC_DRAW)
            dirty = false
        }
        GLES20.glVertexAttribPointer(aPos, 3, GLES20.GL_FLOAT, false, 28, 0)
        GLES20.glVertexAttribPointer(aColor, 4, GLES20.GL_FLOAT, false, 28, 12)
        if (spans != null) {
            // only the parts of the buffer that can be on screen (see CullRanges)
            for (i in 0 until spanCount) {
                val first = spans[i * 2]
                val cnt = min(spans[i * 2 + 1], vertexCount - first)
                if (first >= 0 && cnt > 0) GLES20.glDrawArrays(mode, first, cnt)
            }
        } else {
            GLES20.glDrawArrays(mode, 0, if (limit in 0 until vertexCount) limit else vertexCount)
        }
        GLES20.glBindBuffer(GLES20.GL_ARRAY_BUFFER, 0)
    }
}

/**
 * The point cloud: fixed-size chunks, each with a CPU copy (direct buffer, kept so the data can be
 * re-uploaded after a context loss) and one VBO. Appending only touches the last chunk.
 * GL thread only. [append] and [clear] make no GL calls, so they are safe while the context is gone.
 */
internal class PointStore {

    private class Chunk(val data: FloatBuffer) {
        var count = 0
        var uploaded = 0
        var vbo = 0
    }

    private val chunks = ArrayList<Chunk>()
    private val pendingDelete = ArrayList<Int>()

    var total = 0
        private set

    /** True when a chunk could not be allocated; further points are dropped until [clear]. */
    var outOfMemory = false
        private set

    fun clear() {
        for (c in chunks) if (c.vbo != 0) pendingDelete.add(c.vbo)
        chunks.clear()
        total = 0
        outOfMemory = false
    }

    fun onContextLost() {
        pendingDelete.clear()
        for (c in chunks) {
            c.vbo = 0
            c.uploaded = 0
        }
    }

    fun append(src: FloatArray, n: Int) {
        if (outOfMemory) return
        var done = 0
        while (done < n) {
            var c = if (chunks.isEmpty()) null else chunks[chunks.size - 1]
            if (c == null || c.count >= CHUNK_POINTS) {
                c = try {
                    Chunk(GlUtil.floatBuffer(CHUNK_POINTS * FLOATS))
                } catch (t: Throwable) {
                    Log.e(GlUtil.TAG, "point chunk allocation failed", t)
                    outOfMemory = true
                    return
                }
                chunks.add(c)
            }
            val take = min(n - done, CHUNK_POINTS - c.count)
            c.data.position(c.count * FLOATS)
            c.data.put(src, done * FLOATS, take * FLOATS)
            c.count += take
            done += take
            total += take
        }
    }

    fun hasPendingUploads(): Boolean {
        if (pendingDelete.isNotEmpty()) return true
        for (c in chunks) if (c.uploaded < c.count) return true
        return false
    }

    /** Uploads at most [maxPoints] not-yet-uploaded points (keeps single frames short). */
    fun upload(maxPoints: Int) {
        if (pendingDelete.isNotEmpty()) {
            val ids = IntArray(pendingDelete.size) { pendingDelete[it] }
            pendingDelete.clear()
            GLES20.glDeleteBuffers(ids.size, ids, 0)
        }
        var budget = maxPoints
        var bound = false
        for (c in chunks) {
            if (c.uploaded >= c.count) continue
            if (budget <= 0) break
            if (c.vbo == 0) {
                val ids = IntArray(1)
                GLES20.glGenBuffers(1, ids, 0)
                if (ids[0] == 0) break
                c.vbo = ids[0]
                c.uploaded = 0
                GLES20.glBindBuffer(GLES20.GL_ARRAY_BUFFER, c.vbo)
                GLES20.glBufferData(GLES20.GL_ARRAY_BUFFER, CHUNK_POINTS * STRIDE_BYTES, null, GLES20.GL_DYNAMIC_DRAW)
            } else {
                GLES20.glBindBuffer(GLES20.GL_ARRAY_BUFFER, c.vbo)
            }
            bound = true
            val n = c.count - c.uploaded
            c.data.position(c.uploaded * FLOATS)
            GLES20.glBufferSubData(GLES20.GL_ARRAY_BUFFER, c.uploaded * STRIDE_BYTES, n * STRIDE_BYTES, c.data)
            c.uploaded = c.count
            budget -= n
        }
        if (bound) GLES20.glBindBuffer(GLES20.GL_ARRAY_BUFFER, 0)
    }

    /** Caller has the point program bound and both attribute arrays enabled. */
    fun draw(aPos: Int, aExtra: Int) {
        for (c in chunks) {
            if (c.vbo == 0 || c.uploaded == 0) continue
            GLES20.glBindBuffer(GLES20.GL_ARRAY_BUFFER, c.vbo)
            GLES20.glVertexAttribPointer(aPos, 3, GLES20.GL_FLOAT, false, STRIDE_BYTES, 0)
            GLES20.glVertexAttribPointer(aExtra, 2, GLES20.GL_FLOAT, false, STRIDE_BYTES, 12)
            GLES20.glDrawArrays(GLES20.GL_POINTS, 0, c.uploaded)
        }
        GLES20.glBindBuffer(GLES20.GL_ARRAY_BUFFER, 0)
    }

    companion object {
        /** x, y, z, speed, device index */
        const val FLOATS = 5
        const val STRIDE_BYTES = FLOATS * 4
        const val CHUNK_POINTS = 32768
    }
}

/** Unit-size low-poly props for map edits (height 1 for the tree, width ~1 for the rock), origin at the base. */
internal object ViewerMeshes {

    /**
     * The single conifer (a tree somebody placed by hand, seen from close by): a short trunk and three
     * tiers of eight sides, each with snow lying on its upper part.
     */
    fun tree(): MeshBuilder {
        val b = MeshBuilder(4096)
        prism(b, 0.045f, 0f, 0.20f, 8, 0.40f, 0.27f, 0.17f)
        tier(b, 0.36f, 0.13f, 0.56f, 0.09f, 0.36f, 0.21f)
        tier(b, 0.28f, 0.38f, 0.80f, 0.11f, 0.42f, 0.24f)
        tier(b, 0.19f, 0.63f, 1.00f, 0.14f, 0.48f, 0.28f)
        return b
    }

    private fun tier(b: MeshBuilder, radius: Float, zBase: Float, zTop: Float, r: Float, g: Float, bl: Float) {
        cone(b, radius, zBase, zTop, 8, r, g, bl)
        // the snow: a slightly wider cone over all but the green hem of the tier (the tier above hangs over
        // the upper part, so the snow must start low to be seen at all from above). Brighter than 1: the
        // faces turned away from the light stay white-blue, the lit ones clip to white when baked.
        val f = 0.22f
        cone(b, radius * (1f - f) * 1.08f, zBase + (zTop - zBase) * f, zTop + 0.012f, 8, 1.30f, 1.36f, 1.48f)
    }

    fun rock(): MeshBuilder {
        val b = MeshBuilder(2048)
        val sides = 6
        val jitterLow = floatArrayOf(1.00f, 0.82f, 0.95f, 0.74f, 1.05f, 0.88f)
        val jitterMid = floatArrayOf(0.80f, 0.98f, 0.72f, 0.92f, 0.78f, 1.00f)
        val cz = 0.2f
        for (i in 0 until sides) {
            val j = (i + 1) % sides
            val a0 = (2.0 * Math.PI * i / sides).toFloat()
            val a1 = (2.0 * Math.PI * j / sides).toFloat()
            val m0 = a0 + 0.5f
            val m1 = a1 + 0.5f
            val l0x = cos(a0) * 0.5f * jitterLow[i]; val l0y = sin(a0) * 0.5f * jitterLow[i]
            val l1x = cos(a1) * 0.5f * jitterLow[j]; val l1y = sin(a1) * 0.5f * jitterLow[j]
            val u0x = cos(m0) * 0.36f * jitterMid[i]; val u0y = sin(m0) * 0.36f * jitterMid[i]
            val u1x = cos(m1) * 0.36f * jitterMid[j]; val u1y = sin(m1) * 0.36f * jitterMid[j]
            val g = 0.60f
            b.shadedTri(l0x, l0y, 0f, l1x, l1y, 0f, u0x, u0y, 0.34f, 0f, 0f, cz, g, g * 1.03f, g * 1.10f)
            b.shadedTri(l1x, l1y, 0f, u1x, u1y, 0.34f, u0x, u0y, 0.34f, 0f, 0f, cz, g, g * 1.03f, g * 1.10f)
            b.shadedTri(u0x, u0y, 0.34f, u1x, u1y, 0.34f, 0.04f, -0.03f, 0.56f, 0f, 0f, cz, g, g * 1.03f, g * 1.10f)
        }
        return b
    }

    /** Cheaper conifer for forests (16 triangles): hundreds of them are baked into one buffer. */
    fun forestTree(): MeshBuilder {
        val b = MeshBuilder(512)
        prism(b, 0.05f, 0f, 0.22f, 3, 0.42f, 0.28f, 0.17f)
        cone(b, 0.34f, 0.14f, 0.66f, 5, 0.09f, 0.40f, 0.21f)
        cone(b, 0.23f, 0.46f, 1.00f, 5, 0.16f, 0.55f, 0.29f)
        return b
    }

    /** A little mound of snow (mogul), width 1. */
    fun mogul(): MeshBuilder {
        val b = MeshBuilder(256)
        cone(b, 0.5f, 0f, 0.30f, 6, 0.90f, 0.93f, 1.00f)
        return b
    }

    /** Lift station / hut: a small house (width 1 along x) with a gable roof in the given colour. */
    fun hut(rr: Float, rg: Float, rb: Float): MeshBuilder {
        val b = MeshBuilder(2048)
        val hx = 0.5f; val hy = 0.36f; val wh = 0.40f; val rh = 0.74f
        val wr = 0.95f; val wg = 0.84f; val wb = 0.64f
        val cz = 0.25f
        quad(b, -hx, -hy, 0f, hx, -hy, 0f, hx, -hy, wh, -hx, -hy, wh, cz, wr, wg, wb)
        quad(b, -hx, hy, 0f, hx, hy, 0f, hx, hy, wh, -hx, hy, wh, cz, wr, wg, wb)
        quad(b, -hx, -hy, 0f, -hx, hy, 0f, -hx, hy, wh, -hx, -hy, wh, cz, wr, wg, wb)
        quad(b, hx, -hy, 0f, hx, hy, 0f, hx, hy, wh, hx, -hy, wh, cz, wr, wg, wb)
        // gable ends
        b.shadedTri(-hx, -hy, wh, -hx, hy, wh, -hx, 0f, rh, 0f, 0f, cz, wr, wg, wb)
        b.shadedTri(hx, -hy, wh, hx, hy, wh, hx, 0f, rh, 0f, 0f, cz, wr, wg, wb)
        // roof with a little overhang
        val o = 0.09f
        val ez = wh - o * (rh - wh) / hy
        quad(b, -hx - o, -hy - o, ez, hx + o, -hy - o, ez, hx + o, 0f, rh + 0.01f, -hx - o, 0f, rh + 0.01f, cz, rr, rg, rb)
        quad(b, -hx - o, hy + o, ez, hx + o, hy + o, ez, hx + o, 0f, rh + 0.01f, -hx - o, 0f, rh + 0.01f, cz, rr, rg, rb)
        // door and two windows on the long side that faces south
        val f = -hy - 0.006f
        quad(b, -0.10f, f, 0f, 0.10f, f, 0f, 0.10f, f, 0.27f, -0.10f, f, 0.27f, cz, 0.36f, 0.22f, 0.14f)
        quad(b, 0.22f, f, 0.15f, 0.40f, f, 0.15f, 0.40f, f, 0.30f, 0.22f, f, 0.30f, cz, 0.45f, 0.75f, 0.95f)
        quad(b, -0.40f, f, 0.15f, -0.22f, f, 0.15f, -0.22f, f, 0.30f, -0.40f, f, 0.30f, cz, 0.45f, 0.75f, 0.95f)
        return b
    }

    /** Lift pylon, height 1: a pole with a cross-arm. */
    fun pylon(): MeshBuilder {
        val b = MeshBuilder(1024)
        prism(b, 0.045f, 0f, 0.96f, 5, 0.42f, 0.47f, 0.56f)
        val a = 0.30f; val t = 0.035f; val z0 = 0.90f; val z1 = 0.97f
        quad(b, -a, -t, z0, a, -t, z0, a, -t, z1, -a, -t, z1, 0.93f, 0.36f, 0.40f, 0.48f)
        quad(b, -a, t, z0, a, t, z0, a, t, z1, -a, t, z1, 0.93f, 0.36f, 0.40f, 0.48f)
        quad(b, -a, -t, z1, a, -t, z1, a, t, z1, -a, t, z1, 0.93f, 0.50f, 0.55f, 0.64f)
        // the two sheave trains at the ends of the arm
        prism(b, 0.03f, 0.80f, 0.92f, 3, 1.00f, 0.74f, 0.08f, a, 0f)
        prism(b, 0.03f, 0.80f, 0.92f, 3, 1.00f, 0.74f, 0.08f, -a, 0f)
        return b
    }

    private fun quad(
        b: MeshBuilder,
        ax: Float, ay: Float, az: Float, bx: Float, by: Float, bz: Float,
        cx: Float, cy: Float, cz: Float, dx: Float, dy: Float, dz: Float,
        centreZ: Float, r: Float, g: Float, bl: Float,
    ) {
        b.shadedTri(ax, ay, az, bx, by, bz, cx, cy, cz, 0f, 0f, centreZ, r, g, bl)
        b.shadedTri(ax, ay, az, cx, cy, cz, dx, dy, dz, 0f, 0f, centreZ, r, g, bl)
    }

    private fun cone(b: MeshBuilder, radius: Float, zBase: Float, zTop: Float, sides: Int, r: Float, g: Float, bl: Float) {
        for (i in 0 until sides) {
            val a0 = (2.0 * Math.PI * i / sides).toFloat()
            val a1 = (2.0 * Math.PI * (i + 1) / sides).toFloat()
            b.shadedTri(
                cos(a0) * radius, sin(a0) * radius, zBase,
                cos(a1) * radius, sin(a1) * radius, zBase,
                0f, 0f, zTop,
                0f, 0f, zBase, r, g, bl,
            )
        }
    }

    private fun prism(
        b: MeshBuilder, radius: Float, z0: Float, z1: Float, sides: Int, r: Float, g: Float, bl: Float,
        ox: Float = 0f, oy: Float = 0f,
    ) {
        for (i in 0 until sides) {
            val a0 = (2.0 * Math.PI * i / sides).toFloat()
            val a1 = (2.0 * Math.PI * (i + 1) / sides).toFloat()
            val x0 = ox + cos(a0) * radius; val y0 = oy + sin(a0) * radius
            val x1 = ox + cos(a1) * radius; val y1 = oy + sin(a1) * radius
            val zc = (z0 + z1) / 2f
            b.shadedTri(x0, y0, z0, x1, y1, z0, x1, y1, z1, ox, oy, zc, r, g, bl)
            b.shadedTri(x0, y0, z0, x1, y1, z1, x0, y0, z1, ox, oy, zc, r, g, bl)
        }
    }
}
