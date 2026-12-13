package app.skiin.viewer

import android.opengl.GLES20
import android.util.Log
import java.nio.FloatBuffer
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Draws the crowd of [AmbientWorld]: the anonymous skiers and snowboarders on the pistes and the
 * chairs, cabins and T-bars on the lifts. Everything is TRUE SIZE (a skier is 1.75 m).
 *
 * GLES2 has no instancing, so it is done by hand: every little mesh is stored [BATCH] times in one
 * static buffer, each copy tagged with its number, and the per-figure data (place, heading, lean,
 * colours) goes in as uniform arrays - one draw call per [BATCH] figures and not a single vertex
 * touched by the CPU. Per frame the CPU only evaluates the closed formulas of [AmbientWorld] into
 * preallocated arrays; nothing is allocated.
 *
 * Level of detail by size on screen: a figure of a few pixels or more is the low-poly mesh (with a
 * soft contact shadow when it is big enough to show one); below that it is a soft speck of two pixels
 * whose opacity runs out before it is small enough to shimmer; smaller still, or outside the picture,
 * it is skipped. Lifts whose carriers would be smaller than a few pixels are skipped as a whole.
 *
 * GL thread only. Expects depth test and depth writes on, blending off; restores that.
 */
internal class AmbientGl {

    private var prog = 0
    private var uVp = -1; private var uA = -1; private var uB = -1; private var uC = -1; private var uD = -1
    private var uLight = -1; private var uShift = -1; private var uFlat = -1
    private var aPos = -1; private var aNrm = -1; private var aCol = -1; private var aMeta = -1

    private var dotProg = 0
    private var dVp = -1; private var dOff = -1
    private var dPos = -1; private var dCol = -1
    private var dotVbo = 0

    private val meshes = arrayOfNulls<FloatArray>(KINDS)
    private val vbo = IntArray(KINDS)
    private val vertsPerCopy = IntArray(KINDS)

    // per kind: the figures of this frame, four vec4 each
    private val instA = Array(KINDS + 1) { FloatArray(CAP * 4) }
    private val instB = Array(KINDS + 1) { FloatArray(CAP * 4) }
    private val instC = Array(KINDS + 1) { FloatArray(CAP * 4) }
    private val instD = Array(KINDS + 1) { FloatArray(CAP * 4) }
    private val count = IntArray(KINDS + 1)

    private val st = AmbState()
    private val slope = FloatArray(2)

    // ---- the camera of this frame, for the passes
    private var fVp = FloatArray(16)
    private var fEx = 0f; private var fEy = 0f; private var fEz = 0f
    private var fZRef = 0f; private var fExag = 1f; private var fPxPerM = 1f
    private var fViewW = 1; private var fViewH = 1
    private var fMeshMinPx = 1f; private var fShadowMinPx = 1f; private var fSpeckPx = 1f
    private var fFigMinPx = 1f
    private var fBigPx = 1f; private var fMidPx = 1f; private var fCarrierMinPx = 1f
    private var fRoundS = ROUND_S
    private var fTurnS = ROUND_S * 1.8f

    // ---- per skier: what the formula said last, and when (see [passSkiers])
    private var cacheOf: AmbientWorld? = null
    private var cX = FloatArray(0)
    private var cY = FloatArray(0)
    /** True altitude of the snow under him, or of the cable he hangs on; NaN = off the drawn surface. */
    private var cG = FloatArray(0)
    private var cVx = FloatArray(0)
    private var cVy = FloatArray(0)
    private var cHead = FloatArray(0)
    private var cLean = FloatArray(0)
    private var cAlpha = FloatArray(0)
    private var cPx = FloatArray(0)
    private var cFlags = ByteArray(0)
    private var cT = DoubleArray(0)
    /** In the picture (or close to its edge) at his last turn in the round. */
    private var cShown = BooleanArray(0)
    private var cursor = 0
    private var turnCarry = 0f
    private var lastWallNs = 0L

    // ---- what the rounds produce: the list of the near skiers, and the specks of the far ones as
    // vertices (x, y relative to an anchor, render z, size in pixels, r, g, b, opacity)
    private var nearIdx = IntArray(NEAR_CAP)
    private var nextNear = IntArray(NEAR_CAP)
    private var nearCount = 0
    private var buildNear = 0
    private val speckBuild = FloatArray(SPECK_CAP * SPECK_FLOATS)
    private val speckBuf: FloatBuffer = GlUtil.floatBuffer(SPECK_CAP * SPECK_FLOATS)
    private var buildSpecks = 0
    private var speckCount = 0
    private var speckDirty = false
    private var anchorX = 0f
    private var anchorY = 0f
    private var buildAnchorX = 0f
    private var buildAnchorY = 0f

    /** What the last frame drew (diagnostics and the debug probe). */
    @Volatile var drawnFigures = 0
        private set
    @Volatile var drawnSpecks = 0
        private set
    @Volatile var drawnCarriers = 0
        private set

    /** View pixel and size of the biggest skier of the last frame (debug probe; -1 = none). */
    val probe = FloatArray(4)

    fun onSurfaceCreated() {
        prog = GlUtil.program(VS, FS)
        if (prog != 0) {
            uVp = GLES20.glGetUniformLocation(prog, "uVP")
            uA = GLES20.glGetUniformLocation(prog, "uA")
            uB = GLES20.glGetUniformLocation(prog, "uB")
            uC = GLES20.glGetUniformLocation(prog, "uC")
            uD = GLES20.glGetUniformLocation(prog, "uD")
            uLight = GLES20.glGetUniformLocation(prog, "uLight")
            uShift = GLES20.glGetUniformLocation(prog, "uShift")
            uFlat = GLES20.glGetUniformLocation(prog, "uFlat")
            aPos = GLES20.glGetAttribLocation(prog, "aPos")
            aNrm = GLES20.glGetAttribLocation(prog, "aNrm")
            aCol = GLES20.glGetAttribLocation(prog, "aCol")
            aMeta = GLES20.glGetAttribLocation(prog, "aMeta")
        }
        dotProg = GlUtil.program(DOT_VS, DOT_FS)
        if (dotProg != 0) {
            dVp = GLES20.glGetUniformLocation(dotProg, "uVP")
            dOff = GLES20.glGetUniformLocation(dotProg, "uOff")
            dPos = GLES20.glGetAttribLocation(dotProg, "aPos")
            dCol = GLES20.glGetAttribLocation(dotProg, "aCol")
        }
        java.util.Arrays.fill(vbo, 0)
        dotVbo = 0
        speckDirty = true
        Log.i(GlUtil.TAG, "ambient shaders: mesh=${prog != 0} specks=${dotProg != 0}")
    }

