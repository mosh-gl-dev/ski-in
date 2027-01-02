package app.skiin.map

import app.skiin.core.Rules
import app.skiin.core.sitedoc.Grade
import app.skiin.core.sitedoc.Line
import app.skiin.core.sitedoc.Run
import app.skiin.core.sitedoc.SiteDoc
import kotlin.math.hypot

// What only the map in "חי" has over the map (spec 04, "מפת ההר"; spec 10, rule 12): the data line under the name of
// the site, "מרכז את המפה עליי" and the follow it brings back, the destination shortcuts and the visibility strip.
// A map in "צפייה" has none of them ("אין כפתור מרכוז, אין קיצורי יעד, ואין פס נראות"). Pure: no Android, no Compose.

/** The destination shortcuts of the map, in the order of the row (spec 04). */
enum class MapShortcut {
    /** "לחברים": "תכנון מסלול" with the category "חבר מהקבוצה". */
    FRIENDS,
    /** "למסעדה": "תכנון מסלול" with the category "מסעדה". */
    FOOD,
    /** "לרכבל הקרוב": "תכנון מסלול" whose destination is the nearest lift. */
    LIFT,
    /** "חזרה למלון": "תכנון מסלול" whose destination is the kept hotel. */
    HOTEL,
}

/** What the data line says: the run the position is held on (null: none) and the height in whole metres (null: unknown). */
data class WhereNow(val run: Run?, val altM: Int?)

/** The words of the data line, before they are put into the strings. */
data class DataLine(
    /** "[מספר]" of "מסלול [מספר] [רמה במילה]": the run's number, or its name when it has no number. Null: height only. */
    val run: String?,
    /** The grade whose word follows the number; null for a run that is not graded in a colour. */
    val grade: Grade?,
    /** "2,320"; null when the position has no height. */
    val alt: String?,
)

object MapLive {
    /** Spec 04, "אות GPS חלש": worse than 50 m ([Rules.DAY_DISPLAY_ACCURACY_M]) for this long, and the line shows the height only. */
    const val WEAK_MS = 10_000L
    /** Not in the spec: the view is "moved by hand" when it stands this far from where the follow put it, metres. */
    const val FOLLOW_SLACK_M = 1.0

    /**
     * The shortcuts that are shown (spec 04): all of them on a map that shows them at all, "לחברים" only to someone
     * in a group ("לא בקבוצה: ... אין קיצור לחברים").
     */
    fun shortcuts(shows: MapShows, inGroup: Boolean): List<MapShortcut> =
        if (!shows.shortcuts) emptyList() else MapShortcut.entries.filter { it != MapShortcut.FRIENDS || inGroup }

    /** The visibility strip: only on a map that shows it, and only to someone in a group ("לא בקבוצה: אין פס נראות"). */
    fun strip(shows: MapShows, inGroup: Boolean): Boolean = shows.visibility && inGroup

    /**
     * "מרכז את המפה עליי" is there "כשיש מיקום בשטח האתר": my position ([me], site metres; null for none) within the
     * lines of the site and their margin.
     */
    fun centre(shows: MapShows, bounds: IntArray, me: PickAt?): Boolean =
        shows.centre && me != null && PickRules.inBounds(bounds, me.e, me.n)

    /**
     * "הזזת המפה ביד מפסיקה את המעקב": the view no longer stands where the follow last put it ([held]). A view that
     * cannot be read ([now] null) says nothing.
     */
    fun movedByHand(held: PickAt?, now: PickAt?): Boolean =
        held != null && now != null && hypot(now.e - held.e, now.n - held.n) > FOLLOW_SLACK_M

    /**
     * The data line (spec 04): "מסלול [מספר] [רמה במילה] · [גובה] מ׳" on a run, the height alone anywhere else. Never
     * a speed (spec 10, rule 12). Null when there is nothing to say: no run and no height.
     */
    fun line(now: WhereNow?): DataLine? {
        if (now == null) return null
        val name = now.run?.let { r -> r.ref?.takeIf { it.isNotBlank() } ?: r.name?.takeIf { it.isNotBlank() } }
        val grade = now.run?.grade?.takeIf { name != null && it != Grade.LINK && it != Grade.OTHER }
        val alt = now.altM?.let { String.format(java.util.Locale.US, "%,d", it) }
        return if (name == null && alt == null) null else DataLine(name, grade, alt)
    }

    /** The height of the line: metres, a whole number; null for a position without one or with a senseless one. */
    fun altM(alt: Double?): Int? =
        alt?.takeIf { !it.isNaN() && it >= Rules.DAY_GPS_ALT_MIN_M && it <= Rules.DAY_GPS_ALT_MAX_M }?.let { Math.round(it).toInt() }

