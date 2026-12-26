package app.skiin.core.sites

import app.skiin.core.Rules
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.sqrt

/**
 * One ski site of the catalogue: its names, its centre ("נקודת המרכז") and its outline ("גבול האתר").
 * [outline] holds one array per polygon: east, north, east, north... in metres from the centre.
 * The size fields are what the globe's site card shows ("ק״מ מסלולים", "גובה הפסגה") and how its markers
 * rank; they are 0 when the catalogue does not know them (a version 1 file, or a site with no data).
 */
class Site(
    val id: String,
    val en: String,
    /** The Hebrew name, empty when there is none. */
    val he: String,
    /** ISO country codes, the main one first. */
    val countries: List<String>,
    val lat: Double,
    val lon: Double,
    val outline: List<DoubleArray>,
    /** Kilometres of piste. */
    val km: Double = 0.0,
    /** Number of lifts. */
    val lifts: Int = 0,
    /** The lowest point of the site, metres above sea level. */
    val low: Int = 0,
    /** The highest point of the site ("גובה הפסגה"), metres above sea level. */
    val top: Int = 0,
) {
    /** The farthest outline point from the centre, metres. */
    val reachM: Double = outline.maxOfOrNull { p -> (0 until p.size / 2).maxOfOrNull { hypot(p[it * 2], p[it * 2 + 1]) } ?: 0.0 } ?: 0.0

    fun name(hebrew: Boolean): String = if (hebrew && he.isNotEmpty()) he else en

    /** From the centre to a place, as the crow flies, metres: the distance "טווח ההקלטה" is measured with. */
    fun centreDistM(lat: Double, lon: Double): Double = Geo.distanceM(this.lat, this.lon, lat, lon)

    /** "טווח ההקלטה": within [Rules.RECORDING_RANGE_KM] of the centre. */
    fun inRange(lat: Double, lon: Double): Boolean = centreDistM(lat, lon) <= Rules.RECORDING_RANGE_KM * 1000.0

    /** How far a place is outside the outline, metres; 0 inside it. */
    fun borderDistM(lat: Double, lon: Double): Double {
        val x = Geo.eastM(this.lat, this.lon, lon)
        val y = Geo.northM(this.lat, lat)
        var best = Double.MAX_VALUE
        for (p in outline) {
            val n = p.size / 2
            if (n >= 3 && inside(p, n, x, y)) return 0.0
            for (i in 0 until n) {
                val j = (i + 1) % n
                best = minOf(best, segDist(x, y, p[i * 2], p[i * 2 + 1], p[j * 2], p[j * 2 + 1]))
            }
        }
        return if (best == Double.MAX_VALUE) hypot(x, y) else best
    }

    /** "שטח האתר": the outline and [Rules.SITE_MARGIN_KM] around it. */
    fun inArea(lat: Double, lon: Double): Boolean = borderDistM(lat, lon) <= Rules.SITE_MARGIN_KM * 1000.0

    private fun inside(p: DoubleArray, n: Int, x: Double, y: Double): Boolean {
        var odd = false
        var j = n - 1
        for (i in 0 until n) {
            val xi = p[i * 2]
            val yi = p[i * 2 + 1]
            val xj = p[j * 2]
            val yj = p[j * 2 + 1]
            if ((yi > y) != (yj > y) && x < (xj - xi) * (y - yi) / (yj - yi) + xi) odd = !odd
            j = i
        }
        return odd
    }

    private fun segDist(x: Double, y: Double, x1: Double, y1: Double, x2: Double, y2: Double): Double {
        val dx = x2 - x1
        val dy = y2 - y1
        val len2 = dx * dx + dy * dy
        val t = if (len2 == 0.0) 0.0 else max(0.0, minOf(1.0, ((x - x1) * dx + (y - y1) * dy) / len2))
        val ex = x - (x1 + t * dx)
        val ey = y - (y1 + t * dy)
        return sqrt(ex * ex + ey * ey)
    }
}
