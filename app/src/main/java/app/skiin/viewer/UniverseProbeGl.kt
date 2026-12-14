package app.skiin.viewer

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.opengl.EGL14
import android.opengl.EGLContext
import android.opengl.GLES20
import android.opengl.GLES30
import android.opengl.GLSurfaceView
import android.os.Debug
import android.os.SystemClock
import android.util.Log
import androidx.core.content.ContextCompat
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.Locale
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Universe, stage 0: the frame-budget probe. NOT a feature - a measuring instrument for debuggable
 * builds, off unless it is switched on over adb, and then it costs the renderer one volatile read.
 *
 * The universe will add a "base" pass of terrain tiles drawn right after the opaque snow. This draws
 * N dummy tiles of exactly that shape to see what the pass costs on a phone before it is built:
 *  - every tile is a [GRID] x [GRID] vertex grid (64 x 64 cells = 8,192 triangles), 16 bytes per
 *    vertex (position + a baked vertex colour), no texture;
 *  - one draw call per tile, its own vertex buffer, ONE index buffer shared by all, a per-tile offset
 *    uniform (the tile origin relative to the eye, like the snow);
 *  - opaque, depth-tested, front to back, haze exactly as in the snow shader (same start, same slope,
 *    same 0.55 ceiling, same colour) but computed per vertex.
 *
 * Layout: a disc of tiles centred on the drawn snow and growing outwards (4-fold symmetric for every
 * N that is a multiple of 4), so the first tiles lie UNDER the real terrain (the depth test throws
 * their pixels away) and the rest AROUND it (their pixels are really shaded). Under the snow the
 * synthetic relief stays below the lowest drawn ground; around it, it rises to ridges about as high
 * as the resort. Tiles are NOT frustum-culled: N is the number of draw calls and of vertex batches the
 * GPU gets, whatever the camera looks at.
 *
 * Over adb (the viewer must be open):
 * ```
 * adb shell am broadcast -p app.skiin -a app.skiin.debug.UNIVERSE_PROBE --ei n 24          # 0 = off
 * adb shell am broadcast -p app.skiin -a app.skiin.debug.UNIVERSE_PROBE --ef size 4096     # tile side, m (0 = auto)
 * adb shell am broadcast -p app.skiin -a app.skiin.debug.UNIVERSE_PROBE --ei bench 600 --ef spin 12 --es tag mid
 * adb shell am broadcast -p app.skiin -a app.skiin.debug.UNIVERSE_PROBE --ei bench 600 --ef spin 12 --ei gpu 1
 * adb shell am broadcast -p app.skiin -a app.skiin.debug.UNIVERSE_PROBE --ei bench 600 --ei finish 1
 * ```
 * "bench" renders that many frames back to back and logs one line (tag SkiInViewer, "probe bench"):
 *  - interval: the time from frame to frame, the number the renderer's own "frames n=..." statistics
 *    are made of. The display paces it: 11.1 ms at 90 Hz says "no frame was late", not what a frame costs;
 *  - glCpu: CPU time of the GL thread per frame (thread time, so waiting for the display is not in it),
 *    the buffer swap included;
 *  - gpu (only with "--ei gpu 1"): GPU time of the frame from a timer query
 *    (GL_EXT_disjoint_timer_query), where the driver has it;
 *  - drawWall: wall time inside the renderer's frame (it contains waiting for a free buffer);
 *  - with "finish": the time until glFinish returns. That serialises CPU and GPU and changes how the
 *    driver works, so it is a different regime, not the cost of a normal frame.
 * "spin" orbits the camera (degrees / second), so the frames are those of a moving camera and the
 * renderer logs its own "frames n=..." lines as well.
 */
internal object UniverseProbeGl {

    const val ACTION = "app.skiin.debug.UNIVERSE_PROBE"
    const val GRID = 65
    const val MAX_TILES = 64
    private const val CELLS = GRID - 1
    private const val STRIDE = 16
    private const val IDX_COUNT = CELLS * CELLS * 6
    private const val WARMUP = 30
    private const val MAX_FRAMES = 6000
    private const val QUERIES = 8
    private const val Q_FREE = -2
    private const val Q_DISCARD = -1
    private const val GL_TIME_ELAPSED_EXT = 0x88BF

