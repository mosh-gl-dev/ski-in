package app.skiin.planet

import android.opengl.GLES30
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.sqrt

/**
 * The plain houses of all the real villages: one little house, drawn once for each of them with its own
 * length, width, height, roof and colours (32 bytes a house, tools/build_planet.py). The houses that were
 * looked at one by one on photos have a mesh of their own instead (PlanetTown).
 */
internal class PlanetHouses(private val data: PlanetHouseData) {
    private var prog = 0
    private var uMvp = 0; private var uLight = 0; private var uFade = 0
    private var vao = 0
    private var vboHouse = 0
    /** First index and count of the near and of the far house. */
    private val first = IntArray(2); private val count = IntArray(2)
    /** Quarters that follow each other, [GROUP] together, in one ball: x, y, z, radius. */
    private val groups: FloatArray

    init {
        val p = data.parts; val n = data.first.size
        groups = FloatArray((n + GROUP - 1) / GROUP * 4)
        for (g in 0 until groups.size / 4) {
            val a = g * GROUP; val b = min(n, a + GROUP)
            for (c in 0..2) {
                var s = 0f
                for (k in a until b) s += p[k * 4 + c]
                groups[g * 4 + c] = s / (b - a)
            }
            for (k in a until b) {
                val x = p[k * 4] - groups[g * 4]; val y = p[k * 4 + 1] - groups[g * 4 + 1]; val z = p[k * 4 + 2] - groups[g * 4 + 2]
                groups[g * 4 + 3] = maxOf(groups[g * 4 + 3], sqrt(x * x + y * y + z * z) + p[k * 4 + 3])
            }
        }
    }

