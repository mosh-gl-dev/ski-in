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
    /** Reads the relief of the planet (null: it has none). Called once for every surface, off the GL thread. */
    private val readRelief: () -> PlanetRelief? = { null },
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
    /** The way somebody is shown (nav package), drawn over the pistes. Set before the first frame. */
    @Volatile var way: app.skiin.nav.RouteGl? = null
    /** Draw as fast as the screen goes, whatever happens (for measuring). */
    @Volatile var bench = false
    /** To find out what costs what: layers left out of the picture. 1 sky, 2 ground, 4 lines, 8 houses, 16 things, 32 woods, 64 clouds. */
    @Volatile var off = 0
    private val view = PlanetView()
    private var lastNs = 0L
    private var time = 0f
    private var frames = 0
    private var statNs = 0L

    // ------------------------------------------------------------------ prepared off the GL thread

    // (a fine planet is cut into patches of 48 x 48, an older one into four by four)
    private val patchSide = if (planet.n % 48 == 0) 48 else planet.n / 4
    private val per = planet.n / patchSide
    private val patchCount = 10 * per * per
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
    private val streetIdx0 = IntArray(planet.sites.size)
    private val streetIdxN = IntArray(planet.sites.size)
    private var roadIdx0 = 0
    private var roadIdxN = 0

    private class Kind(val name: String, val first: Int, val count: Int, val scaleKm: Float, val base: Int, val starts: IntArray)

    private val kinds = ArrayList<Kind>()
    private val instBuf: ByteBuffer

    private class Fleet(val name: String, val first: Int, val count: Int, val scaleKm: Float, val base: Int, val n: Int) {
        /** Those in sight in this frame: where they begin in the buffer, how many. */
        var at = 0
        var live = 0
    }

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
    private val skierBuf: ByteBuffer = ByteBuffer.allocateDirect((MAX_SKIERS + MAX_CABINS + MAX_RIDERS + MAX_CROWD) * INST_BYTES).order(ByteOrder.nativeOrder())

    /**
     * What rides on one kind of lift: the model, how big, how far apart, how fast, and how it moves
     * (round and round, two cabins to and fro, skiers dragged up the snow, one way down a zip line).
     */
    private class Ride(val model: String, val first: Int, val count: Int, val scaleKm: Float, val gapKm: Float, val speed: Float, val mode: Int)

    private val rides = ArrayList<Ride>()
    private val lineRide: IntArray
    /** Per line: 1, or how much smaller everything on it is at a site in its real size. */
    private val lineMini: FloatArray
    private val rideAt = IntArray(24)
    private val rideN = IntArray(24)
    private val riderBuf: ByteBuffer = ByteBuffer.allocateDirect(MAX_RIDERS * INST_BYTES).order(ByteOrder.nativeOrder())
    private var riderCount = 0
    private val seenSites = IntArray(planet.sites.size)
    private var seenCount = 0

    // a ball round every line, and the pistes and lifts whose ball is in view: only those have people on them
    private val lineBall: FloatArray
    private val lineTrue: BooleanArray
    private val liveRuns: IntArray
    private val liveLifts: IntArray
    /** How many km a pixel is at the nearest end of a line in view. */
    private val lineThere: FloatArray
    private var liveRunN = 0
    private var liveLiftN = 0
    private val roadBall: FloatArray
    private var vboSkier = 0

    /** Someone in a crowd: where the feet are, which way the face is, and a number of their own. */
    private class Guest(val x: Float, val y: Float, val z: Float, val fx: Float, val fy: Float, val fz: Float, val party: Boolean, val seed: Int)

    /** By site; made once from the crowds of the bake. */
    private val guests: Map<Int, List<Guest>> by lazy { makeGuests() }
    private var partyFull = 0f
    private var partyCheck = -1f
    private var crowdsOut = false

    init {
        val side = planet.side
        val v = planet.verts
        val p = FloatArray(3)
        for (r in 0 until 10) for (pj in 0 until per) for (pi in 0 until per) {
            val k = (r * per + pj) * per + pi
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
            ribbonIdxCount += max(0, m - 1) * 6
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
        ribbons(nLines, lineStart, lineIdx) { l, vb, ib, t ->
            ribbon(lp, lineStart[l], planet.lineCnt[l], planet.lineCls[l].toInt(), lineStart[l] * 2, if (planet.lineCls[l].toInt() == CLS_RIVER && planet.lineKind[l].toInt() == 1 || planet.lineKind[l].toInt() == LIFT_TUBE || planet.greenRun(l)) 100 else 255, vb, ib, t)
        }
        vtx = at * 2
        lineBall = balls(lp, lineStart)
        lineTrue = BooleanArray(nLines)
        for (s in planet.sites) if (s.trueScale) for (l in s.line0 until min(nLines, s.line0 + s.lineCount)) lineTrue[l] = true
        liveRuns = IntArray(nLines); liveLifts = IntArray(nLines); lineThere = FloatArray(nLines)
        lineIdx[nLines] = ribbonIdxCount

        // ---- what rides on each lift, by the kind of lift it really is
        lineRide = IntArray(nLines) { -1 }
        lineMini = FloatArray(nLines) { 1f }
        for (site in planet.sites) if (site.trueScale) for (l in site.line0 until min(nLines, site.line0 + site.lineCount)) {
            lineMini[l] = when (planet.lineKind[l].toInt()) {
                LIFT_GONDOLA, LIFT_BIG, LIFT_TRAM, LIFT_DOUBLE -> 0.3f
                else -> 0.38f
            }
        }
        if (models != null) {
            val index = HashMap<String, Int>()
            fun ride(model: String, scale: Float, gap: Float, speed: Float, mode: Int): Int {
                val m = if (models.count.containsKey(model)) model else if (mode == MODE_LOOP && models.count.containsKey("cableCarCabin")) "cableCarCabin" else return -1
                return index.getOrPut(m) {
                    rides.add(Ride(m, models.first.getValue(m), models.count.getValue(m), scale, gap, speed, mode))
                    rides.size - 1
                }
            }
            for (l in 0 until nLines) {
                val cls = planet.lineCls[l].toInt()
                // (a funicular runs on the ground like a carpet, but nobody stands on it)
                if (cls == CLS_CARPET && planet.lineKind[l] < LIFT_RAIL) lineRide[l] = RIDE_CARPET
                if (cls != CLS_LIFT) continue
                val seats = planet.lineSeats[l].toInt() and 0xff
                lineRide[l] = when (planet.lineKind[l].toInt()) {
                    LIFT_BUBBLE -> if (seats >= 8) ride("chair8b", 0.0286f, 0.12f, 0.02f, MODE_LOOP) else if (seats >= 5) ride("chair6b", 0.026f, 0.11f, 0.02f, MODE_LOOP) else ride("chair4b", 0.026f, 0.1f, 0.02f, MODE_LOOP)
                    LIFT_GONDOLA -> ride("gondolaCabin", 0.03f, 0.16f, 0.022f, MODE_LOOP)
                    LIFT_BIG -> ride("cabinBig", 0.046f, 0.42f, 0.026f, MODE_LOOP)
                    LIFT_TRAM -> ride("tramCabin", 0.056f, 0f, 0.04f, MODE_SHUTTLE)
                    LIFT_DOUBLE -> ride("tramDouble", 0.07f, 0f, 0.04f, MODE_SHUTTLE)
                    LIFT_DRAG -> ride("tbarHanger", 0f, 0.085f, 0.011f, MODE_DRAG)
                    LIFT_ZIP -> ride("zipRider", 0.03f, 0.7f, 0.075f, MODE_ZIP)
                    LIFT_CLOSED -> -1                   // it stands still: a cable and pylons, nothing on it
                    else -> if (seats >= 8) ride("chair8", 0.0286f, 0.12f, 0.017f, MODE_LOOP) else if (seats >= 5) ride("chair6", 0.026f, 0.11f, 0.017f, MODE_LOOP)
                    else if (seats in 1..2) ride("chair2", 0.026f, 0.09f, 0.014f, MODE_LOOP) else ride("chair4", 0.026f, 0.1f, 0.016f, MODE_LOOP)
                }
            }
        }
        for (s in planet.sites.indices) {
            val site = planet.sites[s]
            val a = site.line0.coerceIn(0, nLines); val b = (site.line0 + site.lineCount).coerceIn(a, nLines)
            siteIdx0[s] = lineIdx[a]; siteIdxN[s] = lineIdx[b] - lineIdx[a]
        }
        siteOrder = planet.sites.indices.sortedBy { siteIdx0[it] }.toIntArray()
        roadIdx0 = ribbonIdxCount
        roadStart = IntArray(nRoads + 1)
        val roadIdx = IntArray(nRoads + 1)
        roadCum = FloatArray(rp.size / 3)
        at = 0
        for (r in 0 until nRoads) {
            roadStart[r] = at
            roadIdx[r] = ribbonIdxCount
            val m = planet.roadCnt[r]
            ribbonIdxCount += max(0, m - 1) * 6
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
        ribbons(nRoads, roadStart, roadIdx, vtx) { r, vb, ib, t -> ribbon(rp, roadStart[r], planet.roadCnt[r], CLS_ROAD, vtx + roadStart[r] * 2, 255, vb, ib, t) }
        roadBall = balls(rp, roadStart)
        roadIdx[nRoads] = ribbonIdxCount
        // (the streets of the sites come after the roads of the planet)
        val streets = planet.sites.filter { it.roadN > 0 }.minOfOrNull { it.road0 } ?: nRoads
        roadIdxN = roadIdx[streets] - roadIdx0
        for ((s, site) in planet.sites.withIndex()) if (site.roadN > 0) {
            streetIdx0[s] = roadIdx[site.road0]; streetIdxN[s] = roadIdx[site.road0 + site.roadN] - roadIdx[site.road0]
        }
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
            val paint = planet.instanceTints[kind]
            for ((slot, i) in order.withIndex()) {
                starts[patch[i] + 1] = slot + 1
                val o = i * 6
                val rr = planet.radiusKm + rows[o + 3]
                instBuf.putFloat(rows[o] * rr).putFloat(rows[o + 1] * rr).putFloat(rows[o + 2] * rr).putFloat(rows[o + 5])
                instBuf.putFloat(cos(rows[o + 4])).putFloat(kotlin.math.sin(rows[o + 4])).putInt(if (paint != null && i < paint.size) paint[i] else 0)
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
            if (rows[o + 5] < 0.06f) continue           // (a tree of a site in its real size: planted one by one)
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

    /**
     * Makes the ribbons of [n] lines on all the cores of the phone: there are half a million points of streets
     * and pistes. Where each line goes in the buffers is known before: [start] is its first point, [idx] its first index.
     */
    private fun ribbons(n: Int, start: IntArray, idx: IntArray, vtx0: Int = 0, one: (Int, ByteBuffer, ByteBuffer, FloatArray) -> Unit) {
        val next = java.util.concurrent.atomic.AtomicInteger(0)
        val work = {
            val vb = ribbonVerts.duplicate().order(ByteOrder.nativeOrder()); val ib = ribbonIdx.duplicate().order(ByteOrder.nativeOrder())
            val t = FloatArray(3)
            while (true) {
                val a = next.getAndAdd(256)
                if (a >= n) break
                vb.position((vtx0 + start[a] * 2) * RIBBON_BYTES); ib.position(idx[a] * 4)
                for (l in a until min(n, a + 256)) one(l, vb, ib, t)
            }
        }
        val crew = List(3) { Thread(work).also { it.start() } }
        work()
        for (c in crew) c.join()
    }

    /** Adds one polyline as a ribbon. */
    private fun ribbon(pts: FloatArray, first: Int, m: Int, cls: Int, vtx0: Int, wide: Int, ribbonVerts: ByteBuffer, ribbonIdx: ByteBuffer, tA: FloatArray) {
        if (m < 2) {
            // a line of one point draws nothing, but its vertices keep the numbering simple
            for (i in 0 until m * 2) {
                for (a in 0 until 7) ribbonVerts.putFloat(0f)
                ribbonVerts.putInt(0)
            }
            return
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
                ribbonVerts.put(cls.toByte()).put((s * 255).toByte())
                ribbonVerts.put(if (cls != CLS_ROAD) (first * 37 and 0xff).toByte() else if (planet.roadSnow.size > first + i) planet.roadSnow[first + i] else 0)
                ribbonVerts.put(if (cls == CLS_ROAD && planet.roadWide.size > first + i) planet.roadWide[first + i] else wide.toByte())
            }
            if (i < m - 1) {
                val q = vtx0 + i * 2
                ribbonIdx.putInt(q).putInt(q + 1).putInt(q + 2).putInt(q + 1).putInt(q + 3).putInt(q + 2)
            }
        }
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

    private var uGroundTime = 0; private var uGroundWave = 0; private var uGroundNoise = 0; private var uGroundDetail = 0; private var uGroundWood = 0
    private var texNoise = 0
    private var progCloud = 0
    private var vaoCloud = 0
    private var cloudIdx = 0
    private val cloudRot = FloatArray(9)
    private var uGroundMvp = 0; private var uGroundLight = 0; private var uGroundEye = 0; private var uGroundFog = 0
    private var uSkyRight = 0; private var uSkyUp = 0; private var uSkyBack = 0; private var uSkyEye = 0; private var uSkyTan = 0; private var uSkyR = 0
    private var uRibMvp = 0; private var uRibWidth = 0; private var uRibAnim = 0; private var uRibAlpha = 0; private var uRibMin = 0
    private var kmPxNow = 0f
    private val houses = planet.houses?.let { PlanetHouses(it) }
    private val forest = if (models != null && planet.sites.any { it.wood != null }) PlanetForest(planet, models) else null
    private var progTown = 0; private var vaoTown = 0; private var uTownMvp = 0; private var uTownLight = 0; private var uTownEye = 0; private var uTownFade = 0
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
            uGroundDetail = GLES30.glGetUniformLocation(progGround, "uDetail"); uGroundWood = GLES30.glGetUniformLocation(progGround, "uWood")
            texNoise = noiseTexture()
            uGroundPatch = GLES30.glGetUniformLocation(progGround, "uPatch"); uGroundGrid = GLES30.glGetUniformLocation(progGround, "uGrid")
            uGroundRelief = GLES30.glGetUniformLocation(progGround, "uRelief")
            // (until it is read: one texel that says "nothing to add")
            texRelief = reliefTexture(PlanetRelief(1, ByteBuffer.allocateDirect(20).also { for (i in 0 until 20) it.put(i, 127) }))
            Thread {
                freshRelief = try {
                    readRelief()
                } catch (_: Throwable) {
                    null
                }
                if (freshRelief != null) host.requestRender()
            }.start()
            uSkyRight = GLES30.glGetUniformLocation(progSky, "uRight"); uSkyUp = GLES30.glGetUniformLocation(progSky, "uUp")
            uSkyBack = GLES30.glGetUniformLocation(progSky, "uBack"); uSkyEye = GLES30.glGetUniformLocation(progSky, "uEye")
            uSkyTan = GLES30.glGetUniformLocation(progSky, "uTan"); uSkyR = GLES30.glGetUniformLocation(progSky, "uR")
            uRibMvp = GLES30.glGetUniformLocation(progRibbon, "uMvp"); uRibWidth = GLES30.glGetUniformLocation(progRibbon, "uWidth")
            uRibAnim = GLES30.glGetUniformLocation(progRibbon, "uAnim")
            uRibAlpha = GLES30.glGetUniformLocation(progRibbon, "uAlpha"); uRibMin = GLES30.glGetUniformLocation(progRibbon, "uMin")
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
            houses?.onSurfaceCreated(::program)
            forest?.onSurfaceCreated()
            planet.town?.let { t ->
                progTown = program(TOWN_VS, TOWN_FS)
                uTownMvp = GLES30.glGetUniformLocation(progTown, "uMvp"); uTownLight = GLES30.glGetUniformLocation(progTown, "uLight")
                uTownEye = GLES30.glGetUniformLocation(progTown, "uEye"); uTownFade = GLES30.glGetUniformLocation(progTown, "uFade")
                val b = IntArray(2); GLES30.glGenBuffers(2, b, 0)
                val va = IntArray(1); GLES30.glGenVertexArrays(1, va, 0); vaoTown = va[0]
                GLES30.glBindVertexArray(vaoTown)
                t.verts.position(0); t.index.position(0)
                GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, b[0])
                GLES30.glBufferData(GLES30.GL_ARRAY_BUFFER, t.verts.capacity(), t.verts, GLES30.GL_STATIC_DRAW)
                GLES30.glEnableVertexAttribArray(0); GLES30.glVertexAttribPointer(0, 3, GLES30.GL_FLOAT, false, TOWN_BYTES, 0)
                GLES30.glEnableVertexAttribArray(1); GLES30.glVertexAttribPointer(1, 4, GLES30.GL_BYTE, false, TOWN_BYTES, 12)
                GLES30.glEnableVertexAttribArray(2); GLES30.glVertexAttribPointer(2, 4, GLES30.GL_UNSIGNED_BYTE, true, TOWN_BYTES, 16)
                GLES30.glEnableVertexAttribArray(3); GLES30.glVertexAttribPointer(3, 2, GLES30.GL_SHORT, false, TOWN_BYTES, 20)
                GLES30.glBindBuffer(GLES30.GL_ELEMENT_ARRAY_BUFFER, b[1])
                GLES30.glBufferData(GLES30.GL_ELEMENT_ARRAY_BUFFER, t.index.capacity(), t.index, GLES30.GL_STATIC_DRAW)
            }
            GLES30.glBindVertexArray(0)
            way?.onSurfaceCreated()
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
        mark(0)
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
        if (off and 1 == 0) GLES30.glDrawArrays(GLES30.GL_TRIANGLES, 0, 3)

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
        freshRelief?.let {
            freshRelief = null
            GLES30.glDeleteTextures(1, intArrayOf(texRelief), 0)
            texRelief = reliefTexture(it)
        }
        GLES30.glActiveTexture(GLES30.GL_TEXTURE1); GLES30.glBindTexture(GLES30.GL_TEXTURE_2D_ARRAY, texRelief); GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
        GLES30.glUniform1i(uGroundRelief, 1)
        GLES30.glUniform4fv(GLES30.glGetUniformLocation(progGround, "uPale"), 6, planet.pale, 0)
        GLES30.glUniform2f(uGroundGrid, planet.side.toFloat(), reliefSide.toFloat())
        turnClouds()
        GLES30.glUniformMatrix3fv(GLES30.glGetUniformLocation(progGround, "uCloudRot"), 1, false, cloudRot, 0)
        GLES30.glUniform1f(GLES30.glGetUniformLocation(progGround, "uCloudRad"), planet.radiusKm + planet.highestKm + 0.6f)
        GLES30.glUniform2f(uGroundDetail, 1f - smooth(0.02f, 0.032f, kmPx), 1f - smooth(0.0042f, 0.0062f, kmPx))
        GLES30.glUniform1f(uGroundWave, 1f - smooth(0.004f, 0.011f, kmPx))
        GLES30.glUniform1f(uGroundWood, 0.35f + 0.4f * smooth(0.003f, 0.009f, kmPx))
        val spacingPx = planet.radiusKm * 1.107f / planet.n / kmPx
        val lod = if (spacingPx >= 6f) 0 else if (spacingPx >= 3f) 1 else if (spacingPx >= 1.5f || patchSide < 48) 2 else 3
        var patches = 0
        for (k in 0 until patchCount) {
            val dot = patchDir[k * 3] * eyeDir[0] + patchDir[k * 3 + 1] * eyeDir[1] + patchDir[k * 3 + 2] * eyeDir[2]
            val seen = dot >= cos(min(Math.PI.toFloat(), limb + patchAng[k])) &&
                inFrustum(patchSphere[k * 4], patchSphere[k * 4 + 1], patchSphere[k * 4 + 2], patchSphere[k * 4 + 3])
            patchSeen[k] = seen
            if (!seen || off and 2 != 0) continue
            GLES30.glBindVertexArray(vaoPatch[k])
            val o = patchBase[k] % (planet.side * planet.side)
            GLES30.glUniform4f(uGroundPatch, (o % planet.side).toFloat(), (o / planet.side).toFloat(), (patchBase[k] / (planet.side * planet.side)).toFloat(), 0f)
            GLES30.glBindBuffer(GLES30.GL_ELEMENT_ARRAY_BUFFER, ibo[lod])
            GLES30.glDrawElements(GLES30.GL_TRIANGLES, iboCount[lod], GLES30.GL_UNSIGNED_SHORT, 0)
            patches++
        }

        mark(1)
        // ---- roads, pistes, lifts
        GLES30.glDisable(GLES30.GL_CULL_FACE)
        GLES30.glEnable(GLES30.GL_BLEND); GLES30.glBlendFunc(GLES30.GL_SRC_ALPHA, GLES30.GL_ONE_MINUS_SRC_ALPHA)
        GLES30.glDepthMask(false)
        GLES30.glEnable(GLES30.GL_POLYGON_OFFSET_FILL); GLES30.glPolygonOffset(-2f, -6f)
        // how high a ribbon floats over the ground: a pixel or two, so that the ground does not cut it
        val liftKm = max(0.0028f, 1.6f * kmPx)
        kmPxNow = kmPx
        GLES30.glUseProgram(progRibbon)
        GLES30.glUniformMatrix4fv(uRibMvp, 1, false, v.mvp, 0)
        GLES30.glUniform4f(uRibWidth, max(0.017f, 1.25f * kmPx), max(0.0011f, 0.6f * kmPx), ROAD_HALF_KM, liftKm)
        GLES30.glUniform1f(uRibMin, 0.9f * kmPx)
        GLES30.glUniform1f(uRibAnim, 1f - smooth(ANIM_KM_PX * 0.6f, ANIM_KM_PX, kmPx))
        GLES30.glBindVertexArray(vaoRibbon)
        if (off and 4 != 0) GLES30.glColorMask(false, false, false, false)
        val roadAlpha = 1f - smooth(0.04f, 0.062f, kmPx)
        if (roadAlpha > 0.02f && roadIdxN > 0) {
            GLES30.glUniform1f(uRibAlpha, roadAlpha)
            GLES30.glDrawElements(GLES30.GL_TRIANGLES, roadIdxN, GLES30.GL_UNSIGNED_INT, roadIdx0 * 4)
        }
        // which sites are in view; the streets of those lie under their pistes
        seenCount = 0
        for (s in siteOrder) if (siteSeen(s, limb)) seenSites[seenCount++] = s
        findLive(v)
        val streetAlpha = 1f - smooth(0.009f, 0.014f, kmPx)
        if (streetAlpha > 0.02f) {
            GLES30.glUniform1f(uRibAlpha, streetAlpha)
            for (k in 0 until seenCount) if (streetIdxN[seenSites[k]] > 0) GLES30.glDrawElements(GLES30.GL_TRIANGLES, streetIdxN[seenSites[k]], GLES30.GL_UNSIGNED_INT, streetIdx0[seenSites[k]] * 4)
        }
        GLES30.glUniform1f(uRibAlpha, 1f - 0.2f * smooth(0.02f, 0.06f, kmPx))
        var run0 = -1; var runN = 0; var sitesSeen = 0
        for (k in 0 until seenCount) {
            val s = seenSites[k]
            run {
                sitesSeen++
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
        if (off and 4 != 0) GLES30.glColorMask(true, true, true, true)
        way?.draw(v, liftKm, time)

        // ---- the houses of the real places
        val town = planet.town
        if (town != null && vaoTown != 0 && kmPx < TOWN_KM_PX) {
            GLES30.glUseProgram(progTown)
            GLES30.glUniformMatrix4fv(uTownMvp, 1, false, v.mvp, 0)
            GLES30.glUniform3fv(uTownLight, 1, light, 0)
            GLES30.glUniform3fv(uTownEye, 1, v.eye, 0)
            GLES30.glUniform1f(uTownFade, 1f - smooth(0.0022f, 0.0045f, kmPx))
            GLES30.glBindVertexArray(vaoTown)
            for (k in town.first.indices) {
                val x = town.parts[k * 4]; val y = town.parts[k * 4 + 1]; val z = town.parts[k * 4 + 2]; val r = town.parts[k * 4 + 3]
                val l = sqrt(x * x + y * y + z * z)
                if ((x * eyeDir[0] + y * eyeDir[1] + z * eyeDir[2]) / l < cos(min(Math.PI.toFloat(), limb + r / planet.radiusKm)) || !inFrustum(x, y, z, r)) continue
                GLES30.glDrawElements(GLES30.GL_TRIANGLES, town.count[k], GLES30.GL_UNSIGNED_INT, town.first[k] * 4)
            }
        }

        mark(2)
        val housesSeen = if (off and 8 != 0) 0 else houses?.draw(v.mvp, light, eyeDir, limb, planet.radiusKm, kmPx, 1f - smooth(0.0022f, 0.0045f, kmPx), ::inFrustum) ?: 0

        mark(3)
        moveMe(dt, v, liftKm * 0.3f, liftKm + 0.0008f)

        // ---- things that stand, things that drive
        var things = 0; var trees = 0
        if (models != null) {
            GLES30.glUseProgram(progThing)
            GLES30.glUniformMatrix4fv(uThingMvp, 1, false, v.mvp, 0)
            GLES30.glUniform3fv(uThingLight, 1, light, 0)
            GLES30.glBindVertexArray(vaoThing)
            GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, vboInst)
            for (kind in kinds) {
                if (off and 16 != 0) break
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
            mark(4)
            trees = if (off and 32 != 0) 0 else forest?.draw(seenSites, seenCount, eyeDir, v.eye, kmPx / max(0.05f, v.dist), limb, kmPx, time, { GLES30.glUniform1f(uThingGrow, it) }, ::inFrustum) ?: 0
            mark(5)
            if (cars.isNotEmpty() && kmPx < CAR_KM_PX) {
                moveCars(limb, liftKm * 0.55f + 0.0006f, ROAD_HALF_KM * 0.38f)
                GLES30.glBindVertexArray(vaoCar)
                GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, vboCar)
                carBuf.position(0)
                if (carsLive > 0) GLES30.glBufferSubData(GLES30.GL_ARRAY_BUFFER, 0, carsLive * INST_BYTES, carBuf)
                GLES30.glUniform1f(uThingGrow, 1f - smooth(CAR_KM_PX * 0.7f, CAR_KM_PX, kmPx))
                for (f in fleets) things += drawThings(f.first, f.count, f.at, f.live)
            }
            mark(6)
            val skier = models.first["skier"]
            if (kmPx < CABIN_KM_PX && (skier != null || rides.isNotEmpty())) {
                skierBuf.position(0)
                val snowKm = liftKm + 0.0008f
                // skiers first, then the snowboarders (one run of the buffer for each model)
                val boarder = models.first["snowboarder"]
                val nSki = if (skier != null && kmPx < SKIER_KM_PX) moveSkiers(snowKm, if (boarder != null) false else null, 0) else 0
                val nBoard = if (nSki >= 0 && boarder != null && skier != null && kmPx < SKIER_KM_PX) moveSkiers(snowKm, true, nSki) else 0
                val ns = nSki + nBoard
                val nc = moveRides(liftKm * 0.3f, snowKm, skier != null)
                val nr = riderCount
                val guest = models.first["partyGuest"]
                if (nr > 0) {
                    riderBuf.position(0); riderBuf.limit(nr * INST_BYTES)
                    skierBuf.put(riderBuf)
                    riderBuf.limit(riderBuf.capacity())
                }
                val ng = if (guest != null && kmPx < SKIER_KM_PX) moveGuests() else 0
                if (ns + nc + nr + ng > 0) {
                    GLES30.glBindVertexArray(vaoCar)
                    GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, vboSkier)
                    skierBuf.position(0)
                    GLES30.glBufferSubData(GLES30.GL_ARRAY_BUFFER, 0, (ns + nc + nr + ng) * INST_BYTES, skierBuf)
                    if (ns > 0) {
                        GLES30.glUniform1f(uThingGrow, 1f - smooth(SKIER_KM_PX * 0.75f, SKIER_KM_PX, kmPx))
                        if (nSki > 0) things += drawThings(skier!!, models.count.getValue("skier"), 0, nSki)
                        if (nBoard > 0) things += drawThings(boarder!!, models.count.getValue("snowboarder"), nSki, nBoard)
                    }
                    GLES30.glUniform1f(uThingGrow, 1f - smooth(CABIN_KM_PX * 0.75f, CABIN_KM_PX, kmPx))
                    for ((r, ride) in rides.withIndex()) things += drawThings(ride.first, ride.count, ns + rideAt[r], rideN[r])
                    if (nr > 0) things += drawThings(skier!!, models.count.getValue("skier"), ns + nc, nr)
                    if (ng > 0) {
                        GLES30.glUniform1f(uThingGrow, 1f - smooth(SKIER_KM_PX * 0.75f, SKIER_KM_PX, kmPx))
                        things += drawThings(guest!!, models.count.getValue("partyGuest"), ns + nc + nr, ng)
                    }
                }
            }
            mark(7)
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
        if (off and 64 == 0) drawClouds(v, kmPx)
        GLES30.glBindVertexArray(0)

        mark(8)
        host.onFrame(v)
        mark(9)
        if (moving || bench || forest?.waiting == true) host.requestRender() else if (animating) host.requestRenderSoon() else host.requestRenderLater()

        frames++
        if (now - statNs > 1_000_000_000L) {
            statLine = "fps $frames  lod $lod  patches $patches  sites $sitesSeen  things $things  trees $trees  houses $housesSeen  km/px ${"%.4f".format(kmPx)}  d ${"%.1f".format(v.dist)}"
            if (bench) {
                statLine += "\nms " + (1..9).joinToString(" ") { "%.1f".format(spent[it] / 1e6 / max(1, frames)) }
                spent.fill(0L)
            }
            frames = 0; statNs = now
        }
    }

    // (bench only) what the processor spends on: ground, lines, houses, me, things, woods, cars, skiers and lifts, the rest
    private val spent = LongArray(10)
    private var markNs = 0L
    private fun mark(k: Int) {
        if (!bench) return
        val n = System.nanoTime()
        if (k > 0) spent[k] += n - markNs
        markNs = n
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

    private fun siteSeen(s: Int, limb: Float): Boolean {
        val site = planet.sites[s]
        val c = site.centre
        val dot = c[0] * eyeDir[0] + c[1] * eyeDir[1] + c[2] * eyeDir[2]
        val rr = planet.radiusKm + site.topKm * 0.5f
        return siteIdxN[s] > 0 && dot >= cos(min(Math.PI.toFloat(), limb + site.radiusKm / planet.radiusKm)) &&
            inFrustum(c[0] * rr, c[1] * rr, c[2] * rr, site.radiusKm + site.topKm + 1f)
    }

    /** The pistes and the lifts of the sites in view that are in the picture themselves, and near enough to see who is on them. */
    private fun findLive(v: PlanetView) {
        liveRunN = 0; liveLiftN = 0
        if (v.kmPerPx < CABIN_KM_PX) {
            val one = v.kmPerPx / max(0.05f, v.dist)
            for (k in 0 until seenCount) {
                val site = planet.sites[seenSites[k]]
                for (l in site.line0 until min(planet.lineCnt.size, site.line0 + site.lineCount)) {
                    val lift = lineRide[l] != -1
                    if (!lift && planet.lineCls[l] > 3) continue
                    val b = l * 4
                    if (!inFrustum(lineBall[b], lineBall[b + 1], lineBall[b + 2], lineBall[b + 3] + 0.08f)) continue
                    val x = lineBall[b] - v.eye[0]; val y = lineBall[b + 1] - v.eye[1]; val z = lineBall[b + 2] - v.eye[2]
                    val there = one * max(0.05f, sqrt(x * x + y * y + z * z) - lineBall[b + 3])
                    lineThere[l] = there
                    // (a line so far away that nobody on it would be two pixels tall is empty)
                    val tall = if (lineTrue[l]) SKIER_KM * 0.36f else SKIER_KM
                    if (lift) {
                        if (rides.getOrNull(lineRide[l])?.let { it.mode == MODE_DRAG } != true && lineRide[l] != RIDE_CARPET || tall > 1.2f * there) liveLifts[liveLiftN++] = l
                    } else if (tall > 1.6f * there) liveRuns[liveRunN++] = l
                }
            }
        }
    }

    /** The ball round each of the polylines of [pts] (they begin at [start]): x, y, z, radius. */
    private fun balls(pts: FloatArray, start: IntArray): FloatArray {
        val out = FloatArray((start.size - 1) * 4)
        for (l in 0 until start.size - 1) {
            for (a in 0..2) {
                var lo = Float.MAX_VALUE; var hi = -Float.MAX_VALUE
                for (i in start[l] until start[l + 1]) {
                    val q = pts[i * 3 + a]; if (q < lo) lo = q; if (q > hi) hi = q
                }
                if (lo <= hi) out[l * 4 + a] = (lo + hi) / 2f
            }
            var far = 0f
            for (i in start[l] until start[l + 1]) {
                val x = pts[i * 3] - out[l * 4]; val y = pts[i * 3 + 1] - out[l * 4 + 1]; val z = pts[i * 3 + 2] - out[l * 4 + 2]
                far = max(far, x * x + y * y + z * z)
            }
            out[l * 4 + 3] = sqrt(far)
        }
        return out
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
     * People on the pistes of the sites in view: about one to every 900 m, each of its own kind -
     * a fast one going straight down, a slow one in wide turns, or something in between - and
     * about a third of them on a snowboard. They exist only while they are drawn.
     * One call writes one model: the skiers ([board] false), the snowboarders (true), or everybody
     * (null, when there is no snowboarder to draw). [already] = how many were written before.
     */
    private fun moveSkiers(liftKm: Float, board: Boolean?, already: Int): Int {
        val lp = planet.linePts
        var n = 0
        for (q in 0 until liveRunN) {
            val l = liveRuns[q]
            val p0 = lineStart[l]; val m = lineStart[l + 1] - p0
            if (m < 2) continue
            val len = lineCum[p0 + m - 1]
            if (len < 0.2f) continue
            // downhill is from the higher end to the lower one
            val a0 = p0 * 3; val a1 = (p0 + m - 1) * 3
            val down = if (lp[a0] * lp[a0] + lp[a0 + 1] * lp[a0 + 1] + lp[a0 + 2] * lp[a0 + 2] >=
                lp[a1] * lp[a1] + lp[a1 + 1] * lp[a1 + 1] + lp[a1 + 2] * lp[a1 + 2]) 1f else -1f
            // a short piste is empty half of the time
            if (len < 0.45f && (l * 40503 ushr 3) and 1 == 0) continue
            val count = if (lineTrue[l]) (len / 0.3f + 0.5f).toInt().coerceIn(1, 9) else (len / 0.9f + 0.5f).toInt().coerceIn(1, 4)
            for (j in 0 until count) {
                if (already + n >= MAX_SKIERS) return n
                val h = ((l * 7919 + j * 104729) * 2654435761L.toInt()) ushr 8
                val h2 = ((l * 31337 + j * 7717 + 11) * 2246822519L.toInt()) ushr 8
                if (board != null && (((h2 shr 8) and 0xff) < BOARD_SHARE) != board) continue
                val r1 = (h and 0xfff) / 4096f; val r2 = ((h shr 12) and 0xfff) / 4096f
                // the kind of skier: speed (km a second), half width of the turns (km), their pace
                val kind = h2 and 0xff
                val speed: Float; val swing: Float; val pace: Float
                if (kind < 64) {            // fast, straight down
                    speed = 0.036f + 0.014f * r2; swing = 0.0012f; pace = 1.1f
                } else if (kind < 154) {    // slow, wide turns from edge to edge
                    speed = 0.007f + 0.004f * r2; swing = 0.013f; pace = 0.55f + 0.25f * r2
                } else {                    // in between
                    speed = 0.016f + 0.012f * r2; swing = 0.007f; pace = 1.5f + r2
                }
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
                val ph = time * pace + r1 * 40f
                val sw = kotlin.math.sin(ph) * swing; val turn = cos(ph) * min(1.1f, 0.8f * swing * pace / speed)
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
                skierBuf.putFloat(px).putFloat(py).putFloat(pz).putFloat(if (lineTrue[l]) SKIER_KM * 0.36f else SKIER_KM)
                skierBuf.putFloat(c).putFloat(sn).putInt(TINTS[(h ushr 3) % TINTS.size])
                n++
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

    private val at = FloatArray(6)

    /** The point [s] km along a line and the direction of the line there, into [at]. */
    private fun lineAt(p0: Int, m: Int, s: Float) {
        val lp = planet.linePts
        var lo = 0; var hi = m - 1
        while (hi - lo > 1) {
            val mid = (lo + hi) ushr 1
            if (lineCum[p0 + mid] <= s) lo = mid else hi = mid
        }
        val a = (p0 + lo) * 3; val b = (p0 + hi) * 3
        val t = ((s - lineCum[p0 + lo]) / max(1e-5f, lineCum[p0 + hi] - lineCum[p0 + lo])).coerceIn(0f, 1f)
        at[0] = lp[a] + (lp[b] - lp[a]) * t; at[1] = lp[a + 1] + (lp[b + 1] - lp[a + 1]) * t; at[2] = lp[a + 2] + (lp[b + 2] - lp[a + 2]) * t
        var dx = lp[b] - lp[a]; var dy = lp[b + 1] - lp[a + 1]; var dz = lp[b + 2] - lp[a + 2]
        val dl = max(1e-6f, sqrt(dx * dx + dy * dy + dz * dz)); dx /= dl; dy /= dl; dz /= dl
        at[3] = dx; at[4] = dy; at[5] = dz
    }

    /** Something hanging from the cable at [at]: [side] of the line, going [way] along it. False when out of sight. */
    private fun hang(scale: Float, cableKm: Float, side: Float, way: Float, tint: Int): Boolean {
        var px = at[0]; var py = at[1]; var pz = at[2]
        if (!inFrustum(px, py, pz, 0.08f)) return false
        val pl = sqrt(px * px + py * py + pz * pz)
        val ux = px / pl; val uy = py / pl; val uz = pz / pl
        val dx = at[3]; val dy = at[4]; val dz = at[5]
        val sx = dy * uz - dz * uy; val sy = dz * ux - dx * uz; val sz = dx * uy - dy * ux
        val drop = cableKm - scale
        px += ux * drop + sx * side; py += uy * drop + sy * side; pz += uz * drop + sz * side
        putInst(skierBuf, px, py, pz, scale, dx * way, dy * way, dz * way, tint)
        return true
    }

    /** The lift ride of this phone, null when it is not on one. Any thread. */
    @Volatile var ride: MeRide? = null
    private var rideLine = -1
    private var rideWay = 1f
    private var rideS = 0f
    private var rideSize = 0f

    /**
     * Where the cabin of this phone is in this frame: from its last fix on at the speed of the lift, so
     * that it glides instead of jumping from fix to fix. [moveRides] then lets the whole lift run
     * in step with it, and the names over the planet get its place with the view of the frame.
     */
    private fun moveMe(dt: Float, v: PlanetView, cableKm: Float, snowKm: Float) {
        val r = ride
        v.riding = false
        if (r == null || r.line !in planet.lineCnt.indices || planet.lineCnt[r.line] < 2) {
            rideLine = -1
            return
        }
        val p0 = lineStart[r.line]; val m = lineStart[r.line + 1] - p0
        val len = lineCum[p0 + m - 1]
        val seg = r.seg.coerceIn(0, m - 2)
        val ahead = ((System.currentTimeMillis() - r.timeMs) / 1000f).coerceIn(0f, AHEAD_S)
        val end = min(0.015f, len * 0.1f)
        val want = (lineCum[p0 + seg] + (lineCum[p0 + seg + 1] - lineCum[p0 + seg]) * r.part + r.way * r.speedKmS * ahead).coerceIn(end, len - end)
        if (rideLine != r.line || kotlin.math.abs(want - rideS) > 0.25f) rideS = want
        else {
            rideS += r.way * r.speedKmS * dt
            rideS += (want - rideS) * min(1f, dt * 0.7f)
        }
        rideS = rideS.coerceIn(end, len - end)
        rideLine = r.line; rideWay = r.way.toFloat()

        val kind = rides.getOrNull(lineRide[r.line])
        val drag = kind?.mode == MODE_DRAG
        val size = (kind?.scaleKm ?: 0f) * lineMini[r.line]
        lineAt(p0, m, rideS)
        val pl = sqrt(at[0] * at[0] + at[1] * at[1] + at[2] * at[2])
        val ux = at[0] / pl; val uy = at[1] / pl; val uz = at[2] / pl
        // a little bigger than its neighbours while it would be only a few pixels, but never so big
        // that it touches the snow where the cable hangs low
        val side = if (kind == null || drag) 0f else rideWay * (if (kind.mode == MODE_SHUTTLE) 0.36f * size else 0.32f * size + 0.002f * lineMini[r.line])
        val qx = at[0] + (at[4] * uz - at[5] * uy) * side; val qy = at[1] + (at[5] * ux - at[3] * uz) * side; val qz = at[2] + (at[3] * uy - at[4] * ux) * side
        val ql = sqrt(qx * qx + qy * qy + qz * qz)
        val room = ql + cableKm - planet.radiusKm - planet.heightKm(qx / ql, qy / ql, qz / ql) - 0.0005f
        rideSize = min(max(size, min(size * 1.8f, v.width * 0.035f * v.kmPerPx)), max(room, size * 0.5f))
        if (drag) {
            // pulled over the snow: there one really stands on it
            val rr = planet.radiusKm + planet.heightKm(ux, uy, uz) + snowKm + 0.004f
            v.cabin[0] = ux * rr; v.cabin[1] = uy * rr; v.cabin[2] = uz * rr
        } else {
            val drop = cableKm - rideSize * 0.5f
            v.cabin[0] = qx + ux * drop; v.cabin[1] = qy + uy * drop; v.cabin[2] = qz + uz * drop
        }
        v.cabinPx = if (v.kmPerPx < CABIN_KM_PX) rideSize / v.kmPerPx else 0f
        v.riding = true
    }

    /** Someone standing on the snow under [at] (a skier on a drag lift, on a carpet), looking [way] along the line. */
    private fun rider(snowKm: Float, way: Float, back: Float, seed: Int, mini: Float, me: Boolean = false) {
        if (riderCount >= MAX_RIDERS) return
        val pl = sqrt(at[0] * at[0] + at[1] * at[1] + at[2] * at[2])
        val ux = at[0] / pl; val uy = at[1] / pl; val uz = at[2] / pl
        val rr = planet.radiusKm + planet.heightKm(ux, uy, uz) + snowKm
        riderBuf.position(riderCount * INST_BYTES)
        putInst(riderBuf, ux * rr - at[3] * way * back, uy * rr - at[4] * way * back, uz * rr - at[5] * way * back, if (mini < 1f) RIDER_KM * 0.22f else RIDER_KM,
            at[3] * way, at[4] * way, at[5] * way, if (me) ME_TINT else TINTS[(seed and 0x7fffffff) % TINTS.size])
        riderCount++
    }

    private fun makeGuests(): Map<Int, List<Guest>> {
        val out = HashMap<Int, List<Guest>>()
        for ((i, site) in planet.sites.withIndex()) {
            if (site.crowds.isEmpty()) continue
            val l = ArrayList<Guest>()
            for ((ci, c) in site.crowds.withIndex()) {
                val u = c.p; val f = c.face
                val sx = f[1] * u[2] - f[2] * u[1]; val sy = f[2] * u[0] - f[0] * u[2]; val sz = f[0] * u[1] - f[1] * u[0]
                val rnd = java.util.Random(i * 1009L + ci * 31L)
                for (k in 0 until c.n) {
                    // a sunflower: even all over the ellipse, with no rows; a little off it, so that it is people
                    val r = sqrt((k + 0.5f) / c.n); val a = k * 2.3999632f
                    val w = (r * cos(a) + (rnd.nextFloat() - 0.5f) * 0.09f) * c.wKm
                    val d = (r * kotlin.math.sin(a) + (rnd.nextFloat() - 0.5f) * 0.09f) * c.dKm
                    val rad = planet.radiusKm
                    var x = u[0] + (sx * w + f[0] * d) / rad; var y = u[1] + (sy * w + f[1] * d) / rad; var z = u[2] + (sz * w + f[2] * d) / rad
                    val q = sqrt(x * x + y * y + z * z); x /= q; y /= q; z /= q
                    val h = rad + planet.heightKm(x, y, z) + 0.0012f
                    // at a party most look at the music; elsewhere people stand and talk
                    val t = (rnd.nextFloat() - 0.5f) * if (c.party) 1.2f else 5f
                    val ct = cos(t); val st = kotlin.math.sin(t)
                    l.add(Guest(x * h, y * h, z * h, f[0] * ct + sx * st, f[1] * ct + sy * st, f[2] * ct + sz * st, c.party, rnd.nextInt() and 0xffffff))
                }
            }
            out[i] = l
        }
        return out
    }

    /**
     * The crowds of the sites in view, to the end of [skierBuf]. A party goes by the clock of the
     * phone: a few people standing about, filling from 13:00, full and jumping from 14:30, and the
     * music stops at 16:00 as it does there (docs/SOURCES.md).
     * (`adb shell setprop log.tag.SkiInParty DEBUG` = it is three o'clock.)
     */
    private fun moveGuests(): Int {
        if (partyCheck < 0f || kotlin.math.abs(time - partyCheck) > 20f) {
            partyCheck = time
            val c = java.util.Calendar.getInstance()
            val hour = if (Log.isLoggable("SkiInParty", Log.DEBUG)) 15f else c.get(java.util.Calendar.HOUR_OF_DAY) + c.get(java.util.Calendar.MINUTE) / 60f
            partyFull = smooth(13f, 14.5f, hour) * (1f - smooth(16f, 16.5f, hour))
            crowdsOut = hour in 8.5f..16.5f
        }
        var n = 0
        for (q in 0 until seenCount) {
            val l = guests[seenSites[q]] ?: continue
            for (g in l) {
                if (n >= MAX_CROWD) return n
                val own = (g.seed and 0xff) / 255f
                if (g.party) {
                    if (own > 0.3f + 0.7f * partyFull) continue
                } else if (!crowdsOut && own > 0.3f) continue
                if (!inFrustum(g.x, g.y, g.z, 0.05f)) continue
                val r = planet.radiusKm
                // the whole crowd is on one beat (about 126 a minute), each a little late in their own way
                val beat = time * 6.6f + ((g.seed shr 8) and 0xff) / 255f * 0.9f
                val jump = if (g.party) kotlin.math.abs(kotlin.math.sin(beat)) * partyFull * (0.0004f + 0.0010f * own) else 0f
                val turn = kotlin.math.sin(beat * (if (g.party) 0.5f else 0.12f) + own * 6f) * (if (g.party) 0.35f else 0.25f)
                val k = 1f + jump / r
                val ux = g.x / r; val uy = g.y / r; val uz = g.z / r
                putInst(skierBuf, g.x * k, g.y * k, g.z * k, GUEST_KM * (0.92f + 0.16f * own),
                    g.fx + (g.fy * uz - g.fz * uy) * turn, g.fy + (g.fz * ux - g.fx * uz) * turn, g.fz + (g.fx * uy - g.fy * ux) * turn,
                    TINTS[(g.seed ushr 16) % TINTS.size] or (0xff shl 24))
                n++
            }
        }
        return n
    }

    /**
     * Everything that rides the lifts of the sites in view, each lift by its own kind: chairs of
     * the right width with or without a bubble, small and big cabins, the two cabins of a tramway
     * going to and fro, skiers pulled up a drag lift, people on a carpet. A lift whose colour is
     * known paints its cabins. Written after the skiers in the same buffer, one run per model;
     * those who stand on the snow go to [riderBuf].
     */
    private fun moveRides(cableKm: Float, snowKm: Float, people: Boolean): Int {
        val lp = planet.linePts
        var n = 0
        riderCount = 0
        for ((r, ride) in rides.withIndex()) {
            rideAt[r] = n
            for (q in 0 until liveLiftN) {
                val l = liveLifts[q]
                if (lineRide[l] != r) continue
                val p0 = lineStart[l]; val m = lineStart[l + 1] - p0
                if (m < 2) continue
                val len = lineCum[p0 + m - 1]
                if (len < 0.06f) continue
                val tint = planet.lineTint[l]
                val mini = lineMini[l]
                val size = ride.scaleKm * mini
                val mine = l == rideLine         // the lift of this phone runs in step with it
                if (mini < 1f && ride.mode != MODE_DRAG && size < 2f * max(lineThere[l], kmPxNow * 0.5f)) continue
                val a0 = p0 * 3; val a1 = (p0 + m - 1) * 3
                val uphill = if (lp[a0] * lp[a0] + lp[a0 + 1] * lp[a0 + 1] + lp[a0 + 2] * lp[a0 + 2] <=
                    lp[a1] * lp[a1] + lp[a1 + 1] * lp[a1 + 1] + lp[a1 + 2] * lp[a1 + 2]) 1f else -1f
                when (ride.mode) {
                    MODE_LOOP -> {
                        val count = (len / (ride.gapKm * (if (mini < 1f) 0.62f else 1f)) + 0.5f).toInt().coerceIn(1, if (mini < 1f) 64 else 40)
                        val off = 0.32f * size + 0.002f * mini
                        for (j in 0 until count * 2) {
                            if (n >= MAX_CABINS) break
                            val way = if (j < count) 1f else -1f
                            var s = (j % count).toFloat() / count + way * ride.speed * (if (mini < 1f) 0.5f else 1f) * time / len + (l % 7) * 0.13f
                            if (mine) s = (if (way == rideWay) rideS else -rideS) / len + (j % count).toFloat() / count
                            s = (s - kotlin.math.floor(s)) * len
                            lineAt(p0, m, s)
                            val me = mine && way == rideWay && j % count == 0
                            if (hang(if (me) rideSize else size, cableKm, way * off, way, if (me) ME_TINT else tint)) n++
                        }
                    }
                    MODE_SHUTTLE -> {
                        // two cabins: when one is at the top the other is at the bottom; both wait a little
                        val period = len / ride.speed + 7f
                        var ph = time / period + (l % 5) * 0.37f
                        ph = (ph * 0.5f - kotlin.math.floor(ph * 0.5f)) * 2f
                        val going = if (mine) rideWay else if (ph < 1f) 1f else -1f
                        var f = ((if (ph < 1f) ph else 2f - ph) * 1.16f - 0.08f).coerceIn(0f, 1f)
                        f = if (mine) rideS / len else f * f * (3f - 2f * f)
                        for (cab in 0..1) {
                            if (n >= MAX_CABINS) break
                            lineAt(p0, m, (if (cab == 0) f else 1f - f) * len)
                            val me = mine && cab == 0
                            val side = (if (cab == 0) 1f else -1f) * 0.36f * size * (if (mine) rideWay else 1f)
                            if (hang(if (me) rideSize else size, cableKm, side, if (cab == 0) going else -going, if (me) ME_TINT else tint)) n++
                        }
                    }
                    MODE_DRAG -> {
                        val count = (len / ride.gapKm + 0.5f).toInt().coerceIn(1, 30)
                        for (j in 0 until count) {
                            if (n >= MAX_CABINS) break
                            var s = j.toFloat() / count + ride.speed * time / len + (l % 7) * 0.13f
                            s = (s - kotlin.math.floor(s)) * len
                            if (uphill < 0f) s = len - s
                            if (mine) {
                                s = rideS / len + j.toFloat() / count
                                s = (s - kotlin.math.floor(s)) * len
                            }
                            val me = mine && j == 0
                            lineAt(p0, m, s)
                            if (!inFrustum(at[0], at[1], at[2], 0.06f)) continue
                            val pl = sqrt(at[0] * at[0] + at[1] * at[1] + at[2] * at[2])
                            val ux = at[0] / pl; val uy = at[1] / pl; val uz = at[2] / pl
                            val ground = planet.radiusKm + planet.heightKm(ux, uy, uz) + snowKm
                            val tall = pl + cableKm - ground
                            if (tall < 0.002f) continue
                            putInst(skierBuf, ux * ground, uy * ground, uz * ground, tall, at[3] * uphill, at[4] * uphill, at[5] * uphill, if (me) ME_TINT else 0)
                            n++
                            // not every bar has someone on it
                            if (people && (me || ((l * 31 + j * 17) % 5) != 0)) rider(snowKm, uphill, 0.2f * tall, l * 131 + j * 7, mini, me)
                        }
                    }
                    else -> {
                        // a zip line: one way, down, fast
                        val count = (len / ride.gapKm + 0.5f).toInt().coerceIn(1, 4)
                        for (j in 0 until count) {
                            if (n >= MAX_CABINS) break
                            var s = j.toFloat() / count + ride.speed * time / len + (l % 7) * 0.13f
                            s = (s - kotlin.math.floor(s)) * len
                            if (uphill > 0f) s = len - s
                            lineAt(p0, m, s)
                            if (hang(size, cableKm, 0f, -uphill, tint)) n++
                        }
                    }
                }
            }
            rideN[r] = n - rideAt[r]
        }
        // the carpets: people standing on the belt, slowly up
        if (people) for (q in 0 until liveLiftN) {
            val l = liveLifts[q]
            if (lineRide[l] != RIDE_CARPET) continue
            val p0 = lineStart[l]; val m = lineStart[l + 1] - p0
            if (m < 2) continue
            val len = lineCum[p0 + m - 1]
            if (len < 0.02f) continue
            val a0 = p0 * 3; val a1 = (p0 + m - 1) * 3
            val uphill = if (lp[a0] * lp[a0] + lp[a0 + 1] * lp[a0 + 1] + lp[a0 + 2] * lp[a0 + 2] <=
                lp[a1] * lp[a1] + lp[a1 + 1] * lp[a1 + 1] + lp[a1 + 2] * lp[a1 + 2]) 1f else -1f
            val count = (len / 0.045f + 0.5f).toInt().coerceIn(1, 12)
            for (j in 0 until count) {
                var s = j.toFloat() / count + 0.006f * time / len
                s = (s - kotlin.math.floor(s)) * len
                if (uphill < 0f) s = len - s
                lineAt(p0, m, s)
                if (inFrustum(at[0], at[1], at[2], 0.06f)) rider(snowKm, uphill, 0f, l * 53 + j * 11, lineMini[l])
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

    private var carsLive = 0

    /** Every vehicle in sight to its place on its road (they loop along it), right side of the road. */
    private fun moveCars(limb: Float, liftKm: Float, sideKm: Float) {
        carBuf.position(0)
        val horizon = cos(min(Math.PI.toFloat(), limb))
        carsLive = 0
        for (f in fleets) {
            f.at = carsLive
            for (i in f.base until f.base + f.n) if (moveCar(f, cars[i], horizon, liftKm, sideKm)) carsLive++
            f.live = carsLive - f.at
        }
    }

    private fun moveCar(f: Fleet, c: PlanetVehicle, horizon: Float, liftKm: Float, sideKm: Float): Boolean {
        val rp = planet.roadPts
        val ball = c.road * 4
        if (!inFrustum(roadBall[ball], roadBall[ball + 1], roadBall[ball + 2], roadBall[ball + 3] + 0.1f)) return false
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
        if (ux * eyeDir[0] + uy * eyeDir[1] + uz * eyeDir[2] < horizon || !inFrustum(px, py, pz, 0.1f)) return false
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
        val wide = if (planet.roadWide.size > r0 + lo) (planet.roadWide[r0 + lo].toInt() and 0xff) / 255f else 1f
        val side = sideKm * wide
        px += ux * liftKm + sx * side; py += uy * liftKm + sy * side; pz += uz * liftKm + sz * side
        carBuf.putFloat(px).putFloat(py).putFloat(pz).putFloat(f.scaleKm * (0.05f + 0.95f * wide))
        carBuf.putFloat(dx * nx + dy * ny + dz * nz).putFloat(dx * ex + dy * ey + dz * ez)
        val tint = if (c.kind == "car" || c.kind == "motorcycle") TINTS[c.tint % TINTS.size] else 0
        carBuf.putInt(tint)
        return true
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

    @Volatile private var freshRelief: PlanetRelief? = null
    private var texRelief = 0
    private var reliefSide = 1
    private var uGroundPatch = 0; private var uGroundGrid = 0; private var uGroundRelief = 0

    private fun reliefTexture(r: PlanetRelief): Int {
        val id = IntArray(1)
        GLES30.glGenTextures(1, id, 0)
        GLES30.glActiveTexture(GLES30.GL_TEXTURE1)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D_ARRAY, id[0])
        GLES30.glPixelStorei(GLES30.GL_UNPACK_ALIGNMENT, 1)
        r.slopes.position(0)
        GLES30.glTexImage3D(GLES30.GL_TEXTURE_2D_ARRAY, 0, GLES30.GL_RG8, r.side, r.side, 10, 0, GLES30.GL_RG, GLES30.GL_UNSIGNED_BYTE, r.slopes)
        GLES30.glPixelStorei(GLES30.GL_UNPACK_ALIGNMENT, 4)
        GLES30.glGenerateMipmap(GLES30.GL_TEXTURE_2D_ARRAY)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D_ARRAY, GLES30.GL_TEXTURE_MIN_FILTER, GLES30.GL_LINEAR_MIPMAP_LINEAR)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D_ARRAY, GLES30.GL_TEXTURE_MAG_FILTER, GLES30.GL_LINEAR)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D_ARRAY, GLES30.GL_TEXTURE_WRAP_S, GLES30.GL_CLAMP_TO_EDGE)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D_ARRAY, GLES30.GL_TEXTURE_WRAP_T, GLES30.GL_CLAMP_TO_EDGE)
        GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
        reliefSide = r.side
        return id[0]
    }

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
        private const val LODS = 4
        private const val RIBBON_BYTES = 32
        private const val INST_BYTES = 28
        const val CLS_LIFT = 4
        private const val CLS_ROAD = 6
        private const val CLS_CARPET = 7
        private const val CLS_RIVER = 8
        // the kinds of lift, as tools/site_reality.py writes them
        private const val LIFT_BUBBLE = 2
        const val LIFT_GONDOLA = 3
        const val LIFT_BIG = 4
        const val LIFT_TRAM = 5
        const val LIFT_DOUBLE = 6
        private const val LIFT_DRAG = 7
        const val LIFT_ZIP = 9
        const val LIFT_CLOSED = 10
        /** A funicular: on the ground, and inside the mountain (drawn as a dashed line over it). */
        const val LIFT_RAIL = 11
        const val LIFT_TUBE = 12
        private const val MODE_LOOP = 0
        private const val MODE_SHUTTLE = 1
        private const val MODE_DRAG = 2
        private const val MODE_ZIP = 3
        private const val RIDE_CARPET = -2
        private const val MAX_RIDERS = 400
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
        private const val SKIER_KM_PX = 0.0075f
        private const val SKIER_KM = 0.017f
        /** Someone on a drag lift or a carpet: sized to the lift, not to the skiers on the piste. */
        private const val RIDER_KM = 0.029f
        /** How many of 256 people on the pistes ride a snowboard. */
        private const val BOARD_SHARE = 80
        private const val MAX_SKIERS = 1500
        private const val MAX_CABINS = 3000
        /** The paint of the cabin this phone is in: the blue of its marker, all of it. */
        private const val ME_TINT = 0xFF_FF_88_1E.toInt()
        /** Without a new fix the cabin goes on at its pace for this long, then it waits. */
        private const val AHEAD_S = 90f
        private const val MAX_CROWD = 600
        private const val TOWN_BYTES = 24
        /** Beyond this many km to a pixel a village is a few dots. */
        private const val TOWN_KM_PX = 0.02f
        private const val GUEST_KM = 0.0055f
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
uniform vec4 uPatch;
uniform vec2 uGrid;
uniform vec4 uPale[6];
out vec3 vCol;
out vec3 vP;
out vec3 vN;
out vec4 vWater;
out vec3 vUv;
out float vPale;
void main() {
  // where this corner lies in the picture of the relief: column and row of the grid of its rhombus
  // (uPatch: first column, first row, rhombus; uGrid: corners in a row, texels in a row)
  int side = int(uGrid.x);
  vec2 ij = uPatch.xy + vec2(float(gl_VertexID % side), float(gl_VertexID / side));
  vUv = vec3((ij / (uGrid.x - 1.0) * (uGrid.y - 1.0) + 0.5) / uGrid.y, uPatch.z);
  vec3 up = normalize(aPos);
  vPale = 0.0;
  for (int i = 0; i < 6; i++) vPale = max(vPale, smoothstep(uPale[i].w, uPale[i].w + 0.02 * (1.0 - uPale[i].w) + 1e-5, dot(up, uPale[i].xyz)));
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
precision mediump sampler2DArray;
in vec3 vCol;
in vec3 vP;
in vec3 vN;
in vec4 vWater;
in vec3 vUv;
in float vPale;
uniform sampler3D uNoise;
uniform sampler2DArray uRelief;
uniform vec2 uDetail;
uniform mat3 uCloudRot;
uniform float uCloudRad;
uniform vec3 uLight;
uniform float uTime;
uniform float uWave;
uniform float uWood;
out vec4 o;
void main() {
  vec3 up = normalize(vP);
  vec3 n0 = normalize(vN);
  // the slopes of the real mountain that are finer than the mesh (tools/relief.py)
  vec2 g = (texture(uRelief, vUv).rg - 127.0 / 255.0) * (255.0 / 80.0);
  vec3 north = normalize(vec3(0.0, 1.0, 0.0) - up.y * up);
  n0 = normalize(n0 - (cross(north, up) * g.x + north * g.y) * max(dot(n0, up), 0.3));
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
  // (dolomite: the pale mountains, in bands of cream and rose)
  rock *= mix(vec3(1.0), mix(vec3(1.22, 1.08, 0.95), vec3(1.30, 1.22, 1.10), strata), vPale);
  vec3 land = mix(vCol * (1.0 + 0.34 * det), rock, rk);
  float snow = smoothstep(0.43, 0.57, vWater.w + 0.42 * det - 0.55 * steep);
  snow *= 1.0 - 0.86 * smoothstep(0.22, 0.42, steep + 0.1 * det);
  // a wood stands dark over its snow: from near its trees do that, from afar its colour
  snow *= 1.0 - uWood * smoothstep(0.40, 0.27, vCol.r + 0.16 * det);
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
  // (the fourth colour byte of a vertex: how much of the instance's paint it takes)
  vec3 c = mix(aColor.rgb, iTint.rgb, iTint.a * aColor.a);
  vCol = c * (vec3(0.44, 0.48, 0.56) + 0.08 * dot(n, up) + vec3(0.78, 0.74, 0.66) * dif);
  gl_Position = uMvp * vec4(p, 1.0);
}"""

        private const val TOWN_VS = """#version 300 es
layout(location=0) in vec3 aPos;
layout(location=1) in vec4 aNormal;
layout(location=2) in vec4 aColor;
layout(location=3) in vec2 aWall;
uniform mat4 uMvp;
uniform vec3 uLight;
out vec3 vCol;
out vec3 vLit;
out vec2 vWall;
flat out vec2 vStyle;
void main() {
  vec3 n = normalize(aNormal.xyz);
  vec3 up = normalize(aPos);
  float dif = max(dot(n, uLight), 0.0);
  // (a wall in the shade is lit by the snow around it: warm and bright, only the roofs turn blue)
  float roof = smoothstep(0.2, 0.5, abs(dot(n, up)));
  vLit = mix(vec3(0.66, 0.63, 0.60), vec3(0.46, 0.50, 0.58), roof) + 0.08 * dot(n, up) + mix(vec3(0.56, 0.52, 0.45), vec3(0.74, 0.70, 0.62), roof) * dif;
  vCol = aColor.rgb;
  vWall = aWall / 20.0;
  vStyle = vec2(aNormal.w, aColor.a * 255.0);
  gl_Position = uMvp * vec4(aPos, 1.0);
}"""

        // a wall in metres: floors of 3 m, windows 2.8 m apart, the wooden balconies of the valley
        const val TOWN_FS = """#version 300 es
precision highp float;
in vec3 vCol;
in vec3 vLit;
in vec2 vWall;
flat in vec2 vStyle;
uniform float uFade;
out vec4 o;
float box(float x, float a, float b, float w) { return smoothstep(a - w, a + w, x) * (1.0 - smoothstep(b - w, b + w, x)); }
void main() {
  float st = vStyle.x;
  // (tools/town_mesh.py: +16 x the colour of the shutters, +8 a shop on the ground floor)
  float shut = floor(st / 16.0 + 0.001);
  st -= shut * 16.0;
  bool shop = st > 7.5;
  if (shop) st -= 8.0;
  vec3 c = vCol;
  if (st > 0.5 && st < 1.5) {
    c = mix(vec3(0.93, 0.95, 0.99), vCol, 0.06);
  } else if (st > 1.5) {
    vec2 px = fwidth(vWall) + 1e-4;
    float near = uFade * (1.0 - smoothstep(0.5, 1.3, max(px.x, px.y)));
    float fl = floor(vWall.y / 3.0);
    float y = vWall.y - fl * 3.0;
    float cell = floor(vWall.x / 2.8);
    float x = vWall.x - cell * 2.8;
    float wy = 0.5 * px.y; float wx = 0.5 * px.x;
    if (st > 4.5 && st < 6.5) c *= 0.90 + 0.10 * mix(0.5, step(0.16, fract(vWall.y / 0.42)), near);
    if (vWall.y < 0.0) {
      c = vec3(0.50, 0.49, 0.47);
    } else if (st > 6.5) {
      // a church: one tall window with a round head in every second cell
      float cx = abs(mod(vWall.x, 5.6) - 2.8);
      float top = 5.4 + sqrt(max(0.0, 0.36 - cx * cx));
      float in1 = (1.0 - smoothstep(0.6 - wx, 0.6 + wx, cx)) * box(vWall.y, 2.6, top, wy);
      float in2 = (1.0 - smoothstep(0.8 - wx, 0.8 + wx, cx)) * box(vWall.y, 2.4, top + 0.2, wy);
      c = mix(c, mix(mix(c, vec3(0.62, 0.60, 0.57), in2), vec3(0.15, 0.17, 0.22), in1), near);
    } else if (st < 5.5) {
      bool ground = fl < 0.5;
      float lo = ground && shop ? 0.35 : 1.0; float hi = ground && shop ? 2.65 : 2.35;
      float a = ground && shop ? 0.3 : 0.78; float b = 2.8 - a;
      vec3 glass = vec3(0.17, 0.22, 0.30);
      float warm = step(0.80, fract(sin(cell * 12.9 + fl * 78.2 + vStyle.y * 3.7) * 4375.5));
      glass = mix(glass, vec3(0.98, 0.80, 0.46), warm * 0.75);
      if (st > 3.5 && st < 4.5) {
        // a glass wall: panes in a thin frame
        float w = box(x, 0.12, 2.68, wx) * box(y, 0.25, 2.85, wy);
        c = mix(mix(c, vec3(0.30, 0.42, 0.55), 0.55), mix(c * 0.8, vec3(0.28, 0.42, 0.58), 0.75), w * near);
      } else {
        float frame = box(x, a - 0.16, b + 0.16, wx) * box(y, lo - 0.14, hi + 0.14, wy);
        float win = box(x, a, b, wx) * box(y, lo, hi, wy);
        vec3 w = mix(c, mix(vec3(0.95), vec3(0.34, 0.22, 0.14), step(2.5, st)), frame);
        w = mix(w, glass, win);
        if (shut > 0.5 && !(ground && shop)) {
          vec3 sc = shut < 1.5 ? vec3(0.16, 0.34, 0.22) : (shut < 2.5 ? vec3(0.50, 0.12, 0.11) : (shut < 3.5 ? vec3(0.28, 0.40, 0.55) : vec3(0.33, 0.19, 0.11)));
          float wing = (box(x, 0.06, 0.62, wx) + box(x, 2.18, 2.74, wx)) * box(y, 0.95, 2.40, wy);
          w = mix(w, sc * (0.88 + 0.12 * step(0.5, fract(y / 0.16))), wing);
          c = mix(c, sc, 0.14);
        }
        c = mix(mix(c, glass, 0.24), w, near);
        if (st > 2.5 && st < 3.5 && !ground) {
          // the balcony: a band of carved boards before every floor but the first
          float bal = box(y, 0.0, 1.02, wy);
          vec3 wood = vec3(0.40, 0.26, 0.15) * (0.82 + 0.18 * step(0.3, fract(vWall.x / 0.35)));
          wood = mix(wood, vec3(0.26, 0.16, 0.09), step(0.9, y));
          c = mix(mix(c, vec3(0.40, 0.26, 0.15), 0.33), mix(c, wood, bal), near);
        }
      }
    }
  }
  o = vec4(c * vLit, 1.0);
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
uniform float uMin;
out vec3 vCol;
out vec3 vUv;
flat out float vCls;
const float PISTE_LIGHTEN = 0.5;
void main() {
  float cls = aAttr.x;
  float sgn = aAttr.y > 127.0 ? 1.0 : -1.0;
  bool road = cls > 5.5 && cls < 6.5;
  bool lift = cls > 3.5 && cls < 4.5;
  bool belt = cls > 6.5 && cls < 7.5;
  bool river = cls > 7.5;
  float wide = aAttr.w / 255.0;
  float w = road ? max(uWidth.z * wide, uMin * mix(0.3, 1.0, wide)) : (lift ? uWidth.y : (belt ? uWidth.x * 0.3 : (river ? max(uWidth.x * 0.4, uMin * 0.8) * wide : uWidth.x)));
  vec3 up = normalize(aPos);
  vec3 p = aPos + aSide * (sgn * w) + up * (uWidth.w * (road ? 0.55 : (lift ? 0.3 : (river ? 0.4 : 1.0))));
  vec3 c = wide < 0.6 ? vec3(0.10, 0.62, 0.30) : vec3(0.16, 0.47, 0.93);
  if (cls > 0.5) c = vec3(0.90, 0.17, 0.20);
  if (cls > 1.5) c = vec3(0.07, 0.07, 0.09);
  if (cls > 2.5) c = vec3(0.97, 0.62, 0.12);
  // the pistes: half way to white, so that they sit on the snow and do not shout
  c = mix(c, vec3(1.0), PISTE_LIGHTEN);
  if (cls > 3.5) c = vec3(0.17, 0.19, 0.24);
  if (cls > 4.5) c = vec3(0.62, 0.66, 0.74);
  if (cls > 5.5) c = mix(vec3(0.33, 0.35, 0.40), vec3(0.80, 0.84, 0.90), aAttr.z / 255.0);      // (packed snow in the streets of a high village)
  if (cls > 6.5) c = vec3(0.22, 0.23, 0.27);
  if (cls > 7.5) c = vec3(0.27, 0.56, 0.86);
  vCol = c;
  vUv = vec3(sgn, aAlong, road || belt ? wide : aAttr.z / 255.0);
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
  if (vCls > 7.5) {
    // a river: lighter along its banks
    c = mix(c, vec3(0.62, 0.82, 0.95), smoothstep(0.45, 0.85, x));
  } else if (vCls > 6.5) {
    // a moving carpet: a dark belt with slats
    c = mix(c, vec3(0.46, 0.48, 0.52), step(fract(vUv.y / 0.012), 0.35));
    // a funicular inside the mountain: dashes over it
    if (vUv.z < 0.6) a *= 0.7 * step(fract(vUv.y / 0.07), 0.5);
  } else if (vCls > 5.5) {
    // a road: a soft verge, asphalt, white lines at the sides and a dashed one in the middle
    float px = fwidth(vUv.x);
    float fine = uAnim * (1.0 - smoothstep(0.08, 0.2, px));
    c = mix(c, mix(vec3(0.60, 0.56, 0.47), vec3(0.93, 0.95, 0.98), smoothstep(0.40, 0.62, vCol.r)), smoothstep(0.80, 0.90, x));
    float side = smoothstep(0.66, 0.66 + px, x) * (1.0 - smoothstep(0.73, 0.73 + px, x));
    float mid = (1.0 - smoothstep(0.035, 0.035 + px, x)) * step(fract(vUv.y / (0.09 * max(vUv.z, 0.2))), 0.55) * step(0.13, vUv.z);
    fine *= step(0.1, vUv.z);
    c = mix(c, vec3(0.96), side * fine);
    c = mix(c, vec3(1.0, 0.86, 0.30), mid * fine);
    a = uAlpha * (1.0 - smoothstep(0.90, 1.0, x));
  }
  o = vec4(c, a);
}"""
    }
}