    private fun ensureBuffers(): Boolean {
        if (prog == 0 || aPos < 0 || aMeta < 0) return false
        if (vbo[0] != 0) return true
        try {
            if (meshes[0] == null) {
                meshes[K_SKIER] = AmbientMeshes.skier(false)
                meshes[K_BOARDER] = AmbientMeshes.skier(true)
                meshes[K_CHAIR] = AmbientMeshes.chair(0)
                meshes[K_CHAIR_A] = AmbientMeshes.chair(1)
                meshes[K_CHAIR_B] = AmbientMeshes.chair(2)
                meshes[K_CABIN] = AmbientMeshes.cabin()
                meshes[K_TBAR] = AmbientMeshes.tbar()
                meshes[K_SHADOW] = AmbientMeshes.shadow()
            }
            GLES20.glGenBuffers(KINDS, vbo, 0)
            for (k in 0 until KINDS) {
                val m = meshes[k] ?: return false
                val per = m.size / MESH_FLOATS
                vertsPerCopy[k] = per
                val buf = GlUtil.floatBuffer(per * BATCH * VERT_FLOATS)
                for (copy in 0 until BATCH) {
                    var i = 0
                    while (i < m.size) {
                        buf.put(m, i, MESH_FLOATS)
                        buf.put(copy.toFloat())
                        i += MESH_FLOATS
                    }
                }
                buf.position(0)
                GLES20.glBindBuffer(GLES20.GL_ARRAY_BUFFER, vbo[k])
                GLES20.glBufferData(GLES20.GL_ARRAY_BUFFER, per * BATCH * VERT_FLOATS * 4, buf, GLES20.GL_STATIC_DRAW)
            }
            val ids = IntArray(1)
            GLES20.glGenBuffers(1, ids, 0)
            dotVbo = ids[0]
            GLES20.glBindBuffer(GLES20.GL_ARRAY_BUFFER, 0)
        } catch (t: Throwable) {
            Log.w(GlUtil.TAG, "ambient buffers failed: $t")
            return false
        }
        return vbo[0] != 0
    }

    /**
     * @param t clock in seconds (frozen by the caller when the animation is off)
     * @param skiers false = only what hangs on the lifts
     * @param vp world -> clip, [vpRel] the same camera without its translation (eye at the origin)
     * @param mpp metres of ground per pixel at the point the camera looks at
     */
    fun draw(
        world: AmbientWorld, t: Double, skiers: Boolean, vp: FloatArray, vpRel: FloatArray,
        ex: Float, ey: Float, ez: Float, zRef: Float, exag: Float, pxPerM: Float, density: Float,
        viewW: Int, viewH: Int, height: HeightField, light: FloatArray, mpp: Float,
    ) {
        drawnFigures = 0
        drawnSpecks = 0
        drawnCarriers = 0
        probe[0] = -1f; probe[1] = -1f; probe[2] = 0f; probe[3] = 0f
        if (!ensureBuffers()) return
        java.util.Arrays.fill(count, 0)
        val surface = height.surface ?: return
        // (the two passes below are separate small methods on purpose: the runtime compiles small hot
        // methods to machine code, while one big method that does everything stays in the interpreter
        // and costs twenty times as much)
        fVp = vp
        fEx = ex; fEy = ey; fEz = ez
        fZRef = zRef; fExag = exag; fPxPerM = pxPerM
        fViewW = viewW; fViewH = viewH
        fMeshMinPx = MESH_MIN_DP * density
        fFigMinPx = FIG_MIN_DP * density
        fShadowMinPx = SHADOW_MIN_DP * density
        fSpeckPx = SPECK_DP * density
        fBigPx = EVERY_FRAME_DP * density
        fMidPx = OFTEN_DP * density
        fCarrierMinPx = CARRIER_MIN_DP * density
        // with a whole mountain in view everybody is a speck that crawls a pixel or two a second:
        // the rounds can take their time
        fRoundS = if (mpp > FAR_MPP) ROUND_FAR_S else ROUND_S
        fTurnS = fRoundS * 1.8f
        if (skiers) {
            passSkiers(world, t, surface)
        } else {
            // (switched off: nobody on the pistes, and the next time everybody is looked at afresh)
            nearCount = 0
            speckCount = 0
            cursor = 0
        }
        passCarriers(world, t, skiers)
        var any = speckCount > 0
        for (k in 0 until KINDS) if (count[k] > 0) any = true
        if (!any) return
        render(vpRel, light, ex, ey, ez)
    }

    /**
     * The skiers of this frame.
     *
     * Where a skier is, is a closed formula - but a few hundred of them every frame is real CPU time on
     * a phone (the more so in a debuggable build, whose code runs several times slower). So the work
     * is spread by what the eye can tell:
     *
     *  - ROUNDS. A few dozen skiers per frame, in turn, so that everybody is looked at once in
     *    [ROUND_S]: is he near enough and in the picture? Then he is either a figure (he goes on the
     *    list of the near ones) or a speck (his dot goes into a vertex buffer, relative to a fixed
     *    anchor so that it stays right while the camera moves). When a round is complete the new list
     *    and the new buffer replace the old ones.
     *  - THE NEAR ONES, every frame: the formula every frame for a figure that is big on screen, a
     *    few dozen times a second for a small one.
     *  - In between, and for the specks (three times a second), a skier just carries on along his
     *    last heading at his last speed - over such a short time that is where the formula would have
     *    put him anyway. Somebody far outside the picture is asked every couple of seconds.
     */
    private fun passSkiers(world: AmbientWorld, t: Double, surface: TerrainSurface) {
        val n = world.skierCount
        if (cacheOf !== world || cX.size != n) {
            cacheOf = world
            cX = FloatArray(n); cY = FloatArray(n); cG = FloatArray(n)
            cVx = FloatArray(n); cVy = FloatArray(n)
            cHead = FloatArray(n); cLean = FloatArray(n); cAlpha = FloatArray(n); cPx = FloatArray(n)
            cFlags = ByteArray(n)
            cShown = BooleanArray(n)
            cT = DoubleArray(n) { Double.NaN }
            cursor = 0
            nearCount = 0
            speckCount = 0
        }
        if (n == 0) return
        // ---- the round: whose turn it is this frame (by wall time: frames may be far apart)
        val wall = System.nanoTime()
        val since = if (lastWallNs == 0L) 0.05f else ((wall - lastWallNs) / 1e9f).coerceIn(0.005f, 0.25f)
        lastWallNs = wall
        turnCarry += n * since / fRoundS
        var turns = turnCarry.toInt()
        turnCarry -= turns
        // (a big resort simply takes longer over a round: the work per frame has a ceiling)
        if (turns > TURNS_MAX) {
            turns = TURNS_MAX
            turnCarry = 0f
        }
        if (cursor == 0) {
            buildAnchorX = fEx
            buildAnchorY = fEy
            buildSpecks = 0
            buildNear = 0
        }
        val end = min(n, cursor + turns)
        for (i in cursor until end) look(world, i, t, surface)
        dbgLooks += end - cursor
        dbgFrames++
        cursor = end
        if (cursor >= n) {
            // the round is complete: what it found replaces what is shown
            cursor = 0
            val tmp = nearIdx
            nearIdx = nextNear
            nextNear = tmp
            nearCount = buildNear
            speckBuf.clear()
            speckBuf.put(speckBuild, 0, buildSpecks * SPECK_FLOATS)
            speckBuf.position(0)
            speckCount = buildSpecks
            anchorX = buildAnchorX
            anchorY = buildAnchorY
            speckDirty = true
        }
        // ---- the near ones
        for (q in 0 until nearCount) figure(world, nearIdx[q], t, surface)
        dbgFigs += nearCount
    }

