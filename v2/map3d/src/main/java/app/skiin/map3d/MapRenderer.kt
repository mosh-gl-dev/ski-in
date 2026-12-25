package app.skiin.map3d

import android.opengl.GLES30
import android.opengl.GLSurfaceView
import java.util.concurrent.atomic.AtomicReference
import javax.microedition.khronos.egl.EGLConfig
import javax.microedition.khronos.opengles.GL10

/**
 * Draws the 3D map with OpenGL ES 3.0: sky, terrain chunks, run ribbons, lift stations, cables.
 *
 * It holds the last terrain and lines it was given, so when Android takes the GL context away everything is
 * uploaded again by itself. New lines replace the old buffers in place: the surface and the terrain stay.
 * All methods run on the GL thread, except [setTerrain], [setLines] and the fields marked volatile: those may be
 * used from any thread and at any time, also while the view has no GL thread at all (detached from its window).
 */
internal class MapRenderer(private val density: Float) : GLSurfaceView.Renderer {
    /** The camera of the next frame; set from the touch thread. */
    @Volatile var frame: FrameState? = null
    /** For a bench display: milliseconds the last frame took on the CPU side, and what it drew. */
    @Volatile var lastFrameMs = 0f; private set
    @Volatile var lastTriangles = 0; private set
    @Volatile var lastChunks = 0; private set

    private var terrain: TerrainMesh? = null
    private var lod: TerrainLod? = null
    private var lines: SceneLines? = null
    private var terrainDirty = false
    private var linesDirty = false
    /** Handed over by another thread, taken by the next frame. */
    private val newTerrain = AtomicReference<TerrainMesh?>()
    private val newLines = AtomicReference<SceneLines?>()

    private var skyProg = 0
    private var terrainProg = 0
    private var ribbonProg = 0
    private var cableProg = 0
    private var solidProg = 0
    private val uni = HashMap<Long, Int>()

    private var skyVao = 0
    private var terrainVao = 0
    private var gridBuf = 0
    private var zBuf = 0
    private var terrainIdx = 0
    private var groundTex = 0
    private var ribbonVao = 0
    private var ribbonBuf = 0
    private var ribbonIdx = 0
    private val ribbonOffset = IntArray(Ribbons.LEVELS)
    private val ribbonCount = IntArray(Ribbons.LEVELS)
    private var cableVao = 0
    private var cableBuf = 0
    private var cableIdx = 0
    private var cableCount = 0
    private var stationVao = 0
    private var stationBuf = 0
    private var stationCount = 0
    private val sun = FloatArray(3)
    private val v4 = FloatArray(4)

    /** The terrain to draw from the next frame on. Any thread. */
    fun setTerrain(mesh: TerrainMesh) {
        newTerrain.set(mesh)
    }

    /** The lines to draw from the next frame on. Any thread. */
    fun setLines(l: SceneLines) {
        newLines.set(l)
    }

    private fun takeNew() {
        newTerrain.getAndSet(null)?.let { terrain = it; lod = TerrainLod(it); terrainDirty = true }
        newLines.getAndSet(null)?.let { lines = it; linesDirty = true }
    }

    override fun onSurfaceCreated(gl: GL10?, config: EGLConfig?) {
        // a new context: every GL object of the old one is gone
        uni.clear()
        skyProg = GlUtil.program("sky", Shaders.SKY_VS, Shaders.SKY_FS)
        terrainProg = GlUtil.program("terrain", Shaders.TERRAIN_VS, Shaders.TERRAIN_FS)
        ribbonProg = GlUtil.program("ribbon", Shaders.RIBBON_VS, Shaders.RIBBON_FS)
        cableProg = GlUtil.program("cable", Shaders.CABLE_VS, Shaders.CABLE_FS)
        solidProg = GlUtil.program("solid", Shaders.SOLID_VS, Shaders.SOLID_FS)
        skyVao = GlUtil.newVertexArray()
        terrainVao = GlUtil.newVertexArray()
        gridBuf = GlUtil.newBuffer(); zBuf = GlUtil.newBuffer(); terrainIdx = GlUtil.newBuffer()
        ribbonVao = GlUtil.newVertexArray(); ribbonBuf = GlUtil.newBuffer(); ribbonIdx = GlUtil.newBuffer()
        cableVao = GlUtil.newVertexArray(); cableBuf = GlUtil.newBuffer(); cableIdx = GlUtil.newBuffer()
        stationVao = GlUtil.newVertexArray(); stationBuf = GlUtil.newBuffer()
        val t = IntArray(1)
        GLES30.glGenTextures(1, t, 0)
        groundTex = t[0]
        takeNew()
        terrainDirty = terrain != null
        linesDirty = lines != null
        GLES30.glClearColor(MapColors.SKY_TOP[0], MapColors.SKY_TOP[1], MapColors.SKY_TOP[2], 1f)
    }