    private class Bench(val frames: Int, val finish: Boolean, val timer: Boolean, val spin: Float, val tag: String) {
        val dt = FloatArray(frames)
        val wall = FloatArray(frames)
        val cpu = FloatArray(frames) { Float.NaN }
        val gpu = FloatArray(frames) { Float.NaN }
        val fin = FloatArray(frames)
        var n = 0
        var skip = WARMUP
        var t0 = 0L
        var head0 = Double.NaN
        val tgt = DoubleArray(3)
    }

    // ---- written by the UI thread
    @Volatile private var tileWanted = 0f
    @Volatile private var benchReq: Bench? = null
    private var attached = false

    // ---- GL thread
    private var bench: Bench? = null
    private var owner: EGLContext? = null
    private var prog = 0
    private var progFailed = false
    private var uVp = -1; private var uOff = -1; private var uZ = -1; private var uFog = -1; private var uFogColor = -1
    private var aPos = -1; private var aColor = -1
    private var ibo = 0
    private val vbo = IntArray(MAX_TILES)
    private var built = 0
    private var layoutKey = ""
    private var cx = 0f
    private var cy = 0f
    private var radius = 1000f
    private var tileM = 1000f
    private var zLow = 0f
    private var zHigh = 1000f
    private val order = IntArray(MAX_TILES)
    private val orderKey = FloatArray(MAX_TILES)
    private val light = floatArrayOf(-0.551f, -0.401f, 0.732f)
    private var hTmp = FloatArray(0)
    private var vTmp: ByteBuffer? = null

    // GPU timer queries of the measurement: a few in flight, each remembers the sample it belongs to
    private var gpuTimer = 0
    private val query = IntArray(QUERIES)
    private val querySample = IntArray(QUERIES) { Q_FREE }
    private var queryActive = -1
    private val queryOut = IntArray(1)
    private var lastCpuNs = 0L

    /** Tiles drawn in the last frame. */
    var drawn = 0
        private set

    /** Cells of the tile grid (the scene centre is the corner between the first four), nearest first. */
    private val cells: IntArray by lazy {
        val all = ArrayList<IntArray>()
        for (j in -6..5) for (i in -6..5) all.add(intArrayOf(i, j))
        // by distance, and within one distance as pinwheels of four, so that every multiple of four
        // tiles is the same picture from all four sides
        fun d2(c: IntArray) = (2 * c[0] + 1) * (2 * c[0] + 1) + (2 * c[1] + 1) * (2 * c[1] + 1)
        fun ang(c: IntArray): Double {
            val a = Math.toDegrees(atan2(c[1] + 0.5, c[0] + 0.5))
            return if (a < 0) a + 360.0 else a
        }
        all.sortWith(compareBy<IntArray>({ d2(it) }, { Math.round(ang(it) % 90.0 * 100.0) }, { ang(it) }))
        IntArray(MAX_TILES * 2) { all[it / 2][it % 2] }
    }

    // ------------------------------------------------------------------ the adb switch (UI thread)

    /** Called when a debuggable build opens the viewer (see [ViewerDebug.current]). */
    fun attach(ctx: Context) {
        if (attached) return
        attached = true
        try {
            val rc = object : BroadcastReceiver() {
                override fun onReceive(context: Context?, intent: Intent?) {
                    if (intent == null) return
                    try {
                        command(intent)
                    } catch (t: Throwable) {
                        Log.w(GlUtil.TAG, "probe: command failed: $t")
                    }
                }
            }
            ContextCompat.registerReceiver(ctx.applicationContext, rc, IntentFilter(ACTION), ContextCompat.RECEIVER_EXPORTED)
        } catch (t: Throwable) {
            attached = false
            Log.w(GlUtil.TAG, "probe: not available: $t")
        }
    }

