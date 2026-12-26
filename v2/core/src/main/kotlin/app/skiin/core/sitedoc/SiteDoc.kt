package app.skiin.core.sitedoc

import kotlin.math.cos

/**
 * A ski site as data: the map the app draws and navigates on. Read from a `sitedoc/1` JSON document.
 * Coordinates are whole metres east/north of [originLat]/[originLon].
 */
class SiteDoc(
    val site: String,
    val key: String,
    val titleHe: String,
    val titleEn: String,
    val rev: Int,
    val originLat: Double,
    val originLon: Double,
    val radiusKm: Double,
    val runs: List<Run>,
    val lifts: List<Lift>,
    val places: List<Place>,
    /** Objects of kinds this version does not draw yet (props, crowds), by kind. */
    val otherKinds: Map<String, Int>,
) {
    private val mPerLon = 111_320.0 * cos(Math.toRadians(originLat))

    fun east(lon: Double): Double = (lon - originLon) * mPerLon
    fun north(lat: Double): Double = (lat - originLat) * 111_200.0

    /** minE, minN, maxE, maxN over all lines; the site radius when there are none. */
    val bounds: IntArray by lazy {
        var a = Int.MAX_VALUE; var b = Int.MAX_VALUE; var c = Int.MIN_VALUE; var d = Int.MIN_VALUE
        fun eat(l: Line) {
            var i = 0
            while (i < l.xy.size) {
                val e = l.xy[i]; val n = l.xy[i + 1]
                if (e < a) a = e; if (e > c) c = e; if (n < b) b = n; if (n > d) d = n
                i += 2
            }
        }
        runs.forEach { it.lines.forEach(::eat) }
        lifts.forEach { it.lines.forEach(::eat) }
        if (a > c) {
            val r = (radiusKm * 1000).toInt().coerceAtLeast(500)
            intArrayOf(-r, -r, r, r)
        } else intArrayOf(a, b, c, d)
    }
}

/** A polyline: e0, n0, e1, n1, ... */
class Line(val id: String, val xy: IntArray) {
    val size: Int get() = xy.size / 2
}

/** How hard a run is. [GREEN] is the easiest (sites that grade in four colours); [LINK] a connector, [OTHER] ungraded. */
enum class Grade { GREEN, BLUE, RED, BLACK, LINK, OTHER }

class Run(
    val id: String,
    val ref: String?,
    val name: String?,
    val grade: Grade,
    val open: Boolean,
    val lines: List<Line>,
)

class Lift(
    val id: String,
    val ref: String?,
    val name: String?,
    val he: String?,
    val liftKind: String,
    val seats: Int?,
    val open: Boolean,
    val lines: List<Line>,
)

class Place(
    val id: String,
    val name: String,
    val he: String?,
    val kind: String,
    val e: Int,
    val n: Int,
)
