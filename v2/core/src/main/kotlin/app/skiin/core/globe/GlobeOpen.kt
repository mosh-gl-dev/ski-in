package app.skiin.core.globe

import app.skiin.core.sites.Site
import kotlin.math.acos
import kotlin.math.asin
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Where "הגלובוס" opens (spec 11, "מצבים ותנאים"): "הגלובוס נפתח כשהסמן של האתר האחרון שבו גלש במרכז המסך,
 * ובמרחק שבו כל שטח המדינה של האתר נמצא בתוך המסך"; without a last site, "ממורכז על האלפים".
 * The country's area is read from the catalogue: every site whose main country is the same.
 */
object GlobeOpen {
    /** The opening look: lat, lon, zoom. [aspectHOverW] is the screen's height over its width. */
    fun start(sites: List<Site>, lastSiteId: String?, aspectHOverW: Double): DoubleArray {
        val site = if (lastSiteId.isNullOrEmpty()) null else sites.firstOrNull { it.id == lastSiteId }
        if (site == null) return doubleArrayOf(GlobeRules.ALPS_LAT, GlobeRules.ALPS_LON, GlobeRules.ALPS_ZOOM)
        val country = site.countries.firstOrNull()
        var reach = 0.0
        if (country != null) {
            for (s in sites) if (s.countries.firstOrNull() == country) reach = maxOf(reach, angleDeg(site.lat, site.lon, s.lat, s.lon))
        }
        val zoom = fitZoom(reach * GlobeRules.COUNTRY_MARGIN, aspectHOverW)
        return doubleArrayOf(site.lat.coerceIn(-GlobeRules.MAX_LAT, GlobeRules.MAX_LAT), GlobeCamera.wrap(site.lon), zoom)
    }

    /**
     * "פתיחה, משתמש בלי ימי גלישה שבחר מדינה בשאלה 'איפה אתה גולש בעיקר': ממורכז על המדינה הראשונה שבחר": the
     * middle of the sites of country [cc] (their mean direction from the centre of the Earth) and far enough to
     * see them all, with the margin of a last site's country. Null when the catalogue has no site there.
     */
    fun country(sites: List<Site>, cc: String, aspectHOverW: Double): DoubleArray? {
        val own = sites.filter { it.countries.firstOrNull() == cc }
        if (own.isEmpty()) return null
        var x = 0.0
        var y = 0.0
        var z = 0.0
        for (s in own) {
            val la = Math.toRadians(s.lat)
            val lo = Math.toRadians(s.lon)
            x += cos(la) * cos(lo); y += cos(la) * sin(lo); z += sin(la)
        }
        val len = sqrt(x * x + y * y + z * z)
        if (len < 1e-9) return null
        val lat = Math.toDegrees(asin((z / len).coerceIn(-1.0, 1.0)))
        val lon = Math.toDegrees(kotlin.math.atan2(y, x))
        var reach = 0.0
        for (s in own) reach = maxOf(reach, angleDeg(lat, lon, s.lat, s.lon))
        val zoom = fitZoom(reach * GlobeRules.COUNTRY_MARGIN, aspectHOverW)
        return doubleArrayOf(lat.coerceIn(-GlobeRules.MAX_LAT, GlobeRules.MAX_LAT), GlobeCamera.wrap(lon), zoom)
    }

    /**
     * The zoom at which every place within [angularRadiusDeg] of the middle of the screen is on the screen,
     * across its narrower side; 1..[GlobeRules.MAX_ZOOM]. A place on the cap's edge is seen sin(a) / (DIST - cos(a))
     * off the middle, in lens tangents; past the horizon the ball's own outline is what has to fit.
     */
    fun fitZoom(angularRadiusDeg: Double, aspectHOverW: Double): Double {
        val horizon = acos(1.0 / GlobeCamera.DIST)
        val a = min(Math.toRadians(angularRadiusDeg.coerceAtLeast(0.0)), horizon)
        val t = sin(a) / (GlobeCamera.DIST - cos(a))
        if (t <= 0.0) return GlobeRules.MAX_ZOOM
        val narrow = min(1.0, if (aspectHOverW > 0.0) aspectHOverW else 1.0)
        return (GlobeCamera.TAN_HALF * narrow / t).coerceIn(1.0, GlobeRules.MAX_ZOOM)
    }

    /** The angle between two places seen from the middle of the Earth, degrees. */
    private fun angleDeg(lat1: Double, lon1: Double, lat2: Double, lon2: Double): Double {
        val p1 = Math.toRadians(lat1)
        val p2 = Math.toRadians(lat2)
        val dp = p2 - p1
        val dl = Math.toRadians(lon2 - lon1)
        val h = sin(dp / 2) * sin(dp / 2) + cos(p1) * cos(p2) * sin(dl / 2) * sin(dl / 2)
        return Math.toDegrees(2 * asin(min(1.0, sqrt(h))))
    }
}