    private fun command(intent: Intent) {
        if (intent.hasExtra("size")) tileWanted = intent.getFloatExtra("size", 0f)
        if (intent.hasExtra("n")) ViewerDebug.probeTiles = intent.getIntExtra("n", 0).coerceIn(0, MAX_TILES)
        val frames = intent.getIntExtra("bench", 0)
        if (frames > 0) {
            benchReq = Bench(
                frames.coerceIn(30, MAX_FRAMES), intent.getIntExtra("finish", 0) != 0, intent.getIntExtra("gpu", 0) != 0,
                intent.getFloatExtra("spin", 0f), intent.getStringExtra("tag") ?: "",
            )
            ViewerDebug.probeBench = true
        }
        Log.i(GlUtil.TAG, "probe: tiles=${ViewerDebug.probeTiles} size=$tileWanted bench=$frames")
        (ViewerDebug.current?.view as? GLSurfaceView)?.requestRender()
    }

    // ------------------------------------------------------------------ GL thread

    /** The context is gone (or new): every GL object of the probe with it. */
    fun onContextLost() {
        owner = null
        prog = 0
        progFailed = false
        ibo = 0
        vbo.fill(0)
        built = 0
        gpuTimer = 0
        query.fill(0)
        querySample.fill(Q_FREE)
        queryActive = -1
    }

    /**
     * The probe is one object, but two viewers can be open at once (a resort opened on top of the
     * mountain), each with its own GL context: the objects made in one must never be used - or deleted -
     * in the other. Whoever draws owns the probe; a change of owner starts from nothing.
     */
    private fun claim() {
        val c = EGL14.eglGetCurrentContext()
        if (c != owner) {
            onContextLost()
            owner = c
        }
    }

    /**
     * Draws the first [ViewerDebug.probeTiles] tiles. Expects what the snow leaves behind: depth test
     * and depth writes on, blending off; leaves buffers unbound and its attribute arrays disabled.
     */
    fun draw(
        vpRel: FloatArray, ex: Float, ey: Float, ez: Float, zRef: Float, exag: Float, zLo: Float, zHi: Float,
        fogStart: Float, fogInv: Float, height: HeightField,
    ) {
        drawn = 0
        val want = min(ViewerDebug.probeTiles, MAX_TILES)
        if (want <= 0) return
        claim()
        val s = height.surface ?: return
        if (prog == 0) {
            if (progFailed) return
            prog = GlUtil.program(VS, FS)
            if (prog == 0) {
                progFailed = true
                return
            }
            uVp = GLES20.glGetUniformLocation(prog, "uVP")
            uOff = GLES20.glGetUniformLocation(prog, "uOff")
            uZ = GLES20.glGetUniformLocation(prog, "uZ")
            uFog = GLES20.glGetUniformLocation(prog, "uFog")
            uFogColor = GLES20.glGetUniformLocation(prog, "uFogColor")
            aPos = GLES20.glGetAttribLocation(prog, "aPos")
            aColor = GLES20.glGetAttribLocation(prog, "aColor")
        }
        if (aPos < 0 || aColor < 0) return
        layout(s, zLo, zHi)
        if (ibo == 0 && !createIndices()) return
        while (built < want) {
            if (!buildTile(built)) return
            built++
        }

        // front to back, like the opaque snow: a tile behind a ridge of a nearer one costs no pixels
        val c = cells
        for (i in 0 until want) {
            val dx = cx + (c[i * 2] + 0.5f) * tileM - ex
            val dy = cy + (c[i * 2 + 1] + 0.5f) * tileM - ey
            val key = dx * dx + dy * dy
            var j = i - 1
            while (j >= 0 && orderKey[j] > key) {
                orderKey[j + 1] = orderKey[j]
                order[j + 1] = order[j]
                j--
            }
            orderKey[j + 1] = key
            order[j + 1] = i
        }

        GLES20.glUseProgram(prog)
        GLES20.glUniformMatrix4fv(uVp, 1, false, vpRel, 0)
        GLES20.glUniform2f(uZ, zRef, exag)
        GLES20.glUniform2f(uFog, fogStart, fogInv)
        GLES20.glUniform3f(uFogColor, ViewerShaders.FOG[0], ViewerShaders.FOG[1], ViewerShaders.FOG[2])
        GLES20.glBindBuffer(GLES20.GL_ELEMENT_ARRAY_BUFFER, ibo)
        GLES20.glEnableVertexAttribArray(aPos)
        GLES20.glEnableVertexAttribArray(aColor)
        for (k in 0 until want) {
            val i = order[k]
            GLES20.glBindBuffer(GLES20.GL_ARRAY_BUFFER, vbo[i])
            GLES20.glVertexAttribPointer(aPos, 3, GLES20.GL_FLOAT, false, STRIDE, 0)
            GLES20.glVertexAttribPointer(aColor, 4, GLES20.GL_UNSIGNED_BYTE, true, STRIDE, 12)
            GLES20.glUniform3f(uOff, cx + c[i * 2] * tileM - ex, cy + c[i * 2 + 1] * tileM - ey, ez)
            GLES20.glDrawElements(GLES20.GL_TRIANGLES, IDX_COUNT, GLES20.GL_UNSIGNED_SHORT, 0)
        }
        drawn = want
        GLES20.glDisableVertexAttribArray(aPos)
        GLES20.glDisableVertexAttribArray(aColor)
        GLES20.glBindBuffer(GLES20.GL_ARRAY_BUFFER, 0)
        GLES20.glBindBuffer(GLES20.GL_ELEMENT_ARRAY_BUFFER, 0)
    }