    /** Test aid (GL thread): what one turn in the round, one evaluation of the formula and one figure cost, nanoseconds. */
    fun bench(world: AmbientWorld, t: Double, height: HeightField): String {
        val surface = height.surface ?: return "no surface"
        val n = world.skierCount
        if (n == 0 || cX.size != n) return "no crowd"
        var bestLook = Long.MAX_VALUE
        var bestEval = Long.MAX_VALUE
        var bestFig = Long.MAX_VALUE
        val keepEvals = dbgEvals
        for (round in 0 until 20) {
            buildSpecks = 0
            buildNear = 0
            var t0 = System.nanoTime()
            for (i in 0 until n) look(world, i, t, surface)
            bestLook = min(bestLook, System.nanoTime() - t0)
            t0 = System.nanoTime()
            for (i in 0 until n) evaluate(world, i, t + round * 0.01, surface)
            bestEval = min(bestEval, System.nanoTime() - t0)
            java.util.Arrays.fill(count, 0)
            t0 = System.nanoTime()
            for (i in 0 until n) figure(world, i, t + round * 0.01, surface)
            bestFig = min(bestFig, System.nanoTime() - t0)
        }
        java.util.Arrays.fill(count, 0)
        buildSpecks = 0
        buildNear = 0
        cursor = 0
        dbgEvals = keepEvals
        val live = "since the last call: $dbgFrames frames, $dbgLooks turns in the round, $dbgFigs figures, $dbgEvals calls of the formula"
        dbgFrames = 0; dbgLooks = 0; dbgFigs = 0; dbgEvals = 0
        return "$live | tight loop, per skier: look ${bestLook / n} ns, formula ${bestEval / n} ns, figure ${bestFig / n} ns"
    }

    // (counters for the test aid [bench])
    private var dbgLooks = 0L
    private var dbgFigs = 0L
    private var dbgEvals = 0L
    private var dbgFrames = 0L

    /** Asks the formula where skier [i] is now. */
    private fun evaluate(world: AmbientWorld, i: Int, t: Double, surface: TerrainSurface) {
        dbgEvals++
        world.skier(i, t, st)
        cX[i] = st.x
        cY[i] = st.y
        val h = st.heading * DEG
        cHead[i] = h
        cVx[i] = sin(h) * st.speed
        cVy[i] = cos(h) * st.speed
        // (the tangent of a small angle)
        cLean[i] = st.lean * (1f + st.lean * st.lean * 0.36f)
        cAlpha[i] = if (st.hidden) 0f else st.alpha
        cFlags[i] = if (st.aerial) 1 else 0
        cG[i] = if (st.aerial) st.z else surface.sample(st.x, st.y)
        cT[i] = t
    }

    /** One skier's turn in the round: near, a speck, or nothing to see. */
    private fun look(world: AmbientWorld, i: Int, t: Double, surface: TerrainSurface) {
        var age = t - cT[i]
        if (age.isNaN() || age < 0.0 || age > FAR_TURN_S || (cShown[i] && age >= fTurnS)) {
            if (age != 0.0) evaluate(world, i, t, surface)
            age = 0.0
        }
        cShown[i] = false
        val g = cG[i]
        if (cAlpha[i] <= 0.02f || g.isNaN()) return
        var e = age.toFloat()
        var x = cX[i] + cVx[i] * e
        var y = cY[i] + cVy[i] * e
        val dx = x - fEx
        val dy = y - fEy
        val aerial = cFlags[i].toInt() == 1
        val zr = if (aerial) (g - fZRef) * fExag - SEAT_FEET_M else (g - fZRef) * fExag
        val dz = zr - fEz
        // too far to be even a speck: the cheapest way out, taken by most of a big resort
        val d2 = dx * dx + dy * dy + dz * dz
        val reach = FIGURE_M * MAX_BOOST * fPxPerM / SPECK_GONE_PX
        if (d2 > reach * reach) return
        val vp = fVp
        val cw = vp[3] * x + vp[7] * y + vp[11] * zr + vp[15]
        if (cw < 0.3f) return
        val cx = vp[0] * x + vp[4] * y + vp[8] * zr + vp[12]
        val cy = vp[1] * x + vp[5] * y + vp[9] * zr + vp[13]
        // (generous: whoever is just outside the picture is kept, the camera may be on its way there)
        val wide = cw * ACTIVE_MARGIN + 6f
        if (cx < -wide || cx > wide || cy < -wide || cy > wide) return
        cShown[i] = true
        if (e >= fTurnS) {
            // somebody who was out of sight for a while: where he really is, before he is shown
            evaluate(world, i, t, surface)
            if (cAlpha[i] <= 0.02f || cG[i].isNaN()) return
            e = 0f
            x = cX[i]
            y = cY[i]
        }
        val real = FIGURE_M * fPxPerM / max(0.5f, sqrt(d2))
        val px = real * boost(real, fFigMinPx, MAX_BOOST)
        cPx[i] = px
        if (px >= fMeshMinPx) {
            if (buildNear < nextNear.size) nextNear[buildNear++] = i
            return
        }
        if (buildSpecks >= SPECK_CAP) return
        val look = world.skLook[i]
        val j = (look and 0xFF) * 3
        val o = buildSpecks * SPECK_FLOATS
        val b = speckBuild
        b[o] = x - buildAnchorX
        b[o + 1] = y - buildAnchorY
        // (about the middle of the figure; on a chair the cached height is the cable)
        b[o + 2] = (if (cFlags[i].toInt() == 1) (cG[i] - fZRef) * fExag - SEAT_FEET_M else (cG[i] - fZRef) * fExag) + 0.9f
        b[o + 3] = max(fSpeckPx, px * 1.25f)
        // the jacket, pushed to a clear saturated colour: from afar the crowd is a sprinkle of coloured
        // dots on the runs (dark specks looked like dirt on the snow)
        val jackets = AmbientWorld.JACKETS
        val jr = jackets[j]; val jg = jackets[j + 1]; val jb = jackets[j + 2]
        val grey = (jr + jg + jb) / 3f
        b[o + 4] = ((grey + (jr - grey) * 1.7f) * 0.92f).coerceIn(0f, 1f)
        b[o + 5] = ((grey + (jg - grey) * 1.7f) * 0.92f).coerceIn(0f, 1f)
        b[o + 6] = ((grey + (jb - grey) * 1.7f) * 0.92f).coerceIn(0f, 1f)
        b[o + 7] = cAlpha[i] * SPECK_ALPHA * ((px - SPECK_GONE_PX) / SPECK_FADE_PX).coerceIn(0f, 1f)
        buildSpecks++
    }

