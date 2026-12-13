package app.skiin.viewer

import android.opengl.GLES20
import android.util.Log
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import java.util.Random
import kotlin.math.max
import kotlin.math.sqrt

/**
 * GL side of the terrain surface: one VBO + IBO per [TerrainTile], the piste field texture and a
 * small tiling snow-detail texture.
 * GL thread only. [set] makes no GL calls (uploads happen in the next [draw]); the CPU buffers are
 * kept, so a lost context only needs [onSurfaceCreated]. Tiles whose content did not change between
 * two builds keep their GL buffers.
 *
 * What keeps a close-up sharp (see the fragment shader):
 *  - pistes are not a picture but smooth scalar fields; near an edge the shader reconstructs them
 *    with a bicubic B-spline (four bilinear taps) and thresholds them per SCREEN pixel, so the edge of
 *    a run is a smooth curve about one pixel wide at any zoom; the run itself is only a pale wash on
 *    the snow, held by a fine line in the full difficulty colour (see [MapPalette]); away from the
 *    edges one plain tap is enough;
 *  - the snow is lit per pixel from the interpolated surface normal plus a fine normal detail from the
 *    mip-mapped noise texture (grain, a few sparkles), and hollows are shaded;
 *  - positions are sent relative to the eye, so nothing shimmers far from the origin.
 *
 * Cost, measured on a Mali-G57 at 1080 x 2340 with 4x MSAA: every full-screen texture fetch is about
 * a millisecond, and a shader that can discard loses the early depth test. Hence two fetches per pixel
 * in the common case, no discard, the opaque tiles drawn front to back.
 */
internal class TerrainGl {

    private class GlTile(val t: TerrainTile) {
        var vbo = 0
        var ibo = 0
    }

    private var prog = 0
    private var uVp = -1; private var uEye = -1; private var uZ0 = -1; private var uExag = -1
    private var uTexRect = -1; private var uAlt = -1; private var uLight = -1; private var uFogColor = -1
    private var uFog = -1; private var uTex = -1; private var uPiste = -1; private var uNoise = -1
    private var uTexSize = -1; private var uPxPerM = -1; private var uOrigin = -1; private var uTexelPx = -1
    private var uBumpA = -1; private var uBumpB = -1; private var uLine = -1; private var uCord = -1
    private var aPos = -1; private var aExtra = -1

    /**
     * Live preview of a height suggestion that is not baked into the mesh yet (the user is dragging
     * the slider, or the rebuild is still running): two round bumps added in the vertex shader, each
     * x, y, 1 / radius^2, height. Typically A = the bump as it is now, B = minus what the mesh already
     * contains of it.
     */
    private val preview = FloatArray(8)
    private var previewAbs = 0f

    fun setPreview(a: FloatArray?) {
        if (a == null || a.size < 8) {
            preview.fill(0f)
            previewAbs = 0f
        } else {
            System.arraycopy(a, 0, preview, 0, 8)
            previewAbs = kotlin.math.abs(a[3]) + kotlin.math.abs(a[7])
        }
    }

    private var tiles: List<GlTile> = emptyList()
    private var order = IntArray(0)
    private var orderKey = FloatArray(0)
    private val pendingDelete = ArrayList<Int>()
    private var mesh: TerrainMesh? = null
    private var texId = 0
    private var texDirty = false
    private var noiseId = 0

    val hasMesh: Boolean get() = mesh != null

    /** Tiles drawn in the last frame (diagnostics). */
    var drawnTiles = 0
        private set

    fun onSurfaceCreated() {
        val ext = try {
            GLES20.glGetString(GLES20.GL_EXTENSIONS) ?: ""
        } catch (_: Throwable) {
            ""
        }
        // screen-space derivatives give the one-pixel-wide edges and the contour lines (an extension on
        // GLES2, present on practically every GPU); without them the shader still works, with softer edges
        val deriv = ext.contains("GL_OES_standard_derivatives")
        prog = 0
        if (deriv) {
            prog = GlUtil.program(VS, "#extension GL_OES_standard_derivatives : enable\n#define DERIV 1\n" + FS)
        }
        if (prog == 0) prog = GlUtil.program(VS, FS)
        if (prog != 0) {
            uVp = GLES20.glGetUniformLocation(prog, "uVP")
            uEye = GLES20.glGetUniformLocation(prog, "uEye")
            uZ0 = GLES20.glGetUniformLocation(prog, "uZ0")
            uExag = GLES20.glGetUniformLocation(prog, "uExag")
            uTexRect = GLES20.glGetUniformLocation(prog, "uTexRect")
            uAlt = GLES20.glGetUniformLocation(prog, "uAlt")
            uLight = GLES20.glGetUniformLocation(prog, "uLight")
            uFogColor = GLES20.glGetUniformLocation(prog, "uFogColor")
            uFog = GLES20.glGetUniformLocation(prog, "uFog")
            uTex = GLES20.glGetUniformLocation(prog, "uTex")
            uNoise = GLES20.glGetUniformLocation(prog, "uNoise")
            uTexSize = GLES20.glGetUniformLocation(prog, "uTexSize")
            uPxPerM = GLES20.glGetUniformLocation(prog, "uPxPerM")
            uTexelPx = GLES20.glGetUniformLocation(prog, "uTexelPx")
            uOrigin = GLES20.glGetUniformLocation(prog, "uOrigin")
            uPiste = GLES20.glGetUniformLocation(prog, "uPiste")
            uBumpA = GLES20.glGetUniformLocation(prog, "uBumpA")
            uBumpB = GLES20.glGetUniformLocation(prog, "uBumpB")
            uLine = GLES20.glGetUniformLocation(prog, "uLineV")
            uCord = GLES20.glGetUniformLocation(prog, "uCord")
            aPos = GLES20.glGetAttribLocation(prog, "aPos")
            aExtra = GLES20.glGetAttribLocation(prog, "aExtra")
        }
        Log.i(GlUtil.TAG, "terrain shader: derivatives=$deriv ok=${prog != 0}")
        // everything that lived in the old context is gone
        pendingDelete.clear()
        for (g in tiles) {
            g.vbo = 0
            g.ibo = 0
        }
        texId = 0
        texDirty = mesh != null
        noiseId = 0
    }

