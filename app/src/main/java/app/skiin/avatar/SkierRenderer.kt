package app.skiin.avatar

import android.opengl.GLES20
import android.opengl.Matrix
import android.util.Log
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import java.nio.ShortBuffer
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Draws the cute low-poly skier / snowboarder, built procedurally from primitives (rounded boxes and
 * ellipsoids, see [SkierMesh]), with lambert + hemisphere ambient + rim lighting and a soft blob shadow.
 * No model files. OpenGL ES 2.0 only.
 *
 * Threading: every method must be called on a GL thread with a current OpenGL ES 2.0+ context.
 * One instance per GL context (the viewer and the avatar editor each create their own).
 *
 * GL state contract. ENTRY state guaranteed by the caller: GL_DEPTH_TEST enabled, depth writes on
 * (glDepthMask(true)), GL_BLEND disabled, GL_CULL_FACE disabled. [draw] changes the current program,
 * bound buffers, vertex attrib arrays 0..2 and the blend function (to SRC_ALPHA, ONE_MINUS_SRC_ALPHA),
 * and on EXIT re-applies exactly that entry state, unbinds GL_ARRAY_BUFFER / GL_ELEMENT_ARRAY_BUFFER
 * and disables attrib arrays 0..2. The caller re-binds its own program / buffers / attrib arrays /
 * blend function afterwards.
 */
class SkierRenderer {

    /** Soft blob shadow under the character (on by default). */
    @Volatile
    var shadowEnabled: Boolean = true

    private var ready = false

    private var program = 0
    private var uMvp = -1
    private var uModel = -1
    private var uEye = -1
    private var uLight = -1
    private var uPal = -1

    private var shadowProgram = 0
    private var uShadowMvp = -1
    private var uShadowRadius = -1
    private var uShadowAlpha = -1
    private var uShadowOff = -1
    private var uShadowSoft = -1
    private val shadowModel = FloatArray(16)

    private var drapeProgram = 0
    private var uDrapeVp = -1
    private var uDrapeAlpha = -1
    private var uDrapeSoft = -1
    private val drapeVerts: FloatBuffer =
        ByteBuffer.allocateDirect((DRAPE_N + 1) * (DRAPE_N + 1) * 5 * 4).order(ByteOrder.nativeOrder()).asFloatBuffer()
    private val drapeIdx: ShortBuffer =
        ByteBuffer.allocateDirect(DRAPE_N * DRAPE_N * 6 * 2).order(ByteOrder.nativeOrder()).asShortBuffer().apply {
            val side = DRAPE_N + 1
            for (j in 0 until DRAPE_N) {
                for (i in 0 until DRAPE_N) {
                    val a = j * side + i
                    put(a.toShort()); put((a + 1).toShort()); put((a + side + 1).toShort())
                    put(a.toShort()); put((a + side + 1).toShort()); put((a + side).toShort())
                }
            }
            position(0)
        }
    private val shadowMvp = FloatArray(16)

    private val buffers = IntArray(7) // ski vbo/ibo, board vbo/ibo, pedestal vbo/ibo, shadow quad
    private var skiCount = 0
    private var boardCount = 0
    private var pedestalCount = 0

    private val model = FloatArray(16)
    private val mvp = FloatArray(16)
    private val inv = FloatArray(16)
    private val eye = FloatArray(3)
    private val light = FloatArray(3)
    private val palette = FloatArray(SkierMesh.PART_COUNT * 3)
    private var paletteConfig: AvatarConfig? = null