    override fun onSurfaceChanged(gl: GL10?, width: Int, height: Int) {
        GLES30.glViewport(0, 0, width, height)
    }

    override fun onDrawFrame(gl: GL10?) {
        val start = System.nanoTime()
        takeNew()
        if (terrainDirty) { terrainDirty = false; terrain?.let(::uploadTerrain) }
        if (linesDirty) { linesDirty = false; lines?.let(::uploadLines) }
        GLES30.glDepthMask(true) // or the clear would leave the old depths
        GLES30.glClear(GLES30.GL_COLOR_BUFFER_BIT or GLES30.GL_DEPTH_BUFFER_BIT)
        val f = frame ?: return
        GLES30.glViewport(0, 0, f.width, f.height)
        GLES30.glDisable(GLES30.GL_CULL_FACE)

        Uniforms.sun(f.yaw, sun)

        drawSky(f)
        var triangles = 0
        val mesh = terrain
        val pick = lod
        if (mesh != null && pick != null && terrainProg != 0) {
            pick.select(f)
            drawTerrain(f, mesh, pick)
            triangles += pick.triangles
            lastChunks = pick.count
        }
        val l = lines
        if (l != null) {
            val level = l.ribbons.levelFor(f.distance * f.metresPerPixelAtOne)
            drawRibbons(f, level)
            drawStations(f)
            drawCables(f)
            triangles += ribbonCount[level] / 3 + stationCount / 3 + cableCount / 3
        }
        lastTriangles = triangles
        lastFrameMs = (System.nanoTime() - start) / 1e6f
    }

    private fun u(program: Int, name: String): Int {
        val key = program.toLong() shl 32 or (name.hashCode().toLong() and 0xFFFFFFFFL)
        return uni.getOrPut(key) { GLES30.glGetUniformLocation(program, name) }
    }