    /** New mesh (or null = nothing to draw). */
    fun set(m: TerrainMesh?) {
        val old = HashMap<Long, GlTile>(tiles.size * 2)
        for (g in tiles) old[g.t.key] = g
        val next = ArrayList<GlTile>(m?.tiles?.size ?: 0)
        if (m != null) {
            for (t in m.tiles) {
                val o = old[t.key]
                if (o != null && o.t.hash == t.hash && o.t.vertCount == t.vertCount && o.t.idxCount == t.idxCount) {
                    old.remove(t.key)
                    next.add(o)
                } else {
                    next.add(GlTile(t))
                }
            }
        }
        for (g in old.values) {
            if (g.vbo != 0) pendingDelete.add(g.vbo)
            if (g.ibo != 0) pendingDelete.add(g.ibo)
        }
        tiles = next
        val prev = mesh
        mesh = m
        // the piste texture is megabytes: upload it only when it really changed (a rebuild after a map
        // edit usually leaves it as it was)
        if (m != null && (prev == null || prev.texHash != m.texHash || prev.texW != m.texW || prev.texH != m.texH)) {
            texDirty = true
        }
    }

    private fun upload(m: TerrainMesh) {
        if (pendingDelete.isNotEmpty()) {
            val ids = IntArray(pendingDelete.size) { pendingDelete[it] }
            pendingDelete.clear()
            GLES20.glDeleteBuffers(ids.size, ids, 0)
        }
        if (noiseId == 0) noiseId = createNoise()
        if (texDirty) {
            texDirty = false
            if (texId == 0) {
                val ids = IntArray(1)
                GLES20.glGenTextures(1, ids, 0)
                texId = ids[0]
                GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, texId)
                // no mip-maps: the piste fields are thresholded per pixel, and the size is not a power of two
                GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR)
                GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR)
                GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE)
                GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE)
            } else {
                GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, texId)
            }
            val b: ByteBuffer = m.tex
            b.position(0)
            GLES20.glPixelStorei(GLES20.GL_UNPACK_ALIGNMENT, 1)
            GLES20.glTexImage2D(
                GLES20.GL_TEXTURE_2D, 0, GLES20.GL_RGBA, m.texW, m.texH, 0,
                GLES20.GL_RGBA, GLES20.GL_UNSIGNED_BYTE, b,
            )
            GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, 0)
        }
        val ids = IntArray(2)
        for (g in tiles) {
            if (g.vbo != 0) continue
            GLES20.glGenBuffers(2, ids, 0)
            if (ids[0] == 0 || ids[1] == 0) return
            g.vbo = ids[0]
            g.ibo = ids[1]
            g.t.verts.position(0)
            GLES20.glBindBuffer(GLES20.GL_ARRAY_BUFFER, g.vbo)
            GLES20.glBufferData(GLES20.GL_ARRAY_BUFFER, g.t.vertCount * STRIDE, g.t.verts, GLES20.GL_STATIC_DRAW)
            g.t.idx.position(0)
            GLES20.glBindBuffer(GLES20.GL_ELEMENT_ARRAY_BUFFER, g.ibo)
            GLES20.glBufferData(GLES20.GL_ELEMENT_ARRAY_BUFFER, g.t.idxCount * 2, g.t.idx, GLES20.GL_STATIC_DRAW)
        }
        GLES20.glBindBuffer(GLES20.GL_ARRAY_BUFFER, 0)
        GLES20.glBindBuffer(GLES20.GL_ELEMENT_ARRAY_BUFFER, 0)
    }

    /**
     * Tiling detail texture for the snow, made once per context ([NOISE] x [NOISE], mip-mapped, so the
     * detail fades out by itself with distance instead of shimmering). One repeat covers
     * [NOISE_TILE_M] metres: R, G = slope of a seven-octave value noise with features from a few
     * centimetres to a couple of metres (a ready-made normal perturbation), B = its height,
     * A = sparse sparkle seeds. A single fetch per pixel: every full-screen texture fetch costs this
     * class of GPU about a millisecond.
     */
    private fun createNoise(): Int {
        val n = NOISE
        val h = FloatArray(n * n)
        val rnd = Random(20261211L)
        var period = 4
        var octave = 0
        while (period <= n / 2) {
            // fairly flat spectrum: strong large blobs would show the repetition of the tile
            val amp = NOISE_AMP[octave++ % NOISE_AMP.size]
            val lat = FloatArray(period * period) { rnd.nextFloat() - 0.5f }
            val scale = period.toFloat() / n
            for (y in 0 until n) {
                val fy = y * scale
                val y0 = fy.toInt()
                var ty = fy - y0
                ty = ty * ty * (3f - 2f * ty)
                val r0 = (y0 % period) * period
                val r1 = ((y0 + 1) % period) * period
                for (x in 0 until n) {
                    val fx = x * scale
                    val x0 = fx.toInt()
                    var tx = fx - x0
                    tx = tx * tx * (3f - 2f * tx)
                    val c0 = x0 % period
                    val c1 = (x0 + 1) % period
                    val a = lat[r0 + c0] + (lat[r0 + c1] - lat[r0 + c0]) * tx
                    val b = lat[r1 + c0] + (lat[r1 + c1] - lat[r1 + c0]) * tx
                    h[y * n + x] += amp * (a + (b - a) * ty)
                }
            }
            period *= 2
        }
        var lo = Float.MAX_VALUE
        var hi = -Float.MAX_VALUE
        var sum2 = 0.0
        val gx = FloatArray(n * n)
        val gy = FloatArray(n * n)
        for (y in 0 until n) {
            for (x in 0 until n) {
                val o = y * n + x
                val v = h[o]
                if (v < lo) lo = v
                if (v > hi) hi = v
                gx[o] = h[y * n + (x + 1) % n] - h[y * n + (x + n - 1) % n]
                gy[o] = h[((y + 1) % n) * n + x] - h[((y + n - 1) % n) * n + x]
                sum2 += (gx[o] * gx[o] + gy[o] * gy[o]).toDouble()
            }
        }
        // +-0.5 in the texture = three times the RMS slope
        val gk = (0.5 / (3.0 * sqrt(sum2 / (2.0 * n * n)).coerceAtLeast(1e-9))).toFloat()
        val buf = ByteBuffer.allocateDirect(n * n * 4).order(ByteOrder.nativeOrder())
        for (o in 0 until n * n) {
            buf.put(((0.5f - gx[o] * gk).coerceIn(0f, 1f) * 255f).toInt().toByte())
            buf.put(((0.5f - gy[o] * gk).coerceIn(0f, 1f) * 255f).toInt().toByte())
            buf.put(((h[o] - lo) / max(1e-6f, hi - lo) * 255f).toInt().toByte())
            val s = rnd.nextFloat()
            buf.put((if (s > 0.994f) 60 + rnd.nextInt(196) else 0).toByte())
        }
        buf.position(0)
        val ids = IntArray(1)
        GLES20.glGenTextures(1, ids, 0)
        if (ids[0] == 0) return 0
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, ids[0])
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR_MIPMAP_LINEAR)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_REPEAT)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_REPEAT)
        GLES20.glPixelStorei(GLES20.GL_UNPACK_ALIGNMENT, 1)
        GLES20.glTexImage2D(GLES20.GL_TEXTURE_2D, 0, GLES20.GL_RGBA, n, n, 0, GLES20.GL_RGBA, GLES20.GL_UNSIGNED_BYTE, buf)
        GLES20.glGenerateMipmap(GLES20.GL_TEXTURE_2D)
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, 0)
        return ids[0]
    }

    /**
     * Draws the surface. Expects depth test + depth writes on, blending off (it blends its own fading
     * rim over what was drawn before and switches blending off again); leaves buffers unbound and its
     * attribute arrays disabled.
     *
     * @param vp world -> clip (only for culling the tiles)
     * @param vpRel eye-relative world -> clip (the same camera without its translation)
     * @param corduroy 0..1 strength of the groomed stripes of a close-up (0 = that part of the shader is skipped)
     */
    fun draw(
        vp: FloatArray, vpRel: FloatArray, ex: Float, ey: Float, ez: Float, zRef: Float, exag: Float,
        zLo: Float, zHi: Float, light: FloatArray, fogStart: Float, fogInv: Float, pistes: Boolean, pxPerM: Float,
        density: Float, phase: Int = PHASE_ALL, corduroy: Float = 1f,
    ) {
        val m = mesh
        if (phase != PHASE_RIM) drawnTiles = 0
        if (m == null) {
            if (pendingDelete.isNotEmpty()) {
                val ids = IntArray(pendingDelete.size) { pendingDelete[it] }
                pendingDelete.clear()
                GLES20.glDeleteBuffers(ids.size, ids, 0)
            }
            return
        }
        if (prog == 0 || aPos < 0) return
        upload(m)
        GLES20.glUseProgram(prog)
        GLES20.glUniformMatrix4fv(uVp, 1, false, vpRel, 0)
        GLES20.glUniform3f(uEye, ex, ey, ez)
        GLES20.glUniform1f(uZ0, zRef)
        GLES20.glUniform1f(uExag, exag)
        GLES20.glUniform4f(uTexRect, m.texX0, m.texY0, 1f / (m.texW * m.texCell), 1f / (m.texH * m.texCell))
        GLES20.glUniform2f(uTexSize, m.texW.toFloat(), m.texH.toFloat())
        GLES20.glUniform2f(uAlt, zLo, 1f / max(1f, zHi - zLo))
        GLES20.glUniform3f(uLight, light[0], light[1], light[2])
        GLES20.glUniform3f(uFogColor, ViewerShaders.FOG[0], ViewerShaders.FOG[1], ViewerShaders.FOG[2])
        GLES20.glUniform2f(uFog, fogStart, fogInv)
        GLES20.glUniform1f(uPiste, if (pistes) 1f else 0f)
        GLES20.glUniform1f(uPxPerM, pxPerM)
        GLES20.glUniform4f(uBumpA, preview[0], preview[1], preview[2], preview[3])
        GLES20.glUniform4f(uBumpB, preview[4], preview[5], preview[6], preview[7])
        GLES20.glUniform1f(uTexelPx, pxPerM * m.texCell)
        // the hairline down the middle of a run: half width in pixels
        GLES20.glUniform3f(uLine, LINE_HALF_DP * density, 0f, pxPerM)
        GLES20.glUniform1f(uCord, corduroy)
        // the detail texture repeats every NOISE_TILE_M metres: measuring from a snapped point near the
        // eye keeps its coordinates small (and exact) anywhere in the world
        GLES20.glUniform2f(
            uOrigin,
            Math.floor((ex / NOISE_TILE_M).toDouble()).toFloat() * NOISE_TILE_M,
            Math.floor((ey / NOISE_TILE_M).toDouble()).toFloat() * NOISE_TILE_M,
        )
        GLES20.glActiveTexture(GLES20.GL_TEXTURE1)
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, noiseId)
        GLES20.glUniform1i(uNoise, 1)
        GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, texId)
        GLES20.glUniform1i(uTex, 0)
        GLES20.glEnableVertexAttribArray(aPos)
        if (aExtra >= 0) GLES20.glEnableVertexAttribArray(aExtra)
        // Order matters twice. The inside of the surface is opaque: drawn first and front to back, so
        // the depth test rejects hidden snow before its (not so cheap) shader runs. The tiles on the
        // fading rim are alpha-blended: drawn afterwards and back to front, over everything behind them.
        val n = tiles.size
        if (order.size < n) {
            order = IntArray(n)
            orderKey = FloatArray(n)
        }
        var shown = 0
        for (i in 0 until n) {
            val g = tiles[i]
            if (g.vbo == 0) continue
            val t = g.t
            if (phase == PHASE_OPAQUE && t.rim) continue
            if (phase == PHASE_RIM && !t.rim) continue
            if (!visible(vp, t.minX, t.maxX, t.minY, t.maxY, (t.minZ - previewAbs - zRef) * exag, (t.maxZ + previewAbs - zRef) * exag)) continue
            val dx = (t.minX + t.maxX) * 0.5f - ex
            val dy = (t.minY + t.maxY) * 0.5f - ey
            // rim tiles get a negative key: they sort to the end, farthest first
            val key = if (t.rim) 1e12f - (dx * dx + dy * dy) else -1e12f + dx * dx + dy * dy
            var j = shown - 1
            while (j >= 0 && orderKey[j] > key) {
                orderKey[j + 1] = orderKey[j]
                order[j + 1] = order[j]
                j--
            }
            orderKey[j + 1] = key
            order[j + 1] = i
            shown++
        }
        GLES20.glBlendFunc(GLES20.GL_SRC_ALPHA, GLES20.GL_ONE_MINUS_SRC_ALPHA)
        var blending = false
        for (k in 0 until shown) {
            val g = tiles[order[k]]
            val t = g.t
            if (t.rim != blending) {
                blending = t.rim
                if (blending) GLES20.glEnable(GLES20.GL_BLEND) else GLES20.glDisable(GLES20.GL_BLEND)
            }
            GLES20.glBindBuffer(GLES20.GL_ARRAY_BUFFER, g.vbo)
            GLES20.glBindBuffer(GLES20.GL_ELEMENT_ARRAY_BUFFER, g.ibo)
            GLES20.glVertexAttribPointer(aPos, 3, GLES20.GL_FLOAT, false, STRIDE, 0)
            if (aExtra >= 0) GLES20.glVertexAttribPointer(aExtra, 4, GLES20.GL_FLOAT, false, STRIDE, 12)
            GLES20.glDrawElements(GLES20.GL_TRIANGLES, t.idxCount, GLES20.GL_UNSIGNED_SHORT, 0)
            drawnTiles++
        }
        GLES20.glDisable(GLES20.GL_BLEND)
        GLES20.glDisableVertexAttribArray(aPos)
        if (aExtra >= 0) GLES20.glDisableVertexAttribArray(aExtra)
        GLES20.glBindBuffer(GLES20.GL_ARRAY_BUFFER, 0)
        GLES20.glBindBuffer(GLES20.GL_ELEMENT_ARRAY_BUFFER, 0)
        GLES20.glActiveTexture(GLES20.GL_TEXTURE1)
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, 0)
        GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, 0)
    }

    /** Conservative frustum test of a box: false only when all 8 corners are outside one clip plane. */
    private fun visible(m: FloatArray, x0: Float, x1: Float, y0: Float, y1: Float, z0: Float, z1: Float): Boolean {
        var left = 0; var right = 0; var bottom = 0; var top = 0; var near = 0; var far = 0
        for (i in 0 until 8) {
            val x = if (i and 1 == 0) x0 else x1
            val y = if (i and 2 == 0) y0 else y1
            val z = if (i and 4 == 0) z0 else z1
            val cx = m[0] * x + m[4] * y + m[8] * z + m[12]
            val cy = m[1] * x + m[5] * y + m[9] * z + m[13]
            val cz = m[2] * x + m[6] * y + m[10] * z + m[14]
            val cw = m[3] * x + m[7] * y + m[11] * z + m[15]
            if (cx < -cw) left++
            if (cx > cw) right++
            if (cy < -cw) bottom++
            if (cy > cw) top++
            if (cz < -cw) near++
            if (cz > cw) far++
        }
        return !(left == 8 || right == 8 || bottom == 8 || top == 8 || near == 8 || far == 8)
    }

    companion object {
        /** Which tiles [draw] draws: all, only the opaque inside, or only the alpha-blended rim. */
        const val PHASE_ALL = 0
        const val PHASE_OPAQUE = 1
        const val PHASE_RIM = 2
        private const val STRIDE = TerrainBuilder.VERT_FLOATS * 4
        const val NOISE = 512
        /** Half width (dp) of the hairline down the middle of a run. */
        const val LINE_HALF_DP = MapPalette.LINE_HALF_DP
        /** Metres covered by one repeat of the detail texture. */
        const val NOISE_TILE_M = 10f
        /** Amplitude per octave, from the coarsest (4 lattice cells per tile) to the finest. */
        val NOISE_AMP = floatArrayOf(0.35f, 0.6f, 0.9f, 1.0f, 1.0f, 0.8f, 0.6f)

        val VS = """
uniform mat4 uVP;
uniform vec3 uEye;
uniform float uZ0;
uniform float uExag;
uniform vec4 uTexRect;
uniform vec2 uAlt;
uniform vec2 uOrigin;
uniform vec4 uBumpA;
uniform vec4 uBumpB;
uniform vec3 uLineV;
attribute vec3 aPos;
attribute vec4 aExtra;
varying vec4 vZoom;
varying vec3 vN;
varying vec4 vUvC;
varying vec4 vMisc;
varying vec3 vWA;
varying vec3 vRel;
void main() {
    // height suggestion being edited right now (zero when there is none)
    vec2 dA = aPos.xy - uBumpA.xy;
    vec2 dB = aPos.xy - uBumpB.xy;
    float gA = uBumpA.w * exp(-2.5 * min(dot(dA, dA) * uBumpA.z, 30.0));
    float gB = uBumpB.w * exp(-2.5 * min(dot(dB, dB) * uBumpB.z, 30.0));
    float z = aPos.z + gA + gB;
    vec2 slope = aExtra.xy - 5.0 * (uBumpA.z * gA * dA + uBumpB.z * gB * dB);
    vec3 rel = vec3(aPos.xy, (z - uZ0) * uExag) - uEye;
    gl_Position = uVP * vec4(rel, 1.0);
    vRel = rel;
    vN = vec3(-slope.x * uExag, -slope.y * uExag, 1.0);
    // xy = position in the detail tile, z = altitude in contour steps
    vWA = vec3(aPos.xy - uOrigin, z * 0.02);
    // The corduroy of a groomed run follows the fall line. Its direction as cosine / sine of TWICE
    // the angle of the slope (a smooth field, unlike the angle itself), fading out on flat ground:
    // |x| weighs stripes along x or y, |y| stripes along one of the diagonals.
    float sq = dot(slope, slope);
    vec2 cord = vec2(slope.x * slope.x - slope.y * slope.y, 2.0 * slope.x * slope.y) / max(sq, 1e-6);
    vUvC = vec4((aPos.xy - uTexRect.xy) * uTexRect.zw, cord * clamp(sq * 160.0, 0.0, 1.0));
    float d = max(length(rel), 0.001);
    vMisc = vec4(aExtra.z, d, clamp((z - uAlt.x) * uAlt.y, 0.0, 1.0), aExtra.w);
    // Metres of ground per screen pixel here (uLineV.z = pixels per metre at distance 1): about 0.05
    // in a close-up, 1 with a village in view, 3 to 5 with the whole resort. A slope seen at a flat
    // angle shows more ground per pixel: the piste lines are widened by half of that, or lines that
    // run across the view would thin out to nothing. Computed per vertex (it is smooth), so the
    // fragment shader pays nothing for it:
    //   x = metres per pixel, y = 1 / effective metres per pixel,
    //   z = half width in metres of the hairline down the middle of a run (constant on screen),
    //   w = strength of that hairline: 0 in a close-up .. 1 from the middle distance on
    float mpp = d / uLineV.z;
    float facing = clamp(abs(dot(normalize(vN), rel)) / d, 0.25, 1.0);
    float mppE = mpp * (0.5 + 0.5 / facing);
    vZoom = vec4(mpp, 1.0 / mppE, uLineV.x * mppE, clamp((mpp - ${MapPalette.LINE_FADE_FROM}) * ${MapPalette.LINE_FADE_RATE}, 0.0, 1.0));
}
"""

        /**
         * Snow: lambert sun + bluish sky ambient on the per-pixel normal (surface normal + noise detail),
         * steeper = slightly darker, higher = slightly brighter, hollows shaded, ridges lifted, a few
         * sparkles up close. The pistes are thresholded from the field texture (see the class comment).
         * The rim of the surface (fade < 1) and the far distance dissolve into the haze colour.
         */
        val FS = """
#ifdef GL_FRAGMENT_PRECISION_HIGH
precision highp float;
#else
precision mediump float;
#endif
uniform sampler2D uTex;
uniform sampler2D uNoise;
uniform vec2 uTexSize;
uniform vec3 uLight;
uniform vec3 uFogColor;
uniform vec2 uFog;
uniform float uPiste;
uniform float uPxPerM;
uniform float uTexelPx;
uniform float uCord;
varying vec4 vZoom;
varying vec3 vN;
varying vec4 vUvC;
varying vec4 vMisc;
varying vec3 vWA;
varying vec3 vRel;

// The piste fields, in three steps of rising cost:
//  1. One plain bilinear tap decides whether this pixel is anywhere near an edge (of a run, of a slow
//     area, or between two difficulties inside a run). Most of the screen is not, and stops here -
//     which is what keeps this shader affordable on a small GPU.
//  2. Near an edge the fields are reconstructed with a bicubic B-spline from four bilinear taps:
//     C2-smooth, so a threshold on it is a smooth curve instead of the kinked one of plain bilinear.
//  3. The GPU blends a bilinear tap with only 8 bits of sub-texel position. Once one texel covers
//     hundreds of pixels that turns the edge into a fine saw-tooth, so right ON an edge at such a zoom
//     the same B-spline is summed from its 16 exact texels with full-precision weights (a strip of a
//     few dozen pixels along the edge, so the 16 taps cost next to nothing).
vec4 fields(vec2 uv, float pxPerTexel) {
    vec4 t0 = texture2D(uTex, uv);
    float nearRun = abs(t0.r - 0.5);
    float nearGrade = min(abs(t0.g - ${TerrainBuilder.GRADE_CODE_RED}), abs(t0.g - ${TerrainBuilder.GRADE_CODE_BLACK}));
    if (nearRun > 0.16 && abs(t0.b - 0.5) > 0.16 && (t0.r < 0.34 || nearGrade > 0.005)) return t0;
    vec2 st = uv * uTexSize - 0.5;
    vec2 i = floor(st);
    vec2 f = st - i;
    vec2 f2 = f * f;
    vec2 f3 = f2 * f;
    vec2 w0 = (1.0 - 3.0 * f + 3.0 * f2 - f3) / 6.0;
    vec2 w1 = (4.0 - 6.0 * f2 + 3.0 * f3) / 6.0;
    vec2 w3 = f3 / 6.0;
    vec2 w2 = 1.0 - w0 - w1 - w3;
    vec2 g0 = w0 + w1;
    vec2 g1 = w2 + w3;
    vec2 d = 1.0 / uTexSize;
    vec2 p0 = (i - 0.5 + w1 / g0) * d;
    vec2 p1 = (i + 1.5 + w3 / g1) * d;
    vec4 t = g0.y * (g0.x * texture2D(uTex, p0) + g1.x * texture2D(uTex, vec2(p1.x, p0.y)))
           + g1.y * (g0.x * texture2D(uTex, vec2(p0.x, p1.y)) + g1.x * texture2D(uTex, p1));
    if (pxPerTexel < 90.0) return t;
    nearGrade = min(abs(t.g - ${TerrainBuilder.GRADE_CODE_RED}), abs(t.g - ${TerrainBuilder.GRADE_CODE_BLACK}));
    // (the gradient is nearly flat and has only 8 bits: a whole area can sit one step from a threshold,
    // so its band must stay well under one step, or all of that area would pay for the 16 taps)
    if (abs(t.r - 0.5) > 0.012 && abs(t.b - 0.5) > 0.012 && (t.r < 0.48 || nearGrade > 0.0005)) return t;
    vec2 c = (i + 0.5) * d;
    vec4 r0 = w0.x * texture2D(uTex, c + vec2(-d.x, -d.y)) + w1.x * texture2D(uTex, c + vec2(0.0, -d.y))
            + w2.x * texture2D(uTex, c + vec2(d.x, -d.y)) + w3.x * texture2D(uTex, c + vec2(2.0 * d.x, -d.y));
    vec4 r1 = w0.x * texture2D(uTex, c + vec2(-d.x, 0.0)) + w1.x * texture2D(uTex, c)
            + w2.x * texture2D(uTex, c + vec2(d.x, 0.0)) + w3.x * texture2D(uTex, c + vec2(2.0 * d.x, 0.0));
    vec4 r2 = w0.x * texture2D(uTex, c + vec2(-d.x, d.y)) + w1.x * texture2D(uTex, c + vec2(0.0, d.y))
            + w2.x * texture2D(uTex, c + d) + w3.x * texture2D(uTex, c + vec2(2.0 * d.x, d.y));
    vec4 r3 = w0.x * texture2D(uTex, c + vec2(-d.x, 2.0 * d.y)) + w1.x * texture2D(uTex, c + vec2(0.0, 2.0 * d.y))
            + w2.x * texture2D(uTex, c + vec2(d.x, 2.0 * d.y)) + w3.x * texture2D(uTex, c + 2.0 * d);
    return w0.y * r0 + w1.y * r1 + w2.y * r2 + w3.y * r3;
}

// 0..1 coverage of "field above thr" with a one-pixel soft edge; e = signed distance in pixels
float cover(float v, float thr, out float e) {
#ifdef DERIV
    // the true gradient length: exactly one pixel across the edge also in a flat, foreshortened view
    float w = max(length(vec2(dFdx(v), dFdy(v))), 0.00005);
#else
    float w = 0.05;
#endif
    e = (v - thr) / w;
    return clamp(e + 0.5, 0.0, 1.0);
}

void main() {
    float dist = vMisc.y;
    // ---- snow
    vec4 n1 = texture2D(uNoise, vWA.xy * ${1f / NOISE_TILE_M});
    vec2 bump = (n1.rg - 0.5) * 0.42;
    float inv0 = inversesqrt(dot(vN, vN));
    vec3 nd = vec3(vN.xy + bump, vN.z);
    vec3 n = nd * inversesqrt(dot(nd, nd));
    float lam0 = max(dot(vN, uLight) * inv0, 0.0);
    float lam = max(dot(n, uLight), 0.0);
    float steep = 1.0 - vN.z * inv0;
    float hollow = vMisc.w;
    // (a hollow is shaded towards blue, not towards grey: it takes the red out, hardly any blue)
    vec3 shade = (vec3(1.0) - vec3(0.16, 0.12, 0.05) * max(hollow, 0.0) - 0.08 * min(hollow, 0.0))
        * ((1.0 - 0.12 * clamp(steep * 2.4 - 0.07, 0.0, 1.0)) * (0.965 + 0.07 * n1.b));
    vec3 snow = mix(vec3(0.90, 0.94, 1.0), vec3(1.0, 1.0, 1.0), vMisc.z);
    // Snow in the shade is still SNOW: bright, and blue from the sky (never a grey). The sun adds the
    // warm rest; the relief reads from the change of hue as much as from the change of brightness.
    vec3 lit = snow * (vec3(${MapPalette.glslRaw(MapPalette.SNOW_SHADE)}) + vec3(${MapPalette.glslRaw(MapPalette.SNOW_SUN)}) * lam) * shade;
    // a few sparkles where the snow faces half way between the sun and the eye (n1.a is zero almost
    // everywhere, and its mip-maps average it away with distance)
    float spec = max(dot(n, uLight - vRel / max(dist, 0.001)) * 0.5, 0.0);
    spec *= spec;
    float glint = n1.a * spec * spec;
    // (only on sunlit snow: white dots on a shaded slope look like noise)
    lit += vec3(glint * 1.0 * clamp(lam * 4.0 - 2.2, 0.0, 1.0));
#ifdef DERIV
    // a faint contour line every 50 m of true altitude, about one pixel wide at any zoom
    float cw = fwidth(vWA.z);
    float cl = abs(fract(vWA.z - 0.5) - 0.5) / max(cw, 1e-5);
    lit *= 1.0 - 0.11 * clamp(1.5 - cl, 0.0, 1.0) * clamp(2.0 - 4.0 * cw, 0.0, 1.0);
#endif
    // ---- pistes
    vec4 t = fields(vUvC.xy, uTexelPx / max(dist, 0.001));
    // The runs are groomed SNOW, not paint: a very pale wash of the difficulty colour, so that the
    // mountain reads as a white relief first. What says "blue / red / black" is a fine line in the full
    // colour, and which line follows the zoom (vZoom, see the vertex shader) continuously:
    //   close  - a crisp line along both edges of the run, corduroy in the snow between them;
    //   middle - the edge lines fade out while a hairline down the middle of the run fades in;
    //   far    - only that hairline (the A field), a constant few pixels wide: a drawing on the relief.
    float mpp = vZoom.x;
    float er;
    float run = cover(t.r, 0.5, er) * uPiste;
    // (the A field is flat-bottomed around the centre line - it was smoothed - so the true distance
    // from the line is about sqrt(a * (a + 20 m)); thresholding a itself would give a band, not a hairline)
    float cd = t.a * ${TerrainBuilder.CENTRE_RANGE_M};
    float line = run * clamp((vZoom.z - sqrt(cd * (cd + 20.0))) * vZoom.y + 0.5, 0.0, 1.0) * vZoom.w;
    float es;
    float slow = cover(t.b, 0.5, es) * (1.0 - run) * uPiste;
#ifdef DERIV
    float gw = 1.0 / max(fwidth(t.g), 0.000004);
#else
    float gw = 20.0;
#endif
    vec3 c = lit;
    // (most of the screen is plain snow: everything below is skipped there. The derivatives above
    // are taken outside the branch, where they are defined)
    if (run + slow > 0.001) {
        float red = clamp((t.g - ${TerrainBuilder.GRADE_CODE_RED}) * gw + 0.5, 0.0, 1.0);
        float black = clamp((t.g - ${TerrainBuilder.GRADE_CODE_BLACK}) * gw + 0.5, 0.0, 1.0);
        vec3 col = mix(mix(${MapPalette.glsl(MapPalette.BLUE)}, ${MapPalette.glsl(MapPalette.RED)}, red), ${MapPalette.glsl(MapPalette.BLACK)}, black);
        // the lines along the edges: a couple of pixels just inside the edge, strongest up close and
        // gone before the run gets so slim on screen that two of them would fill it with colour
        // (the distance in pixels is only meaningful close to the edge itself)
        float edgeK = clamp(${MapPalette.EDGE_FADE_FROM} + 1.0 - mpp, 0.0, 1.0);
        float rim = clamp(1.5 - 0.5 * er, 0.0, 1.0) * edgeK * clamp(2.2 - 14.0 * abs(t.r - 0.5), 0.0, 1.0);
        float rimS = clamp(1.5 - 0.5 * es, 0.0, 1.0) * edgeK * clamp(2.2 - 14.0 * abs(t.b - 0.5), 0.0, 1.0);
        // the ink follows the light of the slope a little, so that a line does not glow in the shade
        float tone = 0.66 + 0.40 * mix(lam0, lam, 0.5);
        // groomed corduroy, only where a stripe is several pixels wide: fine ridges along the fall line,
        // in the snow itself. Four fixed stripe directions (wave vectors that are whole multiples of the
        // detail tile, so nothing jumps when the tile origin moves) are blended by the direction of the
        // slope (vUvC.zw, see the vertex shader); at most two of the four are in play. Triangle waves,
        // no trigonometry: this runs for every pixel of a close-up.
        vec3 groomed = lit;
        float cord = clamp((0.045 - mpp) * 60.0, 0.0, 1.0) * run * uCord;
        if (cord > 0.0) {
            // (true scale: a ridge every 12 cm, a handful per ski length - it shows from about 100 m in)
            vec2 kA = vUvC.z > 0.0 ? vec2(0.0, 8.0) : vec2(8.0, 0.0);
            vec2 kB = vUvC.w > 0.0 ? vec2(5.6, -5.6) : vec2(5.6, 5.6);
            float wA = abs(fract(dot(vWA.xy, kA)) - 0.5);
            float wB = abs(fract(dot(vWA.xy, kB)) - 0.5);
            float aA = abs(vUvC.z);
            float aB = abs(vUvC.w);
            groomed *= 1.0 + 0.085 * cord * (aA * wA + aB * wB - 0.25 * (aA + aB));
        }
        // slow areas: the same idea in a cool grey
        c = mix(lit, ${MapPalette.glsl(MapPalette.SLOW)} * tone, slow * (${MapPalette.SLOW_WASH} + 0.50 * rimS));
        // the wash and the edge line of the run ...
        c = mix(c, mix(groomed, col * tone, max(${MapPalette.PISTE_WASH}, ${MapPalette.EDGE_INK} * rim)), run);
        // ... and the hairline down its middle, in flat ink
        c = mix(c, col * mix(tone, 1.0, 0.7) + 0.03, ${MapPalette.LINE_INK} * line);
    }
    // ---- haze, and the rim of the surface dissolves into whatever is behind it (plain alpha, no
    // discard: a shader that may discard loses the early depth test on every pixel of the surface)
    float fog = clamp((dist - uFog.x) * uFog.y, 0.0, 0.55);
    c = mix(c, uFogColor, fog);
    float a = vMisc.x;
    gl_FragColor = vec4(c, a * a * (3.0 - 2.0 * a));
}
"""
    }
}

