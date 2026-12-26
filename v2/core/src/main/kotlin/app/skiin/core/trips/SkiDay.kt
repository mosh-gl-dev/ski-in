package app.skiin.core.trips

import app.skiin.core.day.Estimated
import app.skiin.core.sitedoc.Grade
import java.time.LocalDate

/** The site a day was skied at, as it was named when the day was computed: the screens need no map for it. */
data class SiteRef(
    val key: String,
    val nameHe: String,
    val nameEn: String,
    /** The country in Hebrew; empty when not known. */
    val country: String,
    val lat: Double,
    val lon: Double,
    /** The time zone the site's clock runs by, e.g. "Europe/Vienna". */
    val zone: String,
    /** How far from its centre the site reaches, km. */
    val radiusKm: Double = 0.0,
) {
    companion object {
        /** A recorded day that was at no site the phone has a map of. It has no story and is no ski day. */
        val NONE = SiteRef("", "", "", "", 0.0, 0.0, "UTC")
    }
}

/** What a row of a day's story is. Walking and vehicles are never stored: they are never shown and never counted. */
enum class LegType {
    LIFT,
    DESCENT,
    REST,
    /** A gap that could not be told to be anything: "אין מיקום" / "אין הקלטה". */
    NO_POSITION,
}

/**
 * One stored row of a day: a lift ride, a counted descent, a rest or an unexplained gap, with the names the map
 * gave it on the day it was computed.
 */
data class DayLeg(
    val type: LegType,
    val startMs: Long,
    val endMs: Long,
    /** The lift or the run of the site document ("lift:a1"); a descent over several runs has the one most of it was on. */
    val refId: String? = null,
    /** The number on the sign: a lift's code ("A1") or a run's number ("14a"). */
    val sign: String? = null,
    /** A lift's name in Latin letters, the place a descent ended at, the place of a rest. */
    val name: String? = null,
    /** The grade of the run most of the descent was on. */
    val grade: Grade? = null,
    /** A lift ridden down. */
    val down: Boolean = false,
    /** Metres, measured and estimated together; 0 for an unnamed lift. The few metres of a descent whose way is not known are never shown. */
    val lengthM: Double = 0.0,
    val estimatedM: Double = 0.0,
    /** Metres down (descent) or up (lift), always positive. */
    val verticalM: Double = 0.0,
    /** A descent: metres of [verticalM] that fell where the way is not known. */
    val unknownVerticalM: Double = 0.0,
    /** A descent: time on the move, without stops. */
    val movingMs: Long = 0,
    /** Average speed, whole km/h, of the fastest qualifying continuous descent inside this descent. The only speed there is. */
    val avgKmh: Int? = null,
    val estimated: Estimated = Estimated.NONE,
    /** "ירידה, המסלול לא ידוע": counted, with a drop, with no kilometres. */
    val routeUnknown: Boolean = false,
    /** A gap: the recording has points here, only no usable position ("אין מיקום" and not "אין הקלטה"). */
    val hasPoints: Boolean = false,
) {
    val durationMs: Long get() = endMs - startMs
}

/** The numbers of a day, a holiday, a season or all time. Estimated stretches count; gaps do not. */
data class Sum(
    val days: Int = 0,
    /** "ירידות". */
    val runs: Int = 0,
    /** "עליות ברכבל". */
    val lifts: Int = 0,
    /** "על המגלשיים", metres. */
    val skiM: Double = 0.0,
    /** "ירידה מצטברת", metres. */
    val descentM: Double = 0.0,
    /** "ברכבלים", metres. */
    val liftM: Double = 0.0,
    /** Estimated metres, on skis and on lifts together. */
    val estimatedM: Double = 0.0,
    /** "גלישה נטו". */
    val netSkiMs: Long = 0,
    val blueM: Double = 0.0,
    val redM: Double = 0.0,
    val blackM: Double = 0.0,
    /** "הנקודה הגבוהה", metres above the sea; null while no day knows it. */
    val topAltM: Double? = null,
    /** Descents whose route is not known: counted in "ירידות", not in "על המגלשיים" (spec 10, decision 59). */
    val unknownRuns: Int = 0,
) {
    operator fun plus(o: Sum) = Sum(
        days + o.days, runs + o.runs, lifts + o.lifts, skiM + o.skiM, descentM + o.descentM, liftM + o.liftM,
        estimatedM + o.estimatedM, netSkiMs + o.netSkiMs, blueM + o.blueM, redM + o.redM, blackM + o.blackM,
        listOfNotNull(topAltM, o.topAltM).maxOrNull(), unknownRuns + o.unknownRuns,
    )
}

/**
 * A recorded day after it was read: its numbers and its story. It is derived from the raw recording and can be
 * computed again at any time. [date] is the calendar day by the clock of the site.
 */
data class SkiDay(
    val date: LocalDate,
    val site: SiteRef,
    val sum: Sum,
    val legs: List<DayLeg>,
    /** The time of the last line of the recording inside the day. */
    val lastPointMs: Long = 0,
) {
    /** Spec "יום גלישה": a day with at least one descent. */
    val skiDay: Boolean get() = sum.runs > 0

    val descents: List<DayLeg> get() = legs.filter { it.type == LegType.DESCENT }
}
