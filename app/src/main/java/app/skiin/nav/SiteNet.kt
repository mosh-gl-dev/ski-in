package app.skiin.nav

import app.skiin.planet.Planet
import app.skiin.planet.PlanetSite
import app.skiin.resorts.Grade
import app.skiin.resorts.ResortDetail
import app.skiin.resorts.ResortLift
import app.skiin.resorts.ResortLine
import kotlin.math.abs
import kotlin.math.acos
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

internal enum class SpotKind { ME, POINT, VILLAGE, FOOD, PEAK, MARK, LIFT_BOTTOM, LIFT_TOP, RUN }

/** A place a route can begin or end at. [dir] = unit direction from the centre of the planet. */
internal class NavSpot(
    val kind: SpotKind,
    /** Name as it is shown: "37", "B3 אידיוך", "Pardorama". */
    val name: String,
    /** Other spellings to search by. */
    val also: String,
    val dir: FloatArray,
    val grade: Int = 0,
)

/**
 * The road network of one site of a planet, with the names that are known: those of the planet
 * itself (Ischgl, Gudauri) and, for every other site, those of the public map of the resort, which
 * has the same lines (both are made from OpenSkiMap).
 */
internal class SiteNet private constructor(val site: PlanetSite, val net: SkiNet, val spots: List<NavSpot>) {

    val router = SkiRouter(net)

    /** The line of the net nearest to a place, or -1; [out] gets the distance and the place along the line, km. */
    fun nearestLine(dir: FloatArray, lifts: Boolean, out: FloatArray): Int {
        val r = net.radiusKm
        val along = FloatArray(1)
        var best = -1
        var bd = Float.MAX_VALUE
        for ((l, q) in net.lines.withIndex()) {
            if ((q.way == Way.LIFT) != lifts) continue
            val d = walks[l].near(dir[0] * r, dir[1] * r, dir[2] * r, along)
            if (d < bd) {
                bd = d; best = l; out[0] = d; out[1] = along[0]
            }
        }
        return best
    }

    private val walks: List<LineWalk> by lazy { net.lines.map { LineWalk(it.pts, net.radiusKm) } }

    /**
     * Is somebody at this place on a lift? Under the cable, away from its stations, and with no
     * run near enough to be standing on. Only a guess from one position, for the first half minute
     * on a lift: after that the fixes themselves tell (planet/PlanetRide.kt), see [riding].
     */
    fun ridingAt(dir: FloatArray): Riding? {
        val t = FloatArray(2)
        val l = nearestLine(dir, true, t)
        if (l < 0 || t[0] > UNDER_CABLE_KM) return null
        val along = t[1]
        if (along < STATION_FREE_KM || net.lengthKm[l] - along < STATION_FREE_KM) return null
        val run = nearestLine(dir, false, t)
        if (run >= 0 && t[0] < NO_RUN_KM) return null
        return Riding(l, along, !net.reversed[l])
    }

    /** A ride on line [planetLine] of the planet, at [share] of it and going [way] (+1 = to its last point). Null when it is not of this site. */
    fun riding(planetLine: Int, share: Float, way: Int): Riding? {
        val l = net.lines.indexOfFirst { it.id == planetLine }
        return if (l < 0) null else Riding(l, share.coerceIn(0f, 1f) * net.lengthKm[l], way > 0)
    }