    /** One of the near skiers, this frame: a figure (with its contact shadow when it is big enough). */
    private fun figure(world: AmbientWorld, i: Int, t: Double, surface: TerrainSurface) {
        var age = t - cT[i]
        val was = cPx[i]
        if (age.isNaN() || age < 0.0 || was >= fBigPx || (was >= fMidPx && age >= OFTEN_S) || age >= SOMETIMES_S) {
            if (age != 0.0) evaluate(world, i, t, surface)
            age = 0.0
        }
        val alpha = cAlpha[i]
        val g = cG[i]
        if (alpha <= 0.02f || g.isNaN()) return
        val e = age.toFloat()
        var x = cX[i] + cVx[i] * e
        var y = cY[i] + cVy[i] * e
        val aerial = cFlags[i].toInt() == 1
        val heading = cHead[i]
        val zr: Float
        // enlarged to stay visible from afar (a rider no more than his chair)
        val big: Float
        run {
            val qx = x - fEx; val qy = y - fEy; val qz = (g - fZRef) * fExag - fEz
            val real = FIGURE_M * fPxPerM / max(0.5f, sqrt(qx * qx + qy * qy + qz * qz))
            big = boost(real, fFigMinPx, if (aerial) MAX_BOOST_CARRIER else MAX_BOOST)
        }
        if (aerial) {
            // on the chair: a little to the right of its hanger, feet dangling under the seat
            x += cos(heading) * SEAT_SIDE_M * big
            y -= sin(heading) * SEAT_SIDE_M * big
            zr = (g - fZRef) * fExag - SEAT_FEET_M * big
        } else {
            zr = (g - fZRef) * fExag
        }
        val vp = fVp
        val cw = vp[3] * x + vp[7] * y + vp[11] * zr + vp[15]
        if (cw < 0.3f) return
        val cx = vp[0] * x + vp[4] * y + vp[8] * zr + vp[12]
        val cy = vp[1] * x + vp[5] * y + vp[9] * zr + vp[13]
        val lim = cw * 1.08f + 2f
        if (cx < -lim || cx > lim || cy < -lim || cy > lim) return
        val dx = x - fEx; val dy = y - fEy; val dz = zr - fEz
        val px = big * FIGURE_M * fPxPerM / max(0.5f, sqrt(dx * dx + dy * dy + dz * dz))
        cPx[i] = px
        val look = world.skLook[i]
        val j = (look and 0xFF) * 3
        val q = ((look shr 8) and 0xFF) * 3
        val k = if ((look shr 16) and 1 == 1) K_BOARDER else K_SKIER
        val c = count[k]
        if (c >= CAP) return
        var sx = 0f
        var sy = 0f
        val shadow = !aerial && px >= fShadowMinPx
        if (shadow) {
            surface.slope(x, y, slope)
            sx = slope[0] * fExag
            sy = slope[1] * fExag
        }
        val jackets = AmbientWorld.JACKETS
        val pants = AmbientWorld.PANTS
        val o = c * 4
        val a = instA[k]
        a[o] = dx; a[o + 1] = dy; a[o + 2] = dz; a[o + 3] = heading
        val b = instB[k]
        // (a figure of a few pixels fades in from the speck it was)
        b[o] = cLean[i]; b[o + 1] = sx; b[o + 2] = sy; b[o + 3] = alpha
        val cc = instC[k]
        cc[o] = jackets[j]; cc[o + 1] = jackets[j + 1]; cc[o + 2] = jackets[j + 2]; cc[o + 3] = big
        val dd = instD[k]
        dd[o] = pants[q]; dd[o + 1] = pants[q + 1]; dd[o + 2] = pants[q + 2]; dd[o + 3] = 1f
        count[k] = c + 1
        if (px > probe[2]) {
            probe[0] = (cx / cw * 0.5f + 0.5f) * fViewW
            probe[1] = (0.5f - cy / cw * 0.5f) * fViewH
            probe[2] = px
            probe[3] = i.toFloat()
        }
        if (shadow) {
            val sc = count[K_SHADOW]
            if (sc < CAP) {
                val so = sc * 4
                val sa = instA[K_SHADOW]
                sa[so] = dx; sa[so + 1] = dy; sa[so + 2] = dz; sa[so + 3] = 0f
                val sb = instB[K_SHADOW]
                sb[so] = 0f; sb[so + 1] = sx; sb[so + 2] = sy
                instC[K_SHADOW][so + 3] = big
                sb[so + 3] = alpha * SHADOW_ALPHA * ((px - fShadowMinPx) / fShadowMinPx).coerceIn(0f, 1f)
                count[K_SHADOW] = sc + 1
            }
        }
    }

    /** The chairs, cabins and T-bars of every lift that is near enough for them to be more than a dot. */
    private fun passCarriers(world: AmbientWorld, t: Double, skiers: Boolean) {
        val vp = fVp
        val ex = fEx; val ey = fEy; val ez = fEz
        val zRef = fZRef; val exag = fExag; val pxPerM = fPxPerM
        val carrierMinPx = fCarrierMinPx
        for (li in 0 until world.liftCount) {
            val p = world.paths[world.lifts[li]]
            if (p.grade == AmbientWorld.LIFT_CARPET) continue
            val gx = p.cx - ex
            val gy = p.cy - ey
            val nearest = max(1f, sqrt(gx * gx + gy * gy) - p.radius)
            if (MAX_BOOST_CARRIER * CARRIER_M * pxPerM / nearest < carrierMinPx) continue
            // the whole lift outside the picture (its bounding circle against the sides of the view;
            // generous, the cable hangs above the ground the circle is drawn on)
            val mz = (p.z[p.n / 2] - zRef) * exag
            val lw = vp[3] * p.cx + vp[7] * p.cy + vp[11] * mz + vp[15]
            val reach = p.radius * LIFT_CULL_K + 60f
            if (lw < -reach) continue
            val lx = vp[0] * p.cx + vp[4] * p.cy + vp[8] * mz + vp[12]
            val ly = vp[1] * p.cx + vp[5] * p.cy + vp[9] * mz + vp[13]
            val side = max(lw, 0f) + reach
            if (lx < -side || lx > side || ly < -side || ly > side) continue
            val carriers = world.liftCarriers[li]
            val tint = if (p.grade == AmbientWorld.LIFT_GONDOLA) CABIN_TINT else CHAIR_TINT
            for (c in 0 until carriers) {
                world.carrier(li, c, t, st)
                val up = st.s > 0f
                if (p.grade == AmbientWorld.LIFT_TBAR && !up) continue
                val x = st.x
                val y = st.y
                val zr = (st.z - zRef) * exag
                val cw = vp[3] * x + vp[7] * y + vp[11] * zr + vp[15]
                if (cw < 0.3f) continue
                val cx = vp[0] * x + vp[4] * y + vp[8] * zr + vp[12]
                val cy = vp[1] * x + vp[5] * y + vp[9] * zr + vp[13]
                val lim = cw * 1.1f + 4f
                if (cx < -lim || cx > lim || cy < -lim || cy > lim) continue
                val dx = x - ex; val dy = y - ey; val dz = zr - ez
                val d = sqrt(dx * dx + dy * dy + dz * dz)
                val ck = boost(FIGURE_M * pxPerM / max(0.5f, d), fFigMinPx, MAX_BOOST_CARRIER)
                val px = ck * CARRIER_M * pxPerM / max(0.5f, d)
                if (px < carrierMinPx) continue
                val k = when (p.grade) {
                    AmbientWorld.LIFT_GONDOLA -> K_CABIN
                    AmbientWorld.LIFT_TBAR -> K_TBAR
                    else -> {
                        // who is sitting on it changes every time the chair comes round the base
                        val h = (st.offset.toInt() * 0x9E3779B1.toInt()) ushr 24
                        if (!up || !skiers || h < 120) K_CHAIR else if (h < 190) K_CHAIR_A else K_CHAIR_B
                    }
                }
                val n = count[k]
                if (n >= CAP) continue
                val o = n * 4
                instA[k][o] = dx; instA[k][o + 1] = dy; instA[k][o + 2] = dz
                instA[k][o + 3] = st.heading * DEG
                instB[k][o] = 0f; instB[k][o + 1] = 0f; instB[k][o + 2] = 0f
                instB[k][o + 3] = ((px - carrierMinPx) / carrierMinPx).coerceIn(0f, 1f)
                instC[k][o] = tint[0]; instC[k][o + 1] = tint[1]; instC[k][o + 2] = tint[2]; instC[k][o + 3] = ck
                instD[k][o] = 0.2f; instD[k][o + 1] = 0.22f; instD[k][o + 2] = 0.27f; instD[k][o + 3] = 1f
                count[k] = n + 1
                drawnCarriers++
            }
        }
    }