    /**
     * (Re)creates shaders and vertex buffers. Call from GLSurfaceView.Renderer.onSurfaceCreated
     * (also after a context loss). Never throws; on shader failure [draw] becomes a no-op.
     */
    fun onSurfaceCreated() {
        ready = false
        try {
            // Old ids belong to a lost context: forget them, never delete (they could alias new objects).
            program = buildProgram(BODY_VS, BODY_FS, arrayOf("a_pos", "a_nrm", "a_part"))
            shadowProgram = buildProgram(SHADOW_VS, SHADOW_FS, arrayOf("a_pos"))
            if (program == 0 || shadowProgram == 0) return
            // optional (see Ground): without it the shadows are simply flat
            drapeProgram = buildProgram(DRAPE_VS, SHADOW_FS, arrayOf("a_pos", "a_uv"))
            if (drapeProgram != 0) {
                uDrapeVp = GLES20.glGetUniformLocation(drapeProgram, "u_vp")
                uDrapeAlpha = GLES20.glGetUniformLocation(drapeProgram, "u_alpha")
                uDrapeSoft = GLES20.glGetUniformLocation(drapeProgram, "u_soft")
            }

            uMvp = GLES20.glGetUniformLocation(program, "u_mvp")
            uModel = GLES20.glGetUniformLocation(program, "u_model")
            uEye = GLES20.glGetUniformLocation(program, "u_eye")
            uLight = GLES20.glGetUniformLocation(program, "u_light")
            uPal = uniformArray(program, "u_pal")
            val uGloss = uniformArray(program, "u_gloss")
            GLES20.glUseProgram(program)
            if (uGloss >= 0) GLES20.glUniform1fv(uGloss, SkierMesh.PART_COUNT, GLOSS, 0)

            uShadowMvp = GLES20.glGetUniformLocation(shadowProgram, "u_mvp")
            uShadowRadius = GLES20.glGetUniformLocation(shadowProgram, "u_radius")
            uShadowAlpha = GLES20.glGetUniformLocation(shadowProgram, "u_alpha")
            uShadowOff = GLES20.glGetUniformLocation(shadowProgram, "u_off")
            uShadowSoft = GLES20.glGetUniformLocation(shadowProgram, "u_soft")

            GLES20.glGenBuffers(buffers.size, buffers, 0)
            skiCount = upload(SkierMesh.ski, buffers[0], buffers[1])
            boardCount = upload(SkierMesh.board, buffers[2], buffers[3])
            pedestalCount = upload(SkierMesh.pedestal, buffers[4], buffers[5])

            val quad = floatArrayOf(-1f, -1f, 1f, -1f, -1f, 1f, 1f, 1f)
            val qb = ByteBuffer.allocateDirect(quad.size * 4).order(ByteOrder.nativeOrder()).asFloatBuffer()
            qb.put(quad).position(0)
            GLES20.glBindBuffer(GLES20.GL_ARRAY_BUFFER, buffers[6])
            GLES20.glBufferData(GLES20.GL_ARRAY_BUFFER, quad.size * 4, qb, GLES20.GL_STATIC_DRAW)
            GLES20.glBindBuffer(GLES20.GL_ARRAY_BUFFER, 0)
            GLES20.glBindBuffer(GLES20.GL_ELEMENT_ARRAY_BUFFER, 0)
            GLES20.glUseProgram(0)

            paletteConfig = null
            ready = true
        } catch (t: Throwable) {
            Log.w(TAG, "avatar renderer init failed", t)
            ready = false
        }
    }

    /**
     * Draws one character.
     *
     * @param viewProj 4x4 column-major projection * view matrix (android.opengl.Matrix layout, 16 floats)
     * @param worldPos float[3] = position of the character's FEET in world space: x east, y north, z up, metres
     *        (the caller has already applied vertical exaggeration to z)
     * @param headingDeg compass heading the character faces: 0 = north (+y), 90 = east (+x), clockwise
     * @param scaleMeters total character height in world units (the viewer grows it with camera distance, min ~3 m)
     * @param config colours and ski / snowboard mode
     * @param lightDir float[3] normalised direction TOWARDS the light in world space (e.g. {0.4, 0.3, 0.86})
     * @param slopeX optional: dz/dx of the ground under the feet, in the caller's world space (after
     *        vertical exaggeration). With [slopeY] it makes the character lean with the slope it stands
     *        on (up to about 32 degrees) instead of standing bolt upright. 0, 0 = level ground.
     * @param slopeY optional: dz/dy of the ground, see [slopeX]
     * @param groundSlopeX optional: the TRUE dz/dx of the ground (same space), used only to lay the
     *        shadows on the snow. Defaults to [slopeX]; differs when the caller damps the lean.
     * @param groundSlopeY optional: the true dz/dy of the ground, see [groundSlopeX]
     * @param ground optional: the height of the ground around the character. When given, the shadows
     *        are draped over the real surface (a small grid that follows every bump) instead of lying
     *        on one flat plane, which a rough slope would cut off with a hard edge.
     */
    fun draw(
        viewProj: FloatArray,
        worldPos: FloatArray,
        headingDeg: Float,
        scaleMeters: Float,
        config: AvatarConfig,
        lightDir: FloatArray,
        slopeX: Float = 0f,
        slopeY: Float = 0f,
        groundSlopeX: Float = slopeX,
        groundSlopeY: Float = slopeY,
        ground: Ground? = null,
    ) {
        if (!ready) return
        if (viewProj.size < 16 || worldPos.size < 3) return
        if (!(scaleMeters > 0f) || scaleMeters.isInfinite()) return
        if (worldPos[0].isNaN() || worldPos[1].isNaN() || worldPos[2].isNaN()) return
        try {
            val heading = if (headingDeg.isNaN() || headingDeg.isInfinite()) 0f else headingDeg
            prepare(viewProj, worldPos, heading, scaleMeters, lightDir, slopeX, slopeY)

            if (shadowEnabled) {
                val board = config.mode == AvatarConfig.Mode.SNOWBOARD
                drawShadows(viewProj, worldPos, heading, scaleMeters, groundSlopeX, groundSlopeY, board, ground)
            }

            if (config != paletteConfig) {
                fillPalette(config)
                paletteConfig = config
            }
            if (config.mode == AvatarConfig.Mode.SNOWBOARD) {
                drawMesh(buffers[2], buffers[3], boardCount)
            } else {
                drawMesh(buffers[0], buffers[1], skiCount)
            }
        } catch (t: Throwable) {
            Log.w(TAG, "avatar draw failed", t)
        } finally {
            restoreState()
        }
    }