    /** How far (e, n) is from the nearest point of [lines], metres; [Double.MAX_VALUE] when they have no point. Allocates nothing. */
    fun distance(lines: List<Line>, e: Double, n: Double): Double {
        var best = Double.MAX_VALUE
        for (k in lines.indices) {
            val xy = lines[k].xy
            if (xy.size == 2) {
                val dx = e - xy[0]; val dy = n - xy[1]
                val d = dx * dx + dy * dy
                if (d < best) best = d
            }
            var i = 0
            while (i + 3 < xy.size) {
                val ax = xy[i].toDouble(); val ay = xy[i + 1].toDouble()
                val sx = xy[i + 2] - ax; val sy = xy[i + 3] - ay
                val len = sx * sx + sy * sy
                val t = if (len == 0.0) 0.0 else (((e - ax) * sx + (n - ay) * sy) / len).coerceIn(0.0, 1.0)
                val dx = e - (ax + t * sx); val dy = n - (ay + t * sy)
                val d = dx * dx + dy * dy
                if (d < best) best = d
                i += 2
            }
        }
        return if (best == Double.MAX_VALUE) best else Math.sqrt(best)
    }
}

/**
 * The run the position is on, as the data line names it (spec 04; spec 13, "נשארים על אותו מסלול"): the nearest run
 * within [Rules.RUN_SNAP_M] of its middle line, kept while the position stays within that distance of it, and changed
 * for a neighbour only when that one is nearer by [Rules.DAY_RUN_SWITCH_M] for [Rules.DAY_RUN_SWITCH_MS] in a row, so
 * the line does not flicker between two runs that lie close.
 *
 * "בכיוון הירידה" is read from the height alone: once the position has climbed [Rules.DAY_SEGMENT_UP_M] net it is
 * not on a run (it is carried up), until it has come down [Rules.DAY_SEGMENT_DOWN_M] net again. A position without
 * a height is held by distance only. Connectors are no runs of their own. The lift of a ride is not named here: the
 * phone has no live reading of rides.
 *
 * One object per open map. Positions are given in the order of their time.
 */
class RunHold {
    private var held: String? = null
    private var nearer: String? = null
    private var nearerSince = 0L
    private var weakSince = -1L
    private var climbing = false
    private var low = Double.NaN
    private var high = Double.NaN

    /**
     * The run after the position ([e], [n]) of [timeMs], measured with [accuracyM] (null: unknown) at the height
     * [alt] (null: none). Null when it is on no run, is climbing, or the signal has been weak for [MapLive.WEAK_MS].
     */
    @Synchronized
    fun next(doc: SiteDoc, e: Double, n: Double, timeMs: Long, alt: Double?, accuracyM: Float?): Run? {
        if (accuracyM == null || accuracyM > Rules.DAY_DISPLAY_ACCURACY_M) {
            if (weakSince < 0) weakSince = timeMs
            // a weak moment keeps the run; a weak signal that lasts lets it go
            if (timeMs - weakSince < MapLive.WEAK_MS) return held?.let { id -> doc.runs.firstOrNull { it.id == id } }
            held = null
            nearer = null
            return null
        }
        weakSince = -1
        if (alt != null && !alt.isNaN()) {
            if (low.isNaN()) { low = alt; high = alt }
            if (!climbing) {
                if (alt < low) low = alt
                if (alt - low >= Rules.DAY_SEGMENT_UP_M) { climbing = true; high = alt }
            } else {
                if (alt > high) high = alt
                if (high - alt >= Rules.DAY_SEGMENT_DOWN_M) { climbing = false; low = alt }
            }
        }
        if (climbing) {
            held = null
            nearer = null
            return null
        }
        var best: Run? = null
        var bestD = Double.MAX_VALUE
        var mine: Run? = null
        var mineD = Double.MAX_VALUE
        val runs = doc.runs
        for (k in runs.indices) {
            val r = runs[k]
            if (r.grade == Grade.LINK) continue
            val d = MapLive.distance(r.lines, e, n)
            if (d < bestD) { bestD = d; best = r }
            if (r.id == held) { mine = r; mineD = d }
        }
        if (mine == null || mineD > Rules.RUN_SNAP_M) {
            // the first point of a descent, or the run was left: the nearest run, when one is near enough
            mine = if (bestD <= Rules.RUN_SNAP_M) best else null
            nearer = null
        } else if (best != null && best !== mine && mineD - bestD >= Rules.DAY_RUN_SWITCH_M) {
            if (nearer != best.id) {
                nearer = best.id
                nearerSince = timeMs
            } else if (timeMs - nearerSince >= Rules.DAY_RUN_SWITCH_MS) {
                mine = best
                nearer = null
            }
        } else nearer = null
        held = mine?.id
        return mine
    }
}