    private fun render(vpRel: FloatArray, light: FloatArray, ex: Float, ey: Float, ez: Float) {
        // ---- draw
        GLES20.glEnable(GLES20.GL_DEPTH_TEST)
        GLES20.glEnable(GLES20.GL_BLEND)
        GLES20.glBlendFunc(GLES20.GL_SRC_ALPHA, GLES20.GL_ONE_MINUS_SRC_ALPHA)
        GLES20.glUseProgram(prog)
        GLES20.glUniformMatrix4fv(uVp, 1, false, vpRel, 0)
        GLES20.glUniform3f(uLight, light[0], light[1], light[2])
        GLES20.glEnableVertexAttribArray(aPos)
        if (aNrm >= 0) GLES20.glEnableVertexAttribArray(aNrm)
        if (aCol >= 0) GLES20.glEnableVertexAttribArray(aCol)
        GLES20.glEnableVertexAttribArray(aMeta)
        // contact shadows first: on the snow, under everything else
        if (count[K_SHADOW] > 0) {
            GLES20.glDepthMask(false)
            GLES20.glEnable(GLES20.GL_POLYGON_OFFSET_FILL)
            GLES20.glPolygonOffset(-2f, -4f)
            // (the shadow falls away from the sun)
            GLES20.glUniform3f(uShift, -light[0] * 0.55f, -light[1] * 0.55f, 0f)
            GLES20.glUniform1f(uFlat, 1f)
            drawKind(K_SHADOW)
            GLES20.glDisable(GLES20.GL_POLYGON_OFFSET_FILL)
            GLES20.glDepthMask(true)
        }
        GLES20.glUniform3f(uShift, 0f, 0f, 0f)
        GLES20.glUniform1f(uFlat, 0f)
        for (k in 0 until KINDS) {
            if (k == K_SHADOW || count[k] == 0) continue
            drawKind(k)
            if (k == K_SKIER || k == K_BOARDER) drawnFigures += count[k]
        }
        GLES20.glDisableVertexAttribArray(aPos)
        if (aNrm >= 0) GLES20.glDisableVertexAttribArray(aNrm)
        if (aCol >= 0) GLES20.glDisableVertexAttribArray(aCol)
        GLES20.glDisableVertexAttribArray(aMeta)

        // ---- the far ones: soft specks, straight out of the buffer the last round filled
        if (speckCount > 0 && dotProg != 0 && dPos >= 0 && dotVbo != 0) {
            GLES20.glUseProgram(dotProg)
            GLES20.glUniformMatrix4fv(dVp, 1, false, vpRel, 0)
            GLES20.glUniform3f(dOff, anchorX - ex, anchorY - ey, -ez)
            GLES20.glDepthMask(false)
            GLES20.glBindBuffer(GLES20.GL_ARRAY_BUFFER, dotVbo)
            if (speckDirty) {
                speckDirty = false
                speckBuf.position(0)
                GLES20.glBufferData(GLES20.GL_ARRAY_BUFFER, speckCount * SPECK_FLOATS * 4, speckBuf, GLES20.GL_DYNAMIC_DRAW)
            }
            val stride = SPECK_FLOATS * 4
            GLES20.glEnableVertexAttribArray(dPos)
            GLES20.glVertexAttribPointer(dPos, 4, GLES20.GL_FLOAT, false, stride, 0)
            if (dCol >= 0) {
                GLES20.glEnableVertexAttribArray(dCol)
                GLES20.glVertexAttribPointer(dCol, 4, GLES20.GL_FLOAT, false, stride, 16)
            }
            GLES20.glDrawArrays(GLES20.GL_POINTS, 0, speckCount)
            GLES20.glDisableVertexAttribArray(dPos)
            if (dCol >= 0) GLES20.glDisableVertexAttribArray(dCol)
            GLES20.glDepthMask(true)
            drawnSpecks = speckCount
        }
        GLES20.glBindBuffer(GLES20.GL_ARRAY_BUFFER, 0)
        GLES20.glDisable(GLES20.GL_BLEND)
        GLES20.glUseProgram(0)
    }

    private fun drawKind(k: Int) {
        val total = count[k]
        val per = vertsPerCopy[k]
        GLES20.glBindBuffer(GLES20.GL_ARRAY_BUFFER, vbo[k])
        val stride = VERT_FLOATS * 4
        GLES20.glVertexAttribPointer(aPos, 3, GLES20.GL_FLOAT, false, stride, 0)
        if (aNrm >= 0) GLES20.glVertexAttribPointer(aNrm, 3, GLES20.GL_FLOAT, false, stride, 12)
        if (aCol >= 0) GLES20.glVertexAttribPointer(aCol, 3, GLES20.GL_FLOAT, false, stride, 24)
        GLES20.glVertexAttribPointer(aMeta, 2, GLES20.GL_FLOAT, false, stride, 36)
        var first = 0
        while (first < total) {
            val n = min(BATCH, total - first)
            GLES20.glUniform4fv(uA, n, instA[k], first * 4)
            GLES20.glUniform4fv(uB, n, instB[k], first * 4)
            GLES20.glUniform4fv(uC, n, instC[k], first * 4)
            GLES20.glUniform4fv(uD, n, instD[k], first * 4)
            GLES20.glDrawArrays(GLES20.GL_TRIANGLES, 0, n * per)
            first += n
        }
    }

