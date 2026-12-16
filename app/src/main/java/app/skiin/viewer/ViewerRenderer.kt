package app.skiin.viewer

import android.opengl.GLES20
import android.opengl.GLSurfaceView
import android.opengl.Matrix
import android.os.SystemClock
import android.util.Log
import app.skiin.avatar.SkierRenderer
import java.nio.FloatBuffer
import javax.microedition.khronos.egl.EGLConfig
import javax.microedition.khronos.opengles.GL10
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.log10
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.math.tan

/**
 * OpenGL ES 2.0 renderer of the viewer (render-on-demand; asks for another frame only while the
 * camera is moving or uploads are pending).
 *
 * Frame: background gradient -> ground grid (dim) -> snow surface with the pistes -> map suggestions
 * draped on it (area patches, streams, hand-drawn pistes) -> lift ribbons (detected and suggested) ->
 * suggested props (forests, boulders, stations, pylons) -> the anonymous crowd on the pistes and the
 * carriers on the lifts ([AmbientGl]) -> the characters of the real people -> optional raw-point layer
 * (opaque round sprites) -> place pins -> additive glow halos of the points (skipped automatically for
 * huge clouds or when frames get slow) -> labels and the markers of the real people ([PeopleGl]).
 *
 * TRUE SCALE: everything that stands in the world has its real size (a person 1.75 m, a tree about
 * 12 m, a station building 12 m wide) and nothing is inflated with the distance. What keeps a person
 * findable from afar is his marker, which lives in screen space.
 *
 * All GL objects are recreated in onSurfaceCreated, and the point data is re-uploaded from the CPU
 * copies, so a lost context is harmless.
 */
