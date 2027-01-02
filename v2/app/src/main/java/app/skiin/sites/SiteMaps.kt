package app.skiin.sites

import android.content.Context
import app.skiin.core.sites.SiteCatalog
import app.skiin.packs.PackLocal
import app.skiin.packs.PackStore

/**
 * Which sites have their map on this phone: the one the app ships with ([PackStore.SHIPPED], Ischgl) and every site
 * of a downloaded country (spec 11, "מפות ואחסון"). Every screen that offers "פתח את המפה" (the globe's card,
 * "מידע על אתר") asks only this.
 */
object SiteMaps {
    /** Is the map of site [siteId] on the phone, so "פתח את המפה" opens it without a download question. Blocking (a file check). */
    fun mapOnDevice(ctx: Context, siteId: String): Boolean = siteId.isNotEmpty() && PackStore.onDevice(ctx, siteId)

    /**
     * Only the map shipped in the app, for code that has no Context (the rules tests). Screens use the Context one,
     * which also knows the downloads.
     */
    @Deprecated("knows only the shipped map", ReplaceWith("mapOnDevice(ctx, siteId)"))
    fun mapOnDevice(siteId: String): Boolean = siteId.isNotEmpty() && siteId == PackStore.SHIPPED

    /**
     * The countries whose map is on the phone, the first downloaded first (spec 07's default chip asks this): the
     * downloaded countries in the order their packs were written, then the shipped map's country. Blocking.
     */
    fun countries(ctx: Context, catalog: SiteCatalog): List<String> {
        val index = PackLocal.index(ctx)
        // the times are read once: a pack written during the sort would break the order's contract
        val downloaded = PackStore.sites(ctx).map { it to PackLocal.writtenMs(ctx, it) }.sortedBy { it.second }.map { it.first }
            .mapNotNull { index?.countryOf(it) ?: catalog.site(it)?.countries?.firstOrNull() }
        val shipped = listOfNotNull(catalog.site(PackStore.SHIPPED)?.countries?.firstOrNull())
        return (downloaded + shipped).distinct().also { known = it }
    }

    /**
     * The same for a caller without a Context: what the last call with one found (the shell asks once at start), or
     * the shipped map's country before that.
     */
    fun countries(catalog: SiteCatalog): List<String> =
        known ?: listOfNotNull(catalog.site(PackStore.SHIPPED)?.countries?.firstOrNull())

    @Volatile
    private var known: List<String>? = null
}