    companion object {
        const val BATCH = 24
        private const val CAP = 600
        private const val K_SKIER = 0
        private const val K_BOARDER = 1
        private const val K_CHAIR = 2
        private const val K_CHAIR_A = 3
        private const val K_CHAIR_B = 4
        private const val K_CABIN = 5
        private const val K_TBAR = 6
        private const val K_SHADOW = 7
        private const val KINDS = 8

        /** Floats per vertex of a template mesh (position, normal, colour, tint) and in the buffer (+ copy number). */
        const val MESH_FLOATS = 10
        private const val VERT_FLOATS = 11

        /** Height of a skier and size of a chair, metres. */
        const val FIGURE_M = 1.75f

        // ---- THE SIZE COMPROMISE. In true size a skier is invisible from where one looks at a piste,
        // so a figure never gets smaller on screen than a minimum - but it is never enlarged more than
        // a few times, so from far away it still shrinks to a speck and never covers the map.
        /** An anonymous skier is kept at least this tall on screen... */
        private const val FIG_MIN_DP = 12f
        /** ...by enlarging it at most this many times (about the height of a hut). */
        const val MAX_BOOST = 6f
        /** Chairs and cabins (and who sits on them) grow less: they must not touch each other. */
        private const val MAX_BOOST_CARRIER = 2.5f

        /** By how much a figure that would be [realPx] tall is enlarged: 1 close up, at most [maxK]. */
        @JvmStatic
        fun boost(realPx: Float, minPx: Float, maxK: Float): Float =
            if (realPx >= minPx) 1f else (minPx / max(realPx, 1e-3f)).coerceAtMost(maxK)
        private const val CARRIER_M = 2.6f

        /** Below this height on screen a skier is a speck, and below [SPECK_GONE_PX] pixels nothing. */
        private const val MESH_MIN_DP = 2.2f
        private const val SPECK_DP = 1.9f
        private const val SPECK_GONE_PX = 0.12f
        private const val SPECK_FADE_PX = 0.16f
        private const val SPECK_ALPHA = 0.9f
        private const val SHADOW_MIN_DP = 7f
        private const val SHADOW_ALPHA = 0.30f
        private const val CARRIER_MIN_DP = 1.6f

        private const val DEG = 0.017453292f

        /**
         * Everybody is looked at once in this many seconds (near, a speck, or out of sight); with more
         * than [FAR_MPP] metres of ground per pixel in [ROUND_FAR_S]. A speck asks the formula every
         * other round, somebody out of sight once in [FAR_TURN_S] seconds.
         */
        private const val ROUND_S = 0.3f
        private const val ROUND_FAR_S = 0.8f
        private const val FAR_MPP = 2.5f
        private const val FAR_TURN_S = 2.5
        /** At most this many skiers get their turn in the round per frame. */
        private const val TURNS_MAX = 40
        /**
         * How many clip-space units one metre can be across the view (the horizontal focal factor of
         * the tall portrait screen, rounded up): the bounding circle of a lift is tested with it.
         */
        private const val LIFT_CULL_K = 6f
        private const val NEAR_CAP = 400
        private const val SPECK_CAP = 1400
        private const val SPECK_FLOATS = 8
        /** A figure at least this tall is evaluated every frame; one at least [OFTEN_DP] every [OFTEN_S] seconds; any other mesh every [SOMETIMES_S]. */
        private const val EVERY_FRAME_DP = 16f
        private const val OFTEN_DP = 6f
        private const val OFTEN_S = 0.021
        private const val SOMETIMES_S = 0.043
        /** "In play" = within this many half-screens of the middle of the picture. */
        private const val ACTIVE_MARGIN = 1.35f

        /** A skier on a chair: this far to the right of the hanger, feet this far under the cable. */
        private const val SEAT_SIDE_M = 0.62f
        private const val SEAT_FEET_M = 3.55f

        private val CHAIR_TINT = floatArrayOf(0.86f, 0.62f, 0.20f)
        private val CABIN_TINT = floatArrayOf(0.80f, 0.26f, 0.22f)

        private const val VS = """
uniform mat4 uVP;
uniform vec4 uA[$BATCH];
uniform vec4 uB[$BATCH];
uniform vec4 uC[$BATCH];
uniform vec4 uD[$BATCH];
uniform vec3 uLight;
uniform vec3 uShift;
uniform float uFlat;
attribute vec3 aPos;
attribute vec3 aNrm;
attribute vec3 aCol;
attribute vec2 aMeta;
varying vec4 vCol;
void main() {
    int i = int(aMeta.y + 0.5);
    vec4 a = uA[i];
    vec4 b = uB[i];
    // (uC.w: how much the figure is enlarged to stay visible from afar, see boost())
    float k = uC[i].w;
    vec3 p = aPos * k;
    // leaning into the turn: the skis stay on the snow, the body goes over
    p.x += max(p.z - 0.08 * k, 0.0) * b.x;
    float c = cos(a.w);
    float s = sin(a.w);
    vec3 w = vec3(p.x * c + p.y * s, p.y * c - p.x * s, p.z);
    // standing on the slope
    w.z += dot(b.yz, w.xy + uShift.xy * k);
    vec3 n = vec3(aNrm.x * c + aNrm.y * s, aNrm.y * c - aNrm.x * s, aNrm.z);
    gl_Position = uVP * vec4(a.xyz + w + uShift * k, 1.0);
    vec3 base = aMeta.x < 0.5 ? aCol : (aMeta.x < 1.5 ? uC[i].rgb * aCol : uD[i].rgb * aCol);
    float l = mix(0.66 + 0.42 * max(dot(n, uLight), 0.0) + 0.10 * n.z, 1.0, uFlat);
    vCol = vec4(base * l, b.w * mix(1.0, aCol.r, uFlat));
}
"""

        private const val FS = """
precision mediump float;
varying vec4 vCol;
void main() {
    gl_FragColor = vCol;
}
"""

        private const val DOT_VS = """
uniform mat4 uVP;
uniform vec3 uOff;
attribute vec4 aPos;
attribute vec4 aCol;
varying vec4 vCol;
void main() {
    gl_Position = uVP * vec4(aPos.xyz + uOff, 1.0);
    gl_PointSize = aPos.w;
    vCol = aCol;
}
"""

        private const val DOT_FS = """
precision mediump float;
varying vec4 vCol;
void main() {
    vec2 q = gl_PointCoord * 2.0 - 1.0;
    float a = clamp(1.35 - 1.35 * dot(q, q), 0.0, 1.0);
    gl_FragColor = vec4(vCol.rgb, vCol.a * a);
}
"""
    }
}

