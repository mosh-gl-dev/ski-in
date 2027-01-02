package app.skiin.map

import app.skiin.core.Rules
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
    /** The data line under the name of the site: the run I am on and the height (spec 04). */
    val dataLine: Boolean = false,
    /** "מרכז את המפה עליי" and the follow of my position it brings back. */
    val centre: Boolean = false,
    /** The destination shortcuts: "לחברים", "למסעדה", "לרכבל הקרוב", "חזרה למלון". */
    val shortcuts: Boolean = false,
    /** The visibility strip: "הקבוצה רואה אותך" with "הסתר אותי", or "הקבוצה לא רואה אותך" with "הצג אותי". */
    val visibility: Boolean = false,
)

object MapModes {
    /**
     * Rule 12's table. "צפייה" shows the map, the way to plan between two points and the microphone, and leaves out
     * the marker and the friends. "בחירת נקודה" leaves out the friends, the destinations and the microphone.
     * The data line, the centre button, the destination shortcuts and the visibility strip are of "חי" alone (spec
     * 04, "צפייה": "אין כפתור מרכוז, אין קיצורי יעד, ואין פס נראות").
     */
    fun shows(mode: MapMode): MapShows = when (mode) {
        MapMode.LIVE -> MapShows(me = true, friends = true, question = true, route = true, plan = true, mic = true, siteLines = true, dev = true, pick = false, dataLine = true, centre = true, shortcuts = true, visibility = true)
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
     * Whether the map is drawn in 3D: the user's choice ([wanted]) in every mode. "בחירת נקודה" too: the 3D map
     * tells the ground point under the cross (Map3DController.centreGround) and lets its camera reach "שולי שטח
     * האתר" outside the lines (Map3D's reachM), as the view from above does.
     */
    @Suppress("UNUSED_PARAMETER")
    fun view3d(mode: MapMode, wanted: Boolean): Boolean = wanted
}

/** How a map asked for in "חי" was opened: what decides whether rule 12's check at the entry applies to it. */
enum class LiveEntry {
    /**
     * "למפת ההר", the fixed notification, a question's notification, "עריכת המפה", "הצג במפה" of the plan screen, the
     * "אתה כאן" card of the globe: the position read at the entry and the location permission decide (rule 12).
     */
    CHECKED,
    /** "הראה במפה" of a friend: the map is there to show where the friend is, wherever this phone is. */
    FRIEND,
    /**
     * Guidance is running (spec 04, "הנחיה פעילה"): the map under it stays "חי", as guidance itself reads positions.
     * Never kept for a screen: it holds while guidance runs and ends with it ([LiveGate.now]).
     */
    GUIDANCE,
    /** The development map (More > "פיתוח", the debug intent, "כאילו אני באתר"): always "חי", with its lines. */
    DEV,
}

/** What the one position read at the entry of "חי" said (rule 12: "בכניסה נקרא מיקום אחד"). */
enum class EntryRead {
    /** Not read yet. */
    WAIT,
    /**
     * No position came, or the one that came is outside the site by less than its own accuracy: nothing says the
     * phone is outside the site.
     */
    NONE,
    INSIDE,
    /** "מחוץ לשטח האתר". */
    OUTSIDE,
}

/**
 * Rule 12 of spec 10 and spec 04 ("צפייה", "אין הרשאת מיקום"): the map opened as "חי" switches by itself to "צפייה"
 * when the position read at the entry is outside the site, or when there is no location permission. Pure.
 */
object LiveGate {
    /** Which kind of entry this is. The first that holds wins: the development map, a friend, running guidance. */
    fun entry(dev: Boolean, friend: Boolean, guiding: Boolean): LiveEntry = when {
        dev -> LiveEntry.DEV
        friend -> LiveEntry.FRIEND
        guiding -> LiveEntry.GUIDANCE
        else -> LiveEntry.CHECKED
    }

    /**
     * The kind of entry as it is at this moment, from the kind the screen [opened] with and keeps while it is in
     * the stack. The development map and a friend's map stay what they are. Any other map is under guidance exactly
     * while guidance runs: also one opened before "התחל ניווט" and come back to from the guidance screen
     * (decision 168), and no longer once guidance ended.
     */
    fun now(opened: LiveEntry, guiding: Boolean): LiveEntry = when (opened) {
        LiveEntry.DEV, LiveEntry.FRIEND -> opened
        LiveEntry.GUIDANCE, LiveEntry.CHECKED -> if (guiding) LiveEntry.GUIDANCE else LiveEntry.CHECKED
    }

    /**
     * The mode the screen is in. Only a map asked for in "חי" ever changes, and only to "צפייה". While the position
     * is being read, and when none came, it stays "חי": the rule speaks of a position that is outside the site.
     */
    fun mode(asked: MapMode, entry: LiveEntry, permission: Boolean, read: EntryRead): MapMode = when {
        asked != MapMode.LIVE || entry != LiveEntry.CHECKED -> asked
        !permission || read == EntryRead.OUTSIDE -> MapMode.VIEW
        else -> MapMode.LIVE
    }

