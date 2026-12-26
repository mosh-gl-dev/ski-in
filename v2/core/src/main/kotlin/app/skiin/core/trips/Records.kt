package app.skiin.core.trips

import app.skiin.core.day.Estimated

/** A record held by one descent: the day it was skied on and the descent itself. */
class RunRecord(val day: SkiDay, val leg: DayLeg)

/**
 * The records of a holiday (spec "השיאים"). The only speed is the average over a whole continuous descent;
 * there is no instantaneous top speed anywhere.
 */
class TripRecords(
    /** "הירידה המהירה": null when no descent of the holiday qualifies. */
    val fastest: RunRecord?,
    /** "הירידה הארוכה ביותר": null when no descent has a length. */
    val longest: RunRecord?,
    /** "היום הגדול": null in a holiday of one day. */
    val bigDay: SkiDay?,
) {
    companion object {
        fun of(days: List<SkiDay>): TripRecords =
            TripRecords(Records.fastest(days), Records.longest(days), if (days.count { it.skiDay } > 1) Records.mostKm(days) else null)
    }
}

/** The personal records of all time (spec "שיאים אישיים"). Each is null while nothing can hold it. */
class PersonalRecords(val fastest: RunRecord?, val mostKm: SkiDay?, val mostDescent: SkiDay?, val longest: RunRecord?) {
    companion object {
        fun of(days: List<SkiDay>): PersonalRecords =
            PersonalRecords(Records.fastest(days), Records.mostKm(days), Records.mostDescent(days), Records.longest(days))
    }
}

/** How one record is picked out of many days. A tie always goes to the earlier day and the earlier descent. */
object Records {
    private fun runs(days: List<SkiDay>): List<RunRecord> =
        days.filter { it.skiDay }.sortedBy { it.date }.flatMap { d -> d.descents.sortedBy { it.startMs }.map { RunRecord(d, it) } }

    /**
     * "הירידה המהירה": the descent with the highest average speed over a qualifying continuous descent. A descent
     * has such a speed only when a wholly measured stretch of it is long enough (the day reader decides), so one
     * with an estimated part or a gap all along holds none and cannot be the record.
     */
    fun fastest(days: List<SkiDay>): RunRecord? {
        var best: RunRecord? = null
        for (r in runs(days)) {
            val v = r.leg.avgKmh ?: continue
            if (r.leg.routeUnknown || v <= 0) continue
            if (best == null || v > best.leg.avgKmh!!) best = r
        }
        return best
    }

    /** "הירידה הארוכה ביותר": estimated parts count; a descent whose way is not known has no length and cannot hold it. */
    fun longest(days: List<SkiDay>): RunRecord? {
        var best: RunRecord? = null
        for (r in runs(days)) {
            if (r.leg.routeUnknown || r.leg.lengthM <= 0.0) continue
            if (best == null || r.leg.lengthM > best.leg.lengthM) best = r
        }
        return best
    }

    /** Whether the descent that holds a record carries the tag "חלק מהמסלול משוער". */
    fun partEstimated(r: RunRecord): Boolean = r.leg.estimated != Estimated.NONE

    /** "היום הגדול" / "הכי הרבה ק״מ ביום": most kilometres on skis; then more descent; then the earlier day. */
    fun mostKm(days: List<SkiDay>): SkiDay? =
        days.filter { it.skiDay }.sortedBy { it.date }.maxWithOrNull(
            compareBy<SkiDay>({ it.sum.skiM }, { it.sum.descentM }).thenByDescending { it.date },
        )

    /** "הכי הרבה ירידה ביום": most metres down; then more kilometres; then the earlier day. */
    fun mostDescent(days: List<SkiDay>): SkiDay? =
        days.filter { it.skiDay }.sortedBy { it.date }.maxWithOrNull(
            compareBy<SkiDay>({ it.sum.descentM }, { it.sum.skiM }).thenByDescending { it.date },
        )
}