    /** Where the tiles go: around the DRAWN part of the surface. A new scene or tile size rebuilds them. */
    private fun layout(s: TerrainSurface, zLo: Float, zHi: Float) {
        val key = "${s.x0},${s.y0},${s.cell},${s.nx},${s.ny},$tileWanted"
        if (key == layoutKey) return
        layoutKey = key
        var i0 = s.nx; var i1 = -1; var j0 = s.ny; var j1 = -1
        for (j in 0 until s.ny) {
            val row = j * s.nx
            for (i in 0 until s.nx) {
                if (s.fade[row + i].toInt() != 0) {
                    if (i < i0) i0 = i
                    if (i > i1) i1 = i
                    if (j < j0) j0 = j
                    if (j > j1) j1 = j
                }
            }
        }
        if (i1 < i0) {
            i0 = 0; i1 = s.nx - 1; j0 = 0; j1 = s.ny - 1
        }
        cx = s.x0 + (i0 + i1 + 1) * 0.5f * s.cell
        cy = s.y0 + (j0 + j1 + 1) * 0.5f * s.cell
        radius = max(200f, 0.5f * max(i1 - i0 + 1, j1 - j0 + 1) * s.cell)
        // auto: the first eight tiles are about as wide as the drawn snow
        val w = tileWanted
        tileM = if (w > 0f) w else (radius * 2f / 3f).coerceIn(500f, 8000f)
        zLow = zLo
        zHigh = max(zHi, zLo + 100f)
        if (built > 0) {
            GLES20.glDeleteBuffers(built, vbo, 0)
            vbo.fill(0)
            built = 0
        }
        Log.i(
            GlUtil.TAG,
            "probe: scene centre ${cx.toInt()},${cy.toInt()} half ${radius.toInt()} m, tile ${tileM.toInt()} m " +
                "(cell ${"%.1f".format(Locale.US, tileM / CELLS)} m), relief ${zLow.toInt()}..${zHigh.toInt()} m",
        )
    }

    /** Synthetic relief, one function of the place (so the tiles join): true altitude, metres. */
    private fun relief(x: Float, y: Float): Float {
        val u = x - cx
        val v = y - cy
        val d = hypot(u, v)
        var k = ((d - 0.7f * radius) / (1.5f * radius)).coerceIn(0f, 1f)
        k = k * k * (3f - 2f * k)
        val sc = max(0.25f, tileM / 4000f)
        val low = 0.5f + 0.25f * (sin(u / (900f * sc) + 1.3f) * cos(v / (700f * sc) - 0.4f) + sin((u + v) / (1500f * sc) + 0.7f))
        val ridge = 0.5f + 0.5f * sin(u / (2300f * sc) + 1.1f * sin(v / (1700f * sc))) * cos(v / (2900f * sc) - 0.6f + 0.8f * sin(u / (2100f * sc)))
        val fine = 0.5f + 0.5f * sin(u / (420f * sc) + v / (510f * sc)) * sin(v / (380f * sc) - u / (640f * sc))
        return zLow - 30f - 80f * low * (1f - k) + k * (zHigh - zLow) * (0.15f + 0.85f * ridge) * (0.8f + 0.2f * fine)
    }