    /** Whether a position is to be read at the entry at all: only where its answer can change the mode. */
    fun reads(asked: MapMode, entry: LiveEntry, permission: Boolean): Boolean =
        asked == MapMode.LIVE && entry == LiveEntry.CHECKED && permission

    /**
     * "אין הרשאת מיקום" and its link, in place of the data line (spec 04): on every map asked for in "חי" without
     * the permission, also one that stays "חי" for a friend or for guidance, where it says why my marker is missing.
     * Not on the development map.
     */
    fun permissionLine(asked: MapMode, entry: LiveEntry, permission: Boolean): Boolean =
        asked == MapMode.LIVE && entry != LiveEntry.DEV && !permission

    /**
     * Is the position (site metres of the map) "בשטח האתר". [borderM] is how far the catalogue says it is outside the
     * site's outline (Site.borderDistM; the area is the outline and 2 km); null when the catalogue does not know the
     * site, and then the lines of the map and "שולי שטח האתר" decide, as for a friend's point and for a picked point.
     *
     * [accuracyM] is the accuracy the position came with, null when it has none. A position that is outside the area
     * by no more than its accuracy does not say that the phone is outside the site (a position of the cell network
     * is often kilometres off on a mountain): the answer is [EntryRead.NONE], and the map stays "חי".
     */
    fun read(borderM: Double?, bounds: IntArray, e: Double, n: Double, accuracyM: Float? = null): EntryRead {
        val out = if (borderM != null) borderM - Rules.SITE_MARGIN_KM * 1000.0 else outsideBoundsM(bounds, e, n)
        return when {
            out <= 0.0 -> EntryRead.INSIDE
            accuracyM != null && out <= accuracyM -> EntryRead.NONE
            else -> EntryRead.OUTSIDE
        }
    }

    /** How far (e, n) is outside the lines of the map and "שולי שטח האתר" around them, metres; 0 within them. */
    internal fun outsideBoundsM(bounds: IntArray, e: Double, n: Double, marginM: Int = FriendRules.SITE_MARGIN_M): Double {
        val dx = maxOf(0.0, bounds[0] - marginM - e, e - bounds[2] - marginM)
        val dy = maxOf(0.0, bounds[1] - marginM - n, n - bounds[3] - marginM)
        return hypot(dx, dy)
    }

    /**
     * Whether the satellites are worth asking after a coarse position whose answer was [read]: only when it left the
     * question open and is as vague as the light check of the recording asks them for ([Rules.CHECK_SITE_ACCURACY_M]).
     */
    fun sharper(read: EntryRead, accuracyM: Float?): Boolean =
        read == EntryRead.NONE && accuracyM != null && accuracyM > Rules.CHECK_SITE_ACCURACY_M

    /**
     * The answer of the entry after something newer is known. "מחוץ לאתר" is taken back when the recording says the
     * phone is at this site ([atSite]) or a usable position of the running recording is in its area ([fix], null
     * when there is none). Nothing ever turns another answer into "מחוץ לאתר": the rule reads one position, at the entry.
     */
    fun lifted(read: EntryRead, atSite: Boolean, fix: EntryRead?): EntryRead =
        if (read == EntryRead.OUTSIDE && (atSite || fix == EntryRead.INSIDE)) EntryRead.INSIDE else read

    /**
     * Whether "תכנון מסלול" is planning only: it was opened from a map in "צפייה" ([viewPlanDepth] is the depth of
     * the stack that plan screen stands at, -1 for none) and is the screen at [depth] now. Such a plan reads no
     * position, does not offer "המיקום שלי" as the start and cannot start guidance (spec 04: "תכנון בין שתי נקודות
     * בלי התחלת הנחיה").
     */
    fun planOnly(viewPlanDepth: Int, depth: Int): Boolean = viewPlanDepth >= 0 && viewPlanDepth == depth
}

/** A point of the site map in site metres. */
data class PickAt(val e: Double, val n: Double)

/** The named thing of the map nearest the cross: [spot] stands at the nearest point of it, [distM] away. */
class PickNear(val spot: MapSpot, val distM: Double)

/** Whether the point under the cross can be chosen. */
enum class PickState {
    /** The map is not placed yet: there is no point. Also while the caller cannot say yet whether a way leads there. */
    WAIT,
    OK,
    /** "הנקודה מחוץ לשטח האתר": more than 2 km outside the site. */
    OUTSIDE,
    /** For a start or a destination of a route: no run and no station is near enough for a way to lead there. */
    OFF_WAYS,
}

/** The rules of "בחירת נקודה" for "איפה על ההר" (spec 07) and for a point of a route (spec 10, rule 12). Pure. */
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
     * [routable] is asked only for a point of a route ("נקודה במפה" of "בחירת יעד"): whether the planner can lead
     * there, null while it cannot say yet; true for every other purpose.
     */
    fun state(at: PickAt?, inArea: Boolean?, bounds: IntArray, routable: Boolean? = true): PickState = when {
        at == null -> PickState.WAIT
        !(inArea ?: inBounds(bounds, at.e, at.n)) -> PickState.OUTSIDE
        routable == null -> PickState.WAIT
        routable -> PickState.OK
        else -> PickState.OFF_WAYS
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
