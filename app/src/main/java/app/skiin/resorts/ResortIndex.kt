package app.skiin.resorts

import java.io.DataInputStream
import java.io.InputStream
import java.text.Normalizer
import java.util.zip.GZIPInputStream
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/**
 * One ski area of the world index (OpenSkiMap.org, (c) OpenStreetMap contributors, ODbL).
 * Pure Kotlin, immutable.
 *
 * The outline is exact only for [SRC_OSM] areas; [SRC_HULL] is the convex hull of the area's runs
 * and lifts pushed out by 150 m, [SRC_POINT] areas have no outline at all (a 1 km disc is assumed).
 */
class Resort(
    val id: String,
    val name: String,
    /** ISO 3166-1 alpha-2, "" when unknown. */
    val cc: String,
    val region: String,
    val locality: String,
    val country: String,
    val web: String,
    val status: Int,
    /** Runs and lifts of this area are in the Europe pack ([ResortPack]). */
    val hasDetail: Boolean,
    val outlineSource: Int,
    val downhill: Boolean,
    val nordic: Boolean,
    /** Kilometres of downhill runs. */
    val km: Float,
    val lifts: Int,
    /** Number of downhill runs per difficulty, indexed like [Difficulty] minus one. */
    val diff: IntArray,
    /** Metres above sea level, [NO_ELE] when unknown. */
    val minEl: Int,
    val maxEl: Int,
    val lat: Double,
    val lon: Double,
    val west: Double,
    val south: Double,
    val east: Double,
    val north: Double,
    /** Outline rings as lon, lat pairs (not closed). */
    val rings: Array<DoubleArray>,
) {
    /** What to call it on screen: its name, else the village, else the region. */
    val displayName: String
        get() = when {
            name.isNotEmpty() -> name
            locality.isNotEmpty() -> locality
            region.isNotEmpty() -> region
            else -> country
        }

    /** A place where people ski downhill today (what the sampling logic cares about). */
    val isActiveDownhill: Boolean
        get() = (status == STATUS_OPERATING || status == STATUS_UNKNOWN) && (downhill || lifts > 0)

    /** Lower-case, accents folded: name, village, region and country in one string. */
    val searchKey: String by lazy(LazyThreadSafetyMode.PUBLICATION) { fold("$name $locality $region $country") }

    fun contains(lat: Double, lon: Double): Boolean {
        if (rings.isEmpty()) return distanceM(lat, lon) <= 0.0
        if (lat < south || lat > north || lon < west || lon > east) return false
        for (r in rings) if (inRing(r, lat, lon)) return true
        return false
    }

    /** Metres from the point to the area: 0 inside, else the distance to the nearest outline edge. */
    fun distanceM(lat: Double, lon: Double): Double {
        val kx = M_PER_DEG * cos(Math.toRadians(lat))
        if (rings.isEmpty()) {
            val dx = (lon - this.lon) * kx
            val dy = (lat - this.lat) * M_PER_DEG
            return max(0.0, sqrt(dx * dx + dy * dy) - POINT_RADIUS_M)
        }
        var best = Double.MAX_VALUE
        for (r in rings) {
            if (inRing(r, lat, lon)) return 0.0
            val n = r.size / 2
            for (i in 0 until n) {
                val j = (i + 1) % n
                val ax = (r[i * 2] - lon) * kx
                val ay = (r[i * 2 + 1] - lat) * M_PER_DEG
                val bx = (r[j * 2] - lon) * kx
                val by = (r[j * 2 + 1] - lat) * M_PER_DEG
                val dx = bx - ax
                val dy = by - ay
                val l2 = dx * dx + dy * dy
                val t = if (l2 > 1e-9) ((-ax * dx - ay * dy) / l2).coerceIn(0.0, 1.0) else 0.0
                val px = ax + dx * t
                val py = ay + dy * t
                val d = px * px + py * py
                if (d < best) best = d
            }
        }
        return sqrt(best)
    }

    /** Distance to the centre, metres (for "nearest first" lists). */
    fun centreDistanceM(lat: Double, lon: Double): Double {
        val dx = (lon - this.lon) * M_PER_DEG * cos(Math.toRadians((lat + this.lat) / 2.0))
        val dy = (lat - this.lat) * M_PER_DEG
        return sqrt(dx * dx + dy * dy)
    }

    companion object {
        const val STATUS_OPERATING = 0
        const val STATUS_ABANDONED = 1
        const val STATUS_PROPOSED = 2
        const val STATUS_NEVER_OPENED = 3
        const val STATUS_DISUSED = 4
        const val STATUS_UNKNOWN = 5

        const val SRC_OSM = 0
        const val SRC_HULL = 1
        const val SRC_POINT = 2

        const val NO_ELE = -32768
        const val M_PER_DEG = 111_320.0
        const val POINT_RADIUS_M = 1000.0

        private fun inRing(r: DoubleArray, lat: Double, lon: Double): Boolean {
            val n = r.size / 2
            if (n < 3) return false
            var inside = false
            var j = n - 1
            for (i in 0 until n) {
                val xi = r[i * 2]
                val yi = r[i * 2 + 1]
                val xj = r[j * 2]
                val yj = r[j * 2 + 1]
                if ((yi > lat) != (yj > lat) && lon < (xj - xi) * (lat - yi) / (yj - yi) + xi) inside = !inside
                j = i
            }
            return inside
        }

        fun fold(s: String): String {
            val n = Normalizer.normalize(s.lowercase(), Normalizer.Form.NFD)
            val sb = StringBuilder(n.length)
            for (c in n) {
                when {
                    Character.getType(c) == Character.NON_SPACING_MARK.toInt() -> {}
                    c == 'ß' -> sb.append("ss")
                    c == 'ø' -> sb.append('o')
                    c == 'æ' -> sb.append("ae")
                    c == 'ł' -> sb.append('l')
                    else -> sb.append(c)
                }
            }
            return sb.toString()
        }
    }
}

