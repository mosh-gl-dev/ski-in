package app.skiin.dev

import app.skiin.core.day.DayStory
import app.skiin.core.day.Estimated
import app.skiin.core.day.LegKind
import app.skiin.core.sitedoc.Grade
import app.skiin.core.sitedoc.SiteDoc

/** One line of the day screen: a lift ride or a counted descent, with the names the map gives its ids. */
class DayRow(
    val lift: Boolean,
    val startMs: Long,
    val endMs: Long,
    /** A lift: its code ("C1"); a descent: the numbers of its runs in the order they were skied. Empty when not known. */
    val signs: List<String>,
    /** A lift's name; null for a descent and for a lift that only the altitude saw. */
    val name: String?,
    val grade: Grade?,
    /** A lift ridden down. */
    val down: Boolean,
    val lengthM: Double,
    /** Metres up (lift) or down (descent). */
    val verticalM: Double,
    val estimated: Estimated,
    /** "ירידה, המסלול לא ידוע": the altitude was measured, the way is not known, so there is no length. */
    val routeUnknown: Boolean,
)

/** Turns a read day into the lines of the day screen. No Android here, so it is tested on the PC. */
object DayRows {
    fun of(story: DayStory, doc: SiteDoc): List<DayRow> {
        val lifts = doc.lifts.associateBy { it.id }
        val runs = doc.runs.associateBy { it.id }
        return story.legs.filter { it.kind == LegKind.LIFT || (it.kind == LegKind.DESCENT && it.counted) }.map { leg ->
            if (leg.kind == LegKind.LIFT) {
                val l = lifts[leg.liftId]
                DayRow(
                    true, leg.startMs, leg.endMs, listOfNotNull(l?.ref), l?.he ?: l?.name, null, leg.down,
                    leg.lengthM, leg.verticalM, leg.estimated, false,
                )
            } else {
                // a run skied twice in a row is named once; a piece of the map with no number is left out
                val signs = ArrayList<String>()
                for (id in leg.runIds) {
                    val sign = runs[id]?.ref ?: continue
                    if (signs.lastOrNull() != sign) signs.add(sign)
                }
                DayRow(
                    false, leg.startMs, leg.endMs, signs, null, leg.grade, false,
                    leg.lengthM, leg.verticalM, leg.estimated, leg.routeUnknown,
                )
            }
        }
    }
}
