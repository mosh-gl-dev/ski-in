package app.skiin.site

import android.content.Context
import app.skiin.core.sites.SiteZone
import app.skiin.sites.Sites
import java.time.LocalDate
import java.time.ZoneId
import java.util.concurrent.ConcurrentHashMap

/**
 * The clock of a site (spec 03 and rule 39: "היום" is the calendar day in the site's zone), from the catalogue's
 * country and longitude exactly as the server works it out (core SiteZone, decision 71). Replaces the one zone the app
 * had while only Ischgl had a map (decision 107).
 */
object SiteClock {
    private val zones = ConcurrentHashMap<String, ZoneId>()

    /**
     * The zone of [site]. A site the catalogue does not know (an id from an old map) takes the zone of its longitude
     * [lon] when one is given, else the phone's own.
     */
    fun zone(ctx: Context, site: String, lon: Double = Double.NaN): ZoneId {
        zones[site]?.let { return it }
        val s = Sites.catalog(ctx).site(site)
        val z = when {
            s != null -> SiteZone.of(s)
            lon.isFinite() -> SiteZone.of("", lon)
            else -> return ZoneId.systemDefault()
        }
        zones[site] = z
        return z
    }

    /** Today at [site], "2026-12-27". */
    fun today(ctx: Context, site: String, lon: Double = Double.NaN): LocalDate = LocalDate.now(zone(ctx, site, lon))
}