    private fun uploadTerrain(m: TerrainMesh) {
        GLES30.glBindVertexArray(terrainVao)
        GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, gridBuf)
        GLES30.glBufferData(GLES30.GL_ARRAY_BUFFER, m.gridAttr.size, GlUtil.bytes(m.gridAttr), GLES30.GL_STATIC_DRAW)
        GLES30.glEnableVertexAttribArray(0)
        GLES30.glVertexAttribPointer(0, 3, GLES30.GL_UNSIGNED_BYTE, false, 4, 0)
        GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, zBuf)
        GLES30.glBufferData(GLES30.GL_ARRAY_BUFFER, m.z.size * 4, GlUtil.floats(m.z), GLES30.GL_STATIC_DRAW)
        GLES30.glEnableVertexAttribArray(1)
        GLES30.glBindBuffer(GLES30.GL_ELEMENT_ARRAY_BUFFER, terrainIdx)
        GLES30.glBufferData(GLES30.GL_ELEMENT_ARRAY_BUFFER, m.indices.size * 2, GlUtil.shorts(m.indices), GLES30.GL_STATIC_DRAW)
        GLES30.glBindVertexArray(0)

        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, groundTex)
        GLES30.glPixelStorei(GLES30.GL_UNPACK_ALIGNMENT, 4)
        GLES30.glTexImage2D(
            GLES30.GL_TEXTURE_2D, 0, GLES30.GL_RGBA16F, m.texW, m.texH, 0, GLES30.GL_RGBA, GLES30.GL_FLOAT, GlUtil.floats(m.texture),
        )
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MIN_FILTER, GLES30.GL_LINEAR)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MAG_FILTER, GLES30.GL_LINEAR)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_S, GLES30.GL_CLAMP_TO_EDGE)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_T, GLES30.GL_CLAMP_TO_EDGE)
    }

    private fun uploadLines(l: SceneLines) {
        val r = l.ribbons
        val stride = Ribbons.FLOATS * 4
        GLES30.glBindVertexArray(ribbonVao)
        GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, ribbonBuf)
        GLES30.glBufferData(GLES30.GL_ARRAY_BUFFER, r.vertices.size * 4, GlUtil.floats(r.vertices), GLES30.GL_STATIC_DRAW)
        attrib(0, 3, stride, 0); attrib(1, 3, stride, 12); attrib(2, 4, stride, 24); attrib(3, 4, stride, 40)
        var total = 0
        for (k in 0 until Ribbons.LEVELS) { ribbonOffset[k] = total; ribbonCount[k] = r.indices[k].size; total += r.indices[k].size }
        val all = IntArray(total)
        for (k in 0 until Ribbons.LEVELS) r.indices[k].copyInto(all, ribbonOffset[k])
        GLES30.glBindBuffer(GLES30.GL_ELEMENT_ARRAY_BUFFER, ribbonIdx)
        GLES30.glBufferData(GLES30.GL_ELEMENT_ARRAY_BUFFER, total * 4, GlUtil.ints(all), GLES30.GL_STATIC_DRAW)

        val c = l.lifts
        val cs = Lifts.CABLE_FLOATS * 4
        GLES30.glBindVertexArray(cableVao)
        GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, cableBuf)
        GLES30.glBufferData(GLES30.GL_ARRAY_BUFFER, c.cables.size * 4, GlUtil.floats(c.cables), GLES30.GL_STATIC_DRAW)
        attrib(0, 3, cs, 0); attrib(1, 3, cs, 12); attrib(2, 3, cs, 24); attrib(3, 3, cs, 36)
        GLES30.glBindBuffer(GLES30.GL_ELEMENT_ARRAY_BUFFER, cableIdx)
        GLES30.glBufferData(GLES30.GL_ELEMENT_ARRAY_BUFFER, c.cableIndices.size * 4, GlUtil.ints(c.cableIndices), GLES30.GL_STATIC_DRAW)
        cableCount = c.cableIndices.size

        val ss = Lifts.STATION_FLOATS * 4
        GLES30.glBindVertexArray(stationVao)
        GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, stationBuf)
        GLES30.glBufferData(GLES30.GL_ARRAY_BUFFER, c.stations.size * 4, GlUtil.floats(c.stations), GLES30.GL_STATIC_DRAW)
        attrib(0, 3, ss, 0); attrib(1, 3, ss, 12); attrib(2, 3, ss, 24); attrib(3, 3, ss, 36)
        stationCount = c.stations.size / Lifts.STATION_FLOATS
        GLES30.glBindVertexArray(0)
    }

    private fun attrib(index: Int, size: Int, stride: Int, offset: Int) {
        GLES30.glEnableVertexAttribArray(index)
        GLES30.glVertexAttribPointer(index, size, GLES30.GL_FLOAT, false, stride, offset)
    }

    private fun drawSky(f: FrameState) {
        if (skyProg == 0) return
        GLES30.glDisable(GLES30.GL_DEPTH_TEST)
        GLES30.glDepthMask(false)
        GLES30.glDisable(GLES30.GL_BLEND)
        GLES30.glUseProgram(skyProg)
        GLES30.glUniform2f(u(skyProg, "uViewport"), f.width.toFloat(), f.height.toFloat())
        GLES30.glBindVertexArray(skyVao)
        GLES30.glDrawArrays(GLES30.GL_TRIANGLES, 0, 3)
    }

    private fun drawTerrain(f: FrameState, m: TerrainMesh, pick: TerrainLod) {
        val g = m.ground
        val p = terrainProg
        GLES30.glEnable(GLES30.GL_DEPTH_TEST)
        GLES30.glDepthFunc(GLES30.GL_LEQUAL)
        GLES30.glDepthMask(true)
        GLES30.glDisable(GLES30.GL_BLEND)
        GLES30.glUseProgram(p)
        GLES30.glUniformMatrix4fv(u(p, "uVP"), 1, false, f.vp, 0)
        GLES30.glUniform3f(u(p, "uEye"), f.eye[0], f.eye[1], f.eye[2])
        GLES30.glUniform3f(u(p, "uSun"), sun[0], sun[1], sun[2])
        val step = g.step.toFloat()
        Uniforms.region(m, v4); GLES30.glUniform4fv(u(p, "uRegion"), 1, v4, 0)
        Uniforms.edge(g, v4); GLES30.glUniform4fv(u(p, "uEdge"), 1, v4, 0)
        Uniforms.fade(f, v4); GLES30.glUniform4fv(u(p, "uFade"), 1, v4, 0)
        Uniforms.heights(g, v4); GLES30.glUniform2fv(u(p, "uHeights"), 1, v4, 0)
        GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, groundTex)
        GLES30.glUniform1i(u(p, "uGround"), 0)
        GLES30.glBindVertexArray(terrainVao)
        GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, zBuf)
        val chunkLoc = u(p, "uChunk")
        for (k in 0 until pick.count) {
            val c = pick.chunk[k]
            val l = pick.level[k]
            GLES30.glUniform4f(chunkLoc, m.chunkX0(c).toFloat(), m.chunkY0(c).toFloat(), step, pick.skirtDepth(c, l))
            GLES30.glVertexAttribPointer(1, 1, GLES30.GL_FLOAT, false, 4, c * m.vertsPerChunk * 4)
            GLES30.glDrawElements(GLES30.GL_TRIANGLES, m.levelCount[l], GLES30.GL_UNSIGNED_SHORT, m.levelOffset[l] * 2)
        }
    }

    private fun lineUniforms(p: Int, f: FrameState, last: Float) {
        GLES30.glUseProgram(p)
        GLES30.glUniformMatrix4fv(u(p, "uVP"), 1, false, f.vp, 0)
        GLES30.glUniform3f(u(p, "uEye"), f.eye[0], f.eye[1], f.eye[2])
        Uniforms.view(density, f, last, v4); GLES30.glUniform4fv(u(p, "uView"), 1, v4, 0)
    }

    private fun drawRibbons(f: FrameState, level: Int) {
        if (ribbonProg == 0 || ribbonCount[level] == 0) return
        GLES30.glEnable(GLES30.GL_DEPTH_TEST)
        GLES30.glDepthMask(false)
        GLES30.glEnable(GLES30.GL_BLEND)
        GLES30.glBlendFunc(GLES30.GL_SRC_ALPHA, GLES30.GL_ONE_MINUS_SRC_ALPHA)
        lineUniforms(ribbonProg, f, 0f)
        GLES30.glBindVertexArray(ribbonVao)
        GLES30.glDrawElements(GLES30.GL_TRIANGLES, ribbonCount[level], GLES30.GL_UNSIGNED_INT, ribbonOffset[level] * 4)
    }

    private fun drawStations(f: FrameState) {
        if (solidProg == 0 || stationCount == 0) return
        GLES30.glEnable(GLES30.GL_DEPTH_TEST)
        GLES30.glDepthMask(true)
        GLES30.glDisable(GLES30.GL_BLEND)
        lineUniforms(solidProg, f, Uniforms.STATION_GROW)
        GLES30.glUniform3f(u(solidProg, "uSun"), sun[0], sun[1], sun[2])
        GLES30.glBindVertexArray(stationVao)
        GLES30.glDrawArrays(GLES30.GL_TRIANGLES, 0, stationCount)
    }

    private fun drawCables(f: FrameState) {
        if (cableProg == 0 || cableCount == 0) return
        GLES30.glEnable(GLES30.GL_DEPTH_TEST)
        GLES30.glDepthMask(false)
        GLES30.glEnable(GLES30.GL_BLEND)
        GLES30.glBlendFunc(GLES30.GL_SRC_ALPHA, GLES30.GL_ONE_MINUS_SRC_ALPHA)
        lineUniforms(cableProg, f, 0f)
        GLES30.glUniform2f(u(cableProg, "uViewport"), f.width.toFloat(), f.height.toFloat())
        GLES30.glBindVertexArray(cableVao)
        GLES30.glDrawElements(GLES30.GL_TRIANGLES, cableCount, GLES30.GL_UNSIGNED_INT, 0)
        GLES30.glDepthMask(true)
    }

}