    fun onSurfaceCreated(program: (String, String) -> Int) {
        prog = program(VS, PlanetRenderer.TOWN_FS)
        uMvp = GLES30.glGetUniformLocation(prog, "uMvp"); uLight = GLES30.glGetUniformLocation(prog, "uLight"); uFade = GLES30.glGetUniformLocation(prog, "uFade")
        val verts = ArrayList<ByteArray>(); val idx = ArrayList<Short>()
        // a corner: u side, v side, does it hang over, which height | normal (0 u, 1 v, 2 roof), its side, what it is, how far along the wall
        fun face(normal: Int, side: Int, part: Int, vararg c: IntArray) {
            val b = verts.size
            for (q in c) verts.add(byteArrayOf(q[0].toByte(), q[1].toByte(), q[2].toByte(), q[3].toByte(), normal.toByte(), side.toByte(), part.toByte(), q[4].toByte()))
            for (k in 1 until c.size - 1) {
                idx.add(b.toShort()); idx.add((b + k).toShort()); idx.add((b + k + 1).toShort())
            }
        }
        fun c(u: Int, v: Int, over: Int, z: Int, along: Int = 0) = intArrayOf(u, v, over, z, along)
        for (lod in 0..1) {
            first[lod] = idx.size
            for (s in intArrayOf(1, -1)) {
                face(0, s, WALL, c(s, -s, 0, LOW, 0), c(s, s, 0, LOW, 1), c(s, s, 0, TOP, 1), c(s, -s, 0, TOP, 0))
                face(1, s, WALL, c(s, s, 0, LOW, 0), c(-s, s, 0, LOW, 1), c(-s, s, 0, TOP, 1), c(s, s, 0, TOP, 0))
                face(0, s, BOARD, c(s, -s, 0, TOP, 0), c(s, s, 0, TOP, 1), c(s, 0, 0, PEAK, 2))
                face(2, s, ROOF, c(s, s, 1, EAVE_TOP), c(-s, s, 1, EAVE_TOP), c(-s, 0, 1, RIDGE), c(s, 0, 1, RIDGE))
                if (lod == 0) {
                    face(1, s, EDGE, c(s, s, 1, EAVE), c(-s, s, 1, EAVE), c(-s, s, 1, EAVE_TOP), c(s, s, 1, EAVE_TOP))
                    face(0, s, EDGE, c(s, -s, 1, EAVE), c(s, 0, 1, UNDER), c(s, 0, 1, RIDGE), c(s, -s, 1, EAVE_TOP))
                    face(0, s, EDGE, c(s, 0, 1, UNDER), c(s, s, 1, EAVE), c(s, s, 1, EAVE_TOP), c(s, 0, 1, RIDGE))
                }
            }
            count[lod] = idx.size - first[lod]
        }
        val vb = ByteBuffer.allocateDirect(verts.size * 8).order(ByteOrder.nativeOrder())
        for (b in verts) vb.put(b)
        vb.position(0)
        val ib = ByteBuffer.allocateDirect(idx.size * 2).order(ByteOrder.nativeOrder()).asShortBuffer()
        for (i in idx) ib.put(i)
        ib.position(0)
        val ids = IntArray(3); GLES30.glGenBuffers(3, ids, 0)
        vboHouse = ids[2]
        val va = IntArray(1); GLES30.glGenVertexArrays(1, va, 0); vao = va[0]
        GLES30.glBindVertexArray(vao)
        GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, ids[0])
        GLES30.glBufferData(GLES30.GL_ARRAY_BUFFER, vb.capacity(), vb, GLES30.GL_STATIC_DRAW)
        GLES30.glEnableVertexAttribArray(0); GLES30.glVertexAttribPointer(0, 4, GLES30.GL_BYTE, false, 8, 0)
        GLES30.glEnableVertexAttribArray(1); GLES30.glVertexAttribPointer(1, 4, GLES30.GL_BYTE, false, 8, 4)
        GLES30.glBindBuffer(GLES30.GL_ELEMENT_ARRAY_BUFFER, ids[1])
        GLES30.glBufferData(GLES30.GL_ELEMENT_ARRAY_BUFFER, idx.size * 2, ib, GLES30.GL_STATIC_DRAW)
        GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, vboHouse)
        data.rows.position(0)
        GLES30.glBufferData(GLES30.GL_ARRAY_BUFFER, data.rows.capacity(), data.rows, GLES30.GL_STATIC_DRAW)
        for (a in 2..6) {
            GLES30.glEnableVertexAttribArray(a); GLES30.glVertexAttribDivisor(a, 1)
        }
        GLES30.glBindVertexArray(0)
    }

    /** Returns how many houses were drawn. */
    fun draw(mvp: FloatArray, light: FloatArray, eyeDir: FloatArray, limb: Float, radiusKm: Float, kmPx: Float, fade: Float, inFrustum: (Float, Float, Float, Float) -> Boolean): Int {
        if (prog == 0 || kmPx > KM_PX) return 0
        GLES30.glUseProgram(prog)
        GLES30.glUniformMatrix4fv(uMvp, 1, false, mvp, 0)
        GLES30.glUniform3fv(uLight, 1, light, 0)
        GLES30.glUniform1f(uFade, fade)
        GLES30.glBindVertexArray(vao)
        GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, vboHouse)
        val lod = if (kmPx < EDGES_KM_PX) 0 else 1
        val p = data.parts
        var n = 0
        var a = -1; var m = 0
        val over = cos(min(PI.toFloat(), limb + 0.5f / radiusKm))
        var k = -1
        while (++k < data.first.size) {
            if (k % GROUP == 0) {
                val g = k / GROUP * 4
                if (!inFrustum(groups[g], groups[g + 1], groups[g + 2], groups[g + 3])) {
                    k += GROUP - 1; continue
                }
            }
            val o = k * 4
            val x = p[o]; val y = p[o + 1]; val z = p[o + 2]; val r = p[o + 3]
            if (!inFrustum(x, y, z, r) || x * eyeDir[0] + y * eyeDir[1] + z * eyeDir[2] < over * sqrt(x * x + y * y + z * z)) continue
            // (quarters that follow each other are one call)
            if (a >= 0 && data.first[k] == a + m) m += data.count[k]
            else {
                if (a >= 0) run(a, m, lod)
                a = data.first[k]; m = data.count[k]
            }
            n += data.count[k]
        }
        if (a >= 0) run(a, m, lod)
        return n
    }

    private fun run(from: Int, n: Int, lod: Int) {
        val o = from * ROW
        GLES30.glVertexAttribPointer(2, 3, GLES30.GL_FLOAT, false, ROW, o)
        GLES30.glVertexAttribPointer(3, 2, GLES30.GL_SHORT, true, ROW, o + 12)
        GLES30.glVertexAttribPointer(4, 4, GLES30.GL_UNSIGNED_SHORT, false, ROW, o + 16)
        GLES30.glVertexAttribPointer(5, 4, GLES30.GL_UNSIGNED_BYTE, true, ROW, o + 24)
        GLES30.glVertexAttribPointer(6, 4, GLES30.GL_UNSIGNED_BYTE, true, ROW, o + 28)
        GLES30.glDrawElementsInstanced(GLES30.GL_TRIANGLES, count[lod], GLES30.GL_UNSIGNED_SHORT, first[lod] * 2, n)
    }

    companion object {
        const val ROW = 32
        /** Farther than this a house is less than two pixels. */
        private const val KM_PX = 0.0095f
        private const val GROUP = 24
        private const val EDGES_KM_PX = 0.0017f
        private const val LOW = 0; private const val TOP = 1; private const val EAVE = 2; private const val EAVE_TOP = 3; private const val RIDGE = 4; private const val PEAK = 5; private const val UNDER = 6
        private const val WALL = 0; private const val ROOF = 1; private const val EDGE = 2; private const val BOARD = 3

        // the size of a house: half length, half width, height of the wall, rise of the roof (units of 2 cm)
        private const val VS = """#version 300 es
layout(location=0) in vec4 aCorner;
layout(location=1) in vec4 aFace;
layout(location=2) in vec3 iPos;
layout(location=3) in vec2 iAxis;
layout(location=4) in vec4 iSize;
layout(location=5) in vec4 iWall;
layout(location=6) in vec4 iRoof;
uniform mat4 uMvp;
uniform vec3 uLight;
out vec3 vCol;
out vec3 vLit;
out vec2 vWall;
flat out vec2 vStyle;
void main() {
  vec3 up = normalize(iPos);
  vec3 ref = abs(up.y) > 0.99 ? vec3(1.0, 0.0, 0.0) : vec3(0.0, 1.0, 0.0);
  vec3 east = normalize(cross(ref, up));
  vec3 north = cross(up, east);
  vec3 au = east * iAxis.x + north * iAxis.y;
  vec3 av = cross(up, au);
  vec4 s = iSize * 0.02;
  float low = iRoof.a * 63.75;
  float style = floor(iWall.a * 255.0 + 0.5);
  float over = s.w > 0.2 ? min(1.1, s.y * 0.22) : 0.0;
  float slope = s.w / max(s.y, 0.5);
  float th = s.w > 0.2 ? 0.5 : 0.3;
  float k = aCorner.w;
  float z = -low;
  if (k > 0.5) z = s.z;
  if (k > 1.5) z = s.z - over * slope - 0.1;
  if (k > 2.5) z = s.z - over * slope + th;
  if (k > 3.5) z = s.z + s.w + th;
  if (k > 4.5) z = s.z + s.w;
  if (k > 5.5) z = s.z + s.w - 0.1;
  float u = aCorner.x * (s.x + aCorner.z * over);
  float v = aCorner.y * (s.y + aCorner.z * over);
  vec3 n = aFace.x < 0.5 ? au * aFace.y : (aFace.x < 1.5 ? av * aFace.y : normalize(av * aFace.y * slope + up));
  float seed = floor(fract(dot(iPos, vec3(91.7, 37.3, 53.9))) * 255.0);
  float st = style; vec3 c = iWall.rgb; vec2 w = vec2(0.0);
  float len = aFace.x < 0.5 ? s.y * 2.0 : s.x * 2.0;
  float part = aFace.z;
  if (part < 0.5) {
    // (whole windows only: none is cut by a corner)
    w = vec2(aFace.w * max(1.0, floor(len / 2.8 + 0.5)) * 2.8, z);
    // the balconies look out of the gables; on every second house also along its side
    if (aFace.x > 0.5 && mod(st, 8.0) == 3.0 && mod(seed, 2.0) < 0.5) st -= 1.0;
  } else if (part < 1.5) { st = 1.0; c = iRoof.rgb; }
  else if (part < 2.5) { st = 0.0; c = iRoof.rgb; }
  else { st = 6.0; c = mod(style, 8.0) == 2.0 ? iWall.rgb : vec3(0.36, 0.23, 0.14); w = vec2(aFace.w * len * 0.5, z - s.z); }
  float dif = max(dot(n, uLight), 0.0);
  float roof = smoothstep(0.2, 0.5, abs(dot(n, up)));
  vLit = mix(vec3(0.66, 0.63, 0.60), vec3(0.46, 0.50, 0.58), roof) + 0.08 * dot(n, up) + mix(vec3(0.56, 0.52, 0.45), vec3(0.74, 0.70, 0.62), roof) * dif;
  vCol = c; vWall = w; vStyle = vec2(st, seed);
  vec3 p = iPos + (au * u + av * v + up * z) * 0.001;
  gl_Position = uMvp * vec4(p, 1.0);
}"""
    }
}

/** The houses as the GPU takes them, and the quarters they stand in: x, y, z, radius; first house; how many. */
internal class PlanetHouseData(val rows: ByteBuffer, val parts: FloatArray, val first: IntArray, val count: IntArray)