    companion object {
        private const val UNDER_CABLE_KM = 0.028f
        private const val STATION_FREE_KM = 0.07f
        private const val NO_RUN_KM = 0.05f
        private const val MATCH_KM = 0.03f

        private const val CLS_LIFT = 4
        private const val CLS_LINK = 5
        private const val CLS_CARPET = 7
        private const val KIND_RAIL = 11
        private const val KIND_TRAIN = 13
        private const val KIND_CLOSED = 10
        private const val KIND_ZIP = 9

        /** Metres a second by the kind of lift (the numbers of tools/site_reality.py). */
        private fun speedOf(kind: Int, seats: Int): Float = when (kind) {
            1 -> if (seats >= 6) 5f else 2.6f
            2 -> 5f
            3 -> 5.5f
            4 -> 6f
            5 -> 8f
            6 -> 9f
            7 -> 2.8f
            8 -> 0.7f
            11, 12 -> 10f                       // a funicular
            else -> 3f
        }

        /** [details] = the resort maps of the areas of this site, for the names (may be empty). Blocking. */
        fun build(planet: Planet, site: PlanetSite, details: List<ResortDetail>): SiteNet {
            val start = IntArray(planet.lineCnt.size + 1)
            for (l in planet.lineCnt.indices) start[l + 1] = start[l] + planet.lineCnt[l]
            val lift = HashMap<Int, app.skiin.planet.PlanetLineName>(); val run = HashMap<Int, String>()
            for (q in site.liftNames) lift[site.line0 + q.line] = q
            for (q in site.runNames) run[site.line0 + q.line] = q.ref
            val known = Known(planet, site, details)
            val lines = ArrayList<NetLine>()
            for (l in site.line0 until min(planet.lineCnt.size, site.line0 + site.lineCount)) {
                val n = planet.lineCnt[l]
                if (n < 2) continue
                val cls = planet.lineCls[l].toInt(); val kind = planet.lineKind[l].toInt()
                val pts = planet.linePts.copyOfRange(start[l] * 3, start[l + 1] * 3)
                when (cls) {
                    CLS_LIFT, CLS_CARPET -> {
                        if (kind == KIND_CLOSED || kind == KIND_ZIP || kind == KIND_TRAIN) continue
                        val own = lift[l]
                        val pub = known.lift(pts)
                        val seats = max(planet.lineSeats[l].toInt() and 0xff, pub?.occupancy ?: 0)
                        lines.add(
                            NetLine(
                                l, if (cls == CLS_CARPET && kind < KIND_RAIL) Way.CARPET else Way.LIFT, 0, kind in 3..6 || kind >= KIND_RAIL, speedOf(if (cls == CLS_CARPET && kind < KIND_RAIL) 8 else kind, seats), pub?.durationS ?: 0, pts,
                                own?.ref?.ifEmpty { null } ?: pub?.ref ?: "", own?.name?.ifEmpty { null } ?: pub?.name ?: "", own?.nameHe ?: "",
                            ),
                        )
                    }
                    0, 1, 2, 3, CLS_LINK -> {
                        val pub = known.run(pts)
                        val grade = when {
                            cls == CLS_LINK || cls == 0 -> NetLine.BLUE
                            cls == 1 -> NetLine.RED
                            cls == 2 -> NetLine.BLACK
                            pub != null && pub.grade == Grade.OTHER -> NetLine.UNKNOWN
                            else -> NetLine.OFF_PISTE
                        }
                        lines.add(NetLine(l, if (cls == CLS_LINK) Way.LINK else Way.RUN, grade, false, 0f, 0, pts, run[l] ?: pub?.ref ?: "", pub?.name ?: ""))
                    }
                }
            }
            val net = SkiNet(lines, planet.radiusKm) { x, y, z -> planet.heightKm(x, y, z) }
            return SiteNet(site, net, spots(site, net))
        }

        private fun spots(site: PlanetSite, net: SkiNet): List<NavSpot> {
            val out = ArrayList<NavSpot>()
            fun node(i: Int) = floatArrayOf(net.nx[i] / net.radiusKm, net.ny[i] / net.radiusKm, net.nz[i] / net.radiusKm)
            for (p in site.places) {
                val kind = when (p.kind) { 0 -> SpotKind.PEAK; 1 -> SpotKind.FOOD; 2 -> SpotKind.VILLAGE; else -> SpotKind.MARK }
                out.add(NavSpot(kind, p.nameHe.ifEmpty { p.name }, p.name, p.p))
            }
            val groups = LinkedHashMap<String, ArrayList<Int>>()
            for ((l, q) in net.lines.withIndex()) if (q.key.isNotEmpty() && q.way != Way.LINK) groups.getOrPut((if (q.isLift) "l" else "r") + q.key) { ArrayList() }.add(l)
            for (g in groups.values) {
                val q = net.lines[g[0]]
                val ends = g.flatMap { listOf(net.from[it], net.to[it] - 1) }
                if (q.isLift) {
                    val name = (q.ref + " " + q.title).trim()
                    // where the ride begins and where it ends, also when it has a station in the middle
                    val up = g.map { if (net.reversed[it]) net.to[it] - 1 to net.from[it] else net.from[it] to net.to[it] - 1 }
                    out.add(NavSpot(SpotKind.LIFT_BOTTOM, name, q.name, node(up.minByOrNull { net.nh[it.first] }!!.first)))
                    out.add(NavSpot(SpotKind.LIFT_TOP, name, q.name, node(up.maxByOrNull { net.nh[it.second] }!!.second)))
                } else {
                    val name = if (q.ref.isNotEmpty() && q.name.isNotEmpty() && q.name != q.ref) q.ref + " " + q.name else q.key
                    out.add(NavSpot(SpotKind.RUN, name, q.name, node(ends.maxByOrNull { net.nh[it] }!!), g.maxOf { net.lines[it].grade }))
                }
            }
            return out.sortedWith(compareBy({ ORDER[it.kind.ordinal] }, { number(it.name) }, { it.name }))
        }

        private val ORDER = intArrayOf(0, 0, 1, 3, 2, 4, 5, 5, 6)

        /** "9" comes before "14a". */
        private fun number(s: String): Int = s.takeWhile { it.isDigit() }.take(6).toIntOrNull() ?: 100_000

        /** The site a place of the planet belongs to: the one with a run or lift nearest to it. Null in no-man's-land. */
        fun siteAt(planet: Planet, dir: FloatArray, withinKm: Float = 3f): PlanetSite? {
            var best: PlanetSite? = null
            var bd = withinKm
            var at = 0
            val starts = IntArray(planet.lineCnt.size + 1)
            for (l in planet.lineCnt.indices) {
                starts[l] = at; at += planet.lineCnt[l]
            }
            starts[planet.lineCnt.size] = at
            for (s in planet.sites) {
                val dot = s.centre[0] * dir[0] + s.centre[1] * dir[1] + s.centre[2] * dir[2]
                if (acos(dot.coerceIn(-1f, 1f)) * planet.radiusKm > s.radiusKm + withinKm) continue
                for (q in starts[min(s.line0, planet.lineCnt.size)] until starts[min(s.line0 + s.lineCount, planet.lineCnt.size)]) {
                    val x = planet.linePts[q * 3]; val y = planet.linePts[q * 3 + 1]; val z = planet.linePts[q * 3 + 2]
                    val r = sqrt(x * x + y * y + z * z)
                    val d = SkiNet.dist(x / r, y / r, z / r, dir[0], dir[1], dir[2]) * planet.radiusKm
                    if (d < bd) {
                        bd = d; best = s
                    }
                }
            }
            return best
        }
    }