    /**
     * Draws a round snow mound whose top centre is at [worldPos] (used by the editor preview as a stand).
     * Same GL state contract as [draw].
     */
    fun drawPedestal(viewProj: FloatArray, worldPos: FloatArray, radiusMeters: Float, lightDir: FloatArray) {
        if (!ready || viewProj.size < 16 || worldPos.size < 3 || !(radiusMeters > 0f)) return
        try {
            prepare(viewProj, worldPos, 0f, radiusMeters, lightDir)
            // The palette is shared with the character; only the snow slot matters here and it is constant.
            if (paletteConfig == null) {
                fillPalette(AvatarConfig.DEFAULT)
                paletteConfig = AvatarConfig.DEFAULT
            }
            drawMesh(buffers[4], buffers[5], pedestalCount)
        } catch (t: Throwable) {
            Log.w(TAG, "pedestal draw failed", t)
        } finally {
            restoreState()
        }
    }

    /** Optional: frees GL objects (call on the GL thread before the context goes away). Safe to skip. */
    fun release() {
        if (!ready) return
        ready = false
        try {
            GLES20.glDeleteBuffers(buffers.size, buffers, 0)
            GLES20.glDeleteProgram(program)
            GLES20.glDeleteProgram(shadowProgram)
            if (drapeProgram != 0) GLES20.glDeleteProgram(drapeProgram)
        } catch (_: Throwable) {
        }
        program = 0
        shadowProgram = 0
        drapeProgram = 0
    }

    // ---------------------------------------------------------------------- internals

    /** Computes model, mvp, eye position and the normalised light for this draw. */
    private fun prepare(
        viewProj: FloatArray, pos: FloatArray, headingDeg: Float, scale: Float, lightDir: FloatArray,
        slopeX: Float = 0f, slopeY: Float = 0f,
    ) {
        Matrix.setIdentityM(model, 0)
        Matrix.translateM(model, 0, pos[0], pos[1], pos[2])
        val steep = sqrt(slopeX * slopeX + slopeY * slopeY)
        if (steep > 1e-4f && !steep.isNaN() && !steep.isInfinite()) {
            // Lean with the ground: turn "up" towards the surface normal (-slopeX, -slopeY, 1).
            val lean = Math.toDegrees(Math.atan(steep.toDouble())).toFloat().coerceAtMost(32f)
            Matrix.rotateM(model, 0, lean, slopeY / steep, -slopeX / steep, 0f)
        }
        // Model forward is +y; compass headings turn clockwise, GL rotations counter-clockwise.
        Matrix.rotateM(model, 0, -headingDeg, 0f, 0f, 1f)
        Matrix.scaleM(model, 0, scale, scale, scale)
        Matrix.multiplyMM(mvp, 0, viewProj, 0, model, 0)

        // Camera position = the point every view ray passes through = inverse(viewProj) * (0,0,1,0).
        var haveEye = false
        if (Matrix.invertM(inv, 0, viewProj, 0)) {
            val w = inv[11]
            if (abs(w) > 1e-12f) {
                eye[0] = inv[8] / w; eye[1] = inv[9] / w; eye[2] = inv[10] / w
                haveEye = !(eye[0].isNaN() || eye[1].isNaN() || eye[2].isNaN())
            } else {
                // Orthographic projection: the eye is infinitely far against the view direction.
                val l = sqrt(inv[8] * inv[8] + inv[9] * inv[9] + inv[10] * inv[10])
                if (l > 1e-12f) {
                    val far = 1.0e5f / l
                    eye[0] = pos[0] - inv[8] * far; eye[1] = pos[1] - inv[9] * far; eye[2] = pos[2] - inv[10] * far
                    haveEye = true
                }
            }
        }
        if (!haveEye) {
            eye[0] = pos[0]; eye[1] = pos[1] - scale * 10f; eye[2] = pos[2] + scale * 10f
        }

        var lx = 0.4f; var ly = 0.3f; var lz = 0.86f
        if (lightDir.size >= 3) {
            val l = sqrt(lightDir[0] * lightDir[0] + lightDir[1] * lightDir[1] + lightDir[2] * lightDir[2])
            if (l > 1e-6f && !l.isNaN()) {
                lx = lightDir[0] / l; ly = lightDir[1] / l; lz = lightDir[2] / l
            }
        }
        light[0] = lx; light[1] = ly; light[2] = lz
    }

