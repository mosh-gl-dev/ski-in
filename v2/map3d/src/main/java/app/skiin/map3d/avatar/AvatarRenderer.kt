package app.skiin.map3d.avatar

import android.opengl.GLES30
import android.opengl.GLSurfaceView
import android.util.Log
import app.skiin.core.avatar.Avatar
import app.skiin.map3d.GlUtil
import javax.microedition.khronos.egl.EGLConfig
import javax.microedition.khronos.opengles.GL10

/**
 * Draws the backdrop and the figure. The UI thread hands over [avatar] and [yawDeg]; a new colour is a new set of
 * uniforms on the next frame, and only a new "מי אני" or "גיל" builds the mesh again (a few thousand triangles,
 * well under the 100 ms spec 05 allows for a change to show).
 */
internal class AvatarRenderer : GLSurfaceView.Renderer {
    @Volatile var avatar: Avatar = Avatar.DEFAULT
    @Volatile var yawDeg: Float = AvatarViewRules.START_YAW_DEG
    /** Backdrop colours, ARGB: sky top, sky at the snow line, far snow, near snow. */
    @Volatile var backdrop = intArrayOf(0xFF0F1B36.toInt(), 0xFF1C3A66.toInt(), 0xFFC3D2EC.toInt(), 0xFFFFFFFF.toInt())
    /** Called on the GL thread after the first frame that shows the figure, and when nothing can be drawn. */
    var onFirstFrame: (() -> Unit)? = null
    var onFailed: (() -> Unit)? = null

    private val cam = SkierCamera()
    private var aspect = 1.0
    private var back = 0
    private var fig = 0
    private var vao = 0
    private var vbo = 0
    private var ibo = 0
    private var emptyVao = 0
    private var mesh: SkierMesh? = null
    private var paintFor: Avatar? = null
    private var paint: SkierPaint? = null
    private var shown = false
    private var dead = false
    private val loc = HashMap<String, Int>()

    override fun onSurfaceCreated(gl: GL10?, config: EGLConfig?) {
        try {
            back = GlUtil.program("avatarBack", AvatarShaders.BACK_VS, AvatarShaders.BACK_FS)
            fig = GlUtil.program("avatarFigure", AvatarShaders.FIG_VS, AvatarShaders.FIG_FS)
            if (back == 0 || fig == 0) return fail("program")
            vao = GlUtil.newVertexArray()
            emptyVao = GlUtil.newVertexArray()
            vbo = GlUtil.newBuffer()
            ibo = GlUtil.newBuffer()
            mesh = null                                  // a lost context lost its buffers too
            loc.clear()
            dead = false
        } catch (t: Throwable) {
            fail("setup: $t")
        }
    }

    override fun onSurfaceChanged(gl: GL10?, width: Int, height: Int) {
        GLES30.glViewport(0, 0, width, height)
        aspect = if (height > 0) width.toDouble() / height else 1.0
    }

    override fun onDrawFrame(gl: GL10?) {
        if (dead) return
        try {
            draw()
        } catch (t: Throwable) {
            fail("draw: $t")
        }
    }