/**
 * The lifts: [RibbonBuilder] segments drawn as ribbons of constant width on screen (they grow a
 * little when the camera comes close, like a real cable would, but never thinner than a clean line),
 * with a darker outline. Opaque and depth-tested; MSAA smooths the outer edge.
 * GL thread only; [set] makes no GL calls.
 */
internal class LiftGl {
    private var prog = 0
    private var uVp = -1; private var uEye = -1; private var uZ0 = -1; private var uExag = -1
    private var uView = -1; private var uWidth = -1; private var uStyle = -1
    private var aPos = -1; private var aOther = -1; private var aSide = -1; private var aColor = -1
    private var buf: FloatBuffer? = null
    private var vbo = 0
    private var dirty = false
    var vertexCount = 0
        private set

    fun onSurfaceCreated(derivatives: Boolean) {
        prog = 0
        if (derivatives) prog = GlUtil.program(VS, "#extension GL_OES_standard_derivatives : enable\n#define DERIV 1\n" + FS)
        if (prog == 0) prog = GlUtil.program(VS, FS)
        if (prog != 0) {
            uVp = GLES20.glGetUniformLocation(prog, "uVP")
            uEye = GLES20.glGetUniformLocation(prog, "uEye")
            uZ0 = GLES20.glGetUniformLocation(prog, "uZ0")
            uExag = GLES20.glGetUniformLocation(prog, "uExag")
            uView = GLES20.glGetUniformLocation(prog, "uView")
            uWidth = GLES20.glGetUniformLocation(prog, "uWidth")
            uStyle = GLES20.glGetUniformLocation(prog, "uStyle")
            aPos = GLES20.glGetAttribLocation(prog, "aPos")
            aOther = GLES20.glGetAttribLocation(prog, "aOther")
            aSide = GLES20.glGetAttribLocation(prog, "aSide")
            aColor = GLES20.glGetAttribLocation(prog, "aColor")
        }
        vbo = 0
        dirty = true
    }