internal class ViewerRenderer(
    private val camera: ViewerCamera,
    private val height: HeightField,
    private val host: Host,
) : GLSurfaceView.Renderer {

    interface Host {
        /** Any thread. */
        fun requestRender()
        /** GL thread: the grid cell size changed (metres). */
        fun onGridStep(stepM: Float)
        /** GL thread: the camera moved this frame. */
        fun onCameraMoved()
        /** GL thread: only the crowd is moving; another frame is wanted in [delayMs] (0 = the next one). */
        fun requestRenderIn(delayMs: Long)
    }

    // ---- settings, written by the UI thread ----
    @Volatile var colorMode = 0
    @Volatile var exaggeration = 1f
    @Volatile var pointSize = 3f
    @Volatile var density = 1f
    @Volatile var z0 = 0f
    @Volatile var zLo = 0f
    @Volatile var zHi = 100f
    @Volatile var avatars: List<AvatarInst> = emptyList()

    /** Optional layer: the raw GPS fixes as glowing points. */
    @Volatile var showPoints = false

    /** Names next to the markers of the real people. */
    @Volatile var showLabels = true

    /** The anonymous skiers on the pistes and the moving carriers on the lifts ("the mountain is alive"). */
    @Volatile var ambientOn = true

    /** Test harness: the crowd stands still and asks for no frames of its own. */
    @Volatile var ambientFrozen = false

    /** Where the crowd comes from (set once by the activity). */
    @Volatile var ambientHub: AmbientHub? = null

    /** Test aid: draw the lines the crowd travels on (pistes magenta, their half width as side lines, lifts cyan). */
    @Volatile var ambientShowLines = false

    /** Layer: everything the users suggested (map edits). */
    @Volatile var showEdits = true

    /** Layer: the official map of the resort (thin reference lines and small names, see [ResortScene]). */
    @Volatile var showResort = false

    /** Pixels at the top and at the bottom of the view that belong to the controls: no map labels there. */
    @Volatile var labelSafeTop = 0f
    @Volatile var labelSafeBottom = 0f

    /** The skier of a replayed run (statistics): drawn like the others, without a name chip. */
    @Volatile var ghost: AvatarInst? = null

    /** Vertices / triangles of the current surface mesh (diagnostics). */
    @Volatile var terrainVerts = 0
        private set
    @Volatile var terrainTris = 0
        private set

    /** Points currently held by the renderer (read by the UI for diagnostics). */
    @Volatile var pointCount = 0
        private set

    /** The markers of people outside the picture (off in the map editor: they would sit on its hints and handles). */
    @Volatile var peopleEdges = true

    /** Ground metres per screen pixel at the point the camera looks at (for the scale bar). */
    @Volatile var metresPerPx = 1f
        private set

    /** Pixels of one metre at distance 1 from the eye (GL thread). */
    private var pxPerMetre = 0f

    /**
     * Where the characters are on screen, for taps: per avatar left, top, right, bottom in view pixels
     * (figure and name chip together; zeros while it is off screen), in the order of [hitIds].
     * Written by the GL thread every frame, read by the UI thread.
     */
    @Volatile var hitRects = FloatArray(0)
        private set
    @Volatile var hitIds: Array<String> = emptyArray()
        private set

    /** What a tap inside each of [hitRects] means: [PeopleGl.KIND_PERSON], a merged bubble, or an edge arrow. */
    @Volatile var hitKinds = IntArray(0)
        private set

    /** Diagnostics of the crowd in the last frame: skiers as meshes, as specks, lift carriers, and the biggest skier (x, y, px). */
    @Volatile var ambientInfo = FloatArray(7)
        private set

    /** Frames drawn so far (gesture test harness: render-on-demand must wake for every touch event). */
    @Volatile var frameCount = 0L
        private set

    // ---- GL thread state ----
    private val store = PointStore()
    private var generation = -1
    private val skier = SkierRenderer()
    private var skierReady = false

    private var pointProg = 0
    private var flatProg = 0
    private var bgProg = 0

    private var pMvp = -1; private var pEye = -1; private var pZ0 = -1; private var pExag = -1
    private var pPxPerM = -1; private var pSizeM = -1; private var pMinPx = -1; private var pMaxPx = -1
    private var pSizeMul = -1; private var pMode = -1; private var pAltRange = -1; private var pSpeedInv = -1
    private var pDev = -1; private var pFogColor = -1; private var pFog = -1; private var pAlpha = -1
    private var pDim = -1; private var pGlow = -1
    private var pAPos = -1; private var pAExtra = -1

    private var fMvp = -1; private var fEye = -1; private var fZ0 = -1; private var fExag = -1; private var fFog = -1
    private var fOff = -1
    private var fRel = -1
    private var fAPos = -1; private var fAColor = -1

    private var bAPos = -1
    private val bgQuad: FloatBuffer = GlUtil.floatBuffer(8).apply {
        put(floatArrayOf(-1f, -1f, 1f, -1f, -1f, 1f, 1f, 1f))
        position(0)
    }

    private val gridMesh = DynMesh()
    private val gridBuilder = MeshBuilder(70_000)
    private var gridKeyStep = 0f
    private var gridKeyX = 0L
    private var gridKeyY = 0L
    private var gridKeyZ = Float.NaN
    private var reportedStep = 0f

    private val terrain = TerrainGl()
    private val lifts = LiftGl()
    private val viewRel = FloatArray(16)
    private val vpRel = FloatArray(16)
    private val slopeTmp = FloatArray(2)
    private var groundZRef = 0f
    private var groundExag = 1f
    /** The drawn surface in render space, for the shadows of the characters (GL thread). */
    private val shadowGround = SkierRenderer.Ground { x, y ->
        val g = height.ground(x, y, 0)
        if (g.isNaN()) Float.NaN else (g - groundZRef) * groundExag
    }
    /** Sun for the snow: from the south-west, fairly low, so the relief casts readable shading. */
    private val terrainLight = floatArrayOf(-0.551f, -0.401f, 0.732f)

    private val patchMesh = DynMesh()
    private val solidMesh = DynMesh()
    private val forestMesh = DynMesh()
    private var treeVerts = 1
    private val draftMesh = DynMesh()
    private val editRibbons = LiftGl()

    // ground cells of the edit buffers: only those in view are drawn (see CullRanges)
    private var patchCells = CullRanges.NONE
    private var solidCells = CullRanges.NONE
    private var ribbonCells = CullRanges.NONE
    private var forestCells = CullRanges.NONE
    private var cullSpans = IntArray(8)
    private val draftRibbons = LiftGl()
    private val trailRibbons = LiftGl()
    private val resortRibbons = LiftGl()
    private val resortLabels = ResortLabelGl()

    /** The names of the buildings that users put on the map (see EditModel.Scene.labels). */
    private val editLabels = ResortLabelGl()
    private var editLabelKey = ""
    private val pins = PinGl()
    private val people = PeopleGl()
    private val ambient = AmbientGl()
    private val ambientLines = LiftGl()
    private var ambientLinesOf: AmbientWorld? = null

    /** The clock of the crowd, seconds (it stands still while the crowd is frozen or switched off). */
    @Volatile var ambientClock = 0.0
        private set
    private var peopleRects = FloatArray(0)
    private var peopleKinds = IntArray(0)
    private var headPx = FloatArray(0)
    private var frameDt = 1f / 60f
    // CPU time of the crowd (simulation and its draw calls), for the frame statistics in logcat
    private var crowdNs = 0L
    private var crowdFrames = 0
    private var crowdAvgMs = 0f
    private var lastCrowdMs = 0f
    private var wasAnimating = false
    private var objects: List<EditModel.Obj> = emptyList()
    private val propMeshes = Array(EditModel.MESH_COUNT) { DynMesh() }
    private var propsReady = false

    private val deviceColors = ViewerShaders.deviceColorFloats()
    private val cam = FloatArray(7)
    private val view = FloatArray(16)
    private val proj = FloatArray(16)
    private val vp = FloatArray(16)
    private val model = FloatArray(16)
    private val mvp = FloatArray(16)
    private val avatarPos = FloatArray(3)
    private val glRange = FloatArray(2)

    private var viewW = 1
    private var viewH = 1
    private var maxPointPx = 64f
    private var maxLineWidth = 1f
    private var lastFrameNs = 0L
    private var slowFrames = 0
    private var glowDisabledForPerf = false
    private var statN = 0
    private var corduroy = 0f
    private var statSum = 0f
    private var statMax = 0f
    private var statSlow = 0

    // ------------------------------------------------------------------ GL-thread entry points (queueEvent)

    /** A new load generation starts: forget all points. */
    fun resetPoints(gen: Int) {
        generation = gen
        store.clear()
        pointCount = 0
        glowDisabledForPerf = false
        slowFrames = 0
    }

    fun appendPoints(gen: Int, data: FloatArray, count: Int) {
        if (gen != generation) return
        store.append(data, count)
        pointCount = store.total
    }

    /** A freshly built surface (null = nothing to show, e.g. right after a reset). */
    fun setTerrain(m: TerrainMesh?) {
        terrain.set(m)
        if (m != null) lifts.set(m.lifts, m.liftFloats) else lifts.set(FloatArray(0), 0)
        terrainVerts = m?.vertCount ?: 0
        terrainTris = m?.triCount ?: 0
    }

    fun setEdits(scene: EditModel.Scene) {
        patchMesh.set(scene.patches, scene.patchFloats)
        solidMesh.set(scene.solids, scene.solidFloats)
        forestMesh.set(scene.forest, scene.forestFloats)
        treeVerts = scene.treeVerts
        editRibbons.set(scene.ribbons, scene.ribbonFloats)
        pins.set(scene.pins, scene.pinCount)
        objects = scene.objects
        ambientHub?.setEdits(scene.amb)
        // (the little atlas of names is painted again only when a name or its place changed)
        val key = scene.labels.joinToString("|") { it.text + "@" + Math.round(it.x) + "," + Math.round(it.y) + "," + Math.round(it.z) }
        if (key != editLabelKey) {
            editLabelKey = key
            editLabels.prepare(scene.labels, density)
        }
        patchCells = scene.patchCells
        solidCells = scene.solidCells
        ribbonCells = scene.ribbonCells
        forestCells = scene.forestCells
        val need = 2 * max(max(patchCells.count, forestCells.count), max(solidCells.count, ribbonCells.count)) + 2
        if (cullSpans.size < need) cullSpans = IntArray(need)
    }

    /** The shape the user is drawing right now. */
    fun setDraft(d: EditModel.Draft) {
        draftMesh.set(d.tris, d.triFloats)
        draftRibbons.set(d.ribbons, d.ribbonFloats)
    }

    /** The official layer, draped over the current surface (null = none). GL thread. */
    fun setResort(g: ResortScene.Geometry?) {
        if (g != null) resortRibbons.set(g.ribbons, g.floats) else resortRibbons.set(FloatArray(0), 0)
    }

    /** The labels of the official layer (any thread; painted here, uploaded in the next frame). */
    fun setResortLabels(specs: List<ResortLabelGl.Spec>) {
        resortLabels.prepare(specs, density)
        host.requestRender()
    }

    /** The highlighted run of the statistics: a speed-coloured ribbon on the snow (empty = none). */
    fun setTrail(data: FloatArray, floats: Int) {
        trailRibbons.set(data, floats)
    }

    /** Test aid, GL thread: see [AmbientGl.bench]. */
    fun benchCrowd(): String {
        val w = ambientHub?.world ?: return "no world"
        return ambient.bench(w, ambientClock, height)
    }

    /** Markers of the real people (any thread; the bitmap is painted here, uploaded in the next frame). */
    fun setPeople(specs: List<PeopleGl.Spec>) {
        people.prepare(specs, density)
        host.requestRender()
    }

    /** See [TerrainGl.setPreview]. */
    fun setTerrainPreview(a: FloatArray?) {
        terrain.setPreview(a)
    }

    // ------------------------------------------------------------------ GLSurfaceView.Renderer

    override fun onSurfaceCreated(gl: GL10?, config: EGLConfig?) {
        try {
            pointProg = GlUtil.program(ViewerShaders.POINT_VS, ViewerShaders.POINT_FS)
            flatProg = GlUtil.program(ViewerShaders.FLAT_VS, ViewerShaders.FLAT_FS)
            bgProg = GlUtil.program(ViewerShaders.BG_VS, ViewerShaders.BG_FS)
            if (pointProg != 0) {
                val p = pointProg
                pMvp = GLES20.glGetUniformLocation(p, "uMVP")
                pEye = GLES20.glGetUniformLocation(p, "uEye")
                pZ0 = GLES20.glGetUniformLocation(p, "uZ0")
                pExag = GLES20.glGetUniformLocation(p, "uExag")
                pPxPerM = GLES20.glGetUniformLocation(p, "uPxPerM")
                pSizeM = GLES20.glGetUniformLocation(p, "uSizeM")
                pMinPx = GLES20.glGetUniformLocation(p, "uMinPx")
                pMaxPx = GLES20.glGetUniformLocation(p, "uMaxPx")
                pSizeMul = GLES20.glGetUniformLocation(p, "uSizeMul")
                pMode = GLES20.glGetUniformLocation(p, "uMode")
                pAltRange = GLES20.glGetUniformLocation(p, "uAltRange")
                pSpeedInv = GLES20.glGetUniformLocation(p, "uSpeedInv")
                pDev = GLES20.glGetUniformLocation(p, "uDev")
                pFogColor = GLES20.glGetUniformLocation(p, "uFogColor")
                pFog = GLES20.glGetUniformLocation(p, "uFog")
                pAlpha = GLES20.glGetUniformLocation(p, "uAlpha")
                pDim = GLES20.glGetUniformLocation(p, "uDim")
                pGlow = GLES20.glGetUniformLocation(p, "uGlow")
                pAPos = GLES20.glGetAttribLocation(p, "aPos")
                pAExtra = GLES20.glGetAttribLocation(p, "aExtra")
            }
            if (flatProg != 0) {
                val p = flatProg
                fMvp = GLES20.glGetUniformLocation(p, "uMVP")
                fEye = GLES20.glGetUniformLocation(p, "uEye")
                fZ0 = GLES20.glGetUniformLocation(p, "uZ0")
                fExag = GLES20.glGetUniformLocation(p, "uExag")
                fFog = GLES20.glGetUniformLocation(p, "uFog")
                fOff = GLES20.glGetUniformLocation(p, "uOff")
                fRel = GLES20.glGetUniformLocation(p, "uRel")
                fAPos = GLES20.glGetAttribLocation(p, "aPos")
                fAColor = GLES20.glGetAttribLocation(p, "aColor")
            }
            if (bgProg != 0) bAPos = GLES20.glGetAttribLocation(bgProg, "aPos")

            glRange[0] = 1f
            glRange[1] = 64f
            GLES20.glGetFloatv(GLES20.GL_ALIASED_POINT_SIZE_RANGE, glRange, 0)
            maxPointPx = if (glRange[1] >= 8f) glRange[1] else 64f
            glRange[0] = 1f
            glRange[1] = 1f
            GLES20.glGetFloatv(GLES20.GL_ALIASED_LINE_WIDTH_RANGE, glRange, 0)
            maxLineWidth = glRange[1]
            val bits = IntArray(1)
            GLES20.glGetIntegerv(GLES20.GL_DEPTH_BITS, bits, 0)
            val samples = IntArray(1)
            GLES20.glGetIntegerv(GLES20.GL_SAMPLES, samples, 0)
            Log.i(
                GlUtil.TAG,
                "GL line width max=$maxLineWidth point size max=$maxPointPx depth bits=${bits[0]} MSAA samples=${samples[0]}",
            )

            // everything that lived in the old context is gone
            store.onContextLost()
            gridMesh.onContextLost()
            terrain.onSurfaceCreated()
            UniverseProbeGl.onContextLost()
            val deriv = (GLES20.glGetString(GLES20.GL_EXTENSIONS) ?: "").contains("GL_OES_standard_derivatives")
            lifts.onSurfaceCreated(deriv)
            editRibbons.onSurfaceCreated(deriv)
            draftRibbons.onSurfaceCreated(deriv)
            trailRibbons.onSurfaceCreated(deriv)
            resortRibbons.onSurfaceCreated(deriv)
            ambientLines.onSurfaceCreated(deriv)
            resortLabels.onSurfaceCreated()
            editLabels.onSurfaceCreated()
            pins.onSurfaceCreated()
            people.onSurfaceCreated()
            ambient.onSurfaceCreated()
            patchMesh.onContextLost()
            solidMesh.onContextLost()
            forestMesh.onContextLost()
            draftMesh.onContextLost()
            for (m in propMeshes) m.onContextLost()
            if (!propsReady) {
                propsReady = true
                val meshes = arrayOf(
                    ViewerMeshes.tree(), ViewerMeshes.rock(),
                    ViewerMeshes.hut(0.20f, 0.62f, 0.32f), ViewerMeshes.hut(0.95f, 0.66f, 0.12f), ViewerMeshes.hut(0.86f, 0.20f, 0.18f),
                    ViewerMeshes.pylon(),
                )
                for (i in meshes.indices) propMeshes[i].set(meshes[i].data, meshes[i].size)
            }
            gridKeyStep = 0f
        } catch (t: Throwable) {
            Log.e(GlUtil.TAG, "onSurfaceCreated failed", t)
        }
        skierReady = try {
            skier.onSurfaceCreated()
            true
        } catch (t: Throwable) {
            Log.e(GlUtil.TAG, "skier init failed", t)
            false
        }
        lastFrameNs = 0L
    }

    override fun onSurfaceChanged(gl: GL10?, width: Int, height: Int) {
        viewW = max(1, width)
        viewH = max(1, height)
        try {
            GLES20.glViewport(0, 0, viewW, viewH)
        } catch (_: Throwable) {
        }
        camera.setViewport(viewW, viewH)
    }

    override fun onDrawFrame(gl: GL10?) {
        try {
            drawFrame()
        } catch (t: Throwable) {
            Log.e(GlUtil.TAG, "frame failed", t)
        }
    }

    // ------------------------------------------------------------------ frame

    private fun drawFrame() {
        if (ViewerDebug.probeBench) UniverseProbeGl.frameBegin()
        val now = SystemClock.elapsedRealtimeNanos()
        var dt = if (lastFrameNs == 0L) 1f / 60f else (now - lastFrameNs) / 1e9f
        val continuous = dt < 0.1f
        val rawDt = dt
        if (!continuous) dt = 1f / 60f
        dt = dt.coerceIn(0.001f, 0.05f)
        lastFrameNs = now
        frameDt = dt

        val exag = exaggeration
        val zRef = z0
        camera.setGround(height, zRef, exag)
        val animating = camera.update(dt, cam)
        frameCount++

        val tx = cam[0]; val ty = cam[1]; val tz = cam[2]
        // the pivot distance decides only the orbit; everything that scales with "how far we look"
        // (clip planes, fog, grid) uses its smoothed copy so that re-seating the pivot never pops
        val pivotDist = cam[3]
        val dist = cam[6]
        val h = Math.toRadians(cam[4].toDouble())
        val t = Math.toRadians(cam[5].toDouble())
        val fx = sin(h).toFloat(); val fy = cos(h).toFloat()
        val st = sin(t).toFloat(); val ct = cos(t).toFloat()
        val ex = tx - fx * st * pivotDist
        val ey = ty - fy * st * pivotDist
        val ez = tz + ct * pivotDist
        Matrix.setLookAtM(view, 0, ex, ey, ez, tx, ty, tz, fx * ct, fy * ct, st)
        val aspect = viewW.toFloat() / viewH
        // near plane: 3 % of the viewing distance, but pulled in when the eye is low above the snow
        // (the camera keeps ViewerCamera.CLEAR_MIN metres of air under it), so the ground is never cut open
        var near = max(0.3f, min(dist, pivotDist) * 0.03f)
        val under = height.ground(ex, ey, 0)
        if (!under.isNaN()) near = min(near, max(0.3f, (ez - (under - zRef) * exag) * 0.3f))
        val far = max(dist, pivotDist) * 45f + 200f
        Matrix.perspectiveM(proj, 0, ViewerCamera.FOV_DEG.toFloat(), aspect, near, far)
        Matrix.multiplyMM(vp, 0, proj, 0, view, 0)
        // the same camera without its translation: the surface and the lifts are sent to the GPU relative
        // to the eye, so their float precision does not depend on how far from the origin they are
        Matrix.setLookAtM(viewRel, 0, 0f, 0f, 0f, tx - ex, ty - ey, tz - ez, fx * ct, fy * ct, st)
        Matrix.multiplyMM(vpRel, 0, proj, 0, viewRel, 0)
        val pxPerM = viewH / (2f * tan(Math.toRadians(ViewerCamera.FOV_DEG / 2.0)).toFloat())
        pxPerMetre = pxPerM
        val mpp = dist / pxPerM
        // (a jump of the camera is a single frame, not an animation: the scale bar must still follow)
        val scaleChanged = Math.abs(mpp - metresPerPx) > 1e-4f * mpp
        metresPerPx = mpp

        store.upload(PointStore.CHUNK_POINTS * 8)

        GLES20.glDepthMask(true)
        GLES20.glClearColor(MapPalette.SKY_MID[0], MapPalette.SKY_MID[1], MapPalette.SKY_MID[2], 1f)
        GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT or GLES20.GL_DEPTH_BUFFER_BIT)
        GLES20.glDisable(GLES20.GL_CULL_FACE)
        GLES20.glDisable(GLES20.GL_BLEND)

        GLES20.glEnable(GLES20.GL_DEPTH_TEST)
        GLES20.glDepthFunc(GLES20.GL_LEQUAL)

        val fogStart = dist * 1.3f
        val fogInv = 1f / (dist * 7f)

        // ---- the snow surface (opaque, lit) with the piste colours. Its opaque inside goes first, front
        // to back; then the backdrop and the ground grid, which the depth test confines to the pixels
        // the mountain left free (in a close-up: none, and they cost nothing); then the fading rim of
        // the surface, blended over them.
        // The corduroy of a close-up is fine detail that nobody can see while the picture moves, and it
        // costs a third of a millisecond per frame on a small GPU: it is off during any camera motion
        // and fades in when the camera has come to rest.
        val cordWanted = !animating && mpp < CORD_MAX_MPP
        corduroy = if (!cordWanted) 0f else min(1f, corduroy + rawDt.coerceIn(0.005f, 0.05f) / CORD_FADE_S)
        terrain.draw(
            vp, vpRel, ex, ey, ez, zRef, exag, zLo, zHi, terrainLight, dist * 2.2f, 1f / (dist * 14f), true, pxPerM, density,
            TerrainGl.PHASE_OPAQUE, corduroy,
        )
        // (universe, stage 0: the frame-budget probe of the future base pass - a debug switch, off = this one read)
        if (ViewerDebug.probeTiles > 0) UniverseProbeGl.draw(vpRel, ex, ey, ez, zRef, exag, zLo, zHi, dist * 2.2f, 1f / (dist * 14f), height)

        drawBackground()

        if (flatProg != 0) {
            // ---- ground grid (translucent, no depth writes)
            buildGrid(tx, ty, dist)
            useFlat(vp, ex, ey, ez, zRef, exag, dist * 1.2f, 1f / (dist * 4.5f))
            GLES20.glEnable(GLES20.GL_BLEND)
            GLES20.glBlendFunc(GLES20.GL_SRC_ALPHA, GLES20.GL_ONE_MINUS_SRC_ALPHA)
            GLES20.glDepthMask(false)
            gridMesh.draw(GLES20.GL_LINES, fAPos, fAColor)
            GLES20.glDepthMask(true)
            GLES20.glDisable(GLES20.GL_BLEND)
            endFlat()
        }

        terrain.draw(
            vp, vpRel, ex, ey, ez, zRef, exag, zLo, zHi, terrainLight, dist * 2.2f, 1f / (dist * 14f), true, pxPerM, density,
            TerrainGl.PHASE_RIM, corduroy,
        )

        val edits = showEdits
        val drafting = draftMesh.vertexCount > 0
        if (flatProg != 0 && ((edits && patchMesh.vertexCount > 0) || drafting)) {
            // ---- suggestions painted on the snow (areas, streams, pistes): translucent, laid on the
            // triangles of the surface, so a polygon offset is enough to keep them from z-fighting
            useFlat(vpRel, ex, ey, ez, zRef, exag, 1e12f, 0f)
            GLES20.glUniform3f(fRel, ex, ey, ez)
            GLES20.glEnable(GLES20.GL_BLEND)
            GLES20.glBlendFunc(GLES20.GL_SRC_ALPHA, GLES20.GL_ONE_MINUS_SRC_ALPHA)
            GLES20.glDepthMask(false)
            GLES20.glEnable(GLES20.GL_POLYGON_OFFSET_FILL)
            GLES20.glPolygonOffset(-2f, -3f)
            if (edits) {
                if (patchCells.count > 0) {
                    val n = patchCells.spans(vpRel, ex, ey, ez, zRef, exag, 4f, cullSpans)
                    if (n > 0) patchMesh.draw(GLES20.GL_TRIANGLES, fAPos, fAColor, -1, cullSpans, n)
                } else {
                    patchMesh.draw(GLES20.GL_TRIANGLES, fAPos, fAColor)
                }
            }
            if (drafting) {
                GLES20.glPolygonOffset(-3f, -6f)
                draftMesh.draw(GLES20.GL_TRIANGLES, fAPos, fAColor)
            }
            GLES20.glDisable(GLES20.GL_POLYGON_OFFSET_FILL)
            GLES20.glDepthMask(true)
            GLES20.glDisable(GLES20.GL_BLEND)
            endFlat()
        }

        // ---- the official map of the resort: pencil strokes on the snow, under everything recorded.
        // Hairlines with the whole resort in view, a few metres wide (and a little stronger) up close.
        val resort = showResort && resortRibbons.vertexCount > 0
        if (resort) {
            val mppNow = dist / pxPerM
            val near = (1f - (mppNow - 0.6f) / 4.4f).coerceIn(0f, 1f)
            GLES20.glEnable(GLES20.GL_BLEND)
            GLES20.glBlendFunc(GLES20.GL_SRC_ALPHA, GLES20.GL_ONE_MINUS_SRC_ALPHA)
            GLES20.glDepthMask(false)
            GLES20.glEnable(GLES20.GL_POLYGON_OFFSET_FILL)
            GLES20.glPolygonOffset(-2f, -6f)
            // (like the recorded runs: a fine line in the colour of the difficulty on white snow)
            resortRibbons.draw(
                vpRel, ex, ey, ez, zRef, exag, viewW, viewH, pxPerM, density, 0.50f + 0.20f * near,
                halfM = 1.2f, maxHalfDp = 1.15f, outline = 0f, alpha = 0.66f + 0.24f * near,
            )
            GLES20.glDisable(GLES20.GL_POLYGON_OFFSET_FILL)
            GLES20.glDepthMask(true)
            GLES20.glDisable(GLES20.GL_BLEND)
        }

        // ---- lifts: amber cables, pylons and stations as outlined ribbons above the snow
        // (with the whole resort in view the cables thin out to hairlines, like the pistes)
        val liftMin = 1.25f - 0.55f * ((dist / pxPerM - 1.0f) * 0.55f).coerceIn(0f, 1f)
        // (true scale: a cable is a hairline that never gets fat; pylons and station frames, the
        // segments with a width factor above 1, grow to their real thickness when the camera is close)
        lifts.draw(vpRel, ex, ey, ez, zRef, exag, viewW, viewH, pxPerM, density, liftMin, halfM = 0.05f, maxHalfDp = 1.6f, structM = STRUCT_HALF_M)
        if (edits) {
            if (ribbonCells.count > 0) {
                // (cables hang up to 13 m above their end points and are a few pixels wide)
                val n = ribbonCells.spans(vpRel, ex, ey, ez, zRef, exag, 20f, cullSpans)
                editRibbons.draw(vpRel, ex, ey, ez, zRef, exag, viewW, viewH, pxPerM, density, liftMin, cullSpans, n, halfM = 0.05f, maxHalfDp = 1.6f, structM = STRUCT_HALF_M)
            } else {
                editRibbons.draw(vpRel, ex, ey, ez, zRef, exag, viewW, viewH, pxPerM, density, liftMin, halfM = 0.05f, maxHalfDp = 1.6f, structM = STRUCT_HALF_M)
            }
        }
        draftRibbons.draw(vpRel, ex, ey, ez, zRef, exag, viewW, viewH, pxPerM, density, 1.25f)
        // ---- the run picked in the statistics: a wider ribbon, coloured by speed
        trailRibbons.draw(vpRel, ex, ey, ez, zRef, exag, viewW, viewH, pxPerM, density, 1.7f)

        if (flatProg != 0 && edits) {
            // ---- forests and boulders: baked into one buffer each. Far away only a part of the trees
            // is drawn (the buffer is ordered so that any prefix is an even thinning of the forest).
            if (solidMesh.vertexCount > 0 || forestMesh.vertexCount > 0) {
                useFlat(vpRel, ex, ey, ez, zRef, exag, 1e12f, 0f)
                GLES20.glUniform3f(fRel, ex, ey, ez)
                if (solidCells.count > 0) {
                    val n = solidCells.spans(vpRel, ex, ey, ez, zRef, exag, 25f, cullSpans)
                    if (n > 0) solidMesh.draw(GLES20.GL_TRIANGLES, fAPos, fAColor, -1, cullSpans, n)
                } else {
                    solidMesh.draw(GLES20.GL_TRIANGLES, fAPos, fAColor)
                }
                val part = (2600f / max(1f, dist)).coerceIn(0.35f, 1f)
                if (forestCells.count > 0) {
                    // only the cells in view, and of each cell the same share of its trees (every cell
                    // is ordered so that a prefix thins it evenly)
                    val n = forestCells.spans(vpRel, ex, ey, ez, zRef, exag, 30f, cullSpans, part >= 1f)
                    if (part < 1f) {
                        for (i in 0 until n) {
                            cullSpans[i * 2 + 1] = max(1, (cullSpans[i * 2 + 1] / treeVerts * part).toInt()) * treeVerts
                        }
                    }
                    if (n > 0) forestMesh.draw(GLES20.GL_TRIANGLES, fAPos, fAColor, -1, cullSpans, n)
                } else {
                    val trees = forestMesh.vertexCount / treeVerts
                    forestMesh.draw(GLES20.GL_TRIANGLES, fAPos, fAColor, (trees * part).toInt() * treeVerts)
                }
                endFlat()
            }

            // ---- single props: one unit mesh per kind, a model matrix per instance, in their real size
            // (a station building is 12 m wide and 9 m to the ridge, a lone pylon 10 m): from afar they
            // are as small as they really are, which is what makes the mountain look big.
            val objs = objects
            if (objs.isNotEmpty()) {
                useFlat(vp, ex, ey, ez, 0f, 1f, 1e12f, 0f)
                for (o in objs) {
                    // (the scene is rebuilt whenever the surface changes, so its baked height is the ground)
                    val oz = (o.z - zRef) * exag
                    val dx = o.x - ex; val dy = o.y - ey; val dz = oz - ez
                    val d = sqrt(dx * dx + dy * dy + dz * dz)
                    if (d > far) continue
                    // outside the picture (with room for its own size): no draw call
                    val cw = vp[3] * o.x + vp[7] * o.y + vp[11] * oz + vp[15]
                    val room = 60f + cw * 0.1f
                    if (cw < -60f) continue
                    val cx = vp[0] * o.x + vp[4] * o.y + vp[8] * oz + vp[12]
                    val cy = vp[1] * o.x + vp[5] * o.y + vp[9] * oz + vp[13]
                    if (cx < -cw - room || cx > cw + room || cy < -cw - room || cy > cw + room) continue
                    // smaller than a pixel or two: not worth a draw call
                    if (d > PROP_FAR_PER_PX * pxPerM) continue
                    val s = when (o.mesh) {
                        EditModel.MESH_TREE -> EditModel.TREE_M
                        EditModel.MESH_ROCK -> EditModel.ROCK_M
                        EditModel.MESH_PYLON -> EditModel.PYLON_M
                        else -> EditModel.STATION_M
                    }
                    Matrix.setIdentityM(model, 0)
                    Matrix.translateM(model, 0, o.x, o.y, oz)
                    if (o.headingDeg != 0f) Matrix.rotateM(model, 0, 90f - o.headingDeg, 0f, 0f, 1f)
                    Matrix.scaleM(model, 0, s, s, s)
                    Matrix.multiplyMM(mvp, 0, vp, 0, model, 0)
                    GLES20.glUniformMatrix4fv(fMvp, 1, false, mvp, 0)
                    propMeshes[o.mesh.coerceIn(0, propMeshes.size - 1)].draw(GLES20.GL_TRIANGLES, fAPos, fAColor)
                }
                endFlat()
            }
        }

        // ---- the crowd: anonymous skiers on every piste, chairs and cabins on every lift
        val world = ambientHub?.world
        val crowdMoves = world != null && ambientOn && !ambientFrozen && (world.skierCount > 0 || world.liftCount > 0)
        if (world != null) {
            if (crowdMoves) ambientClock = now / 1e9
            val c0 = System.nanoTime()
            ambient.draw(
                world, ambientClock, ambientOn, vp, vpRel, ex, ey, ez, zRef, exag, pxPerM, density, viewW, viewH, height, terrainLight, mpp,
            )
            lastCrowdMs = (System.nanoTime() - c0) / 1e6f
            crowdAvgMs += (lastCrowdMs - crowdAvgMs) * 0.03f
            if (ambientShowLines) {
                if (ambientLinesOf !== world) {
                    ambientLinesOf = world
                    val rb = RibbonBuilder(1 shl 14)
                    for (p in world.paths) {
                        for (k in 1 until p.n) {
                            val za = height.nearest(p.x[k - 1], p.y[k - 1]) + 1.5f
                            val zb = height.nearest(p.x[k], p.y[k]) + 1.5f
                            if (p.lift) {
                                rb.seg(p.x[k - 1], p.y[k - 1], p.z[k - 1], p.x[k], p.y[k], p.z[k], 1f, 0.1f, 0.9f, 0.9f)
                            } else {
                                rb.seg(p.x[k - 1], p.y[k - 1], za, p.x[k], p.y[k], zb, 1f, 0.95f, 0.1f, 0.8f)
                                for (side in -1..1 step 2) {
                                    val ha = p.half[k - 1] * side
                                    val hb = p.half[k] * side
                                    rb.seg(
                                        p.x[k - 1] + p.nx[k - 1] * ha, p.y[k - 1] + p.ny[k - 1] * ha, za,
                                        p.x[k] + p.nx[k] * hb, p.y[k] + p.ny[k] * hb, zb, 0.5f, 0.2f, 0.7f, 0.2f,
                                    )
                                }
                            }
                        }
                    }
                    ambientLines.set(rb.data, rb.size)
                }
                ambientLines.draw(vpRel, ex, ey, ez, zRef, exag, viewW, viewH, pxPerM, density, 1.1f, outline = 0f)
            }
            val info = ambientInfo
            info[0] = ambient.drawnFigures.toFloat(); info[1] = ambient.drawnSpecks.toFloat(); info[2] = ambient.drawnCarriers.toFloat()
            info[3] = ambient.probe[0]; info[4] = ambient.probe[1]; info[5] = ambient.probe[2]
            info[6] = crowdAvgMs
        }

        drawAvatars(ex, ey, ez, zRef, exag)

        // state after foreign draw code: make sure of everything we rely on
        GLES20.glEnable(GLES20.GL_DEPTH_TEST)
        GLES20.glDepthFunc(GLES20.GL_LEQUAL)
        GLES20.glDepthMask(true)
        GLES20.glDisable(GLES20.GL_BLEND)
        GLES20.glDisable(GLES20.GL_CULL_FACE)

        val glow = showPoints && !glowDisabledForPerf && store.total in 1..GLOW_MAX_POINTS
        if (showPoints && pointProg != 0 && store.total > 0) {
            beginPoints(ex, ey, ez, zRef, exag, fogStart, fogInv)
            // ---- solid cores
            GLES20.glUniform1f(pGlow, 0f)
            GLES20.glUniform1f(pSizeMul, 1f)
            GLES20.glUniform1f(pDim, 0f)
            GLES20.glUniform1f(pAlpha, 1f)
            GLES20.glUniform3f(pFogColor, ViewerShaders.FOG[0], ViewerShaders.FOG[1], ViewerShaders.FOG[2])
            store.draw(pAPos, pAExtra)
            endPoints()
        }

        // ---- places: icon pins of constant size on screen
        if (edits) pins.draw(vpRel, ex, ey, ez, zRef, exag, viewW, viewH, PIN_DP * density, pxPerMetre, EditModel.FAR_MARK_DP * density)

        if (glow && pointProg != 0) {
            // ---- additive halos, depth-tested against the cores but not written
            beginPoints(ex, ey, ez, zRef, exag, fogStart, fogInv)
            GLES20.glEnable(GLES20.GL_BLEND)
            GLES20.glBlendFunc(GLES20.GL_ONE, GLES20.GL_ONE)
            GLES20.glDepthMask(false)
            GLES20.glUniform1f(pGlow, 1f)
            GLES20.glUniform1f(pSizeMul, 2.6f)
            GLES20.glUniform1f(pDim, 1f)
            GLES20.glUniform1f(pAlpha, 0.30f)
            GLES20.glUniform3f(pFogColor, 0f, 0f, 0f)
            store.draw(pAPos, pAExtra)
            endPoints()
            GLES20.glDepthMask(true)
            GLES20.glDisable(GLES20.GL_BLEND)
        }
        // ---- run numbers and lift names of the official layer, then the name chips of the characters on top
        if (showResort) resortLabels.draw(vp, zRef, exag, viewW, viewH, pxPerM, density, dist, labelSafeTop, labelSafeBottom)
        // (the name of a house only once the house itself is more than a dot: about a pixel per metre)
        if (showEdits) editLabels.draw(vp, zRef, exag, viewW, viewH, pxPerM, density, dist, labelSafeTop, labelSafeBottom, BUILDING_NAME_SCALE)
        drawPeople(ex, ey, ez, zRef, exag)
        GLES20.glUseProgram(0)

        // ---- adaptive quality: drop the glow pass if moving frames are consistently slow
        if (animating && continuous && glow) {
            if (dt > 0.026f) slowFrames++ else if (slowFrames > 0) slowFrames--
            if (slowFrames > 40) glowDisabledForPerf = true
        }

        // ---- frame statistics while the camera moves (logcat, tag SkiInViewer). Only frames that
        // FOLLOW a frame of the same movement count: the crowd alone redraws the map at its own slower
        // pace, and the gap before the first frame of a flight is that pace, not a dropped frame.
        val moving = animating && continuous && wasAnimating
        wasAnimating = animating
        if (moving) {
            crowdNs += (lastCrowdMs * 1e6f).toLong()
            crowdFrames++
        }
        if (moving) {
            statN++
            statSum += rawDt
            if (rawDt > statMax) statMax = rawDt
            if (rawDt > 0.020f) statSlow++
        }
        if (statN >= 240 || (!animating && statN >= 30)) {
            Log.i(
                GlUtil.TAG,
                "frames n=$statN avg=${"%.1f".format(statSum / statN * 1000f)}ms max=${"%.1f".format(statMax * 1000f)}ms " +
                    "over20ms=$statSlow terrainVerts=$terrainVerts tris=$terrainTris tilesDrawn=${terrain.drawnTiles} " +
                    "points=${if (showPoints) store.total else 0} crowd=${ambient.drawnFigures}+${ambient.drawnSpecks} carriers=${ambient.drawnCarriers} " +
                    "crowdCpu=${"%.2f".format(crowdNs / 1e6f / max(1, crowdFrames))}ms",
            )
            crowdNs = 0L
            crowdFrames = 0
            statN = 0; statSum = 0f; statMax = 0f; statSlow = 0
        } else if (!animating) {
            statN = 0; statSum = 0f; statMax = 0f; statSlow = 0
            crowdNs = 0L
            crowdFrames = 0
        }

        if (animating || scaleChanged) host.onCameraMoved()
        if (animating || store.hasPendingUploads() || (cordWanted && corduroy < 1f) || people.animating) {
            host.requestRender()
        } else if (crowdMoves && ambient.drawnFigures + ambient.drawnSpecks + ambient.drawnCarriers > 0) {
            // Nothing but the crowd moves. Close up it gets every frame; further out the figures need
            // many frames to cross a pixel, so about thirty frames a second do, and with a whole
            // mountain in view about fifteen (battery).
            host.requestRenderIn(if (mpp < CROWD_FULL_RATE_MPP) 0L else if (mpp < CROWD_HALF_RATE_MPP) 28L else 60L)
        } else if (crowdMoves) {
            // (nobody in the picture right now: look again in a while, somebody may ski into it)
            host.requestRenderIn(400L)
        }
        if (ViewerDebug.probeBench) UniverseProbeGl.frameEnd(now, rawDt, terrain.drawnTiles)
    }

    /** The backdrop, at the far plane: only where nothing was drawn yet. Leaves the depth test on. */
    private fun drawBackground() {
        if (bgProg == 0 || bAPos < 0) return
        GLES20.glEnable(GLES20.GL_DEPTH_TEST)
        GLES20.glDepthFunc(GLES20.GL_LEQUAL)
        GLES20.glDepthMask(false)
        GLES20.glUseProgram(bgProg)
        GLES20.glBindBuffer(GLES20.GL_ARRAY_BUFFER, 0)
        bgQuad.position(0)
        GLES20.glEnableVertexAttribArray(bAPos)
        GLES20.glVertexAttribPointer(bAPos, 2, GLES20.GL_FLOAT, false, 8, bgQuad)
        GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4)
        GLES20.glDisableVertexAttribArray(bAPos)
        GLES20.glDepthMask(true)
    }

    private fun useFlat(m: FloatArray, ex: Float, ey: Float, ez: Float, zRef: Float, exag: Float, fogStart: Float, fogInv: Float) {
        GLES20.glUseProgram(flatProg)
        GLES20.glUniformMatrix4fv(fMvp, 1, false, m, 0)
        GLES20.glUniform3f(fEye, ex, ey, ez)
        GLES20.glUniform1f(fZ0, zRef)
        GLES20.glUniform1f(fExag, exag)
        GLES20.glUniform2f(fFog, fogStart, fogInv)
        GLES20.glUniform2f(fOff, 0f, 0f)
        GLES20.glUniform3f(fRel, 0f, 0f, 0f)
        GLES20.glEnableVertexAttribArray(fAPos)
        GLES20.glEnableVertexAttribArray(fAColor)
    }

    private fun endFlat() {
        GLES20.glDisableVertexAttribArray(fAPos)
        GLES20.glDisableVertexAttribArray(fAColor)
        GLES20.glBindBuffer(GLES20.GL_ARRAY_BUFFER, 0)
    }

    private fun beginPoints(ex: Float, ey: Float, ez: Float, zRef: Float, exag: Float, fogStart: Float, fogInv: Float) {
        GLES20.glUseProgram(pointProg)
        GLES20.glUniformMatrix4fv(pMvp, 1, false, vp, 0)
        GLES20.glUniform3f(pEye, ex, ey, ez)
        GLES20.glUniform1f(pZ0, zRef)
        GLES20.glUniform1f(pExag, exag)
        val pxPerM = viewH / (2f * tan(Math.toRadians(ViewerCamera.FOV_DEG / 2.0)).toFloat())
        val size = pointSize
        val dens = density
        val minPx = (1.2f + 0.55f * size) * dens
        GLES20.glUniform1f(pPxPerM, pxPerM)
        GLES20.glUniform1f(pSizeM, size * 0.8f)
        GLES20.glUniform1f(pMinPx, minPx)
        GLES20.glUniform1f(pMaxPx, max(minPx, min(maxPointPx / 2.6f, 30f * dens)))
        GLES20.glUniform1f(pMode, colorMode.toFloat())
        val lo = zLo
        val hi = zHi
        GLES20.glUniform2f(pAltRange, lo, 1f / max(1f, hi - lo))
        GLES20.glUniform1f(pSpeedInv, 1f / 22f)
        GLES20.glUniform3fv(pDev, 12, deviceColors, 0)
        GLES20.glUniform2f(pFog, fogStart, fogInv)
        GLES20.glEnableVertexAttribArray(pAPos)
        GLES20.glEnableVertexAttribArray(pAExtra)
    }

    private fun endPoints() {
        GLES20.glDisableVertexAttribArray(pAPos)
        GLES20.glDisableVertexAttribArray(pAExtra)
        GLES20.glBindBuffer(GLES20.GL_ARRAY_BUFFER, 0)
    }

    private fun drawAvatars(ex: Float, ey: Float, ez: Float, zRef: Float, exag: Float) {
        val list = avatars
        val extra = ghost
        if (headPx.size != list.size * HEAD) headPx = FloatArray(list.size * HEAD)
        if (list.isEmpty() && extra == null) return
        GLES20.glUseProgram(0)
        GLES20.glBindBuffer(GLES20.GL_ARRAY_BUFFER, 0)
        GLES20.glBindBuffer(GLES20.GL_ELEMENT_ARRAY_BUFFER, 0)
        GLES20.glEnable(GLES20.GL_DEPTH_TEST)
        GLES20.glDepthMask(true)
        GLES20.glDisable(GLES20.GL_BLEND)
        GLES20.glDisable(GLES20.GL_CULL_FACE)
        val pxPerM = viewH / (2f * tan(Math.toRadians(ViewerCamera.FOV_DEG / 2.0)).toFloat())
        groundZRef = zRef
        groundExag = exag
        var idx = -1
        try {
            for (a in list) {
                idx++
                drawAvatar(a, idx, ex, ey, ez, zRef, exag, pxPerM)
            }
            if (extra != null) drawAvatar(extra, -1, ex, ey, ez, zRef, exag, pxPerM)
        } catch (t: Throwable) {
            Log.e(GlUtil.TAG, "avatar draw failed", t)
            skierReady = false
        }
    }

    /**
     * One character, in its real size ([AVATAR_M] tall); [idx] = its place in [avatars] (for the
     * marker and taps), -1 = none.
     */
    private fun drawAvatar(a: AvatarInst, idx: Int, ex: Float, ey: Float, ez: Float, zRef: Float, exag: Float, pxPerM: Float) {
        // feet on the drawn surface (the fix's own altitude only where there is no surface)
        val g = height.ground(a.x, a.y, 0)
        val az = ((if (g.isNaN()) a.z else g) - zRef) * exag
        val dx = a.x - ex; val dy = a.y - ey; val dz = az - ez
        val d = max(0.5f, sqrt(dx * dx + dy * dy + dz * dz))
        // real people: never smaller than a small figure on screen, never enlarged more than a few
        // times (the same compromise as the anonymous skiers, a little bigger)
        val realPx = AVATAR_M * pxPerM / d
        val tall = AVATAR_M * AmbientGl.boost(realPx, AVATAR_SEE_DP * density, AVATAR_MAX_BOOST)
        val hPx = tall * pxPerM / d
        // (a figure of a pixel or two is carried by its marker alone)
        if (skierReady && hPx >= AVATAR_MIN_PX) {
            avatarPos[0] = a.x
            avatarPos[1] = a.y
            avatarPos[2] = az
            var gx = 0f
            var gy = 0f
            val surf = height.surface
            if (surf != null && !g.isNaN()) {
                surf.slope(a.x, a.y, slopeTmp)
                gx = slopeTmp[0] * exag
                gy = slopeTmp[1] * exag
            }
            // the figure leans with the slope it stands on, and its shadows lie on the real snow
            skier.draw(
                vp, avatarPos, a.headingDeg, tall, a.config, terrainLight, gx, gy, gx, gy,
                if (g.isNaN()) null else shadowGround,
            )
        }
        if (idx < 0) return
        // where it is on screen: the spot it stands on, its height in pixels, its distance, and how
        // much of the way to it is behind a ridge - for the marker and for taps
        val o = idx * HEAD
        val cw = vp[3] * a.x + vp[7] * a.y + vp[11] * az + vp[15]
        val cx = vp[0] * a.x + vp[4] * a.y + vp[8] * az + vp[12]
        val cy = vp[1] * a.x + vp[5] * a.y + vp[9] * az + vp[13]
        val w = if (kotlin.math.abs(cw) < 1e-3f) 1e-3f else cw
        headPx[o] = (cx / w * 0.5f + 0.5f) * viewW
        headPx[o + 1] = (0.5f - cy / w * 0.5f) * viewH
        headPx[o + 2] = hPx
        headPx[o + 3] = d
        headPx[o + 4] = cw
        headPx[o + 5] = if (cw > 0.01f) hiddenBehindTerrain(ex, ey, ez, a.x, a.y, az + tall * 0.8f, zRef, exag) else 0f
        // a position nobody confirmed for a while: the marker fades (demo skiers never age)
        headPx[o + 6] = if (a.timeMs > 0L && System.currentTimeMillis() - a.timeMs > STALE_MS) 1f else 0f
    }

    /** 1 when the snow hides the point (x, y, z in render space) from the eye, 0 when it is in plain view. */
    private fun hiddenBehindTerrain(ex: Float, ey: Float, ez: Float, x: Float, y: Float, z: Float, zRef: Float, exag: Float): Float {
        val surf = height.surface ?: return 0f
        var hit = 0
        for (k in 1 until OCCLUSION_STEPS) {
            // (denser towards the person: the ridge that hides him is usually close to him)
            val u = k.toFloat() / OCCLUSION_STEPS
            val t = 1f - u * u
            val g = surf.sample(ex + (x - ex) * t, ey + (y - ey) * t)
            if (g.isNaN()) continue
            if ((g - zRef) * exag > ez + (z - ez) * t + 1.5f) hit++
        }
        return if (hit >= 2) 1f else 0f
    }

    /** Lays out and draws the markers of the real people and publishes where they can be tapped. */
    private fun drawPeople(ex: Float, ey: Float, ez: Float, zRef: Float, exag: Float) {
        val list = avatars
        val n = list.size
        if (headPx.size != n * HEAD) {
            if (hitRects.isNotEmpty()) {
                hitRects = FloatArray(0)
                hitIds = emptyArray()
                hitKinds = IntArray(0)
            }
            return
        }
        if (peopleRects.size != n * 4) {
            peopleRects = FloatArray(n * 4)
            peopleKinds = IntArray(n)
        }
        var rects = hitRects
        var kinds = hitKinds
        if (rects.size != n * 4 || hitIds.size != n || kinds.size != n) {
            rects = FloatArray(n * 4)
            kinds = IntArray(n)
            hitIds = Array(n) { list[it].deviceId }
        }
        people.begin()
        // somebody who is not on this map at all (the phone left at home, a friend in another resort)
        // gets no marker and no arrow: there is nothing here to fly to
        val sf = height.surface
        for (i in 0 until n) {
            val o = i * HEAD
            val a = list[i]
            val onMap = sf == null || (a.x > sf.x0 - OFF_MAP_M && a.x < sf.x0 + sf.nx * sf.cell + OFF_MAP_M &&
                a.y > sf.y0 - OFF_MAP_M && a.y < sf.y0 + sf.ny * sf.cell + OFF_MAP_M)
            people.add(if (onMap) a.deviceId else "", headPx[o], headPx[o + 1], headPx[o + 4], headPx[o + 2], headPx[o + 3], headPx[o + 5], headPx[o + 6] > 0.5f)
        }
        people.flush(viewW, viewH, density, labelSafeTop, labelSafeBottom, showLabels, frameDt, peopleRects, peopleKinds, peopleEdges)
        val tap = TAP_DP * density
        for (i in 0 until n) {
            val o = i * HEAD
            val q = i * 4
            var l = peopleRects[q]; var t = peopleRects[q + 1]; var r = peopleRects[q + 2]; var b = peopleRects[q + 3]
            var kind = peopleKinds[i]
            // the figure itself, once it is big enough to aim at
            if (headPx[o + 4] > 0.01f && headPx[o + 2] >= FIGURE_TAP_DP * density) {
                val half = max(tap / 2f, headPx[o + 2] * 0.32f)
                val fl = headPx[o] - half
                val ft = headPx[o + 1] - max(tap, headPx[o + 2])
                val fr = headPx[o] + half
                val fb = headPx[o + 1] + headPx[o + 2] * 0.08f
                if (kind == PeopleGl.KIND_NONE) {
                    l = fl; t = ft; r = fr; b = fb
                    kind = PeopleGl.KIND_PERSON
                } else {
                    l = min(l, fl); t = min(t, ft); r = max(r, fr); b = max(b, fb)
                }
            }
            rects[q] = l; rects[q + 1] = t; rects[q + 2] = r; rects[q + 3] = b
            kinds[i] = kind
        }
        hitKinds = kinds
        hitRects = rects
    }

    /**
     * Ground grid around the camera target on the plane of the area's lowest altitude. The cell size
     * follows the zoom in 1-2-5 steps; every 5th line is brighter. Lines are cut into cell-long pieces
     * so the per-vertex distance fade works. Rebuilt only when the snapped centre or the step changes.
     */
    private fun buildGrid(tx: Float, ty: Float, dist: Float) {
        val raw = max(1f, dist / 6f)
        val pow = 10.0.pow(floor(log10(raw.toDouble()))).toFloat()
        val m = raw / pow
        val step = (if (m < 2f) 1f else if (m < 5f) 2f else 5f) * pow
        val kx = floor(tx / step).toLong()
        val ky = floor(ty / step).toLong()
        val gz = zLo
        if (step == gridKeyStep && kx == gridKeyX && ky == gridKeyY && gz == gridKeyZ && gridMesh.vertexCount > 0) return
        gridKeyStep = step; gridKeyX = kx; gridKeyY = ky; gridKeyZ = gz
        val b = gridBuilder
        b.reset()
        val n = GRID_HALF
        val x0 = kx * step
        val y0 = ky * step
        for (i in -n..n) {
            val idxX = kx + i
            val idxY = ky + i
            val majorX = Math.floorMod(idxX, 5L) == 0L
            val majorY = Math.floorMod(idxY, 5L) == 0L
            val ax = if (majorX) 0.13f else 0.045f
            val ay = if (majorY) 0.13f else 0.045f
            val x = x0 + i * step
            val y = y0 + i * step
            for (j in -n until n) {
                // line parallel to the y axis at x
                b.v(x, y0 + j * step, gz, 0.50f, 0.66f, 1.0f, ax)
                b.v(x, y0 + (j + 1) * step, gz, 0.50f, 0.66f, 1.0f, ax)
                // line parallel to the x axis at y
                b.v(x0 + j * step, y, gz, 0.50f, 0.66f, 1.0f, ay)
                b.v(x0 + (j + 1) * step, y, gz, 0.50f, 0.66f, 1.0f, ay)
            }
        }
        gridMesh.set(b.data, b.size)
        if (step != reportedStep) {
            reportedStep = step
            host.onGridStep(step)
        }
    }

    private companion object {
        const val GLOW_MAX_POINTS = 600_000
        const val GRID_HALF = 22
        /** The corduroy is drawn below this many metres of ground per pixel (see the terrain shader). */
        const val CORD_MAX_MPP = 0.05f
        const val CORD_FADE_S = 0.35f
        const val PIN_DP = 40f
        /** Height of a person, metres: the one size of every character, at every zoom. */
        const val AVATAR_M = 1.75f
        /** A real person's figure is kept at least this tall on screen, by enlarging it at most [AVATAR_MAX_BOOST] times. */
        const val AVATAR_SEE_DP = 20f
        const val AVATAR_MAX_BOOST = 8f
        /** A character smaller than this many pixels is not drawn (its marker stands for it). */
        const val AVATAR_MIN_PX = 2.5f
        /** Floats per character in [headPx]. */
        const val HEAD = 7
        const val TAP_DP = 48f
        /** From this height on screen the figure itself can be tapped. */
        const val FIGURE_TAP_DP = 14f
        const val OCCLUSION_STEPS = 18
        /** A person further than this outside the drawn surface is not on this map. */
        const val OFF_MAP_M = 1500f
        /** No fix for this long: the marker of the person fades. */
        const val STALE_MS = 15L * 60_000L // (a phone at rest reports once in ten minutes)
        /** Half thickness (metres per unit of width factor) of pylons and station frames, see [LiftGl]. */
        const val STRUCT_HALF_M = 0.22f

        /** Pixels per metre of ground from which the names of buildings are shown. */
        const val BUILDING_NAME_SCALE = 1.0f
        /** A prop further away than this many metres per (pixel per metre at 1 m) is under two pixels: skipped. */
        const val PROP_FAR_PER_PX = 5f
        /** Metres of ground per pixel below which the crowd gets every frame, and below which every other one. */
        const val CROWD_FULL_RATE_MPP = 0.5f
        const val CROWD_HALF_RATE_MPP = 2.5f
    }
}