/** Where a point is relative to the ski areas of the world. */
class ResortHit(val resort: Resort, val distanceM: Double) {
    val inside: Boolean get() = distanceM <= 0.0
}

/**
 * Every ski area of the world with a degree-cell grid on top: "which resort is this point in",
 * "what is nearby", search by name. Built once (about 12,000 areas), then read-only and thread-safe.
 */
class ResortIndex(val areas: List<Resort>) {

    private val byId = HashMap<String, Resort>(areas.size * 2)

    /** Degree cell -> indices of the areas whose box, widened by [REACH_DEG], touches it. */
    private val grid = HashMap<Int, IntArray>()

    init {
        val tmp = HashMap<Int, ArrayList<Int>>()
        for ((i, a) in areas.withIndex()) {
            byId[a.id] = a
            val mLon = REACH_DEG / max(0.2, cos(Math.toRadians(a.lat)))
            val y0 = floor(a.south - REACH_DEG).toInt()
            val y1 = floor(a.north + REACH_DEG).toInt()
            val x0 = floor(a.west - mLon).toInt()
            val x1 = floor(a.east + mLon).toInt()
            if (y1 - y0 > 20 || x1 - x0 > 40) continue // a broken box must not flood the grid
            for (y in y0..y1) for (x in x0..x1) tmp.getOrPut(cell(y, x)) { ArrayList() }.add(i)
        }
        for ((k, v) in tmp) grid[k] = v.toIntArray()
    }

    val size: Int get() = areas.size

    fun byId(id: String): Resort? = byId[id]

    /**
     * The areas within [maxM] metres of the point (at most about 28 km: the reach of the grid),
     * nearest first; an area that contains the point has distance 0. [activeOnly] keeps only places
     * where people ski downhill today.
     */
    fun around(lat: Double, lon: Double, maxM: Double, activeOnly: Boolean = false): List<ResortHit> {
        if (lat.isNaN() || lon.isNaN()) return emptyList()
        val ids = grid[cell(floor(lat).toInt(), floor(wrap(lon)).toInt())] ?: return emptyList()
        val out = ArrayList<ResortHit>()
        val l = wrap(lon)
        for (i in ids) {
            val a = areas[i]
            if (activeOnly && !a.isActiveDownhill) continue
            // cheap reject on the box first
            val dLat = max(0.0, max(a.south - lat, lat - a.north)) * Resort.M_PER_DEG
            if (dLat > maxM + Resort.POINT_RADIUS_M) continue
            val d = a.distanceM(lat, l)
            if (d <= maxM) out.add(ResortHit(a, d))
        }
        // inside several (a big domain and one of its parts): the bigger one names the place
        out.sortWith(compareBy<ResortHit> { it.distanceM }.thenByDescending { it.resort.km })
        return out
    }

    /** The area the point is in, else the nearest one within [maxM]; null when there is none. */
    fun locate(lat: Double, lon: Double, maxM: Double = 20_000.0, activeOnly: Boolean = false): ResortHit? =
        around(lat, lon, maxM, activeOnly).firstOrNull()