    fun set(data: FloatArray, floats: Int) {
        val n = floats - floats % RibbonBuilder.STRIDE
        var b = buf
        if (b == null || b.capacity() < n) {
            b = GlUtil.floatBuffer(max(n, RibbonBuilder.STRIDE * 64))
            buf = b
        }
        b.clear()
        b.put(data, 0, n)
        b.position(0)
        vertexCount = n / RibbonBuilder.STRIDE
        dirty = true
    }

    /**
     * Expects depth test + depth writes on, blending off. [density] = pixels per dp.
     * [halfM] / [maxHalfDp] = half width on the ground and its cap on screen; [outline] = strength of
     * the dark rim (0 = a plain stroke); [alpha] below 1 is for a caller that has blending on.
     * [structM] > 0: segments with a width factor above 1 (pylons, station frames) are solid things
     * that many metres thick per unit of their factor - they grow to it when the camera comes close.
     */
    fun draw(
        vpRel: FloatArray, ex: Float, ey: Float, ez: Float, zRef: Float, exag: Float,
        viewW: Int, viewH: Int, pxPerM: Float, density: Float, minHalfDp: Float = 1.25f,
        spans: IntArray? = null, spanCount: Int = 0,
        halfM: Float = 0.45f, maxHalfDp: Float = 3.0f, outline: Float = 1f, alpha: Float = 1f, structM: Float = 0f,
    ) {
        val b = buf ?: return
        if (vertexCount == 0 || prog == 0 || aPos < 0 || aOther < 0 || aSide < 0) return
        if (spans != null && spanCount == 0) return
        if (vbo == 0) {
            val ids = IntArray(1)
            GLES20.glGenBuffers(1, ids, 0)
            vbo = ids[0]
            dirty = true
            if (vbo == 0) return
        }
        GLES20.glUseProgram(prog)
        GLES20.glUniformMatrix4fv(uVp, 1, false, vpRel, 0)
        GLES20.glUniform3f(uEye, ex, ey, ez)
        GLES20.glUniform1f(uZ0, zRef)
        GLES20.glUniform1f(uExag, exag)
        GLES20.glUniform2f(uView, viewW.toFloat(), viewH.toFloat())
        // half width: a 0.9 m thick "cable" (drawn much thicker than a real one so that it reads),
        // between 1.25 dp and 3 dp on screen
        GLES20.glUniform3f(uWidth, halfM * pxPerM, minHalfDp * density, maxHalfDp * density)
        GLES20.glUniform3f(uStyle, outline, alpha, structM * pxPerM)
        GLES20.glBindBuffer(GLES20.GL_ARRAY_BUFFER, vbo)
        if (dirty) {
            b.position(0)
            GLES20.glBufferData(GLES20.GL_ARRAY_BUFFER, vertexCount * STRIDE, b, GLES20.GL_STATIC_DRAW)
            dirty = false
        }
        GLES20.glEnableVertexAttribArray(aPos)
        GLES20.glEnableVertexAttribArray(aOther)
        GLES20.glEnableVertexAttribArray(aSide)
        if (aColor >= 0) GLES20.glEnableVertexAttribArray(aColor)
        GLES20.glVertexAttribPointer(aPos, 3, GLES20.GL_FLOAT, false, STRIDE, 0)
        GLES20.glVertexAttribPointer(aOther, 3, GLES20.GL_FLOAT, false, STRIDE, 12)
        GLES20.glVertexAttribPointer(aSide, 3, GLES20.GL_FLOAT, false, STRIDE, 24)
        if (aColor >= 0) GLES20.glVertexAttribPointer(aColor, 3, GLES20.GL_FLOAT, false, STRIDE, 36)
        if (spans != null) {
            // only the parts of the buffer that can be on screen (see CullRanges)
            for (i in 0 until spanCount) {
                val first = spans[i * 2]
                val cnt = kotlin.math.min(spans[i * 2 + 1], vertexCount - first)
                if (first >= 0 && cnt > 0) GLES20.glDrawArrays(GLES20.GL_TRIANGLES, first, cnt)
            }
        } else {
            GLES20.glDrawArrays(GLES20.GL_TRIANGLES, 0, vertexCount)
        }
        GLES20.glDisableVertexAttribArray(aPos)
        GLES20.glDisableVertexAttribArray(aOther)
        GLES20.glDisableVertexAttribArray(aSide)
        if (aColor >= 0) GLES20.glDisableVertexAttribArray(aColor)
        GLES20.glBindBuffer(GLES20.GL_ARRAY_BUFFER, 0)
    }