    private fun drawMesh(vbo: Int, ibo: Int, count: Int) {
        if (count <= 0) return
        GLES20.glUseProgram(program)
        GLES20.glUniformMatrix4fv(uMvp, 1, false, mvp, 0)
        GLES20.glUniformMatrix4fv(uModel, 1, false, model, 0)
        GLES20.glUniform3f(uEye, eye[0], eye[1], eye[2])
        GLES20.glUniform3f(uLight, light[0], light[1], light[2])
        GLES20.glUniform3fv(uPal, SkierMesh.PART_COUNT, palette, 0)

        val stride = SkierMesh.STRIDE_FLOATS * 4
        GLES20.glBindBuffer(GLES20.GL_ARRAY_BUFFER, vbo)
        GLES20.glBindBuffer(GLES20.GL_ELEMENT_ARRAY_BUFFER, ibo)
        GLES20.glEnableVertexAttribArray(0)
        GLES20.glEnableVertexAttribArray(1)
        GLES20.glEnableVertexAttribArray(2)
        GLES20.glVertexAttribPointer(0, 3, GLES20.GL_FLOAT, false, stride, 0)
        GLES20.glVertexAttribPointer(1, 3, GLES20.GL_FLOAT, false, stride, 12)
        GLES20.glVertexAttribPointer(2, 1, GLES20.GL_FLOAT, false, stride, 24)
        GLES20.glDrawElements(GLES20.GL_TRIANGLES, count, GLES20.GL_UNSIGNED_SHORT, 0)
    }