/**
 * The little meshes of the crowd, in metres. A figure stands at the origin and looks along +y, x is
 * its right, z is up; what hangs on a lift has its origin where it grips the cable.
 * Per vertex: position, normal, colour, tint (0 = the colour as it is, 1 = times the first colour of
 * the figure - the jacket, 2 = times its second colour - the trousers).
 */
internal object AmbientMeshes {

    private class B {
        var a = FloatArray(4096)
        var n = 0

        private fun v(x: Float, y: Float, z: Float, nx: Float, ny: Float, nz: Float, c: FloatArray, tint: Float) {
            if (n + AmbientGl.MESH_FLOATS > a.size) a = a.copyOf(a.size * 2)
            a[n++] = x; a[n++] = y; a[n++] = z
            a[n++] = nx; a[n++] = ny; a[n++] = nz
            a[n++] = c[0]; a[n++] = c[1]; a[n++] = c[2]
            a[n++] = tint
        }

        private fun quad(p: FloatArray, i0: Int, i1: Int, i2: Int, i3: Int, c: FloatArray, tint: Float) {
            val ux = p[i1 * 3] - p[i0 * 3]; val uy = p[i1 * 3 + 1] - p[i0 * 3 + 1]; val uz = p[i1 * 3 + 2] - p[i0 * 3 + 2]
            val wx = p[i3 * 3] - p[i0 * 3]; val wy = p[i3 * 3 + 1] - p[i0 * 3 + 1]; val wz = p[i3 * 3 + 2] - p[i0 * 3 + 2]
            var nx = uy * wz - uz * wy
            var ny = uz * wx - ux * wz
            var nz = ux * wy - uy * wx
            val l = max(1e-9f, sqrt(nx * nx + ny * ny + nz * nz))
            nx /= l; ny /= l; nz /= l
            for (i in intArrayOf(i0, i1, i2, i0, i2, i3)) v(p[i * 3], p[i * 3 + 1], p[i * 3 + 2], nx, ny, nz, c, tint)
        }

        /**
         * A bar with a rectangular cross-section from a to b: [w] wide (across, level) and [t] thick.
         * Good for limbs, skis, poles and - standing upright - for bodies.
         */
        fun beam(ax: Float, ay: Float, az: Float, bx: Float, by: Float, bz: Float, w: Float, t: Float, c: FloatArray, tint: Float) {
            var dx = bx - ax; var dy = by - ay; var dz = bz - az
            val l = max(1e-6f, sqrt(dx * dx + dy * dy + dz * dz))
            dx /= l; dy /= l; dz /= l
            // "across" is level and square to the bar; for an upright bar it is x
            var sx = dy; var sy = -dx; var sz = 0f
            val sl = sqrt(sx * sx + sy * sy)
            if (sl < 1e-3f) { sx = 1f; sy = 0f } else { sx /= sl; sy /= sl }
            // the third axis: across x along
            val tx = sy * dz - sz * dy
            val ty = sz * dx - sx * dz
            val tz = sx * dy - sy * dx
            val p = FloatArray(24)
            var k = 0
            for (end in 0 until 2) {
                val ox = if (end == 0) ax else bx
                val oy = if (end == 0) ay else by
                val oz = if (end == 0) az else bz
                for (corner in 0 until 4) {
                    val su = if (corner == 0 || corner == 3) -0.5f else 0.5f
                    val tu = if (corner < 2) -0.5f else 0.5f
                    p[k++] = ox + sx * su * w + tx * tu * t
                    p[k++] = oy + sy * su * w + ty * tu * t
                    p[k++] = oz + sz * su * w + tz * tu * t
                }
            }
            quad(p, 0, 1, 5, 4, c, tint)
            quad(p, 1, 2, 6, 5, c, tint)
            quad(p, 2, 3, 7, 6, c, tint)
            quad(p, 3, 0, 4, 7, c, tint)
            quad(p, 3, 2, 1, 0, c, tint)
            quad(p, 4, 5, 6, 7, c, tint)
        }

        fun result(): FloatArray = a.copyOf(n)
    }

    private val WHITE = floatArrayOf(1f, 1f, 1f)
    private val DARK = floatArrayOf(0.27f, 0.29f, 0.35f)
    private val STEEL = floatArrayOf(0.30f, 0.33f, 0.40f)
    private val HELMET = floatArrayOf(0.84f, 0.85f, 0.88f)
    private val SKIN = floatArrayOf(0.86f, 0.68f, 0.56f)
    private val GOGGLES = floatArrayOf(0.95f, 0.62f, 0.18f)

    /**
     * A skier (two skis, poles) or a snowboarder, 1.75 m tall, knees bent and leaning forward a
     * little: about 130 triangles.
     */
    fun skier(board: Boolean): FloatArray {
        val b = B()
        if (board) {
            b.beam(0f, -0.74f, 0.025f, 0f, 0.74f, 0.025f, 0.27f, 0.035f, DARK, 0f)
        } else {
            b.beam(-0.15f, -0.72f, 0.02f, -0.15f, 0.88f, 0.02f, 0.09f, 0.03f, DARK, 0f)
            b.beam(0.15f, -0.72f, 0.02f, 0.15f, 0.88f, 0.02f, 0.09f, 0.03f, DARK, 0f)
        }
        // legs: from the boots to the hips, knees forward (a boarder stands side on, feet along the board)
        val hipZ = 0.84f
        for (side in 0 until 2) {
            val sx = if (side == 0) -0.14f else 0.14f
            val footX = if (board) 0f else sx
            val footY = if (board) sx * 2.0f else 0f
            val kneeX = if (board) 0.10f else sx
            val kneeY = if (board) sx * 1.5f else 0.14f
            val hipX = if (board) 0.02f else sx * 0.8f
            val hipY = if (board) sx * 0.8f else -0.02f
            b.beam(footX, footY, 0.04f, kneeX, kneeY, 0.46f, 0.15f, 0.17f, WHITE, 2f)
            b.beam(kneeX, kneeY, 0.46f, hipX, hipY, hipZ, 0.16f, 0.18f, WHITE, 2f)
        }
        // torso, leaning forward (for a boarder: towards the nose of the board, body side on)
        val shX = if (board) 0.06f else 0f
        val shY = if (board) 0f else 0.13f
        if (board) {
            b.beam(0.02f, 0f, hipZ - 0.04f, shX, 0f, 1.42f, 0.42f, 0.25f, WHITE, 1f)
        } else {
            b.beam(0f, -0.02f, hipZ - 0.04f, shX, shY, 1.42f, 0.42f, 0.25f, WHITE, 1f)
        }
        // arms
        for (side in 0 until 2) {
            val s = if (side == 0) -1f else 1f
            if (board) {
                b.beam(shX, s * 0.24f, 1.36f, shX + 0.10f, s * 0.46f, 1.04f, 0.11f, 0.11f, WHITE, 1f)
            } else {
                b.beam(s * 0.26f, shY, 1.36f, s * 0.36f, shY + 0.26f, 1.00f, 0.11f, 0.11f, WHITE, 1f)
                // pole: from the hand back down to the snow
                b.beam(s * 0.38f, shY + 0.28f, 1.02f, s * 0.44f, shY - 0.34f, 0.06f, 0.03f, 0.03f, STEEL, 0f)
            }
        }
        // head: helmet with a band of goggles on the side it looks to
        val hx = if (board) shX + 0.02f else 0f
        val hy = if (board) 0.05f else shY + 0.04f
        b.beam(hx, hy, 1.46f, hx, hy, 1.73f, 0.24f, 0.25f, HELMET, 0f)
        b.beam(hx, hy + 0.115f, 1.56f, hx, hy + 0.115f, 1.65f, 0.20f, 0.04f, GOGGLES, 0f)
        b.beam(hx, hy + 0.11f, 1.47f, hx, hy + 0.11f, 1.55f, 0.16f, 0.03f, SKIN, 0f)
        return b.result()
    }