    private companion object {
        const val STRIDE = RibbonBuilder.STRIDE * 4

        const val VS = """
uniform mat4 uVP;
uniform vec3 uEye;
uniform float uZ0;
uniform float uExag;
uniform vec2 uView;
uniform vec3 uWidth;
uniform mediump vec3 uStyle;
attribute vec3 aPos;
attribute vec3 aOther;
attribute vec3 aSide;
attribute vec3 aColor;
varying vec3 vColor;
varying vec2 vAcross;
void main() {
    vec4 ca = uVP * vec4(vec3(aPos.xy, (aPos.z - uZ0) * uExag) - uEye, 1.0);
    vec4 cb = uVP * vec4(vec3(aOther.xy, (aOther.z - uZ0) * uExag) - uEye, 1.0);
    // a segment that runs past the camera: cut it just in front of the eye, or its direction on
    // screen would be meaningless
    float eps = 0.05;
    if (ca.w < eps && cb.w > eps) ca = mix(ca, cb, (eps - ca.w) / (cb.w - ca.w));
    else if (cb.w < eps && ca.w > eps) cb = mix(cb, ca, (eps - cb.w) / (ca.w - cb.w));
    vec2 d = (cb.xy * ca.w - ca.xy * cb.w) * uView;
    float l = length(d);
    d = l > 1e-9 ? d / l : vec2(1.0, 0.0);
    float hw = clamp(uWidth.x / max(ca.w, 0.01), uWidth.y, uWidth.z) * aSide.z;
    // solid parts (width factor above 1) are never thinner than they really are
    hw = max(hw, step(1.05, aSide.z) * aSide.z * uStyle.z / max(ca.w, 0.01));
    gl_Position = ca;
    gl_Position.xy += vec2(-d.y, d.x) * (aSide.x * hw * 2.0 * ca.w) / uView;
    vColor = aColor;
    // (a hairline - width factor under 0.4 - has no room for a dark rim: it is a plain stroke of its colour)
    vAcross = vec2(aSide.y, step(0.4, aSide.z));
}
"""

        const val FS = """
precision mediump float;
uniform vec3 uStyle;
varying vec3 vColor;
varying vec2 vAcross;
void main() {
    float e = abs(vAcross.x);
#ifdef DERIV
    float w = fwidth(e);
#else
    float w = 0.08;
#endif
    float k = smoothstep(0.60 - w, 0.60 + w, e);
    vec3 core = vColor * (1.10 - 0.35 * e * e);
    gl_FragColor = vec4(mix(vColor, mix(core, vColor * 0.22, k), uStyle.x * vAcross.y), uStyle.y);
}
"""
    }
}