    private fun createIndices(): Boolean {
        val ids = IntArray(1)
        GLES20.glGenBuffers(1, ids, 0)
        if (ids[0] == 0) return false
        val b = ByteBuffer.allocateDirect(IDX_COUNT * 2).order(ByteOrder.nativeOrder()).asShortBuffer()
        for (j in 0 until CELLS) {
            for (i in 0 until CELLS) {
                val a = j * GRID + i
                b.put(a.toShort()); b.put((a + 1).toShort()); b.put((a + GRID + 1).toShort())
                b.put(a.toShort()); b.put((a + GRID + 1).toShort()); b.put((a + GRID).toShort())
            }
        }
        b.position(0)
        GLES20.glBindBuffer(GLES20.GL_ELEMENT_ARRAY_BUFFER, ids[0])
        GLES20.glBufferData(GLES20.GL_ELEMENT_ARRAY_BUFFER, IDX_COUNT * 2, b, GLES20.GL_STATIC_DRAW)
        GLES20.glBindBuffer(GLES20.GL_ELEMENT_ARRAY_BUFFER, 0)
        ibo = ids[0]
        return true
    }

    /** Tile [t]: heights on a grid one cell wider than the tile (for the normals), the lit colour baked per vertex. */
    private fun buildTile(t: Int): Boolean {
        val ids = IntArray(1)
        GLES20.glGenBuffers(1, ids, 0)
        if (ids[0] == 0) return false
        val w = GRID + 2
        if (hTmp.size != w * w) hTmp = FloatArray(w * w)
        val h = hTmp
        val buf = vTmp ?: ByteBuffer.allocateDirect(GRID * GRID * STRIDE).order(ByteOrder.nativeOrder()).also { vTmp = it }
        val c = cells
        val ox = cx + c[t * 2] * tileM
        val oy = cy + c[t * 2 + 1] * tileM
        val step = tileM / CELLS
        for (j in 0 until w) for (i in 0 until w) h[j * w + i] = relief(ox + (i - 1) * step, oy + (j - 1) * step)
        // every other tile a shade darker: the tiles can be told apart in a screenshot
        val tint = if ((c[t * 2] + c[t * 2 + 1]) and 1 == 0) 1f else 0.9f
        val span = zHigh - zLow
        buf.clear()
        for (j in 0 until GRID) {
            for (i in 0 until GRID) {
                val o = (j + 1) * w + i + 1
                val z = h[o]
                var nx = -(h[o + 1] - h[o - 1]) / (2f * step)
                var ny = -(h[o + w] - h[o - w]) / (2f * step)
                val inv = 1f / sqrt(nx * nx + ny * ny + 1f)
                nx *= inv; ny *= inv
                val lam = max(0f, nx * light[0] + ny * light[1] + inv * light[2])
                var a = ((z - zLow) / span / 0.35f).coerceIn(0f, 1f)
                a = a * a * (3f - 2f * a)
                val rock = ((1f - inv) * 3f - 0.15f).coerceIn(0f, 0.7f)
                val k = (0.62f + 0.45f * lam) * tint
                val r = ((0.55f + (0.93f - 0.55f) * a) * (1f - rock) + 0.50f * rock) * k
                val g = ((0.62f + (0.95f - 0.62f) * a) * (1f - rock) + 0.50f * rock) * k
                val b = ((0.56f + (1.00f - 0.56f) * a) * (1f - rock) + 0.54f * rock) * k
                buf.putFloat(i * step)
                buf.putFloat(j * step)
                buf.putFloat(z)
                buf.put((r.coerceIn(0f, 1f) * 255f).toInt().toByte())
                buf.put((g.coerceIn(0f, 1f) * 255f).toInt().toByte())
                buf.put((b.coerceIn(0f, 1f) * 255f).toInt().toByte())
                buf.put(255.toByte())
            }
        }
        buf.position(0)
        GLES20.glBindBuffer(GLES20.GL_ARRAY_BUFFER, ids[0])
        GLES20.glBufferData(GLES20.GL_ARRAY_BUFFER, GRID * GRID * STRIDE, buf, GLES20.GL_STATIC_DRAW)
        GLES20.glBindBuffer(GLES20.GL_ARRAY_BUFFER, 0)
        vbo[t] = ids[0]
        return true
    }

    // ------------------------------------------------------------------ the measurement (GL thread)

