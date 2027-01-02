package app.skiin.map

import app.skiin.core.planner.MapSpot
import app.skiin.core.planner.SpotKind
import app.skiin.core.sitedoc.Grade
import app.skiin.core.sitedoc.Line
import app.skiin.core.sitedoc.SiteDoc
import kotlin.math.cos
import kotlin.math.hypot

/**
 * The modes of the mountain map this screen has (spec 10, rule 12: "מפת ההר היא מסך אחד בחמישה מצבים"). "עריכה" is
 * the sheet of the microphone over [LIVE] or [VIEW]; "ניגון" is not built.
 */
enum class MapMode {
    /** "חי": my marker, the friends of the group, the questions of the site. */
    LIVE,
    /** "צפייה": a site opened from its page or from the globe. No position, no friends. */
    VIEW,
    /** "בחירת נקודה": a cross in the middle of the screen, the name of what is nearest, "בחר נקודה זו" and "בטל". */
    PICK,
}

/** What the map screen shows in a mode. */
data class MapShows(
    /** My marker, and "where I stand" for the voice edit. */
    val me: Boolean,
    /** The friends of the group, and the group's line kept open for them. */
    val friends: Boolean,
    /** The question card of the site ("האם המסלול פתוח?"): only for someone who may be there. */
    val question: Boolean,
    /** The planned way and the line that names it. */
    val route: Boolean,
    /** The button that opens "תכנון מסלול". */
    val plan: Boolean,
    /** The microphone "דבר אל המפה". */
    val mic: Boolean,
    /** The lines of the site channel under the title ("המפה עודכנה", the age of the runs' state). */
    val siteLines: Boolean,
    /** What only the development map shows: the counts, the revision, the source of the file and its errors. */
    val dev: Boolean,
    /** The cross, the nearest name and the two buttons of "בחירת נקודה". */
    val pick: Boolean,
)

object MapModes {
    /**
     * Rule 12's table. "צפייה" shows the map, the way to plan between two points and the microphone, and leaves out
     * the marker and the friends. "בחירת נקודה" leaves out the friends, the destinations and the microphone.
     */
    fun shows(mode: MapMode): MapShows = when (mode) {
        MapMode.LIVE -> MapShows(me = true, friends = true, question = true, route = true, plan = true, mic = true, siteLines = true, dev = true, pick = false)
        MapMode.VIEW -> MapShows(me = false, friends = false, question = false, route = true, plan = true, mic = true, siteLines = true, dev = false, pick = false)
        MapMode.PICK -> MapShows(me = true, friends = false, question = false, route = false, plan = false, mic = false, siteLines = false, dev = false, pick = true)
    }

    /**
     * The mode the map of [site] opens in from a card that can stand for the site the phone is at ([here], "" when
     * it is at none): "חי" there, "צפייה" anywhere else (spec 11, the globe: on the "אתה כאן" card the map opens in
     * "חי" and not in "צפייה").
     */
    fun opens(site: String, here: String): MapMode = if (site.isNotEmpty() && site == here) MapMode.LIVE else MapMode.VIEW

    /**
     * Whether the map is drawn in 3D: the user's choice ([wanted]), except in "בחירת נקודה", which is always seen
     * from above. There the middle of the screen is exactly a point of the map and can reach the village outside the
     * lines; the 3D camera is held inside the lines' bounds and its middle is not the ground under the cross while
     * its height still follows a drag.
     */
    fun view3d(mode: MapMode, wanted: Boolean): Boolean = wanted && mode != MapMode.PICK
}

/** A point of the site map in site metres. */
data class PickAt(val e: Double, val n: Double)

/** The named thing of the map nearest the cross: [spot] stands at the nearest point of it, [distM] away. */
class PickNear(val spot: MapSpot, val distM: Double)

/** Whether the point under the cross can be chosen. */
enum class PickState {
    /** The map is not placed yet: there is no point. */
    WAIT,
    OK,
    /** "הנקודה מחוץ לשטח האתר": more than 2 km outside the site. */
    OUTSIDE,
}

/** The rules of "בחירת נקודה" for "איפה על ההר" (spec 07). Pure. */
object PickRules {
    /** How often the screen reads where the cross stands, ms. Not in the spec. */
    const val POLL_MS = 200L

    /**
     * Where the map opens (spec 07: "המשתמש נמצא באתר וההקלטה פעילה: מפת הבחירה נפתחת ממורכזת על המיקום שלו. אחרת היא
     * ממורכזת על מרכז האתר"): my place when the recording runs and it is within the site's lines and their margin,
     * else null, and the map stays on the whole site, whose middle is under the cross.
     */
    fun start(bounds: IntArray, running: Boolean, me: PickAt?): PickAt? =
        me?.takeIf { running && inBounds(bounds, it.e, it.n) }