    /** The lines of the public map of the resort in the same frame, to find out what a line is called. */
    private class Known(private val planet: Planet, private val site: PlanetSite, details: List<ResortDetail>) {
        private class Ends(val ax: Float, val ay: Float, val bx: Float, val by: Float, val km: Float)

        private val runs = ArrayList<Pair<Ends, app.skiin.resorts.ResortRun>>()
        private val lifts = ArrayList<Pair<Ends, ResortLift>>()

        init {
            val o = site.real
            if (o != null) {
                fun ends(l: ResortLine): Ends {
                    val kx = 111.32 * cos(Math.toRadians(o[0]))
                    fun x(i: Int) = ((l.lon[i] - o[1]) * kx).toFloat()
                    fun y(i: Int) = ((l.lat[i] - o[0]) * 111.2).toFloat()
                    return Ends(x(0), y(0), x(l.size - 1), y(l.size - 1), (l.lengthM() / 1000.0).toFloat())
                }
                for (d in details) {
                    for (r in d.runs) for (l in r.lines) if (!l.closed) runs.add(ends(l) to r)
                    for (f in d.lifts) for (l in f.lines) lifts.add(ends(l) to f)
                }
            }
        }

        fun run(pts: FloatArray) = find(pts, runs)
        fun lift(pts: FloatArray) = find(pts, lifts)

        private fun <T> find(pts: FloatArray, all: List<Pair<Ends, T>>): T? {
            if (all.isEmpty()) return null
            val a = local(pts, 0); val b = local(pts, pts.size / 3 - 1)
            val km = LineWalk(pts, planet.radiusKm).length
            var best: T? = null
            var bd = MATCH_KM * 2
            for ((e, t) in all) {
                val d = hyp(e.ax - a[0], e.ay - a[1]) + hyp(e.bx - b[0], e.by - b[1]) + abs(e.km - km) * 0.2f
                if (d < bd) {
                    bd = d; best = t
                }
            }
            return best
        }

        private fun hyp(x: Float, y: Float) = sqrt(x * x + y * y)

        /** Km east and north of the middle of the site: the way back from what tools/build_planet.py does (log_map). */
        private fun local(p: FloatArray, i: Int): FloatArray {
            val l = sqrt(p[i * 3] * p[i * 3] + p[i * 3 + 1] * p[i * 3 + 1] + p[i * 3 + 2] * p[i * 3 + 2])
            val x = p[i * 3] / l; val y = p[i * 3 + 1] / l; val z = p[i * 3 + 2] / l
            val c = site.centre; val e = site.east
            val nx = c[1] * e[2] - c[2] * e[1]; val ny = c[2] * e[0] - c[0] * e[2]; val nz = c[0] * e[1] - c[1] * e[0]
            val te = x * e[0] + y * e[1] + z * e[2]; val tn = x * nx + y * ny + z * nz
            val s = sqrt(te * te + tn * tn)
            val k = if (s > 1e-9f) kotlin.math.atan2(s, x * c[0] + y * c[1] + z * c[2]) * planet.radiusKm / s else planet.radiusKm
            return floatArrayOf(te * k, tn * k)
        }
    }
}
