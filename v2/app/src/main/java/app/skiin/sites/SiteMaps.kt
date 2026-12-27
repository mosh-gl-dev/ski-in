package app.skiin.sites

import app.skiin.core.sites.SiteCatalog
import app.skiin.map.MapModel

/**
 * Which sites have their map on this phone. Today that is the one map the app ships with ([MapModel.SITE],
 * Ischgl); the downloads by country (spec 11, "מפות ואחסון") will answer here, and every screen that offers
 * "פתח את המפה" (the globe's card, "מידע על אתר") asks only this.
 */
object SiteMaps {
    /** Is the map of site [siteId] on the phone, so "פתח את המפה" opens it without a download question. */
    fun mapOnDevice(siteId: String): Boolean = siteId.isNotEmpty() && siteId == MapModel.SITE

    /** The countries whose map is on the phone, the first downloaded first (spec 07's default chip asks this). */
    fun countries(catalog: SiteCatalog): List<String> =
        listOf(MapModel.SITE).filter { mapOnDevice(it) }.mapNotNull { catalog.site(it)?.countries?.firstOrNull() }.distinct()
}