    /** Within the site's lines and "שולי שטח האתר" around them. */
    fun inBounds(bounds: IntArray, e: Double, n: Double, marginM: Int = FriendRules.SITE_MARGIN_M): Boolean =
        e >= bounds[0] - marginM && n >= bounds[1] - marginM && e <= bounds[2] + marginM && n <= bounds[3] + marginM

    /**
     * Can the point be chosen (spec 07: "הנקודה חייבת להיות בשטח האתר", "יותר מ-2 ק״מ מגבול האתר, נדחית עם הסבר").
     * [inArea] is the catalogue's answer for the point (the site's outline and 2 km, the rule the server checks by);
     * null when the catalogue does not know the site, and then the lines of the map and the same margin decide.
     */
    fun state(at: PickAt?, inArea: Boolean?, bounds: IntArray): PickState = when {
        at == null -> PickState.WAIT
        inArea ?: inBounds(bounds, at.e, at.n) -> PickState.OK
        else -> PickState.OUTSIDE
    }

    /** The latitude and longitude of a point of the map: the inverse of [SiteDoc.east] and [SiteDoc.north]. */
    fun latLon(doc: SiteDoc, e: Double, n: Double): Pair<Double, Double> =
        (doc.originLat + n / 111_200.0) to (doc.originLon + e / (111_320.0 * cos(Math.toRadians(doc.originLat))))

    /**
     * The named run, lift or place nearest the point ("שם המקום הקרוב במפה (מסלול, רכבל או תחנה)", spec 07), by the
     * whole line of a run or a lift and not only by its end. A lift is named by the station nearer the point. The
     * names are those of MapSpots. Null when the map names nothing.
     */
    fun near(doc: SiteDoc, e: Double, n: Double): PickNear? {
        var best: PickNear? = null
        fun take(kind: SpotKind, name: String, at: DoubleArray, grade: Grade? = null) {
            if (best?.let { at[2] < it.distM } != false) {
                val (lat, lon) = latLon(doc, at[0], at[1])
                best = PickNear(MapSpot(kind, name, lat, lon, grade), at[2])
            }
        }
        for (lift in doc.lifts) {
            val name = lift.he?.takeIf { it.isNotBlank() } ?: lift.name?.takeIf { it.isNotBlank() } ?: lift.ref?.takeIf { it.isNotBlank() } ?: continue
            val at = nearestOn(lift.lines, e, n) ?: continue
            val l = lift.lines.firstOrNull { it.size >= 2 }
            val top = l != null &&
                hypot(e - l.xy[l.xy.size - 2], n - l.xy[l.xy.size - 1]) < hypot(e - l.xy[0], n - l.xy[1])
            take(if (top) SpotKind.LIFT_TOP else SpotKind.LIFT_BOTTOM, name, at)
        }
        for (run in doc.runs) {
            if (run.grade == Grade.LINK) continue
            val name = run.name?.takeIf { it.isNotBlank() } ?: run.ref?.takeIf { it.isNotBlank() } ?: continue
            take(SpotKind.RUN, name, nearestOn(run.lines, e, n) ?: continue, run.grade)
        }
        for (p in doc.places) {
            val d = hypot(e - p.e, n - p.n)
            take(SpotKind.PLACE, p.he?.takeIf { it.isNotBlank() } ?: p.name, doubleArrayOf(p.e.toDouble(), p.n.toDouble(), d))
        }
        return best
    }

    /**
     * What the pick card shows and hands to the form for [near]: the name with its kind as [of] writes it ("מסלול ·
     * 81", "תחנה עליונה · B2"), or [noName] when the map names nothing there, so a chosen point always has a text.
     */
    fun label(near: PickNear?, noName: String, of: (kind: SpotKind, name: String) -> String): String =
        near?.spot?.takeIf { it.name.isNotBlank() }?.let { of(it.kind, it.name) }?.takeIf { it.isNotBlank() } ?: noName

    /** The point of [lines] nearest (e, n) and its distance: east, north, metres. Null when they have no point. */
    internal fun nearestOn(lines: List<Line>, e: Double, n: Double): DoubleArray? {
        var out: DoubleArray? = null
        fun take(x: Double, y: Double) {
            val d = hypot(e - x, n - y)
            if (out?.let { d < it[2] } != false) out = doubleArrayOf(x, y, d)
        }
        for (l in lines) {
            val xy = l.xy
            if (xy.size >= 2) take(xy[0].toDouble(), xy[1].toDouble())
            var i = 0
            while (i + 3 < xy.size) {
                val ax = xy[i].toDouble(); val ay = xy[i + 1].toDouble()
                val dx = xy[i + 2] - ax; val dy = xy[i + 3] - ay
                val len = dx * dx + dy * dy
                val t = if (len == 0.0) 0.0 else (((e - ax) * dx + (n - ay) * dy) / len).coerceIn(0.0, 1.0)
                take(ax + t * dx, ay + t * dy)
                i += 2
            }
        }
        return out
    }
}