    /**
     * A chair for three: hanger, seat, backrest, foot bar. [riders] 0 = empty, 1 / 2 = two people on
     * it in two sets of colours. The origin is the grip on the cable; the chair looks along +y.
     */
    fun chair(riders: Int): FloatArray {
        val b = B()
        b.beam(0f, 0f, 0f, 0f, 0f, -0.25f, 0.30f, 0.12f, STEEL, 0f)
        b.beam(0f, 0f, -0.2f, 0f, -0.12f, -2.15f, 0.08f, 0.08f, STEEL, 0f)
        // the bail across the top of the backrest and the two side arms
        b.beam(-0.95f, -0.14f, -2.15f, 0.95f, -0.14f, -2.15f, 0.07f, 0.07f, STEEL, 0f)
        b.beam(-0.95f, -0.14f, -2.15f, -0.95f, 0.02f, -3.0f, 0.07f, 0.07f, STEEL, 0f)
        b.beam(0.95f, -0.14f, -2.15f, 0.95f, 0.02f, -3.0f, 0.07f, 0.07f, STEEL, 0f)
        // seat and backrest in the colour of the lift
        b.beam(-0.95f, 0.10f, -3.0f, 0.95f, 0.10f, -3.0f, 0.52f, 0.07f, WHITE, 1f)
        b.beam(-0.95f, -0.17f, -2.72f, 0.95f, -0.17f, -2.72f, 0.07f, 0.48f, WHITE, 1f)
        if (riders > 0) {
            val jackets = if (riders == 1) arrayOf(floatArrayOf(0.30f, 0.50f, 0.74f), floatArrayOf(0.88f, 0.70f, 0.30f))
            else arrayOf(floatArrayOf(0.70f, 0.34f, 0.50f), floatArrayOf(0.36f, 0.62f, 0.52f))
            val seats = floatArrayOf(-0.58f, 0.0f)
            for (k in 0 until 2) {
                val x = seats[k]
                // thighs on the seat, lower legs hanging, skis under them
                b.beam(x, -0.05f, -2.88f, x, 0.42f, -2.90f, 0.34f, 0.16f, DARK, 0f)
                b.beam(x, 0.42f, -2.90f, x, 0.50f, -3.42f, 0.32f, 0.15f, DARK, 0f)
                b.beam(x, -0.10f, -3.47f, x, 1.20f, -3.40f, 0.30f, 0.03f, DARK, 0f)
                b.beam(x, -0.06f, -2.90f, x, -0.02f, -2.30f, 0.40f, 0.24f, jackets[k], 0f)
                b.beam(x, 0.0f, -2.26f, x, 0.0f, -2.00f, 0.23f, 0.24f, HELMET, 0f)
            }
        }
        return b.result()
    }

    /** A gondola cabin: light body, a band of dark glass, a stripe in the colour of the lift. */
    fun cabin(): FloatArray {
        val b = B()
        b.beam(0f, 0f, 0f, 0f, 0f, -0.25f, 0.34f, 0.14f, STEEL, 0f)
        b.beam(0f, 0f, -0.2f, 0f, 0f, -1.15f, 0.10f, 0.10f, STEEL, 0f)
        val body = floatArrayOf(0.93f, 0.94f, 0.96f)
        val glass = floatArrayOf(0.16f, 0.22f, 0.32f)
        b.beam(0f, 0f, -3.25f, 0f, 0f, -2.85f, 1.80f, 2.10f, WHITE, 1f)
        b.beam(0f, 0f, -2.85f, 0f, 0f, -1.75f, 1.86f, 2.16f, glass, 0f)
        b.beam(0f, 0f, -1.75f, 0f, 0f, -1.15f, 1.80f, 2.10f, body, 0f)
        return b.result()
    }

    /** The bar of a drag lift: a long hanger with a little cross-piece. */
    fun tbar(): FloatArray {
        val b = B()
        b.beam(0f, 0f, 0f, 0f, -0.9f, -4.6f, 0.05f, 0.05f, STEEL, 0f)
        b.beam(-0.45f, -0.9f, -4.6f, 0.45f, -0.9f, -4.6f, 0.07f, 0.07f, STEEL, 0f)
        return b.result()
    }

    /**
     * Contact shadow: a round patch on the snow whose colour channel carries the opacity (dark in the
     * middle, nothing at the rim). Drawn flat, see uFlat in the shader.
     */
    fun shadow(): FloatArray {
        val out = FloatArray(12 * 3 * 3 * AmbientGl.MESH_FLOATS)
        var n = 0
        fun v(x: Float, y: Float, a: Float) {
            out[n++] = x; out[n++] = y; out[n++] = 0.03f
            out[n++] = 0f; out[n++] = 0f; out[n++] = 1f
            // (times a black "jacket": the colour only carries the opacity)
            out[n++] = a; out[n++] = 0f; out[n++] = 0f
            out[n++] = 3f
        }
        val sides = 12
        val r0 = 0.42f
        val r1 = 0.95f
        for (i in 0 until sides) {
            val a0 = (2.0 * Math.PI * i / sides)
            val a1 = (2.0 * Math.PI * (i + 1) / sides)
            val c0 = cos(a0).toFloat(); val s0 = sin(a0).toFloat()
            val c1 = cos(a1).toFloat(); val s1 = sin(a1).toFloat()
            v(0f, 0f, 1f); v(c0 * r0, s0 * r0, 0.8f); v(c1 * r0, s1 * r0, 0.8f)
            v(c0 * r0, s0 * r0, 0.8f); v(c0 * r1, s0 * r1, 0f); v(c1 * r1, s1 * r1, 0f)
            v(c0 * r0, s0 * r0, 0.8f); v(c1 * r1, s1 * r1, 0f); v(c1 * r0, s1 * r0, 0.8f)
        }
        return out.copyOf(n)
    }
}
