package app.skiin.core.planner

import app.skiin.core.sitedoc.Grade
import app.skiin.core.sitedoc.SiteDoc
import kotlin.math.cos

/** What a spot of the map is: the name of the place shown in "איפה על ההר" comes with it. */
enum class SpotKind { LIFT_BOTTOM, LIFT_TOP, RUN, PLACE }

/** A named spot of a site's map, at [lat]/[lon], to pick "איפה על ההר" from. */
class MapSpot(val kind: SpotKind, val name: String, val lat: Double, val lon: Double, val grade: Grade? = null)

/**
 * The named spots of a site doc, and the name of what is nearest a point (spec 07, "נקודה נבחרה: ... שם המקום הקרוב
 * במפה (מסלול, רכבל או תחנה)"). The form's point is one of these until the map has its "בחירת נקודה" mode; the
 * nearest-name rule is the one that mode will use too.
 */
object MapSpots {
    /** Lifts by both stations, named runs by their top, and the places of the doc; each name once per kind. */
    fun of(doc: SiteDoc): List<MapSpot> {
        val out = ArrayList<MapSpot>()
        for (lift in doc.lifts) {
            val name = lift.he?.takeIf { it.isNotBlank() } ?: lift.name?.takeIf { it.isNotBlank() } ?: lift.ref?.takeIf { it.isNotBlank() } ?: continue
            val l = lift.lines.firstOrNull { it.size >= 2 } ?: continue
            out += spot(doc, SpotKind.LIFT_BOTTOM, name, l.xy[0], l.xy[1])
            out += spot(doc, SpotKind.LIFT_TOP, name, l.xy[l.xy.size - 2], l.xy[l.xy.size - 1])
        }
        for (run in doc.runs) {
            if (run.grade == Grade.LINK) continue
            val name = run.name?.takeIf { it.isNotBlank() } ?: run.ref?.takeIf { it.isNotBlank() } ?: continue
            val l = run.lines.firstOrNull { it.size >= 1 } ?: continue
            out += spot(doc, SpotKind.RUN, name, l.xy[0], l.xy[1], run.grade)
        }
        for (p in doc.places) out += spot(doc, SpotKind.PLACE, p.he?.takeIf { it.isNotBlank() } ?: p.name, p.e, p.n)
        return out.distinctBy { it.kind to it.name }
    }

    /** The spot nearest [lat]/[lon], or null when the doc names nothing. */
    fun nearest(spots: List<MapSpot>, lat: Double, lon: Double): MapSpot? =
        spots.minByOrNull { flatDistM(lat, lon, it.lat, it.lon) }

    private fun spot(doc: SiteDoc, kind: SpotKind, name: String, e: Int, n: Int, grade: Grade? = null): MapSpot {
        val lat = doc.originLat + n / 111_200.0
        val lon = doc.originLon + e / (111_320.0 * cos(Math.toRadians(doc.originLat)))
        return MapSpot(kind, name, lat, lon, grade)
    }
}

/**
 * The saved plans (spec 07, "שמירה: תוכנית אחת לכל צירוף של אתר ו'מתאריך'. שמירה חוזרת מחליפה אותה. עד 10 תוכניות
 * שמורות, והישנה ביותר נמחקת אחרי אישור").
 */
object PlanShelf {
    /** The plan that saving [p] would delete (the oldest), or null when it fits or replaces one of the same key. */
    fun wouldDrop(saved: List<SavedPlan>, p: SavedPlan): SavedPlan? {
        val key = p.trip.saveKey ?: return null
        if (saved.any { it.trip.saveKey == key }) return null
        if (saved.size < PlannerRules.SAVED_MAX) return null
        return saved.minByOrNull { it.savedMs }
    }

    /** The shelf after saving [p]: the same key replaced, the oldest dropped when there is no room. Newest first. */
    fun save(saved: List<SavedPlan>, p: SavedPlan): List<SavedPlan> {
        val drop = wouldDrop(saved, p)
        return (listOf(p) + saved.filter { it.trip.saveKey != p.trip.saveKey && it !== drop }).sortedByDescending { it.savedMs }
    }

    /** Is [draft] the saved plan unchanged ("התוכנית נשמרה ולא שונתה: הכפתור מציג 'נשמר' וכבוי"). */
    fun isSaved(saved: List<SavedPlan>, draft: Trip): Boolean = saved.any { it.trip == draft }
}