    /**
     * For the browser: areas matching [query] (every word must occur in name / village / region /
     * country, accents ignored) and [cc] ("" = all). With a known position ([lat] not NaN) nearest
     * first, else biggest first.
     */
    fun search(query: String, cc: String = "", lat: Double = Double.NaN, lon: Double = Double.NaN, limit: Int = 200): List<Resort> {
        val words = Resort.fold(query).split(' ', ',', '/', '-').filter { it.isNotEmpty() }
        val out = ArrayList<Resort>()
        for (a in areas) {
            if (cc.isNotEmpty() && a.cc != cc) continue
            if (a.status != Resort.STATUS_OPERATING && a.status != Resort.STATUS_UNKNOWN) continue
            if (a.displayName.isEmpty()) continue
            // without a query the list shows real resorts, not every village tow and cross-country loop
            if (words.isEmpty() && (!a.downhill || (a.km < 1f && a.lifts < 1))) continue
            var ok = true
            for (w in words) if (!a.searchKey.contains(w)) { ok = false; break }
            if (ok) out.add(a)
        }
        if (!lat.isNaN() && !lon.isNaN()) {
            out.sortBy { it.centreDistanceM(lat, lon) }
        } else {
            out.sortWith(compareByDescending<Resort> { it.km }.thenBy { it.displayName })
        }
        return if (out.size > limit) out.subList(0, limit) else out
    }

    /** Countries that have areas, most areas first: code, English name, count. */
    fun countries(): List<Triple<String, String, Int>> {
        val n = HashMap<String, Int>()
        val names = HashMap<String, String>()
        for (a in areas) {
            if (a.cc.isEmpty() || !a.downhill || a.status != Resort.STATUS_OPERATING) continue
            n[a.cc] = (n[a.cc] ?: 0) + 1
            if (a.country.isNotEmpty()) names[a.cc] = a.country
        }
        return n.entries.sortedByDescending { it.value }.map { Triple(it.key, names[it.key] ?: it.key, it.value) }
    }

    companion object {
        /** How far (degrees of latitude, about 28 km) around its box an area is registered in the grid. */
        const val REACH_DEG = 0.25

        private fun cell(latCell: Int, lonCell: Int): Int = (latCell + 90) * 512 + (((lonCell % 360) + 540) % 360)

        private fun wrap(lon: Double): Double = if (lon >= 180.0) lon - 360.0 else if (lon < -180.0) lon + 360.0 else lon

        /** Reads the gzip asset written by tools/pack_resorts.py. Throws on a damaged file. */
        fun read(gz: InputStream): ResortIndex {
            DataInputStream(GZIPInputStream(gz, 1 shl 16).buffered(1 shl 16)).use { d ->
                val magic = ByteArray(4)
                d.readFully(magic)
                require(String(magic, Charsets.US_ASCII) == "SKIR") { "not a resort index" }
                require(d.readUnsignedByte() == 1) { "unknown index version" }
                val n = d.readInt()
                require(n in 0..200_000) { "bad count" }
                val list = ArrayList<Resort>(n)
                for (i in 0 until n) {
                    val id = str(d)
                    val name = str(d); val cc = str(d); val reg = str(d); val loc = str(d); val country = str(d); val web = str(d)
                    val status = d.readUnsignedByte()
                    val flags = d.readUnsignedByte()
                    val km = d.readFloat()
                    val lifts = d.readUnsignedShort()
                    val diff = IntArray(8) { d.readUnsignedShort() }
                    val minEl = d.readShort().toInt()
                    val maxEl = d.readShort().toInt()
                    val lat = d.readInt() / 1e5
                    val lon = d.readInt() / 1e5
                    val w = d.readInt() / 1e5; val s = d.readInt() / 1e5; val e = d.readInt() / 1e5; val nn = d.readInt() / 1e5
                    val rc = d.readUnsignedByte()
                    val rings = Array(rc) {
                        val pn = d.readUnsignedShort()
                        DoubleArray(pn * 2) { d.readInt() / 1e5 }
                    }
                    list.add(
                        Resort(
                            id, name, cc, reg, loc, country, web, status,
                            hasDetail = flags and 1 != 0, outlineSource = (flags shr 1) and 3,
                            downhill = flags and 8 != 0, nordic = flags and 16 != 0,
                            km = km, lifts = lifts, diff = diff, minEl = minEl, maxEl = maxEl,
                            lat = lat, lon = lon, west = min(w, e), south = min(s, nn), east = max(w, e), north = max(s, nn),
                            rings = rings.filter { it.size >= 6 }.toTypedArray(),
                        )
                    )
                }
                return ResortIndex(list)
            }
        }

        internal fun str(d: DataInputStream): String {
            val n = d.readUnsignedShort()
            if (n == 0) return ""
            val b = ByteArray(n)
            d.readFully(b)
            return String(b, Charsets.UTF_8)
        }

        @Suppress("unused")
        private fun near(a: Double, b: Double) = abs(a - b) < 1e-9
    }
}