    private fun draw() {
        val a = avatar
        val m = mesh?.takeIf { it.who == a.who && it.age == a.age } ?: upload(SkierMesh(a.who, a.age))
        val p = paint?.takeIf { paintFor == a } ?: SkierPaint(a).also { paint = it; paintFor = a }
        cam.set(yawDeg, aspect)

        GLES30.glClear(GLES30.GL_COLOR_BUFFER_BIT or GLES30.GL_DEPTH_BUFFER_BIT)
        GLES30.glDisable(GLES30.GL_DEPTH_TEST)
        GLES30.glUseProgram(back)
        val bd = backdrop
        vec3(back, "uSkyTop", SkierPaint.rgb(bd[0]))
        vec3(back, "uSkyLow", SkierPaint.rgb(bd[1]))
        vec3(back, "uSnowFar", SkierPaint.rgb(bd[2]))
        vec3(back, "uSnowNear", SkierPaint.rgb(bd[3]))
        GLES30.glUniform1f(at(back, "uSnowLine"), AvatarViewRules.SNOW_LINE)
        GLES30.glBindVertexArray(emptyVao)
        GLES30.glDrawArrays(GLES30.GL_TRIANGLES, 0, 3)

        GLES30.glUseProgram(fig)
        GLES30.glUniformMatrix4fv(at(fig, "uMvp"), 1, false, cam.mvp, 0)
        GLES30.glUniformMatrix4fv(at(fig, "uModel"), 1, false, cam.model, 0)
        GLES30.glUniform3fv(at(fig, "uSlot"), Slot.COUNT, p.slots, 0)
        vec3(fig, "uHeadC", m.headCentre)
        vec3(fig, "uHeadR", m.headRadii)
        vec3(fig, "uSkin", p.skin)
        vec3(fig, "uLens", p.lens)
        vec3(fig, "uFrame", p.frame)
        vec3(fig, "uMouth", p.mouth)
        vec3(fig, "uCheek", p.cheek)
        vec3(fig, "uLight", AvatarViewRules.LIGHT)
        val b = a.age.body
        vec3(fig, "uShadowC", floatArrayOf(0f, 0.04f * b, 0f))
        vec3(fig, "uShadowR", floatArrayOf(0.3f * b, 0.62f * b, 1f))
        GLES30.glBindVertexArray(vao)
        // the shadow lies on the snow under everything: blended, and it writes no depth
        GLES30.glEnable(GLES30.GL_BLEND)
        GLES30.glBlendFunc(GLES30.GL_SRC_ALPHA, GLES30.GL_ONE_MINUS_SRC_ALPHA)
        GLES30.glDrawElements(GLES30.GL_TRIANGLES, m.shadowCount, GLES30.GL_UNSIGNED_SHORT, 0)
        GLES30.glDisable(GLES30.GL_BLEND)
        GLES30.glEnable(GLES30.GL_DEPTH_TEST)
        GLES30.glDepthFunc(GLES30.GL_LEQUAL)
        GLES30.glDrawElements(GLES30.GL_TRIANGLES, m.indices.size - m.shadowCount, GLES30.GL_UNSIGNED_SHORT, m.shadowCount * 2)
        GLES30.glBindVertexArray(0)

        if (!shown) {
            shown = true
            onFirstFrame?.invoke()
        }
    }

    private fun upload(m: SkierMesh): SkierMesh {
        GLES30.glBindVertexArray(vao)
        GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, vbo)
        GLES30.glBufferData(GLES30.GL_ARRAY_BUFFER, m.vertices.size * 4, GlUtil.floats(m.vertices), GLES30.GL_STATIC_DRAW)
        GLES30.glBindBuffer(GLES30.GL_ELEMENT_ARRAY_BUFFER, ibo)
        GLES30.glBufferData(GLES30.GL_ELEMENT_ARRAY_BUFFER, m.indices.size * 2, GlUtil.shorts(m.indices), GLES30.GL_STATIC_DRAW)
        val stride = SkierMesh.STRIDE * 4
        GLES30.glEnableVertexAttribArray(0)
        GLES30.glVertexAttribPointer(0, 3, GLES30.GL_FLOAT, false, stride, 0)
        GLES30.glEnableVertexAttribArray(1)
        GLES30.glVertexAttribPointer(1, 3, GLES30.GL_FLOAT, false, stride, 12)
        GLES30.glEnableVertexAttribArray(2)
        GLES30.glVertexAttribPointer(2, 1, GLES30.GL_FLOAT, false, stride, 24)
        GLES30.glBindVertexArray(0)
        mesh = m
        return m
    }

    private fun at(prog: Int, name: String): Int = loc.getOrPut("$prog/$name") { GLES30.glGetUniformLocation(prog, name) }

    private fun vec3(prog: Int, name: String, v: FloatArray) = GLES30.glUniform3f(at(prog, name), v[0], v[1], v[2])

    private fun fail(why: String) {
        Log.e(GlUtil.TAG, "avatar view: $why")
        dead = true
        onFailed?.invoke()
    }
}
