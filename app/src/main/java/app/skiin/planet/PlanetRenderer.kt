package app.skiin.planet

import android.opengl.GLES30
import android.opengl.GLSurfaceView
import android.util.Log
import java.nio.ByteBuffer
import java.nio.ByteOrder
import javax.microedition.khronos.egl.EGLConfig
import javax.microedition.khronos.opengles.GL10
import kotlin.math.acos
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/**
 * Draws a whole planet. Everything of the planet is in GPU memory from the first frame - the
 * ground, every piste and lift of every site, roads, trees, animals, landmarks - and each frame
 * draws the part of it that the camera can see, at the detail the zoom can show:
 *
 *  - the ground is 160 patches with three levels of detail; patches over the horizon or outside
 *    the screen are skipped;
 *  - pistes and lifts are ribbons, one range per site, drawn for the sites in view;
 *  - trees, cows, houses... are instanced models sorted by patch; a kind is drawn only when the
 *    zoom makes it more than a few pixels big;
 *  - skiers, lift cabins and traffic move only when the zoom is close enough to see them, and only
 *    then does the screen keep drawing frames by itself.
 */
internal class PlanetRenderer(
    private val planet: Planet,
    private val models: PlanetModels?,
    private val camera: PlanetCamera,
    private val host: Host,
) : GLSurfaceView.Renderer {

    interface Host {
        fun requestRender()
        /** Ask for one more frame in a little while (animations that nobody is touching). */
        fun requestRenderSoon()
        /** From far only the clouds drift: a few frames a second are enough. */
        fun requestRenderLater()
        /** A frame was drawn with this view (GL thread). */
        fun onFrame(view: PlanetView)
        fun onFailed()
    }

    @Volatile var statLine = ""
    /** Draw as fast as the screen goes, whatever happens (for measuring). */
    @Volatile var bench = false
    private val view = PlanetView()
    private var lastNs = 0L
    private var time = 0f
    private var frames = 0
    private var statNs = 0L

    // ------------------------------------------------------------------ prepared off the GL thread

    private val patchSide = planet.n / PER
    private val patchCount = 10 * PER * PER
    private val patchBase = IntArray(patchCount)
    private val patchDir = FloatArray(patchCount * 3)
    private val patchAng = FloatArray(patchCount)
    private val patchSphere = FloatArray(patchCount * 4)
    private val patchSeen = BooleanArray(patchCount)
    private val tA = FloatArray(3)

    private val ribbonVerts: ByteBuffer
    private val ribbonIdx: ByteBuffer
    private var ribbonIdxCount = 0
    private val siteIdx0 = IntArray(planet.sites.size)
    private val siteIdxN = IntArray(planet.sites.size)
    private val siteOrder: IntArray
    private var roadIdx0 = 0
    private var roadIdxN = 0

    private class Kind(val name: String, val first: Int, val count: Int, val scaleKm: Float, val base: Int, val starts: IntArray)

    private val kinds = ArrayList<Kind>()
    private val instBuf: ByteBuffer

    private class Fleet(val name: String, val first: Int, val count: Int, val scaleKm: Float, val base: Int, val n: Int)

    private val fleets = ArrayList<Fleet>()
    private val cars: List<PlanetVehicle>
    private val carBuf: ByteBuffer
    private val roadStart: IntArray
    private val roadCum: FloatArray

    /**
     * Something that flies a circle over the planet: round a peak, round a meadow, or all the way
     * round the planet (a circle a quarter turn wide). A rotor rides on its helicopter and spins.
     */
    private class Flyer(
        val model: String, val c: FloatArray, val a: FloatArray, val b: FloatArray, val rho: Float, val omega: Float, val phase: Float,
        val altKm: Float, val clearKm: Float, val bobKm: Float, val scaleKm: Float, val parent: Flyer?, val hub: FloatArray?,
    ) {
        val pos = FloatArray(3); val fwd = FloatArray(3); val up = FloatArray(3)
        var shown = false
        var cloud = false
        var size = 0f
    }

    private class FlyRange(val first: Int, val count: Int, val base: Int, val n: Int)

    private val flyers = ArrayList<Flyer>()
    private val flyRanges = ArrayList<FlyRange>()
    private val flyBuf: ByteBuffer
    private var vboFly = 0

    // skiers: made up each frame for the sites in view, never stored
    private val lineStart: IntArray
    private val lineCum: FloatArray
    private val skierBuf: ByteBuffer = ByteBuffer.allocateDirect((MAX_SKIERS + MAX_CABINS) * INST_BYTES).order(ByteOrder.nativeOrder())
    private val seenSites = IntArray(planet.sites.size)
    private var seenCount = 0
    private var vboSkier = 0

    init {
        val side = planet.side
        val v = planet.verts
        val p = FloatArray(3)
        for (r in 0 until 10) for (pj in 0 until PER) for (pi in 0 until PER) {
            val k = (r * PER + pj) * PER + pi
            val base = r * planet.perRhombus + pj * patchSide * side + pi * patchSide
            patchBase[k] = base
            var cx = 0f; var cy = 0f; var cz = 0f
            val step = patchSide / 4
            for (j in 0..4) for (i in 0..4) {
                val o = (base + j * step * side + i * step) * Planet.VERT_BYTES
                cx += v.getFloat(o); cy += v.getFloat(o + 4); cz += v.getFloat(o + 8)
            }
            cx /= 25f; cy /= 25f; cz /= 25f
            var rad = 0f
            var minDot = 1f
            p[0] = cx; p[1] = cy; p[2] = cz; norm3(p)
            for (j in 0..4) for (i in 0..4) {
                val o = (base + j * step * side + i * step) * Planet.VERT_BYTES
                val x = v.getFloat(o); val y = v.getFloat(o + 4); val z = v.getFloat(o + 8)
                rad = max(rad, sqrt((x - cx) * (x - cx) + (y - cy) * (y - cy) + (z - cz) * (z - cz)))
                val l = sqrt(x * x + y * y + z * z)
                minDot = min(minDot, (x * p[0] + y * p[1] + z * p[2]) / l)
            }
            patchDir[k * 3] = p[0]; patchDir[k * 3 + 1] = p[1]; patchDir[k * 3 + 2] = p[2]
            patchAng[k] = acos(minDot.coerceIn(-1f, 1f))
            patchSphere[k * 4] = cx; patchSphere[k * 4 + 1] = cy; patchSphere[k * 4 + 2] = cz
            patchSphere[k * 4 + 3] = rad + planet.highestKm * 0.6f + 0.5f
        }

        // ---- ribbons: pistes and lifts of every site, then the roads
        val lp = planet.linePts; val rp = planet.roadPts
        val nLines = planet.lineCnt.size; val nRoads = planet.roadCnt.size
        val nPts = lp.size / 3 + rp.size / 3
        ribbonVerts = ByteBuffer.allocateDirect(nPts * 2 * RIBBON_BYTES).order(ByteOrder.nativeOrder())
        ribbonIdx = ByteBuffer.allocateDirect(max(0, nPts - nLines - nRoads) * 6 * 4).order(ByteOrder.nativeOrder())
        val lineIdx = IntArray(nLines + 1)
        lineStart = IntArray(nLines + 1)
        lineCum = FloatArray(lp.size / 3)
        var vtx = 0
        var at = 0
        for (l in 0 until nLines) {
            lineIdx[l] = ribbonIdxCount
            lineStart[l] = at
            val m = planet.lineCnt[l]
            vtx = ribbon(lp, at, m, planet.lineCls[l].toInt(), vtx)
            var cum = 0f
            for (i in 0 until m) {
                if (i > 0) {
                    val o = (at + i) * 3
                    cum += sqrt((lp[o] - lp[o - 3]).let { it * it } + (lp[o + 1] - lp[o - 2]).let { it * it } + (lp[o + 2] - lp[o - 1]).let { it * it })
                }
                lineCum[at + i] = cum
            }
            at += m
        }
        lineStart[nLines] = at
        lineIdx[nLines] = ribbonIdxCount
        for (s in planet.sites.indices) {
            val site = planet.sites[s]
            val a = site.line0.coerceIn(0, nLines); val b = (site.line0 + site.lineCount).coerceIn(a, nLines)
            siteIdx0[s] = lineIdx[a]; siteIdxN[s] = lineIdx[b] - lineIdx[a]
        }
        siteOrder = planet.sites.indices.sortedBy { siteIdx0[it] }.toIntArray()
        roadIdx0 = ribbonIdxCount
        roadStart = IntArray(nRoads + 1)
        roadCum = FloatArray(rp.size / 3)
        at = 0
        for (r in 0 until nRoads) {
            roadStart[r] = at
            val m = planet.roadCnt[r]
            vtx = ribbon(rp, at, m, CLS_ROAD, vtx)
            var cum = 0f
            for (i in 0 until m) {
                if (i > 0) {
                    val o = (at + i) * 3
                    cum += sqrt((rp[o] - rp[o - 3]).let { it * it } + (rp[o + 1] - rp[o - 2]).let { it * it } + (rp[o + 2] - rp[o - 1]).let { it * it })
                }
                roadCum[at + i] = cum
            }
            at += m
        }
        roadStart[nRoads] = at
        roadIdxN = ribbonIdxCount - roadIdx0
        ribbonVerts.position(0); ribbonIdx.position(0)

        // ---- things that stand: sorted by patch, so that a patch out of sight costs nothing
        var total = 0
        val rowsOf = LinkedHashMap<String, FloatArray>()
        if (models != null) {
            for ((kind, rows) in planet.instances.toSortedMap()) if (models.count.containsKey(kind) && rows.isNotEmpty()) {
                rowsOf[kind] = if (kind in GROVES) grove(rows, GROVES.getValue(kind), kind.hashCode()) else rows
            }
            for (m in planet.landmarks) if (models.count.containsKey(m.kind)) {
                val old = rowsOf[m.kind] ?: FloatArray(0)
                rowsOf[m.kind] = old + floatArrayOf(m.p[0], m.p[1], m.p[2], m.hKm, m.heading, m.scaleKm)
            }
        }
        for (rows in rowsOf.values) total += rows.size / 6
        instBuf = ByteBuffer.allocateDirect(max(1, total) * INST_BYTES).order(ByteOrder.nativeOrder())
        var base = 0
        for ((kind, rows) in rowsOf) {
            val cnt = rows.size / 6
            val patch = IntArray(cnt) { planet.patchOf(rows[it * 6], rows[it * 6 + 1], rows[it * 6 + 2], patchSide) }
            val order = (0 until cnt).sortedBy { patch[it] }
            val starts = IntArray(patchCount + 1)
            var scale = 0f
            for ((slot, i) in order.withIndex()) {
                starts[patch[i] + 1] = slot + 1
                val o = i * 6
                val rr = planet.radiusKm + rows[o + 3]
                instBuf.putFloat(rows[o] * rr).putFloat(rows[o + 1] * rr).putFloat(rows[o + 2] * rr).putFloat(rows[o + 5])
                instBuf.putFloat(cos(rows[o + 4])).putFloat(kotlin.math.sin(rows[o + 4])).putInt(0)
                scale += rows[o + 5]
            }
            for (k in 1..patchCount) if (starts[k] < starts[k - 1]) starts[k] = starts[k - 1]
            kinds.add(Kind(kind, models!!.first[kind]!!, models.count[kind]!!, scale / cnt, base, starts))
            base += cnt
        }
        instBuf.position(0)

        // ---- things that fly: made up here, the same every time the planet opens
        if (models != null) {
            val rnd = java.util.Random(planet.name.hashCode().toLong() * 31 + 7)
            val area = 4f * Math.PI.toFloat() * planet.radiusKm * planet.radiusKm
            val has = { k: String -> models.count.containsKey(k) }
            fun any(out: FloatArray) {
                do {
                    out[0] = rnd.nextFloat() * 2f - 1f; out[1] = rnd.nextFloat() * 2f - 1f; out[2] = rnd.nextFloat() * 2f - 1f
                } while (out[0] * out[0] + out[1] * out[1] + out[2] * out[2] < 0.05f)
                norm3(out)
            }
            fun add(model: String, centre: FloatArray?, radiusKm: Float, speedKmS: Float, altKm: Float, clearKm: Float, bobKm: Float, scaleKm: Float): Flyer? {
                if (!has(model)) return null
                val c = FloatArray(3)
                if (centre != null) System.arraycopy(centre, 0, c, 0, 3) else any(c)
                val a = FloatArray(3); val b = FloatArray(3)
                do {
                    any(a)
                    val d = a[0] * c[0] + a[1] * c[1] + a[2] * c[2]
                    for (i in 0..2) a[i] -= c[i] * d
                } while (a[0] * a[0] + a[1] * a[1] + a[2] * a[2] < 0.01f)
                norm3(a)
                b[0] = c[1] * a[2] - c[2] * a[1]; b[1] = c[2] * a[0] - c[0] * a[2]; b[2] = c[0] * a[1] - c[1] * a[0]
                val rho = if (radiusKm <= 0f) (Math.PI / 2).toFloat() else radiusKm / planet.radiusKm
                val way = if (rnd.nextBoolean()) 1f else -1f
                val f = Flyer(model, c, a, b, rho, way * speedKmS / (planet.radiusKm * kotlin.math.sin(rho)), rnd.nextFloat() * 6.283f,
                    altKm, clearKm, bobKm, scaleKm, null, null)
                flyers.add(f)
                return f
            }
            val balloons = listOf("hotAirBalloon", "hotAirBalloon2").filter(has)
            if (balloons.isNotEmpty()) for (i in 0 until max(5, (area / 650f).toInt())) {
                add(balloons[i % balloons.size], null, 0f, 0.008f + 0.008f * rnd.nextFloat(), 0.7f + 0.5f * rnd.nextFloat(), 0.45f, 0.06f, 0.2f + 0.1f * rnd.nextFloat())
            }
            for (i in 0 until max(1, (area / 9000f).toInt())) add("zeppelin", null, 0f, 0.03f, planet.highestKm + 0.7f, 0.8f, 0.03f, 0.5f)
            for (i in 0 until max(2, (area / 6000f).toInt())) add("smallPlane", null, 0f, 0.11f, planet.highestKm + 0.5f + 0.4f * rnd.nextFloat(), 0.6f, 0f, 0.13f)
            val big = planet.sites.sortedByDescending { it.km }
            for ((i, site) in big.withIndex()) {
                if (i < 10 && site.km >= 40f) {
                    val h = add("helicopter", site.top, 1.2f + 1.3f * rnd.nextFloat(), 0.06f, site.topKm + 0.3f, 0.25f, 0.02f, 0.1f)
                    if (h != null) for ((part, key) in listOf("helicopterRotor" to "helicopter", "helicopterTailRotor" to "helicopter/2")) {
                        val hub = models.hubs[key]
                        if (has(part) && hub != null) flyers.add(Flyer(part, h.c, h.a, h.b, 0f, 24f, 0f, 0f, 0f, 0f, h.scaleKm, h, hub))
                    }
                }
                if (i < 40 && site.km >= 15f) {
                    val glider = if (i % 3 == 2) "hangGlider" else "paraglider"
                    for (k in 0 until (if (site.km >= 100f) 3 else 1)) {
                        add(glider, site.top, 0.45f + 0.6f * rnd.nextFloat(), 0.016f + 0.01f * rnd.nextFloat(), site.topKm + 0.1f + 0.15f * rnd.nextFloat(), 0.12f, 0.05f, 0.075f)
                    }
                }
            }
            for (i in 0 until (area / 70f).toInt()) {
                if (i % 3 == 0) add("birdFlock", null, 0.8f + 1.4f * rnd.nextFloat(), 0.035f, 0f, 0.3f + 0.3f * rnd.nextFloat(), 0.03f, 0.16f)
                else add("eagle", null, 0.35f + 0.6f * rnd.nextFloat(), 0.022f, 0f, 0.25f + 0.35f * rnd.nextFloat(), 0.03f, 0.06f)
            }
            flyers.sortBy { it.model }      // (stable: a rotor stays after nothing in particular; it finds its helicopter by reference)
            var f0 = 0
            while (f0 < flyers.size) {
                var f1 = f0
                while (f1 < flyers.size && flyers[f1].model == flyers[f0].model) f1++
                flyRanges.add(FlyRange(models.first.getValue(flyers[f0].model), models.count.getValue(flyers[f0].model), f0, f1 - f0))
                f0 = f1
            }
        }
        flyBuf = ByteBuffer.allocateDirect(max(1, flyers.size) * INST_BYTES).order(ByteOrder.nativeOrder())

        // ---- things that drive
        cars = if (models == null) emptyList() else planet.vehicles
            .filter { models.count.containsKey(it.kind) && it.road in 0 until nRoads && planet.roadCnt[it.road] >= 2 }
            .sortedBy { it.kind }
        carBuf = ByteBuffer.allocateDirect(max(1, cars.size) * INST_BYTES).order(ByteOrder.nativeOrder())
        var i0 = 0
        while (i0 < cars.size) {
            var i1 = i0
            while (i1 < cars.size && cars[i1].kind == cars[i0].kind) i1++
            val k = cars[i0].kind
            fleets.add(Fleet(k, models!!.first[k]!!, models.count[k]!!, VEHICLE_KM[k] ?: 0.045f, i0, i1 - i0))
            i0 = i1
        }
    }

    /**
     * A tree of the bake becomes a little wood: [more] trees around it, each on the ground where it
     * stands, none in water and none on the snow of a piste.
     */
    private fun grove(rows: FloatArray, more: Int, seed: Int): FloatArray {
        val rnd = java.util.Random(seed.toLong())
        val out = FloatArray(rows.size * (1 + more))
        System.arraycopy(rows, 0, out, 0, rows.size)
        var k = rows.size
        val v = planet.verts
        val d = FloatArray(3)
        for (i in 0 until rows.size / 6) {
            val o = i * 6
            for (c in 0 until more) {
                val reach = (0.08f + 0.34f * rnd.nextFloat()) / planet.radiusKm
                d[0] = rows[o] + (rnd.nextFloat() * 2f - 1f) * reach
                d[1] = rows[o + 1] + (rnd.nextFloat() * 2f - 1f) * reach
                d[2] = rows[o + 2] + (rnd.nextFloat() * 2f - 1f) * reach
                norm3(d)
                val scale = rows[o + 5] * (0.75f + 0.55f * rnd.nextFloat())
                val heading = rnd.nextFloat() * 6.283f
                val cv = planet.nearestVertex(d[0], d[1], d[2]) * Planet.VERT_BYTES + 16
                val wet = v.get(cv + 3).toInt() and 0xff
                if (wet < 136 || v.get(cv - 1) > 70) continue
                out[k] = d[0]; out[k + 1] = d[1]; out[k + 2] = d[2]
                out[k + 3] = planet.heightKm(d[0], d[1], d[2]); out[k + 4] = heading; out[k + 5] = scale
                k += 6
            }
        }
        return out.copyOf(k)
    }

    /** Adds one polyline as a ribbon; returns the next free vertex. */
    private fun ribbon(pts: FloatArray, first: Int, m: Int, cls: Int, vtx0: Int): Int {
        if (m < 2) {
            // a line of one point draws nothing, but its vertices keep the numbering simple
            for (i in 0 until m * 2) {
                for (a in 0 until 7) ribbonVerts.putFloat(0f)
                ribbonVerts.putInt(0)
            }
            return vtx0 + m * 2
        }
        val v = planet.verts
        var along = 0f
        for (i in 0 until m) {
            val o = (first + i) * 3
            val a = (first + max(0, i - 1)) * 3; val b = (first + min(m - 1, i + 1)) * 3
            var dx = pts[b] - pts[a]; var dy = pts[b + 1] - pts[a + 1]; var dz = pts[b + 2] - pts[a + 2]
            val dl = sqrt(dx * dx + dy * dy + dz * dz)
            if (dl > 0f) {
                dx /= dl; dy /= dl; dz /= dl
            }
            if (i > 0) along += sqrt((pts[o] - pts[o - 3]).let { it * it } + (pts[o + 1] - pts[o - 2]).let { it * it } + (pts[o + 2] - pts[o - 1]).let { it * it })
            // across the line and along the ground: the ribbon lies on the slope
            val pl = sqrt(pts[o] * pts[o] + pts[o + 1] * pts[o + 1] + pts[o + 2] * pts[o + 2])
            val ux = pts[o] / pl; val uy = pts[o + 1] / pl; val uz = pts[o + 2] / pl
            val nv = planet.nearestVertex(ux, uy, uz) * Planet.VERT_BYTES + 12
            var nx = v.get(nv).toFloat(); var ny = v.get(nv + 1).toFloat(); var nz = v.get(nv + 2).toFloat()
            if (cls == CLS_LIFT) {
                nx = ux; ny = uy; nz = uz
            }
            tA[0] = dy * nz - dz * ny; tA[1] = dz * nx - dx * nz; tA[2] = dx * ny - dy * nx
            if (tA[0] * tA[0] + tA[1] * tA[1] + tA[2] * tA[2] < 1e-6f) {
                tA[0] = dy * uz - dz * uy; tA[1] = dz * ux - dx * uz; tA[2] = dx * uy - dy * ux
            }
            norm3(tA)
            for (s in 0..1) {
                ribbonVerts.putFloat(pts[o]).putFloat(pts[o + 1]).putFloat(pts[o + 2])
                ribbonVerts.putFloat(tA[0]).putFloat(tA[1]).putFloat(tA[2])
                ribbonVerts.putFloat(along)
                ribbonVerts.put(cls.toByte()).put((s * 255).toByte()).put((first * 37 and 0xff).toByte()).put(0)
            }
            if (i < m - 1) {
                val q = vtx0 + i * 2
                ribbonIdx.putInt(q).putInt(q + 1).putInt(q + 2).putInt(q + 1).putInt(q + 3).putInt(q + 2)
                ribbonIdxCount += 6
            }
        }
        return vtx0 + m * 2
    }

    // ------------------------------------------------------------------ GL

    private var progGround = 0
    private var progSky = 0
    private var progRibbon = 0
    private var progThing = 0
    private val vaoPatch = IntArray(patchCount)
    private val ibo = IntArray(LODS)
    private val iboCount = IntArray(LODS)
    private var vaoRibbon = 0
    private var vaoThing = 0
    private var vaoCar = 0
    private var vaoSky = 0
    private var vboInst = 0
    private var vboCar = 0
    private var ready = false

    private var uGroundTime = 0; private var uGroundWave = 0; private var uGroundNoise = 0; private var uGroundDetail = 0
    private var texNoise = 0
    private var progCloud = 0
    private var vaoCloud = 0
    private var cloudIdx = 0
    private val cloudRot = FloatArray(9)
    private var uGroundMvp = 0; private var uGroundLight = 0; private var uGroundEye = 0; private var uGroundFog = 0
    private var uSkyRight = 0; private var uSkyUp = 0; private var uSkyBack = 0; private var uSkyEye = 0; private var uSkyTan = 0; private var uSkyR = 0
    private var uRibMvp = 0; private var uRibWidth = 0; private var uRibAnim = 0; private var uRibAlpha = 0
    private var uThingMvp = 0; private var uThingLight = 0; private var uThingGrow = 0

    override fun onSurfaceCreated(gl: GL10?, config: EGLConfig?) {
        ready = false
        try {
            progGround = program(GROUND_VS, GROUND_FS)
            progSky = program(SKY_VS, SKY_FS)
            progRibbon = program(RIBBON_VS, RIBBON_FS)
            progThing = program(THING_VS, THING_FS)
            progCloud = program(CLOUD_VS, CLOUD_FS)
            cloudBall()
            uGroundMvp = GLES30.glGetUniformLocation(progGround, "uMvp"); uGroundLight = GLES30.glGetUniformLocation(progGround, "uLight")
            uGroundEye = GLES30.glGetUniformLocation(progGround, "uEye"); uGroundFog = GLES30.glGetUniformLocation(progGround, "uFog")
            uGroundTime = GLES30.glGetUniformLocation(progGround, "uTime"); uGroundWave = GLES30.glGetUniformLocation(progGround, "uWave")
            uGroundNoise = GLES30.glGetUniformLocation(progGround, "uNoise")
            uGroundDetail = GLES30.glGetUniformLocation(progGround, "uDetail")
            texNoise = noiseTexture()
            uSkyRight = GLES30.glGetUniformLocation(progSky, "uRight"); uSkyUp = GLES30.glGetUniformLocation(progSky, "uUp")
            uSkyBack = GLES30.glGetUniformLocation(progSky, "uBack"); uSkyEye = GLES30.glGetUniformLocation(progSky, "uEye")
            uSkyTan = GLES30.glGetUniformLocation(progSky, "uTan"); uSkyR = GLES30.glGetUniformLocation(progSky, "uR")
            uRibMvp = GLES30.glGetUniformLocation(progRibbon, "uMvp"); uRibWidth = GLES30.glGetUniformLocation(progRibbon, "uWidth")
            uRibAnim = GLES30.glGetUniformLocation(progRibbon, "uAnim")
            uRibAlpha = GLES30.glGetUniformLocation(progRibbon, "uAlpha")
            uThingMvp = GLES30.glGetUniformLocation(progThing, "uMvp"); uThingLight = GLES30.glGetUniformLocation(progThing, "uLight")
            uThingGrow = GLES30.glGetUniformLocation(progThing, "uGrow")

            val ids = IntArray(8)
            GLES30.glGenBuffers(8, ids, 0)
            val vboGround = ids[0]; val vboRibbon = ids[1]; val iboRibbon = ids[2]; val vboModels = ids[3]
            vboInst = ids[4]; vboCar = ids[5]; vboSkier = ids[6]; vboFly = ids[7]

            // ground: one vertex buffer, a vertex array per patch, one index buffer per level of detail
            GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, vboGround)
            planet.verts.position(0)
            GLES30.glBufferData(GLES30.GL_ARRAY_BUFFER, planet.verts.capacity(), planet.verts, GLES30.GL_STATIC_DRAW)
            GLES30.glGenBuffers(LODS, ibo, 0)
            for (lod in 0 until LODS) {
                val s = 1 shl lod
                val q = patchSide / s
                val idx = ByteBuffer.allocateDirect(q * q * 6 * 2).order(ByteOrder.nativeOrder()).asShortBuffer()
                for (j in 0 until q) for (i in 0 until q) {
                    val a = (j * s) * planet.side + i * s
                    val b = a + s; val c = a + s * planet.side; val d = c + s
                    idx.put(a.toShort()).put(b.toShort()).put(c.toShort()).put(b.toShort()).put(d.toShort()).put(c.toShort())
                }
                idx.position(0)
                iboCount[lod] = q * q * 6
                GLES30.glBindBuffer(GLES30.GL_ELEMENT_ARRAY_BUFFER, ibo[lod])
                GLES30.glBufferData(GLES30.GL_ELEMENT_ARRAY_BUFFER, q * q * 12, idx, GLES30.GL_STATIC_DRAW)
            }
            GLES30.glGenVertexArrays(patchCount, vaoPatch, 0)
            for (k in 0 until patchCount) {
                GLES30.glBindVertexArray(vaoPatch[k])
                GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, vboGround)
                val o = patchBase[k] * Planet.VERT_BYTES
                GLES30.glEnableVertexAttribArray(0); GLES30.glVertexAttribPointer(0, 3, GLES30.GL_FLOAT, false, Planet.VERT_BYTES, o)
                GLES30.glEnableVertexAttribArray(1); GLES30.glVertexAttribPointer(1, 4, GLES30.GL_BYTE, true, Planet.VERT_BYTES, o + 12)
                GLES30.glEnableVertexAttribArray(2); GLES30.glVertexAttribPointer(2, 4, GLES30.GL_UNSIGNED_BYTE, true, Planet.VERT_BYTES, o + 16)
                GLES30.glBindBuffer(GLES30.GL_ELEMENT_ARRAY_BUFFER, ibo[0])
            }

            val one = IntArray(4)
            GLES30.glGenVertexArrays(4, one, 0)
            vaoRibbon = one[0]; vaoThing = one[1]; vaoCar = one[2]; vaoSky = one[3]

            GLES30.glBindVertexArray(vaoRibbon)
            GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, vboRibbon)
            GLES30.glBufferData(GLES30.GL_ARRAY_BUFFER, ribbonVerts.capacity(), ribbonVerts, GLES30.GL_STATIC_DRAW)
            GLES30.glEnableVertexAttribArray(0); GLES30.glVertexAttribPointer(0, 3, GLES30.GL_FLOAT, false, RIBBON_BYTES, 0)
            GLES30.glEnableVertexAttribArray(1); GLES30.glVertexAttribPointer(1, 3, GLES30.GL_FLOAT, false, RIBBON_BYTES, 12)
            GLES30.glEnableVertexAttribArray(2); GLES30.glVertexAttribPointer(2, 1, GLES30.GL_FLOAT, false, RIBBON_BYTES, 24)
            GLES30.glEnableVertexAttribArray(3); GLES30.glVertexAttribPointer(3, 4, GLES30.GL_UNSIGNED_BYTE, false, RIBBON_BYTES, 28)
            GLES30.glBindBuffer(GLES30.GL_ELEMENT_ARRAY_BUFFER, iboRibbon)
            GLES30.glBufferData(GLES30.GL_ELEMENT_ARRAY_BUFFER, ribbonIdxCount * 4, ribbonIdx, GLES30.GL_STATIC_DRAW)

            if (models != null) {
                GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, vboModels)
                models.verts.position(0)
                GLES30.glBufferData(GLES30.GL_ARRAY_BUFFER, models.verts.capacity(), models.verts, GLES30.GL_STATIC_DRAW)
                GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, vboInst)
                GLES30.glBufferData(GLES30.GL_ARRAY_BUFFER, instBuf.capacity(), instBuf, GLES30.GL_STATIC_DRAW)
                GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, vboCar)
                GLES30.glBufferData(GLES30.GL_ARRAY_BUFFER, carBuf.capacity(), null, GLES30.GL_DYNAMIC_DRAW)
                GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, vboFly)
                GLES30.glBufferData(GLES30.GL_ARRAY_BUFFER, flyBuf.capacity(), null, GLES30.GL_DYNAMIC_DRAW)
                GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, vboSkier)
                GLES30.glBufferData(GLES30.GL_ARRAY_BUFFER, skierBuf.capacity(), null, GLES30.GL_DYNAMIC_DRAW)
                for (vao in intArrayOf(vaoThing, vaoCar)) {
                    GLES30.glBindVertexArray(vao)
                    GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, vboModels)
                    GLES30.glEnableVertexAttribArray(0); GLES30.glVertexAttribPointer(0, 3, GLES30.GL_FLOAT, false, Planet.VERT_BYTES, 0)
                    GLES30.glEnableVertexAttribArray(1); GLES30.glVertexAttribPointer(1, 3, GLES30.GL_BYTE, true, Planet.VERT_BYTES, 12)
                    GLES30.glEnableVertexAttribArray(2); GLES30.glVertexAttribPointer(2, 4, GLES30.GL_UNSIGNED_BYTE, true, Planet.VERT_BYTES, 16)
                    for (a in 3..5) {
                        GLES30.glEnableVertexAttribArray(a); GLES30.glVertexAttribDivisor(a, 1)
                    }
                }
            }
            GLES30.glBindVertexArray(0)
            ready = true
        } catch (t: Throwable) {
            Log.e(TAG, "cannot set the planet up", t)
            host.onFailed()
        }
    }

    override fun onSurfaceChanged(gl: GL10?, width: Int, height: Int) {
        GLES30.glViewport(0, 0, width, height)
        camera.setViewport(width, height)
    }

    private val planes = FloatArray(24)
    private val light = FloatArray(3)
    private val eyeDir = FloatArray(3)

    override fun onDrawFrame(gl: GL10?) {
        val now = System.nanoTime()
        val dt = if (lastNs == 0L) 0f else min(0.1f, (now - lastNs) / 1e9f)
        lastNs = now
        val moving = camera.frame(dt, view)
        GLES30.glClearColor(0.04f, 0.07f, 0.16f, 1f)
        GLES30.glDepthMask(true)
        GLES30.glClear(GLES30.GL_COLOR_BUFFER_BIT or GLES30.GL_DEPTH_BUFFER_BIT)
        if (!ready) return
        val v = view
        val kmPx = v.kmPerPx
        val animating = kmPx < FLY_KM_PX
        time += dt
        frustum(v.mvp)
        eyeDir[0] = v.eye[0]; eyeDir[1] = v.eye[1]; eyeDir[2] = v.eye[2]; norm3(eyeDir)
        val limb = acos(v.horizonCos.coerceIn(-1f, 1f))
        // the sun stands half way up the sky of the place the camera looks at, to the left of the
        // screen: wherever the camera goes it is day, and slopes always have a lit and a shaded side
        val uf = v.up[0] * v.focus[0] + v.up[1] * v.focus[1] + v.up[2] * v.focus[2]
        for (a in 0..2) light[a] = v.up[a] - v.focus[a] * uf
        norm3(light)
        for (a in 0..2) light[a] = v.focus[a] * 0.5f - v.right[a] * 0.62f + light[a] * 0.5f
        norm3(light)

        // ---- sky
        GLES30.glDisable(GLES30.GL_DEPTH_TEST); GLES30.glDisable(GLES30.GL_CULL_FACE); GLES30.glDisable(GLES30.GL_BLEND)
        GLES30.glDepthMask(false)
        GLES30.glUseProgram(progSky)
        GLES30.glUniform3fv(uSkyRight, 1, v.right, 0); GLES30.glUniform3fv(uSkyUp, 1, v.up, 0); GLES30.glUniform3fv(uSkyBack, 1, v.back, 0)
        GLES30.glUniform3fv(uSkyEye, 1, v.eye, 0); GLES30.glUniform2f(uSkyTan, v.tanX, v.tanY); GLES30.glUniform1f(uSkyR, planet.radiusKm)
        GLES30.glBindVertexArray(vaoSky)
        GLES30.glDrawArrays(GLES30.GL_TRIANGLES, 0, 3)

        // ---- ground
        GLES30.glDepthMask(true)
        GLES30.glEnable(GLES30.GL_DEPTH_TEST); GLES30.glDepthFunc(GLES30.GL_LEQUAL)
        GLES30.glEnable(GLES30.GL_CULL_FACE); GLES30.glCullFace(GLES30.GL_BACK); GLES30.glFrontFace(GLES30.GL_CCW)
        GLES30.glUseProgram(progGround)
        GLES30.glUniformMatrix4fv(uGroundMvp, 1, false, v.mvp, 0)
        GLES30.glUniform3fv(uGroundLight, 1, light, 0); GLES30.glUniform3fv(uGroundEye, 1, v.eye, 0)
        GLES30.glUniform3f(uGroundFog, v.dist * 0.9f, v.far, 0.2f + 0.45f * (v.tilt / PlanetCamera.TILT_MAX.toFloat()))
        GLES30.glUniform1f(uGroundTime, time % 600f)
        GLES30.glActiveTexture(GLES30.GL_TEXTURE0); GLES30.glBindTexture(GLES30.GL_TEXTURE_3D, texNoise)
        GLES30.glUniform1i(uGroundNoise, 0)
        turnClouds()
        GLES30.glUniformMatrix3fv(GLES30.glGetUniformLocation(progGround, "uCloudRot"), 1, false, cloudRot, 0)
        GLES30.glUniform1f(GLES30.glGetUniformLocation(progGround, "uCloudRad"), planet.radiusKm + planet.highestKm + 0.6f)
        GLES30.glUniform2f(uGroundDetail, 1f - smooth(0.02f, 0.032f, kmPx), 1f - smooth(0.0042f, 0.0062f, kmPx))
        GLES30.glUniform1f(uGroundWave, 1f - smooth(0.004f, 0.011f, kmPx))
        val spacingPx = planet.radiusKm * 1.107f / planet.n / kmPx
        val lod = if (spacingPx >= 6f) 0 else if (spacingPx >= 3f) 1 else 2
        var patches = 0
        for (k in 0 until patchCount) {
            val dot = patchDir[k * 3] * eyeDir[0] + patchDir[k * 3 + 1] * eyeDir[1] + patchDir[k * 3 + 2] * eyeDir[2]
            val seen = dot >= cos(min(Math.PI.toFloat(), limb + patchAng[k])) &&
                inFrustum(patchSphere[k * 4], patchSphere[k * 4 + 1], patchSphere[k * 4 + 2], patchSphere[k * 4 + 3])
            patchSeen[k] = seen
            if (!seen) continue
            GLES30.glBindVertexArray(vaoPatch[k])
            GLES30.glBindBuffer(GLES30.GL_ELEMENT_ARRAY_BUFFER, ibo[lod])
            GLES30.glDrawElements(GLES30.GL_TRIANGLES, iboCount[lod], GLES30.GL_UNSIGNED_SHORT, 0)
            patches++
        }

        // ---- roads, pistes, lifts
        GLES30.glDisable(GLES30.GL_CULL_FACE)
        GLES30.glEnable(GLES30.GL_BLEND); GLES30.glBlendFunc(GLES30.GL_SRC_ALPHA, GLES30.GL_ONE_MINUS_SRC_ALPHA)
        GLES30.glDepthMask(false)
        GLES30.glEnable(GLES30.GL_POLYGON_OFFSET_FILL); GLES30.glPolygonOffset(-2f, -6f)
        GLES30.glUseProgram(progRibbon)
        GLES30.glUniformMatrix4fv(uRibMvp, 1, false, v.mvp, 0)
        GLES30.glUniform4f(uRibWidth, max(0.017f, 1.25f * kmPx), max(0.0035f, 0.6f * kmPx), max(ROAD_HALF_KM, 0.9f * kmPx), max(0.01f, 1.6f * kmPx))
        GLES30.glUniform1f(uRibAnim, 1f - smooth(ANIM_KM_PX * 0.6f, ANIM_KM_PX, kmPx))
        GLES30.glBindVertexArray(vaoRibbon)
        val roadAlpha = 1f - smooth(0.04f, 0.062f, kmPx)
        if (roadAlpha > 0.02f && roadIdxN > 0) {
            GLES30.glUniform1f(uRibAlpha, roadAlpha)
            GLES30.glDrawElements(GLES30.GL_TRIANGLES, roadIdxN, GLES30.GL_UNSIGNED_INT, roadIdx0 * 4)
        }
        GLES30.glUniform1f(uRibAlpha, 1f - 0.2f * smooth(0.02f, 0.06f, kmPx))
        var run0 = -1; var runN = 0; var sitesSeen = 0
        seenCount = 0
        for (s in siteOrder) {
            val site = planet.sites[s]
            val c = site.centre
            val dot = c[0] * eyeDir[0] + c[1] * eyeDir[1] + c[2] * eyeDir[2]
            val rr = planet.radiusKm + site.topKm * 0.5f
            val seen = siteIdxN[s] > 0 && dot >= cos(min(Math.PI.toFloat(), limb + site.radiusKm / planet.radiusKm)) &&
                inFrustum(c[0] * rr, c[1] * rr, c[2] * rr, site.radiusKm + site.topKm + 1f)
            if (seen) {
                sitesSeen++
                seenSites[seenCount++] = s
                if (run0 >= 0 && run0 + runN == siteIdx0[s]) runN += siteIdxN[s]
                else {
                    if (run0 >= 0) GLES30.glDrawElements(GLES30.GL_TRIANGLES, runN, GLES30.GL_UNSIGNED_INT, run0 * 4)
                    run0 = siteIdx0[s]; runN = siteIdxN[s]
                }
            }
        }
        if (run0 >= 0) GLES30.glDrawElements(GLES30.GL_TRIANGLES, runN, GLES30.GL_UNSIGNED_INT, run0 * 4)
        GLES30.glDisable(GLES30.GL_POLYGON_OFFSET_FILL)
        GLES30.glDisable(GLES30.GL_BLEND)
        GLES30.glDepthMask(true)

        // ---- things that stand, things that drive
        var things = 0
        if (models != null) {
            GLES30.glUseProgram(progThing)
            GLES30.glUniformMatrix4fv(uThingMvp, 1, false, v.mvp, 0)
            GLES30.glUniform3fv(uThingLight, 1, light, 0)
            GLES30.glBindVertexArray(vaoThing)
            GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, vboInst)
            for (kind in kinds) {
                val px = kind.scaleKm / kmPx
                if (px < THING_MIN_PX) continue
                GLES30.glUniform1f(uThingGrow, smooth(THING_MIN_PX, THING_MIN_PX * 1.8f, px))
                var a = -1; var b = 0
                for (k in 0..patchCount) {
                    val on = k < patchCount && patchSeen[k] && kind.starts[k + 1] > kind.starts[k]
                    if (on) {
                        if (a < 0) a = kind.starts[k]
                        b = kind.starts[k + 1]
                    } else if (a >= 0 && (k == patchCount || kind.starts[k + 1] > kind.starts[k])) {
                        things += drawThings(kind.first, kind.count, kind.base + a, b - a)
                        a = -1
                    }
                }
                if (a >= 0) things += drawThings(kind.first, kind.count, kind.base + a, b - a)
            }
            if (cars.isNotEmpty() && kmPx < CAR_KM_PX) {
                moveCars(limb, max(0.01f, 1.6f * kmPx) * 0.55f + 0.003f, ROAD_HALF_KM * 0.38f)
                GLES30.glBindVertexArray(vaoCar)
                GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, vboCar)
                carBuf.position(0)
                GLES30.glBufferSubData(GLES30.GL_ARRAY_BUFFER, 0, cars.size * INST_BYTES, carBuf)
                GLES30.glUniform1f(uThingGrow, 1f - smooth(CAR_KM_PX * 0.7f, CAR_KM_PX, kmPx))
                for (f in fleets) things += drawThings(f.first, f.count, f.base, f.n)
            }
            val skier = models.first["skier"]
            val cabin = models.first["cableCarCabin"]
            if (kmPx < CABIN_KM_PX && (skier != null || cabin != null)) {
                skierBuf.position(0)
                val ns = if (skier != null && kmPx < SKIER_KM_PX) moveSkiers(max(0.01f, 1.6f * kmPx) + 0.003f) else 0
                val nc = if (cabin != null) moveCabins(max(0.01f, 1.6f * kmPx) * 0.3f) else 0
                if (ns + nc > 0) {
                    GLES30.glBindVertexArray(vaoCar)
                    GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, vboSkier)
                    skierBuf.position(0)
                    GLES30.glBufferSubData(GLES30.GL_ARRAY_BUFFER, 0, (ns + nc) * INST_BYTES, skierBuf)
                    if (ns > 0) {
                        GLES30.glUniform1f(uThingGrow, 1f - smooth(SKIER_KM_PX * 0.75f, SKIER_KM_PX, kmPx))
                        things += drawThings(skier!!, models.count.getValue("skier"), 0, ns)
                    }
                    if (nc > 0) {
                        GLES30.glUniform1f(uThingGrow, 1f - smooth(CABIN_KM_PX * 0.75f, CABIN_KM_PX, kmPx))
                        things += drawThings(cabin!!, models.count.getValue("cableCarCabin"), ns, nc)
                    }
                }
            }
            if (flyers.isNotEmpty()) {
                moveFlyers(kmPx)
                GLES30.glBindVertexArray(vaoCar)
                GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, vboFly)
                flyBuf.position(0)
                GLES30.glBufferSubData(GLES30.GL_ARRAY_BUFFER, 0, flyers.size * INST_BYTES, flyBuf)
                GLES30.glUniform1f(uThingGrow, 1f)
                for (r in flyRanges) things += drawThings(r.first, r.count, r.base, r.n)
            }
        }
        drawClouds(v, kmPx)
        GLES30.glBindVertexArray(0)

        host.onFrame(v)
        if (moving || bench) host.requestRender() else if (animating) host.requestRenderSoon() else host.requestRenderLater()

        frames++
        if (now - statNs > 1_000_000_000L) {
            statLine = "fps $frames  lod $lod  patches $patches  sites $sitesSeen  things $things  km/px ${"%.4f".format(kmPx)}  d ${"%.1f".format(v.dist)}"
            frames = 0; statNs = now
        }
    }

    /** How far the clouds have turned round the planet by now. */
    private fun turnClouds() {
        val ang = time * CLOUD_TURN
        val c = cos(ang); val sn = kotlin.math.sin(ang); val t = 1f - c
        val ax = 0.302f; val ay = 0.905f; val az = 0.302f
        cloudRot[0] = t * ax * ax + c; cloudRot[1] = t * ax * ay + sn * az; cloudRot[2] = t * ax * az - sn * ay
        cloudRot[3] = t * ax * ay - sn * az; cloudRot[4] = t * ay * ay + c; cloudRot[5] = t * ay * az + sn * ax
        cloudRot[6] = t * ax * az + sn * ay; cloudRot[7] = t * ay * az - sn * ax; cloudRot[8] = t * az * az + c
    }

    /** A ball of latitudes and longitudes for the cloud layers (positions only, radius one). */
    private fun cloudBall() {
        val cols = 96; val rows = 48
        val vb = ByteBuffer.allocateDirect((cols + 1) * (rows + 1) * 12).order(ByteOrder.nativeOrder()).asFloatBuffer()
        for (j in 0..rows) for (i in 0..cols) {
            val lo = (i / cols.toFloat() * 2f - 1f) * Math.PI.toFloat(); val la = (0.5f - j / rows.toFloat()) * Math.PI.toFloat()
            vb.put(cos(la) * cos(lo)).put(cos(la) * kotlin.math.sin(lo)).put(kotlin.math.sin(la))
        }
        vb.position(0)
        val ib = ByteBuffer.allocateDirect(cols * rows * 6 * 2).order(ByteOrder.nativeOrder()).asShortBuffer()
        for (j in 0 until rows) for (i in 0 until cols) {
            val a = j * (cols + 1) + i; val b = a + 1; val c = a + cols + 1; val d = c + 1
            ib.put(a.toShort()).put(c.toShort()).put(b.toShort()).put(b.toShort()).put(c.toShort()).put(d.toShort())
        }
        ib.position(0)
        cloudIdx = cols * rows * 6
        val id = IntArray(1)
        GLES30.glGenVertexArrays(1, id, 0)
        vaoCloud = id[0]
        val bufs = IntArray(2)
        GLES30.glGenBuffers(2, bufs, 0)
        GLES30.glBindVertexArray(vaoCloud)
        GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, bufs[0])
        GLES30.glBufferData(GLES30.GL_ARRAY_BUFFER, vb.capacity() * 4, vb, GLES30.GL_STATIC_DRAW)
        GLES30.glEnableVertexAttribArray(0); GLES30.glVertexAttribPointer(0, 3, GLES30.GL_FLOAT, false, 12, 0)
        GLES30.glBindBuffer(GLES30.GL_ELEMENT_ARRAY_BUFFER, bufs[1])
        GLES30.glBufferData(GLES30.GL_ELEMENT_ARRAY_BUFFER, cloudIdx * 2, ib, GLES30.GL_STATIC_DRAW)
        GLES30.glBindVertexArray(0)
    }

    /**
     * The clouds: two thin layers of the noise block above the highest summit, soft at their edges,
     * big banks and small puffs, all of it turning slowly round the planet. They never go away; only
     * over the place the camera looks at from close they open, so that the pistes stay in sight.
     */
    private fun drawClouds(v: PlanetView, kmPx: Float) {
        GLES30.glUseProgram(progCloud)
        GLES30.glEnable(GLES30.GL_BLEND); GLES30.glBlendFunc(GLES30.GL_SRC_ALPHA, GLES30.GL_ONE_MINUS_SRC_ALPHA)
        GLES30.glDepthMask(false)
        GLES30.glDisable(GLES30.GL_CULL_FACE)
        GLES30.glUniformMatrix4fv(GLES30.glGetUniformLocation(progCloud, "uMvp"), 1, false, v.mvp, 0)
        GLES30.glUniformMatrix3fv(GLES30.glGetUniformLocation(progCloud, "uRot"), 1, false, cloudRot, 0)
        GLES30.glUniform3fv(GLES30.glGetUniformLocation(progCloud, "uLight"), 1, light, 0)
        GLES30.glUniform3fv(GLES30.glGetUniformLocation(progCloud, "uFocus"), 1, v.focus, 0)
        GLES30.glUniform2f(GLES30.glGetUniformLocation(progCloud, "uHole"), (1.5f * v.dist / planet.radiusKm).coerceIn(0.1f, 0.45f), 1f - smooth(0.012f, 0.03f, kmPx))
        GLES30.glActiveTexture(GLES30.GL_TEXTURE0); GLES30.glBindTexture(GLES30.GL_TEXTURE_3D, texNoise)
        GLES30.glUniform1i(GLES30.glGetUniformLocation(progCloud, "uNoise"), 0)
        GLES30.glBindVertexArray(vaoCloud)
        val uRad = GLES30.glGetUniformLocation(progCloud, "uRad"); val uCover = GLES30.glGetUniformLocation(progCloud, "uCover")
        val base = planet.radiusKm + planet.highestKm
        // from under the layers the upper one is the farther one, from above the lower one
        val eye = sqrt(v.eye[0] * v.eye[0] + v.eye[1] * v.eye[1] + v.eye[2] * v.eye[2])
        val under = eye < base + 0.7f
        for (pass in 0..1) {
            val top = (pass == 0) == under
            GLES30.glUniform1f(uRad, base + if (top) 0.88f else 0.6f)
            GLES30.glUniform2f(uCover, if (top) 0.58f else 0.52f, if (top) 0.85f else 0.92f)
            GLES30.glDrawElements(GLES30.GL_TRIANGLES, cloudIdx, GLES30.GL_UNSIGNED_SHORT, 0)
        }
        GLES30.glDepthMask(true)
        GLES30.glDisable(GLES30.GL_BLEND)
    }

    private fun drawThings(first: Int, count: Int, inst0: Int, instN: Int): Int {
        if (instN <= 0) return 0
        val o = inst0 * INST_BYTES
        GLES30.glVertexAttribPointer(3, 4, GLES30.GL_FLOAT, false, INST_BYTES, o)
        GLES30.glVertexAttribPointer(4, 2, GLES30.GL_FLOAT, false, INST_BYTES, o + 16)
        GLES30.glVertexAttribPointer(5, 4, GLES30.GL_UNSIGNED_BYTE, true, INST_BYTES, o + 24)
        GLES30.glDrawArraysInstanced(GLES30.GL_TRIANGLES, first, count, instN)
        return instN
    }

    /**
     * Skiers on the pistes of the sites in view: about one to every 400 m, each going down its
     * piste at its own speed and swinging from side to side. They exist only while they are drawn.
     */
    private fun moveSkiers(liftKm: Float): Int {
        val lp = planet.linePts
        var n = 0
        for (q in 0 until seenCount) {
            val site = planet.sites[seenSites[q]]
            val l1 = min(planet.lineCnt.size, site.line0 + site.lineCount)
            for (l in site.line0 until l1) {
                if (planet.lineCls[l] > 3) continue
                val p0 = lineStart[l]; val m = lineStart[l + 1] - p0
                if (m < 2) continue
                val len = lineCum[p0 + m - 1]
                if (len < 0.2f) continue
                // downhill is from the higher end to the lower one
                val a0 = p0 * 3; val a1 = (p0 + m - 1) * 3
                val down = if (lp[a0] * lp[a0] + lp[a0 + 1] * lp[a0 + 1] + lp[a0 + 2] * lp[a0 + 2] >=
                    lp[a1] * lp[a1] + lp[a1 + 1] * lp[a1 + 1] + lp[a1 + 2] * lp[a1 + 2]) 1f else -1f
                val count = (len / 0.4f + 0.5f).toInt().coerceIn(1, 8)
                for (j in 0 until count) {
                    if (n >= MAX_SKIERS) return n
                    val h = ((l * 7919 + j * 104729) * 2654435761L.toInt()) ushr 8
                    val r1 = (h and 0xfff) / 4096f; val r2 = ((h shr 12) and 0xfff) / 4096f
                    val speed = 0.014f + 0.016f * r2
                    var s = r1 + (j.toFloat() / count) + down * speed * time / len
                    s = (s - kotlin.math.floor(s)) * len
                    var lo = 0; var hi = m - 1
                    while (hi - lo > 1) {
                        val mid = (lo + hi) ushr 1
                        if (lineCum[p0 + mid] <= s) lo = mid else hi = mid
                    }
                    val a = (p0 + lo) * 3; val b = (p0 + hi) * 3
                    val seg = max(1e-5f, lineCum[p0 + hi] - lineCum[p0 + lo])
                    val t = ((s - lineCum[p0 + lo]) / seg).coerceIn(0f, 1f)
                    var px = lp[a] + (lp[b] - lp[a]) * t; var py = lp[a + 1] + (lp[b + 1] - lp[a + 1]) * t; var pz = lp[a + 2] + (lp[b + 2] - lp[a + 2]) * t
                    if (!inFrustum(px, py, pz, 0.06f)) continue
                    val pl = sqrt(px * px + py * py + pz * pz)
                    val ux = px / pl; val uy = py / pl; val uz = pz / pl
                    var dx = (lp[b] - lp[a]) * down; var dy = (lp[b + 1] - lp[a + 1]) * down; var dz = (lp[b + 2] - lp[a + 2]) * down
                    val dl = max(1e-6f, sqrt(dx * dx + dy * dy + dz * dz)); dx /= dl; dy /= dl; dz /= dl
                    val sx = dy * uz - dz * uy; val sy = dz * ux - dx * uz; val sz = dx * uy - dy * ux
                    // the turns: side to side across the piste, the body leaning into each
                    val ph = time * (1.5f + r2) + r1 * 40f
                    val sw = kotlin.math.sin(ph) * 0.011f; val turn = cos(ph) * 0.55f
                    px += ux * liftKm + sx * sw; py += uy * liftKm + sy * sw; pz += uz * liftKm + sz * sw
                    dx += sx * turn; dy += sy * turn; dz += sz * turn
                    var ex: Float; var ey: Float; var ez: Float
                    if (kotlin.math.abs(uy) > 0.99f) {
                        ex = 0f; ey = -uz; ez = uy
                    } else {
                        ex = uz; ey = 0f; ez = -ux
                    }
                    val el = sqrt(ex * ex + ey * ey + ez * ez); ex /= el; ey /= el; ez /= el
                    val nx = uy * ez - uz * ey; val ny = uz * ex - ux * ez; val nz = ux * ey - uy * ex
                    var c = dx * nx + dy * ny + dz * nz; var sn = dx * ex + dy * ey + dz * ez
                    val cl = max(1e-6f, sqrt(c * c + sn * sn)); c /= cl; sn /= cl
                    skierBuf.putFloat(px).putFloat(py).putFloat(pz).putFloat(SKIER_KM)
                    skierBuf.putFloat(c).putFloat(sn).putInt(TINTS[(h ushr 3) % TINTS.size])
                    n++
                }
            }
        }
        return n
    }

    private val fE = FloatArray(3)
    private val fN = FloatArray(3)

    /** One instance: at this place, this big, looking this way along the ground (the shader's frame). */
    private fun putInst(buf: ByteBuffer, px: Float, py: Float, pz: Float, scale: Float, dx: Float, dy: Float, dz: Float, tint: Int) {
        val pl = sqrt(px * px + py * py + pz * pz)
        val ux = px / pl; val uy = py / pl; val uz = pz / pl
        if (kotlin.math.abs(uy) > 0.99f) {
            fE[0] = 0f; fE[1] = -uz; fE[2] = uy
        } else {
            fE[0] = uz; fE[1] = 0f; fE[2] = -ux
        }
        norm3(fE)
        fN[0] = uy * fE[2] - uz * fE[1]; fN[1] = uz * fE[0] - ux * fE[2]; fN[2] = ux * fE[1] - uy * fE[0]
        var c = dx * fN[0] + dy * fN[1] + dz * fN[2]; var sn = dx * fE[0] + dy * fE[1] + dz * fE[2]
        val cl = max(1e-6f, sqrt(c * c + sn * sn)); c /= cl; sn /= cl
        buf.putFloat(px).putFloat(py).putFloat(pz).putFloat(scale).putFloat(c).putFloat(sn).putInt(tint)
    }

    /**
     * Cabins on the lifts of the sites in view: up on one side of the cable, down on the other,
     * hanging from it. Written after the skiers in the same buffer.
     */
    private fun moveCabins(cableKm: Float): Int {
        val lp = planet.linePts
        var n = 0
        for (q in 0 until seenCount) {
            val site = planet.sites[seenSites[q]]
            val l1 = min(planet.lineCnt.size, site.line0 + site.lineCount)
            for (l in site.line0 until l1) {
                if (planet.lineCls[l].toInt() != CLS_LIFT) continue
                val p0 = lineStart[l]; val m = lineStart[l + 1] - p0
                if (m < 2) continue
                val len = lineCum[p0 + m - 1]
                if (len < 0.15f) continue
                val count = (len / 0.24f + 0.5f).toInt().coerceIn(1, 12)
                for (j in 0 until count * 2) {
                    if (n >= MAX_CABINS) return n
                    val way = if (j < count) 1f else -1f
                    var s = (j % count).toFloat() / count + way * 0.02f * time / len + (l % 7) * 0.13f
                    s = (s - kotlin.math.floor(s)) * len
                    var lo = 0; var hi = m - 1
                    while (hi - lo > 1) {
                        val mid = (lo + hi) ushr 1
                        if (lineCum[p0 + mid] <= s) lo = mid else hi = mid
                    }
                    val a = (p0 + lo) * 3; val b = (p0 + hi) * 3
                    val t = ((s - lineCum[p0 + lo]) / max(1e-5f, lineCum[p0 + hi] - lineCum[p0 + lo])).coerceIn(0f, 1f)
                    var px = lp[a] + (lp[b] - lp[a]) * t; var py = lp[a + 1] + (lp[b + 1] - lp[a + 1]) * t; var pz = lp[a + 2] + (lp[b + 2] - lp[a + 2]) * t
                    if (!inFrustum(px, py, pz, 0.06f)) continue
                    val pl = sqrt(px * px + py * py + pz * pz)
                    val ux = px / pl; val uy = py / pl; val uz = pz / pl
                    var dx = (lp[b] - lp[a]) * way; var dy = (lp[b + 1] - lp[a + 1]) * way; var dz = (lp[b + 2] - lp[a + 2]) * way
                    val dl = max(1e-6f, sqrt(dx * dx + dy * dy + dz * dz)); dx /= dl; dy /= dl; dz /= dl
                    val sx = dy * uz - dz * uy; val sy = dz * ux - dx * uz; val sz = dx * uy - dy * ux
                    val drop = cableKm - CABIN_KM
                    px += ux * drop + sx * 0.007f; py += uy * drop + sy * 0.007f; pz += uz * drop + sz * 0.007f
                    putInst(skierBuf, px, py, pz, CABIN_KM, dx, dy, dz, 0)
                    n++
                }
            }
        }
        return n
    }

    /** Everything in the air to where it is now. What is out of sight or too small gets no size. */
    private fun moveFlyers(kmPx: Float) {
        val horizon = view.horizonCos
        for (f in flyers) {
            if (f.parent != null) continue
            val th = f.phase + f.omega * time
            val cr = cos(f.rho); val sr = kotlin.math.sin(f.rho)
            val ct = cos(th); val st = kotlin.math.sin(th)
            var l = 0f
            for (i in 0..2) {
                f.up[i] = f.c[i] * cr + (f.a[i] * ct + f.b[i] * st) * sr
                f.fwd[i] = (-f.a[i] * st + f.b[i] * ct) * (if (f.omega >= 0f) 1f else -1f)
                l += f.up[i] * f.up[i]
            }
            l = sqrt(l)
            for (i in 0..2) f.up[i] /= l
            f.size = f.scaleKm
            if (f.cloud) {
                // whole from far; from close only those that stand well away from the place looked at
                val fo = view.focus
                val away = planet.radiusKm * acos((f.up[0] * fo[0] + f.up[1] * fo[1] + f.up[2] * fo[2]).coerceIn(-1f, 1f)) / view.dist
                f.size *= max(smooth(0.02f, 0.034f, kmPx), smooth(1.5f, 2.3f, away))
            } else if (kmPx >= FLY_KM_PX) f.size = 0f
            f.shown = f.size / kmPx >= 3.5f && f.up[0] * eyeDir[0] + f.up[1] * eyeDir[1] + f.up[2] * eyeDir[2] >= horizon
            if (!f.shown) continue
            val alt = max(f.altKm, planet.heightKm(f.up[0], f.up[1], f.up[2]) + f.clearKm) + f.bobKm * kotlin.math.sin(time * 0.45f + f.phase * 3f)
            val rr = planet.radiusKm + alt
            for (i in 0..2) f.pos[i] = f.up[i] * rr
            f.shown = inFrustum(f.pos[0], f.pos[1], f.pos[2], f.scaleKm)
        }
        flyBuf.position(0)
        for (f in flyers) {
            val p = f.parent
            if (p == null) {
                putInst(flyBuf, f.pos[0], f.pos[1], f.pos[2], if (f.shown) f.size else 0f, f.fwd[0], f.fwd[1], f.fwd[2], 0)
            } else if (!p.shown) {
                flyBuf.putFloat(0f).putFloat(planet.radiusKm).putFloat(0f).putFloat(0f).putFloat(1f).putFloat(0f).putInt(0)
            } else {
                // on its hub: the model's x is up x forward
                val h = f.hub!!
                val xx = p.up[1] * p.fwd[2] - p.up[2] * p.fwd[1]; val xy = p.up[2] * p.fwd[0] - p.up[0] * p.fwd[2]; val xz = p.up[0] * p.fwd[1] - p.up[1] * p.fwd[0]
                val k = p.scaleKm
                val px = p.pos[0] + (xx * h[0] + p.up[0] * h[1] + p.fwd[0] * h[2]) * k
                val py = p.pos[1] + (xy * h[0] + p.up[1] * h[1] + p.fwd[1] * h[2]) * k
                val pz = p.pos[2] + (xz * h[0] + p.up[2] * h[1] + p.fwd[2] * h[2]) * k
                val sp = time * f.omega
                val c = cos(sp); val sn = kotlin.math.sin(sp)
                putInst(flyBuf, px, py, pz, k, p.fwd[0] * c + xx * sn, p.fwd[1] * c + xy * sn, p.fwd[2] * c + xz * sn, 0)
            }
        }
    }

    /** Every vehicle to its place on its road (they loop along it), right side of the road. */
    private fun moveCars(limb: Float, liftKm: Float, sideKm: Float) {
        val rp = planet.roadPts
        carBuf.position(0)
        val horizon = cos(min(Math.PI.toFloat(), limb))
        for (f in fleets) for (i in f.base until f.base + f.n) {
            val c = cars[i]
            val r0 = roadStart[c.road]; val m = roadStart[c.road + 1] - r0
            val len = roadCum[r0 + m - 1]
            // to the end of the road and back again, on the other side
            var s = (c.u + c.speed * time / max(0.05f, len)) * 0.5f
            s = (s - kotlin.math.floor(s)) * 2f
            val way = if (s <= 1f) c.dir.toFloat() else -c.dir.toFloat()
            s = (if (s <= 1f) s else 2f - s) * len
            if (c.dir < 0) s = len - s
            var lo = 0; var hi = m - 1
            while (hi - lo > 1) {
                val mid = (lo + hi) ushr 1
                if (roadCum[r0 + mid] <= s) lo = mid else hi = mid
            }
            val a = (r0 + lo) * 3; val b = (r0 + hi) * 3
            val seg = max(1e-5f, roadCum[r0 + hi] - roadCum[r0 + lo])
            val t = ((s - roadCum[r0 + lo]) / seg).coerceIn(0f, 1f)
            var px = rp[a] + (rp[b] - rp[a]) * t; var py = rp[a + 1] + (rp[b + 1] - rp[a + 1]) * t; var pz = rp[a + 2] + (rp[b + 2] - rp[a + 2]) * t
            val pl = sqrt(px * px + py * py + pz * pz)
            val ux = px / pl; val uy = py / pl; val uz = pz / pl
            if (ux * eyeDir[0] + uy * eyeDir[1] + uz * eyeDir[2] < horizon) {
                // over the horizon: no size, no work for the GPU
                carBuf.putFloat(px).putFloat(py).putFloat(pz).putFloat(0f).putFloat(1f).putFloat(0f).putInt(0)
                continue
            }
            var dx = (rp[b] - rp[a]) * way; var dy = (rp[b + 1] - rp[a + 1]) * way; var dz = (rp[b + 2] - rp[a + 2]) * way
            val dl = max(1e-6f, sqrt(dx * dx + dy * dy + dz * dz)); dx /= dl; dy /= dl; dz /= dl
            // the same frame as the shader: east = ref x up, north = up x east
            var ex: Float; var ey: Float; var ez: Float
            if (kotlin.math.abs(uy) > 0.99f) {
                ex = 0f; ey = -uz; ez = uy
            } else {
                ex = uz; ey = 0f; ez = -ux
            }
            val el = sqrt(ex * ex + ey * ey + ez * ez); ex /= el; ey /= el; ez /= el
            val nx = uy * ez - uz * ey; val ny = uz * ex - ux * ez; val nz = ux * ey - uy * ex
            // right of the way it drives: direction x up
            val sx = dy * uz - dz * uy; val sy = dz * ux - dx * uz; val sz = dx * uy - dy * ux
            px += ux * liftKm + sx * sideKm; py += uy * liftKm + sy * sideKm; pz += uz * liftKm + sz * sideKm
            carBuf.putFloat(px).putFloat(py).putFloat(pz).putFloat(f.scaleKm)
            carBuf.putFloat(dx * nx + dy * ny + dz * nz).putFloat(dx * ex + dy * ey + dz * ez)
            val tint = if (c.kind == "car" || c.kind == "motorcycle") TINTS[c.tint % TINTS.size] else 0
            carBuf.putInt(tint)
        }
    }

    private fun frustum(m: FloatArray) {
        for (p in 0 until 6) {
            val row = p / 2; val sign = if (p % 2 == 0) 1f else -1f
            var a = m[3] + sign * m[row]; var b = m[7] + sign * m[4 + row]; var c = m[11] + sign * m[8 + row]; var d = m[15] + sign * m[12 + row]
            val l = sqrt(a * a + b * b + c * c)
            if (l > 0f) {
                a /= l; b /= l; c /= l; d /= l
            }
            planes[p * 4] = a; planes[p * 4 + 1] = b; planes[p * 4 + 2] = c; planes[p * 4 + 3] = d
        }
    }

    private fun inFrustum(x: Float, y: Float, z: Float, r: Float): Boolean {
        for (p in 0 until 6) if (planes[p * 4] * x + planes[p * 4 + 1] * y + planes[p * 4 + 2] * z + planes[p * 4 + 3] < -r) return false
        return true
    }

    private fun smooth(a: Float, b: Float, x: Float): Float {
        val t = ((x - a) / (b - a)).coerceIn(0f, 1f)
        return t * t * (3f - 2f * t)
    }

    /**
     * A block of noise that repeats in all three directions, four different noises in its four
     * channels: the ground takes its small detail from it, at three sizes.
     */
    private fun noiseTexture(): Int {
        val size = NOISE
        val px = noiseBytes ?: ByteBuffer.allocateDirect(size * size * size * 4).order(ByteOrder.nativeOrder()).also { out ->
            val acc = FloatArray(size * size * size)
            for (ch in 0..3) {
                java.util.Arrays.fill(acc, 0f)
                var amp = 0.5f
                for (cells in intArrayOf(8, 16, 32)) {
                    val rnd = java.util.Random(977L * ch + cells)
                    val lat = FloatArray(cells * cells * cells) { rnd.nextFloat() }
                    val step = size / cells
                    val wgt = FloatArray(step) { val t = it / step.toFloat(); t * t * (3f - 2f * t) }
                    var i = 0
                    for (z in 0 until size) {
                        val z0 = z / step; val z1 = (z0 + 1) % cells; val fz = wgt[z % step]
                        for (y in 0 until size) {
                            val y0 = y / step; val y1 = (y0 + 1) % cells; val fy = wgt[y % step]
                            val r00 = (z0 * cells + y0) * cells; val r01 = (z0 * cells + y1) * cells
                            val r10 = (z1 * cells + y0) * cells; val r11 = (z1 * cells + y1) * cells
                            for (x in 0 until size) {
                                val x0 = x / step; val x1 = (x0 + 1) % cells; val fx = wgt[x % step]
                                val a = lat[r00 + x0] + (lat[r00 + x1] - lat[r00 + x0]) * fx
                                val b = lat[r01 + x0] + (lat[r01 + x1] - lat[r01 + x0]) * fx
                                val c = lat[r10 + x0] + (lat[r10 + x1] - lat[r10 + x0]) * fx
                                val d = lat[r11 + x0] + (lat[r11 + x1] - lat[r11 + x0]) * fx
                                val ab = a + (b - a) * fy; val cd = c + (d - c) * fy
                                acc[i++] += (ab + (cd - ab) * fz - 0.5f) * amp
                            }
                        }
                    }
                    amp *= 0.5f
                }
                // spread to the whole range: 0.5 stays the middle
                for (i in acc.indices) out.put(i * 4 + ch, (127.5f + acc[i] * 2.3f * 127f).coerceIn(0f, 255f).toInt().toByte())
            }
            noiseBytes = out
        }
        val id = IntArray(1)
        GLES30.glGenTextures(1, id, 0)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_3D, id[0])
        px.position(0)
        GLES30.glTexImage3D(GLES30.GL_TEXTURE_3D, 0, GLES30.GL_RGBA8, size, size, size, 0, GLES30.GL_RGBA, GLES30.GL_UNSIGNED_BYTE, px)
        GLES30.glGenerateMipmap(GLES30.GL_TEXTURE_3D)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_3D, GLES30.GL_TEXTURE_MIN_FILTER, GLES30.GL_LINEAR_MIPMAP_NEAREST)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_3D, GLES30.GL_TEXTURE_MAG_FILTER, GLES30.GL_LINEAR)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_3D, GLES30.GL_TEXTURE_WRAP_S, GLES30.GL_REPEAT)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_3D, GLES30.GL_TEXTURE_WRAP_T, GLES30.GL_REPEAT)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_3D, GLES30.GL_TEXTURE_WRAP_R, GLES30.GL_REPEAT)
        return id[0]
    }
    private var noiseBytes: ByteBuffer? = null

    private fun program(vs: String, fs: String): Int {
        val p = GLES30.glCreateProgram()
        for ((type, src) in listOf(GLES30.GL_VERTEX_SHADER to vs, GLES30.GL_FRAGMENT_SHADER to fs)) {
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
        const val TAG = "SkiInPlanet"
        private const val PER = 4
        private const val LODS = 3
        private const val RIBBON_BYTES = 32
        private const val INST_BYTES = 28
        private const val CLS_LIFT = 4
        private const val CLS_ROAD = 6
        /** Below this many km to a pixel the skiers, cabins and traffic are big enough to move. */
        const val ANIM_KM_PX = 0.013f
        private const val CAR_KM_PX = 0.011f
        private const val ROAD_HALF_KM = 0.03f
        /** Below this many km to a pixel something in the air or on the water is big enough to be seen moving. */
        const val FLY_KM_PX = 0.045f
        const val NOISE = 64
        /** The clouds go round the planet at this many radians a second. */
        const val CLOUD_TURN = 0.0015f
        private const val CABIN_KM_PX = 0.009f
        private const val CABIN_KM = 0.03f
        private const val SKIER_KM_PX = 0.0075f
        private const val SKIER_KM = 0.034f
        private const val MAX_SKIERS = 1500
        private const val MAX_CABINS = 1200
        private const val THING_MIN_PX = 5f
        /** How many more of a kind grow around each one of the bake. */
        private val GROVES = mapOf("conifer" to 8, "conifer2" to 8, "coniferSnowy" to 4, "broadleaf" to 8, "broadleaf2" to 8, "bush" to 5, "flowerPatch" to 4)
        private val VEHICLE_KM = mapOf("car" to 0.042f, "camperVan" to 0.05f, "bus" to 0.07f, "tractor" to 0.042f, "motorcycle" to 0.03f, "truck" to 0.07f, "cyclist" to 0.026f)
        // ABGR as the bytes go to the GPU (little endian): r, g, b, how much of the tint
        private val TINTS = intArrayOf(
            0x73_30_3A_E0.toInt(), 0x73_E0_8A_2A.toInt(), 0x73_F2_F2_F2.toInt(), 0x73_2E_C8_F2.toInt(), 0x73_5A_B8_3C.toInt(), 0x73_38_38_3C.toInt(),
        )

        private const val GROUND_VS = """#version 300 es
layout(location=0) in vec3 aPos;
layout(location=1) in vec4 aNormal;
layout(location=2) in vec4 aColor;
uniform mat4 uMvp;
uniform vec3 uLight;
uniform vec3 uEye;
uniform vec3 uFog;
out vec3 vCol;
out vec3 vP;
out vec3 vN;
out vec4 vWater;
void main() {
  vec3 up = normalize(aPos);
  float fog = clamp((distance(aPos, uEye) - uFog.x) / max(uFog.y - uFog.x, 0.001), 0.0, 1.0);
  vCol = aColor.rgb;
  vP = aPos;
  vN = normalize(aNormal.xyz);
  // x: the water field (below 0.502 is water), y: how bright the water is here, z: haze, w: the snow field
  vWater = vec4(aColor.a, 0.62 + 0.5 * max(dot(up, uLight), 0.0), fog * fog * uFog.z, aNormal.w);
  gl_Position = uMvp * vec4(aPos, 1.0);
}"""

        // Lit per pixel, and what the mesh is too coarse for comes from a block of noise: the mottled
        // meadow, the ragged snow line, the rock of whatever is steep, the roughness of the ground.
        // The shore is the contour of the water field inside the triangles, not their edges: smooth at
        // any zoom. Sand under the shallows, turquoise, then deep blue; a line of foam; slow ripples.
        private const val GROUND_FS = """#version 300 es
precision highp float;
precision mediump sampler3D;
in vec3 vCol;
in vec3 vP;
in vec3 vN;
in vec4 vWater;
uniform sampler3D uNoise;
uniform vec2 uDetail;
uniform mat3 uCloudRot;
uniform float uCloudRad;
uniform vec3 uLight;
uniform float uTime;
uniform float uWave;
out vec4 o;
void main() {
  vec3 up = normalize(vP);
  vec3 n0 = normalize(vN);
  vec4 a = texture(uNoise, vP * 0.31);
  // the finer two only from where they can be told apart
  vec4 b = vec4(0.5);
  vec4 c = vec4(0.5);
  if (uDetail.x > 0.0) b = mix(b, texture(uNoise, vP * 2.3 + 0.37), uDetail.x);
  if (uDetail.y > 0.0) c = mix(c, texture(uNoise, vP * 11.0 + 0.71), uDetail.y);
  float det = (a.r - 0.5) + 0.6 * (b.r - 0.5) + 0.35 * (c.r - 0.5);
  float steep = 1.0 - dot(n0, up);
  float rk = smoothstep(0.15, 0.33, steep + 0.14 * det);
  float strata = 0.5 + 0.5 * sin(length(vP) * 46.0 + det * 7.0);
  vec3 rock = mix(vec3(0.47, 0.45, 0.44), vec3(0.67, 0.64, 0.60), 0.22 * strata + 0.4 * b.g + 0.38 * c.g);
  vec3 land = mix(vCol * (1.0 + 0.34 * det), rock, rk);
  float snow = smoothstep(0.43, 0.57, vWater.w + 0.42 * det - 0.55 * steep);
  snow *= 1.0 - 0.8 * smoothstep(0.3, 0.52, steep + 0.1 * det);
  land = mix(land, vec3(0.95, 0.97, 1.0) * (1.0 + 0.05 * det), snow);
  vec3 n = normalize(n0 + ((b.gba - 0.5) * 0.42 + (c.gba - 0.5) * 0.3) * (1.0 - 0.6 * snow));
  float w = dot(n, uLight);
  float dif = mix(max(w, 0.0), w * 0.5 + 0.5, 0.42);
  vec3 lit = vec3(0.40, 0.45, 0.57) + 0.06 * dot(n, up) + vec3(0.92, 0.87, 0.77) * dif;
  // the shadow of the clouds that drift overhead (their big banks only)
  float cloud = texture(uNoise, uCloudRot * up * (uCloudRad * 0.012)).r * 0.62 + 0.19;
  lit *= 1.0 - 0.27 * smoothstep(0.50, 0.63, cloud);
  vec3 col = mix(land * lit, vec3(0.66, 0.82, 0.98), vWater.z);
  float d = 0.502 - vWater.x;
  if (d < -0.03) { o = vec4(col, 1.0); return; }
  float aa = fwidth(vWater.x) * 0.9 + 0.0004;
  float depth = clamp(d / 0.42, 0.0, 1.0);
  // ripples: each wave bent by another one, so that they never line up into a grid
  float r1 = sin(dot(vP, vec3(31.0, 17.0, 23.0)) + 2.2 * sin(dot(vP, vec3(-9.0, 13.0, 7.0)) + uTime * 0.5) + uTime * 1.1);
  float r2 = sin(dot(vP, vec3(-19.0, 27.0, 14.0)) + 1.8 * sin(dot(vP, vec3(11.0, 5.0, -8.0)) - uTime * 0.4) - uTime * 0.8);
  float lap = 0.006 * sin(uTime * 0.9 + dot(vP, vec3(5.0, 7.0, 3.0))) * uWave;
  float inWater = smoothstep(-aa, aa, d + lap);
  vec3 wc = mix(vec3(0.50, 0.84, 0.84), vec3(0.20, 0.58, 0.84), smoothstep(0.0, 0.22, depth));
  wc = mix(wc, vec3(0.09, 0.36, 0.68), smoothstep(0.2, 0.95, depth));
  wc += (0.03 * (r1 + r2) + 0.07 * pow(max(r1 * r2, 0.0), 5.0)) * uWave;
  float foam = 1.0 - smoothstep(0.0, 0.03 + 3.0 * aa, d + lap);
  wc = mix(wc, vec3(0.97, 0.99, 1.0), foam * 0.6);
  wc = mix(wc * vWater.y, vec3(0.66, 0.82, 0.98), vWater.z);
  o = vec4(mix(col, wc, inWater), 1.0);
}"""

        private const val CLOUD_VS = """#version 300 es
layout(location=0) in vec3 aPos;
uniform mat4 uMvp;
uniform mat3 uRot;
uniform float uRad;
out vec3 vDir;
out vec3 vQ;
void main() {
  vDir = aPos;
  vQ = uRot * aPos * uRad;
  gl_Position = uMvp * vec4(aPos * uRad, 1.0);
}"""

        // Big banks and small puffs from two sizes of the noise; lit from the side of the sun by
        // asking how thick the cloud is a little towards it.
        private const val CLOUD_FS = """#version 300 es
precision highp float;
precision mediump sampler3D;
in vec3 vDir;
in vec3 vQ;
uniform sampler3D uNoise;
uniform mat3 uRot;
uniform vec3 uLight;
uniform vec3 uFocus;
uniform vec2 uHole;
uniform vec2 uCover;
out vec4 o;
float dens(vec3 q) {
  return texture(uNoise, q * 0.012).r * 0.62 + texture(uNoise, q * 0.071 + 0.3).g * 0.38;
}
void main() {
  float d = dens(vQ);
  float a = smoothstep(uCover.x, uCover.x + 0.11, d);
  a *= mix(1.0, smoothstep(uHole.x * 0.55, uHole.x, distance(normalize(vDir), uFocus)), uHole.y);
  if (a < 0.01) discard;
  float dl = dens(vQ + uRot * uLight * 0.8);
  float shade = clamp(0.66 + (d - dl) * 3.2, 0.0, 1.0);
  vec3 col = mix(vec3(0.64, 0.70, 0.83), vec3(1.0), shade);
  o = vec4(col, a * uCover.y);
}"""

        private const val THING_FS = """#version 300 es
precision mediump float;
in vec3 vCol;
out vec4 o;
void main() { o = vec4(vCol, 1.0); }"""

        private const val THING_VS = """#version 300 es
layout(location=0) in vec3 aPos;
layout(location=1) in vec3 aNormal;
layout(location=2) in vec4 aColor;
layout(location=3) in vec4 iPos;
layout(location=4) in vec2 iRot;
layout(location=5) in vec4 iTint;
uniform mat4 uMvp;
uniform vec3 uLight;
uniform float uGrow;
out vec3 vCol;
void main() {
  vec3 up = normalize(iPos.xyz);
  vec3 ref = abs(up.y) > 0.99 ? vec3(1.0, 0.0, 0.0) : vec3(0.0, 1.0, 0.0);
  vec3 east = normalize(cross(ref, up));
  vec3 north = cross(up, east);
  vec3 z = north * iRot.x + east * iRot.y;
  vec3 x = cross(up, z);
  vec3 l = aPos * (iPos.w * uGrow);
  vec3 p = iPos.xyz + x * l.x + up * l.y + z * l.z;
  vec3 n = normalize(x * aNormal.x + up * aNormal.y + z * aNormal.z);
  float dif = max(dot(n, uLight), 0.0);
  vec3 c = mix(aColor.rgb, iTint.rgb, iTint.a);
  vCol = c * (vec3(0.44, 0.48, 0.56) + 0.08 * dot(n, up) + vec3(0.78, 0.74, 0.66) * dif);
  gl_Position = uMvp * vec4(p, 1.0);
}"""

        private const val SKY_VS = """#version 300 es
out vec2 vNdc;
void main() {
  vec2 p = vec2(gl_VertexID == 1 ? 3.0 : -1.0, gl_VertexID == 2 ? 3.0 : -1.0);
  vNdc = p;
  gl_Position = vec4(p, 0.0, 1.0);
}"""

        private const val SKY_FS = """#version 300 es
precision highp float;
in vec2 vNdc;
uniform vec3 uRight;
uniform vec3 uUp;
uniform vec3 uBack;
uniform vec3 uEye;
uniform vec2 uTan;
uniform float uR;
out vec4 o;
void main() {
  vec3 dir = normalize(uRight * (vNdc.x * uTan.x) + uUp * (vNdc.y * uTan.y) - uBack);
  float t = -dot(uEye, dir);
  float el = length(uEye);
  float b = t > 0.0 ? sqrt(max(el * el - t * t, 0.0)) : el - t;
  float x = max(b - uR, 0.0) / uR;
  float halo = exp(-x * 17.0);
  vec3 space = mix(vec3(0.030, 0.055, 0.135), vec3(0.055, 0.095, 0.230), vNdc.y * 0.5 + 0.5);
  vec3 glow = mix(vec3(0.30, 0.58, 0.98), vec3(0.82, 0.93, 1.0), halo * halo);
  vec3 c = mix(space, glow, halo * 0.96);
  vec3 q = floor(dir * 700.0);
  float h = fract(sin(dot(q, vec3(12.9898, 78.233, 37.719))) * 43758.5453);
  c += vec3(step(0.9988, h) * (0.35 + 0.65 * fract(h * 917.0)) * (1.0 - min(1.0, halo * 3.0)));
  o = vec4(c, 1.0);
}"""

        private const val RIBBON_VS = """#version 300 es
layout(location=0) in vec3 aPos;
layout(location=1) in vec3 aSide;
layout(location=2) in float aAlong;
layout(location=3) in vec4 aAttr;
uniform mat4 uMvp;
uniform vec4 uWidth;
out vec3 vCol;
out vec3 vUv;
flat out float vCls;
void main() {
  float cls = aAttr.x;
  float sgn = aAttr.y > 127.0 ? 1.0 : -1.0;
  bool road = cls > 5.5;
  bool lift = cls > 3.5 && cls < 4.5;
  float w = road ? uWidth.z : (lift ? uWidth.y : uWidth.x);
  vec3 up = normalize(aPos);
  vec3 p = aPos + aSide * (sgn * w) + up * (uWidth.w * (road ? 0.55 : (lift ? 0.3 : 1.0)));
  vec3 c = vec3(0.16, 0.47, 0.93);
  if (cls > 0.5) c = vec3(0.90, 0.17, 0.20);
  if (cls > 1.5) c = vec3(0.07, 0.07, 0.09);
  if (cls > 2.5) c = vec3(0.97, 0.62, 0.12);
  if (cls > 3.5) c = vec3(0.17, 0.19, 0.24);
  if (cls > 4.5) c = vec3(0.62, 0.66, 0.74);
  if (cls > 5.5) c = vec3(0.33, 0.35, 0.40);
  vCol = c;
  vUv = vec3(sgn, aAlong, aAttr.z / 255.0);
  vCls = cls;
  gl_Position = uMvp * vec4(p, 1.0);
}"""

        private const val RIBBON_FS = """#version 300 es
precision highp float;
in vec3 vCol;
in vec3 vUv;
flat in float vCls;
uniform float uAnim;
uniform float uAlpha;
out vec4 o;
void main() {
  vec3 c = vCol;
  float x = abs(vUv.x);
  float a = uAlpha * (1.0 - smoothstep(0.78, 1.0, x));
  if (vCls > 5.5) {
    // a road: a soft verge, asphalt, white lines at the sides and a dashed one in the middle
    float px = fwidth(vUv.x);
    float fine = uAnim * (1.0 - smoothstep(0.08, 0.2, px));
    c = mix(c, vec3(0.60, 0.56, 0.47), smoothstep(0.80, 0.90, x));
    float side = smoothstep(0.66, 0.66 + px, x) * (1.0 - smoothstep(0.73, 0.73 + px, x));
    float mid = (1.0 - smoothstep(0.035, 0.035 + px, x)) * step(fract(vUv.y / 0.09), 0.55);
    c = mix(c, vec3(0.96), side * fine);
    c = mix(c, vec3(1.0, 0.86, 0.30), mid * fine);
    a = uAlpha * (1.0 - smoothstep(0.90, 1.0, x));
  }
  o = vec4(c, a);
}"""
    }
}
