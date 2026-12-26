package app.skiin.core.sites

import kotlin.math.asin
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt

/** Distances on the ground for the site catalogue. The same radius as tools/build_site_catalog.py. */
object Geo {
    const val EARTH_R_M = 6_371_000.0
    const val M_PER_DEG = EARTH_R_M * Math.PI / 180.0

    /** The distance between two places as the crow flies, metres. */
    fun distanceM(lat1: Double, lon1: Double, lat2: Double, lon2: Double): Double {
        val p1 = Math.toRadians(lat1)
        val p2 = Math.toRadians(lat2)
        val dp = p2 - p1
        val dl = Math.toRadians(lon2 - lon1)
        val a = sin(dp / 2) * sin(dp / 2) + cos(p1) * cos(p2) * sin(dl / 2) * sin(dl / 2)
        return 2 * EARTH_R_M * asin(min(1.0, sqrt(a)))
    }

    /** Metres east of the meridian [lon0] at latitude [lat0]; right near [lat0] only. */
    fun eastM(lat0: Double, lon0: Double, lon: Double): Double {
        val dl = (lon - lon0 + 540.0) % 360.0 - 180.0
        return dl * cos(Math.toRadians(lat0)) * M_PER_DEG
    }

    /** Metres north of the parallel [lat0]. */
    fun northM(lat0: Double, lat: Double): Double = (lat - lat0) * M_PER_DEG
}
