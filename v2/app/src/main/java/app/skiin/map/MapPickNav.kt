package app.skiin.map

import app.skiin.community.PickFor
import app.skiin.community.PointPick
import app.skiin.core.nav.NavEnd
import app.skiin.nav.NavSite
import app.skiin.nav.NavTarget
import app.skiin.nav.TargetKind
import java.util.Locale

/**
 * A point picked on the map in "בחירת נקודה" as a start or a destination of a route ("בחר נקודה במפה", spec 10, rule
 * 12 and round-2 item 9). The point is kept exactly where the cross stood: the planner snaps it to the nearest run
 * or station like any point of the map (NavPlanner.nodeOf, within Rules.NAV_POINT_SNAP_M), as it does for a friend's
 * point. Pure.
 */
object PickedPoint {
    /** The ids of picked points: no place of the site document has such an id. */
    const val ID_PREFIX = "pick:"

    /** Whether the planner can lead to or from the point ([e], [n]) of the site map, site metres. */
    fun routable(site: NavSite, e: Double, n: Double): Boolean =
        site.planner.nodeOf(site.planner.endAt(e.toFloat(), n.toFloat())) >= 0

    /**
     * The point as a line of the destination list: named [name] (what the map's card showed: "מסלול · 81", or "נקודה
     * במפה"), an "other" place, with no lift code. [NavTarget.onMap] is false when no run and no station is near
     * enough; the map does not let such a point be chosen ([PickState.OFF_WAYS]).
     */
    fun target(site: NavSite, lat: Double, lon: Double, name: String): NavTarget {
        val end = NavEnd(name, name, site.doc.east(lon).toFloat(), site.doc.north(lat).toFloat())
        val id = ID_PREFIX + String.format(Locale.US, "%.5f,%.5f", lat, lon)
        return NavTarget(id, TargetKind.OTHER, name, null, end, site.planner.nodeOf(end) >= 0)
    }

    /** What the list of a start ([start]) or of a destination opens the map for. */
    fun purpose(start: Boolean): PickFor = if (start) PickFor.NAV_START else PickFor.NAV_DEST

    /**
     * The point the map handed back for the list of a start ([start]) or of a destination, taken once; null when
     * none was picked. [site] is the network of the map that is shown and [siteId] the id that map was opened by
     * (MapSite.current, the one Dest.MapPick was given). [noName] names a point the map gave no name.
     */
    fun take(site: NavSite, siteId: String, start: Boolean, noName: String): NavTarget? {
        val p = PointPick.take(siteId, purpose(start)) ?: return null
        return target(site, p.first, p.second, p.third?.takeIf { it.isNotBlank() } ?: noName)
    }
}