    /** The measurement that is running (a new request replaces it). */
    private fun running(a: ViewerDebug.Access?): Bench? {
        val req = benchReq
        if (req != null) {
            benchReq = null
            bench?.let { finishSpin(it, a) }
            bench = req
            lastCpuNs = 0L
            for (i in 0 until QUERIES) if (querySample[i] != Q_FREE) querySample[i] = Q_DISCARD
        }
        return bench
    }

    /**
     * Start of a frame while a measurement runs. The timers of earlier frames are read HERE, before
     * anything of the new frame is drawn: asking whether a result is there flushes the pipeline, and a
     * flush between the last draw call and the buffer swap makes this GPU render the frame in two
     * passes (measured: 11.1 ms from frame to frame became 15). Then the timer of this frame starts.
     */
    fun frameBegin() {
        val b = running(ViewerDebug.current) ?: return
        claim()
        if (gpuTimer > 0) {
            for (i in 0 until QUERIES) {
                val smp = querySample[i]
                if (smp == Q_FREE || i == queryActive) continue
                GLES30.glGetQueryObjectuiv(query[i], GLES30.GL_QUERY_RESULT_AVAILABLE, queryOut, 0)
                if (queryOut[0] == 0) continue
                GLES30.glGetQueryObjectuiv(query[i], GLES30.GL_QUERY_RESULT, queryOut, 0)
                if (smp >= 0 && smp < b.frames) b.gpu[smp] = (queryOut[0].toLong() and 0xFFFFFFFFL) / 1e6f
                querySample[i] = Q_FREE
            }
        }
        if (!b.timer) return
        if (gpuTimer == 0) {
            val ver = GLES20.glGetString(GLES20.GL_VERSION) ?: ""
            val ext = GLES20.glGetString(GLES20.GL_EXTENSIONS) ?: ""
            val es3 = ver.contains("OpenGL ES 3")
            gpuTimer = if (es3 && ext.contains("GL_EXT_disjoint_timer_query")) 1 else -1
            Log.i(GlUtil.TAG, "probe: GPU timer ${if (gpuTimer > 0) "available" else "NOT available"} ($ver)")
        }
        if (gpuTimer < 0 || queryActive >= 0) return
        var slot = -1
        for (i in 0 until QUERIES) {
            if (querySample[i] == Q_FREE) {
                slot = i
                break
            }
        }
        if (slot < 0) return
        if (query[slot] == 0) {
            GLES30.glGenQueries(1, query, slot)
            if (query[slot] == 0) return
        }
        GLES30.glBeginQuery(GL_TIME_ELAPSED_EXT, query[slot])
        queryActive = slot
        // (taken until the end of the frame says which sample it is)
        querySample[slot] = Q_DISCARD
    }

    /**
     * End of a frame while a measurement runs. [frameStartNs] and [rawDt] are the renderer's own:
     * the start of this frame and the seconds since the start of the one before (the number its
     * "frames n=..." statistics are made of).
     */
    fun frameEnd(frameStartNs: Long, rawDt: Float, snowTiles: Int) {
        val a = ViewerDebug.current
        val b = running(a)
        if (queryActive >= 0) {
            GLES30.glEndQuery(GL_TIME_ELAPSED_EXT)
            querySample[queryActive] = if (b == null || b.skip > 0) Q_DISCARD else b.n
            queryActive = -1
        }
        if (b == null || a == null) {
            bench = null
            ViewerDebug.probeBench = false
            return
        }
        val wallNs = SystemClock.elapsedRealtimeNanos() - frameStartNs
        var finNs = 0L
        if (b.finish) {
            GLES20.glFinish()
            finNs = SystemClock.elapsedRealtimeNanos() - frameStartNs
        }
        // CPU time of this thread since the end of the frame before: the swap of that frame and all of this one
        val cpuNow = Debug.threadCpuTimeNanos()
        val cpuNs = if (lastCpuNs == 0L) -1L else cpuNow - lastCpuNs
        lastCpuNs = cpuNow
        if (b.t0 == 0L) {
            b.t0 = frameStartNs
            b.head0 = a.camera.currentHeading().toDouble()
            a.camera.goalTarget(b.tgt)
        }
        if (b.skip > 0) {
            b.skip--
        } else {
            b.dt[b.n] = rawDt * 1000f
            b.wall[b.n] = wallNs / 1e6f
            if (cpuNs >= 0L) b.cpu[b.n] = cpuNs / 1e6f
            b.fin[b.n] = finNs / 1e6f
            b.n++
        }
        if (b.n >= b.frames) {
            bench = null
            ViewerDebug.probeBench = false
            for (i in 0 until QUERIES) if (querySample[i] != Q_FREE) querySample[i] = Q_DISCARD
            report(b, a, snowTiles)
            finishSpin(b, a)
            return
        }
        // the next frame, at once: an orbit keeps the camera "moving" (the renderer's own statistics
        // count only such frames), a standing camera just gets asked again
        if (b.spin != 0f) {
            val t = (frameStartNs - b.t0) / 1e9
            a.camera.follow(b.tgt[0], b.tgt[1], b.tgt[2], b.head0 + b.spin * (t + 0.25))
        }
        (a.view as? GLSurfaceView)?.requestRender()
    }