    /**
     * Two soft blobs laid on the ground plane (which follows the slope under the feet): a tight dark
     * contact shadow under the skis / board, and a longer, fainter one cast away from the sun. Drawn
     * with a small polygon offset so they never z-fight with the snow.
     */
    private fun drawShadows(
        viewProj: FloatArray, pos: FloatArray, headingDeg: Float, scale: Float,
        slopeX: Float, slopeY: Float, board: Boolean, ground: Ground?,
    ) {
        val lh = sqrt(light[0] * light[0] + light[1] * light[1])
        val h = Math.toRadians(headingDeg.toDouble())
        if (ground != null && drapeProgram != 0) {
            GLES20.glEnable(GLES20.GL_BLEND)
            GLES20.glBlendFunc(GLES20.GL_SRC_ALPHA, GLES20.GL_ONE_MINUS_SRC_ALPHA)
            GLES20.glDepthMask(false)
            GLES20.glEnable(GLES20.GL_POLYGON_OFFSET_FILL)
            GLES20.glPolygonOffset(-1f, -6f)
            GLES20.glUseProgram(drapeProgram)
            GLES20.glUniformMatrix4fv(uDrapeVp, 1, false, viewProj, 0)
            GLES20.glBindBuffer(GLES20.GL_ARRAY_BUFFER, 0)
            GLES20.glBindBuffer(GLES20.GL_ELEMENT_ARRAY_BUFFER, 0)
            GLES20.glEnableVertexAttribArray(0)
            GLES20.glEnableVertexAttribArray(1)
            if (lh > 0.05f && light[2] > 0.05f) {
                val t = (lh / light[2]).coerceAtMost(1.6f)
                drapeBlob(pos, -light[0] / lh, -light[1] / lh, 0.30f + 0.36f * t, 0.30f, 0.40f * t, scale, 0.10f, 0.34f, ground)
            }
            drapeBlob(
                pos, sin(h).toFloat(), cos(h).toFloat(), if (board) 0.60f else 0.64f, if (board) 0.36f else 0.40f,
                0f, scale, 0.40f, 0.55f, ground,
            )
            GLES20.glDisableVertexAttribArray(1)
            GLES20.glDisable(GLES20.GL_POLYGON_OFFSET_FILL)
            GLES20.glDepthMask(true)
            GLES20.glDisable(GLES20.GL_BLEND)
            return
        }
        var gx = if (slopeX.isNaN() || slopeX.isInfinite()) 0f else slopeX
        var gy = if (slopeY.isNaN() || slopeY.isInfinite()) 0f else slopeY
        val steep = sqrt(gx * gx + gy * gy)
        if (steep > 2.5f) {
            gx *= 2.5f / steep
            gy *= 2.5f / steep
        }
        GLES20.glEnable(GLES20.GL_BLEND)
        GLES20.glBlendFunc(GLES20.GL_SRC_ALPHA, GLES20.GL_ONE_MINUS_SRC_ALPHA)
        GLES20.glDepthMask(false)
        GLES20.glEnable(GLES20.GL_POLYGON_OFFSET_FILL)
        GLES20.glPolygonOffset(-1f, -6f)
        GLES20.glUseProgram(shadowProgram)
        GLES20.glBindBuffer(GLES20.GL_ARRAY_BUFFER, buffers[6])
        GLES20.glEnableVertexAttribArray(0)
        GLES20.glVertexAttribPointer(0, 2, GLES20.GL_FLOAT, false, 8, 0)

        // cast shadow: away from the sun, longer the lower the sun stands
        if (lh > 0.05f && light[2] > 0.05f) {
            val t = (lh / light[2]).coerceAtMost(1.6f)
            shadowPlane(viewProj, pos, -light[0] / lh, -light[1] / lh, gx, gy, scale)
            GLES20.glUniformMatrix4fv(uShadowMvp, 1, false, shadowMvp, 0)
            GLES20.glUniform2f(uShadowRadius, 0.30f + 0.36f * t, 0.30f)
            GLES20.glUniform2f(uShadowOff, 0.40f * t, 0f)
            GLES20.glUniform1f(uShadowSoft, 0.10f)
            GLES20.glUniform1f(uShadowAlpha, 0.34f)
            GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4)
        }
        // contact shadow: along the skis / board
        shadowPlane(viewProj, pos, sin(h).toFloat(), cos(h).toFloat(), gx, gy, scale)
        GLES20.glUniformMatrix4fv(uShadowMvp, 1, false, shadowMvp, 0)
        GLES20.glUniform2f(uShadowRadius, if (board) 0.60f else 0.64f, if (board) 0.36f else 0.40f)
        GLES20.glUniform2f(uShadowOff, 0f, 0f)
        GLES20.glUniform1f(uShadowSoft, 0.40f)
        GLES20.glUniform1f(uShadowAlpha, 0.55f)
        GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4)

        GLES20.glDisable(GLES20.GL_POLYGON_OFFSET_FILL)
        GLES20.glDepthMask(true)
        GLES20.glDisable(GLES20.GL_BLEND)
    }

    /**
     * One soft elliptical blob as a (DRAPE_N x DRAPE_N) grid whose every vertex sits on the ground:
     * centred [offset] character heights from the feet along the horizontal direction (ux, uy), with
     * half axes [along] and [across] (character heights).
     */
    private fun drapeBlob(
        pos: FloatArray, ux: Float, uy: Float, along: Float, across: Float, offset: Float, scale: Float,
        soft: Float, alpha: Float, ground: Ground,
    ) {
        val n = DRAPE_N
        val cx = pos[0] + ux * offset * scale
        val cy = pos[1] + uy * offset * scale
        val ax = ux * along * scale
        val ay = uy * along * scale
        val bx = -uy * across * scale
        val by = ux * across * scale
        val lift = 0.012f * scale
        val b = drapeVerts
        b.position(0)
        for (j in 0..n) {
            val t = -1f + 2f * j / n
            for (i in 0..n) {
                val s = -1f + 2f * i / n
                val x = cx + ax * s + bx * t
                val y = cy + ay * s + by * t
                var z = ground.z(x, y)
                if (z.isNaN()) z = pos[2]
                b.put(x); b.put(y); b.put(z + lift); b.put(s); b.put(t)
            }
        }
        GLES20.glUniform1f(uDrapeSoft, soft)
        GLES20.glUniform1f(uDrapeAlpha, alpha)
        b.position(0)
        GLES20.glVertexAttribPointer(0, 3, GLES20.GL_FLOAT, false, 20, b)
        b.position(3)
        GLES20.glVertexAttribPointer(1, 2, GLES20.GL_FLOAT, false, 20, b)
        drapeIdx.position(0)
        GLES20.glDrawElements(GLES20.GL_TRIANGLES, n * n * 6, GLES20.GL_UNSIGNED_SHORT, drapeIdx)
        b.position(0)
    }

    /**
     * shadowMvp = viewProj * (frame on the ground plane at [pos]): x axis = the horizontal direction
     * (ux, uy) laid onto the slope, z axis = the ground normal, all scaled by [scale].
     */
    private fun shadowPlane(viewProj: FloatArray, pos: FloatArray, ux: Float, uy: Float, gx: Float, gy: Float, scale: Float) {
        var ax = ux
        var ay = uy
        var az = gx * ux + gy * uy
        val al = sqrt(ax * ax + ay * ay + az * az)
        ax /= al; ay /= al; az /= al
        val nl = sqrt(gx * gx + gy * gy + 1f)
        val nx = -gx / nl
        val ny = -gy / nl
        val nz = 1f / nl
        val bx = ny * az - nz * ay
        val by = nz * ax - nx * az
        val bz = nx * ay - ny * ax
        val m = shadowModel
        m[0] = ax * scale; m[1] = ay * scale; m[2] = az * scale; m[3] = 0f
        m[4] = bx * scale; m[5] = by * scale; m[6] = bz * scale; m[7] = 0f
        m[8] = nx * scale; m[9] = ny * scale; m[10] = nz * scale; m[11] = 0f
        m[12] = pos[0]; m[13] = pos[1]; m[14] = pos[2]; m[15] = 1f
        Matrix.multiplyMM(shadowMvp, 0, viewProj, 0, m, 0)
    }

    /** Re-applies the entry state of the contract. */
    private fun restoreState() {
        try {
            GLES20.glDisableVertexAttribArray(0)
            GLES20.glDisableVertexAttribArray(1)
            GLES20.glDisableVertexAttribArray(2)
            GLES20.glBindBuffer(GLES20.GL_ARRAY_BUFFER, 0)
            GLES20.glBindBuffer(GLES20.GL_ELEMENT_ARRAY_BUFFER, 0)
            GLES20.glDisable(GLES20.GL_BLEND)
            GLES20.glDisable(GLES20.GL_POLYGON_OFFSET_FILL)
            GLES20.glDisable(GLES20.GL_CULL_FACE)
            GLES20.glDepthMask(true)
            GLES20.glEnable(GLES20.GL_DEPTH_TEST)
        } catch (_: Throwable) {
        }
    }

    private fun fillPalette(c: AvatarConfig) {
        put(SkierMesh.P_JACKET, c.jacket)
        put(SkierMesh.P_PANTS, c.pants)
        put(SkierMesh.P_HELMET, c.helmet)
        put(SkierMesh.P_GOGGLES, c.goggles)
        put(SkierMesh.P_GEAR, c.gear)
        put(SkierMesh.P_BOOTS, c.boots)
        put(SkierMesh.P_SKIN, 1.00f, 0.80f, 0.66f)
        put(SkierMesh.P_DARK, 0.13f, 0.14f, 0.18f)
        put(SkierMesh.P_METAL, 0.80f, 0.82f, 0.86f)
        put(SkierMesh.P_SNOW, 0.93f, 0.96f, 1.00f)
        put(SkierMesh.P_BLUSH, 1.00f, 0.58f, 0.56f)
        // Mittens: the helmet colour, unless that would melt into the jacket - then the pants colour.
        put(SkierMesh.P_MITTEN, if (c.helmet != c.jacket) c.helmet else c.pants)
        // Goggle frame + strap: a deep shade of the lens colour.
        val g = SkierMesh.P_GOGGLES * 3
        put(SkierMesh.P_STRAP, palette[g] * 0.30f + 0.05f, palette[g + 1] * 0.30f + 0.05f, palette[g + 2] * 0.30f + 0.06f)
        // Bindings / board stripe: contrast with the gear colour (lighter on dark gear, darker on light gear).
        val s = SkierMesh.P_GEAR * 3
        val lum = 0.30f * palette[s] + 0.59f * palette[s + 1] + 0.11f * palette[s + 2]
        if (lum < 0.30f) {
            put(SkierMesh.P_GEAR2, palette[s] * 0.5f + 0.42f, palette[s + 1] * 0.5f + 0.42f, palette[s + 2] * 0.5f + 0.45f)
        } else {
            put(SkierMesh.P_GEAR2, palette[s] * 0.42f, palette[s + 1] * 0.42f, palette[s + 2] * 0.45f)
        }
    }

    private fun put(slot: Int, argb: Int) {
        put(slot, ((argb shr 16) and 0xFF) / 255f, ((argb shr 8) and 0xFF) / 255f, (argb and 0xFF) / 255f)
    }

    private fun put(slot: Int, r: Float, g: Float, b: Float) {
        palette[slot * 3] = r
        palette[slot * 3 + 1] = g
        palette[slot * 3 + 2] = b
    }

    private fun upload(mesh: SkierMesh, vbo: Int, ibo: Int): Int {
        val vb = ByteBuffer.allocateDirect(mesh.vertices.size * 4).order(ByteOrder.nativeOrder()).asFloatBuffer()
        vb.put(mesh.vertices).position(0)
        GLES20.glBindBuffer(GLES20.GL_ARRAY_BUFFER, vbo)
        GLES20.glBufferData(GLES20.GL_ARRAY_BUFFER, mesh.vertices.size * 4, vb, GLES20.GL_STATIC_DRAW)
        val ib = ByteBuffer.allocateDirect(mesh.indices.size * 2).order(ByteOrder.nativeOrder()).asShortBuffer()
        ib.put(mesh.indices).position(0)
        GLES20.glBindBuffer(GLES20.GL_ELEMENT_ARRAY_BUFFER, ibo)
        GLES20.glBufferData(GLES20.GL_ELEMENT_ARRAY_BUFFER, mesh.indices.size * 2, ib, GLES20.GL_STATIC_DRAW)
        return mesh.indexCount
    }

    private fun uniformArray(prog: Int, name: String): Int {
        val loc = GLES20.glGetUniformLocation(prog, "$name[0]")
        return if (loc >= 0) loc else GLES20.glGetUniformLocation(prog, name)
    }

    private fun buildProgram(vs: String, fs: String, attribs: Array<String>): Int {
        val v = compile(GLES20.GL_VERTEX_SHADER, vs)
        val f = compile(GLES20.GL_FRAGMENT_SHADER, fs)
        if (v == 0 || f == 0) return 0
        val p = GLES20.glCreateProgram()
        if (p == 0) return 0
        GLES20.glAttachShader(p, v)
        GLES20.glAttachShader(p, f)
        for (i in attribs.indices) GLES20.glBindAttribLocation(p, i, attribs[i])
        GLES20.glLinkProgram(p)
        val status = IntArray(1)
        GLES20.glGetProgramiv(p, GLES20.GL_LINK_STATUS, status, 0)
        GLES20.glDeleteShader(v)
        GLES20.glDeleteShader(f)
        if (status[0] == 0) {
            Log.w(TAG, "link failed: " + GLES20.glGetProgramInfoLog(p))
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
            Log.w(TAG, "compile failed: " + GLES20.glGetShaderInfoLog(s))
            GLES20.glDeleteShader(s)
            return 0
        }
        return s
    }

    /**
     * Height of the ground at (x, y) in the caller's world space (the space of `worldPos`, after any
     * vertical exaggeration); NaN where it is unknown. Called on the GL thread, many times per frame.
     */
    fun interface Ground {
        fun z(x: Float, y: Float): Float
    }

    companion object {
        private const val TAG = "SkierRenderer"

        /** Cells per side of the draped shadow grid. */
        private const val DRAPE_N = 8

        private const val DRAPE_VS = """
uniform mat4 u_vp;
attribute vec3 a_pos;
attribute vec2 a_uv;
varying vec2 v_uv;
void main() {
    v_uv = a_uv;
    gl_Position = u_vp * vec4(a_pos, 1.0);
}
"""

        /**
         * Compass heading in degrees (0 = north, clockwise, 0..360) from fix 1 to fix 2, for devices whose
         * last fix has no bearing. Returns [fallback] when the two fixes are closer than ~[minDistanceM].
         */
        @JvmStatic
        @JvmOverloads
        fun headingBetween(
            lat1: Double, lon1: Double, lat2: Double, lon2: Double,
            fallback: Float = 0f, minDistanceM: Double = 2.0,
        ): Float {
            val north = (lat2 - lat1) * 111_320.0
            val east = (lon2 - lon1) * 111_320.0 * cos(Math.toRadians((lat1 + lat2) * 0.5))
            if (north.isNaN() || east.isNaN()) return fallback
            if (north * north + east * east < minDistanceM * minDistanceM) return fallback
            val deg = Math.toDegrees(atan2(east, north)).toFloat()
            return if (deg < 0f) deg + 360f else deg
        }

        /** Unit vector (east, north) of a compass heading; handy for callers that smooth headings. */
        @JvmStatic
        fun headingVector(headingDeg: Float): FloatArray {
            val r = Math.toRadians(headingDeg.toDouble())
            return floatArrayOf(sin(r).toFloat(), cos(r).toFloat())
        }

        /** Specular strength per palette slot: glossy lens and helmet, waxed gear, matte cloth. */
        private val GLOSS = floatArrayOf(
            0.06f, 0.05f, 0.45f, 1.00f, 0.30f, 0.18f, 0.03f, 0.10f, 0.10f, 0.50f, 0.05f, 0.25f, 0.04f, 0.0f,
        )

        private const val BODY_VS = """
uniform mat4 u_mvp;
uniform mat4 u_model;
uniform vec3 u_eye;
uniform vec3 u_pal[14];
uniform float u_gloss[14];
attribute vec3 a_pos;
attribute vec3 a_nrm;
attribute float a_part;
varying vec3 v_n;
varying vec3 v_view;
varying vec3 v_col;
varying float v_gloss;
varying float v_h;
void main() {
    vec4 wp = u_model * vec4(a_pos, 1.0);
    v_n = normalize((u_model * vec4(a_nrm, 0.0)).xyz);
    v_view = normalize(u_eye - wp.xyz);
    int i = int(a_part + 0.5);
    v_col = u_pal[i];
    v_gloss = u_gloss[i];
    v_h = a_pos.z;
    gl_Position = u_mvp * vec4(a_pos, 1.0);
}
"""

        private const val BODY_FS = """
precision mediump float;
uniform vec3 u_light;
varying vec3 v_n;
varying vec3 v_view;
varying vec3 v_col;
varying float v_gloss;
varying float v_h;
void main() {
    vec3 N = normalize(v_n);
    vec3 V = normalize(v_view);
    float ndl = dot(N, u_light);
    float diff = clamp(ndl * 0.6 + 0.4, 0.0, 1.0);
    diff *= diff;
    vec3 amb = mix(vec3(0.36, 0.38, 0.48), vec3(0.50, 0.58, 0.74), N.z * 0.5 + 0.5);
    float ao = mix(0.68, 1.0, smoothstep(0.0, 0.30, v_h));
    vec3 c = v_col * (amb + vec3(1.0, 0.96, 0.88) * diff * 0.64) * ao;
    float fres = 1.0 - max(dot(N, V), 0.0);
    float rim = fres * fres * fres * (0.35 + 0.65 * clamp(ndl * 0.5 + 0.5, 0.0, 1.0));
    c += vec3(0.55, 0.72, 1.0) * rim * 0.45;
    vec3 H = normalize(u_light + V);
    c += vec3(pow(max(dot(N, H), 0.0), 40.0) * v_gloss);
    gl_FragColor = vec4(c, 1.0);
}
"""

        private const val SHADOW_VS = """
uniform mat4 u_mvp;
uniform vec2 u_radius;
uniform vec2 u_off;
attribute vec2 a_pos;
varying vec2 v_uv;
void main() {
    v_uv = a_pos;
    gl_Position = u_mvp * vec4(a_pos * u_radius + u_off, 0.012, 1.0);
}
"""

        private const val SHADOW_FS = """
precision mediump float;
uniform float u_alpha;
uniform float u_soft;
varying vec2 v_uv;
void main() {
    float d = length(v_uv);
    float a = (1.0 - smoothstep(u_soft, 1.0, d)) * u_alpha;
    gl_FragColor = vec4(0.02, 0.06, 0.16, a);
}
"""
    }
}