    /** Back to where the orbit started, at the camera's normal pace. */
    private fun finishSpin(b: Bench, a: ViewerDebug.Access?) {
        if (b.spin == 0f || a == null || b.head0.isNaN()) return
        a.camera.flyTo(b.tgt[0], b.tgt[1], b.tgt[2], -1.0, b.head0, Double.NaN)
        (a.view as? GLSurfaceView)?.requestRender()
    }

    private fun report(b: Bench, a: ViewerDebug.Access, snowTiles: Int) {
        val n = b.n
        // (samples without a value - a timer result that had not arrived yet - are left out and counted)
        fun stats(v: FloatArray): String {
            var m = 0
            val s = FloatArray(n)
            for (i in 0 until n) if (!v[i].isNaN()) s[m++] = v[i]
            if (m == 0) return "n=0"
            s.sort(0, m)
            var sum = 0.0
            for (i in 0 until m) sum += s[i]
            fun p(q: Double) = s[min(m - 1, (q * (m - 1)).toInt())]
            return "n=%d mean=%.2f p50=%.2f p90=%.2f p99=%.2f max=%.2f".format(Locale.US, m, sum / m, p(0.5), p(0.9), p(0.99), s[m - 1])
        }
        var late = 0
        var veryLate = 0
        for (i in 0 until n) {
            if (b.dt[i] > 16.7f) late++
            if (b.dt[i] > 27.8f) veryLate++
        }
        Log.i(
            GlUtil.TAG,
            "probe bench tag=${b.tag} tiles=${if (ViewerDebug.probeTiles > 0) drawn else 0} tileM=${tileM.toInt()} spin=${b.spin} finish=${if (b.finish) 1 else 0} " +
                "dist=${a.camera.goalDistance().toInt()} tilt=${a.camera.goalTilt().toInt()} snowTiles=$snowTiles" +
                " | interval ms ${stats(b.dt)} over16.7=$late over27.8=$veryLate" +
                " | glCpu ms ${stats(b.cpu)}" +
                " | gpu ms ${if (!b.timer) "off" else if (gpuTimer > 0) stats(b.gpu) else "n/a"}" +
                " | drawWall ms ${stats(b.wall)}" +
                (if (b.finish) " | toGpuDone ms ${stats(b.fin)}" else ""),
        )
    }

    private const val VS = """
uniform mat4 uVP;
uniform vec3 uOff;
uniform vec2 uZ;
uniform vec2 uFog;
attribute vec3 aPos;
attribute vec4 aColor;
varying vec4 vColor;
void main() {
    // uOff = tile origin - eye (x, y) and the height of the eye: everything relative to the eye
    vec3 rel = vec3(aPos.xy + uOff.xy, (aPos.z - uZ.x) * uZ.y - uOff.z);
    gl_Position = uVP * vec4(rel, 1.0);
    vColor = vec4(aColor.rgb, clamp((length(rel) - uFog.x) * uFog.y, 0.0, 0.55));
}
"""

    private const val FS = """
precision mediump float;
uniform vec3 uFogColor;
varying vec4 vColor;
void main() {
    gl_FragColor = vec4(mix(vColor.rgb, uFogColor, vColor.a), 1.0);
}
"""
}
