package app.skiin.core.day

import app.skiin.core.sitedoc.Grade

/** Spec "סיווג לפי דיוק": what a point's position is good for. */
enum class Accuracy { USABLE, DISPLAY_ONLY, UNUSABLE }

/** Why a point's position is not part of a measured stretch as it was recorded. */
enum class Mark {
    NONE,
    /** Saved after a later point of the same boot. */
    OUT_OF_ORDER,
    /** The worse of two points less than half a second apart. */
    DUPLICATE,
    /** Needs an impossible speed, or lies off the ground of the map. */
    JUMP,
    /** A usable position that no other position agrees with: evidence only. */
    UNCONFIRMED,
    /** The first seconds after the signal came back. */
    SETTLING,
    /** The skier stood: the position is the place of the stand. */
    STANDING,
    /** On a lift ride: the position is moved onto the lift line. */
    ON_LIFT,
}

/**
 * A recorded point after the cleanup. [raw] is untouched; everything else is derived and can be thrown
 * away and computed again.
 */
class CleanPoint(val raw: RawPoint) {
    /** The time the day is ordered by: the phone's own clock inside one boot. */
    var t: Long = raw.timeMs
    /** Goes up by one at every restart of the phone. */
    var boot: Int = 0
    var accuracy: Accuracy = Accuracy.UNUSABLE
    var mark: Mark = Mark.NONE
    /** Another usable position agrees with this one (spec "נקודה לא מאושרת" is one where none does). */
    var confirmed: Boolean = false
    /** Metres east / north of the site's origin: as measured, or moved by [mark]. NaN without a position. */
    var e: Double = Double.NaN
    var n: Double = Double.NaN
    /** The clean altitude at its time, on the heights of the map; NaN when there is none. */
    var alt: Double = Double.NaN
    /** The lift it rides ([Mark.ON_LIFT]) or the run it was snapped to, by id of the site document. */
    var on: String? = null

    /** May build a measured stretch. */
    val good: Boolean get() = accuracy == Accuracy.USABLE && (mark == Mark.NONE || mark == Mark.STANDING || mark == Mark.ON_LIFT)
}

/** Spec "חלק נמדד, חלק משוער ופער": the only three kinds of a stretch of the clean track. */
enum class PartKind { MEASURED, ESTIMATED, GAP }

/**
 * One stretch of the clean track: a line with a time at every vertex. A [PartKind.GAP] has only its two
 * ends and is never drawn. [alt] is on the heights of the map (NaN when the day's level is not known).
 */
class TrackPart(
    val kind: PartKind,
    /** The lift it runs along, or null on skis. */
    val liftId: String?,
    /** The run under every vertex, null off the runs. Empty for a gap. */
    val runIds: Array<String?>,
    val t: LongArray,
    val e: DoubleArray,
    val n: DoubleArray,
    val alt: DoubleArray,
    /** Metres that count: by the measured-distance rule, or the map's centre line (with the turns factor on a run). */
    val lengthM: Double,
    /** An estimated stretch through parallel runs: drawn and counted, but the run is not known. */
    val runUnsure: Boolean = false,
) {
    val startMs: Long get() = t.first()
    val endMs: Long get() = t.last()
}

enum class LegKind {
    LIFT,
    /** Skiing down, from a lift or a rest to the next one. */
    DESCENT,
    REST,
    /** Spec "תנועה בלי גלישה" / "נסיעה ברכב": never counted, never shown. */
    NOT_SKIING,
    /** A gap that could not be told to be anything: "אין מיקום" / "אין הקלטה". */
    NO_POSITION,
}

/** How much of a leg was worked out from the map and not measured. */
enum class Estimated { NONE, PART, ALL }

/** One row of the day's story. */
class Leg(
    val kind: LegKind,
    val startMs: Long,
    val endMs: Long,
    /** A lift ride: the lift, or null for a climb that was a lift by the altitude only ("רכבל" with no name). */
    val liftId: String? = null,
    /** A lift ride down (closed lifts only). */
    val down: Boolean = false,
    /** A descent: the runs in the order they were skied. Empty when the way is not known. */
    val runIds: List<String> = emptyList(),
    /** The hardest of them. */
    val grade: Grade? = null,
    /** Metres, measured and estimated together. */
    val lengthM: Double = 0.0,
    val measuredM: Double = 0.0,
    val estimatedM: Double = 0.0,
    /** Metres down (descent) or up (lift), by the altitude that was measured. Always positive. */
    val verticalM: Double = 0.0,
    /**
     * A descent: the metres of [verticalM] that fell inside gaps, where the altitude was measured and the way
     * is not known. More than 0 with a named run means the name and the length tell only a part of the descent.
     */
    val unknownVerticalM: Double = 0.0,
    /** Time on the move, without stops. */
    val movingMs: Long = 0,
    /**
     * Average speed in whole km/h of the fastest qualifying continuous descent inside this descent (wholly
     * measured, 800 m or 90 s, no stop over 20 s). Null when there is none. The only speed there is.
     */
    val avgKmh: Int? = null,
    /** The length and the time that [avgKmh] was computed from. */
    val avgOverM: Double = 0.0,
    val avgOverMs: Long = 0,
    val estimated: Estimated = Estimated.NONE,
    /** A descent that counts in "ירידות". */
    val counted: Boolean = false,
    /** Spec "ירידה, המסלול לא ידוע": the altitude was measured, the way is not known. No kilometres. */
    val routeUnknown: Boolean = false,
    /** A rest: where it was (NaN when no position saw it) and the place of the map next to it. */
    val e: Double = Double.NaN,
    val n: Double = Double.NaN,
    val placeId: String? = null,
    /** [LegKind.NO_POSITION]: the recording has points here, only no usable position. */
    val hasPoints: Boolean = false,
    /** Altitude at the start and the end, on the heights of the map; NaN when the level is not known. */
    val startAlt: Double = Double.NaN,
    val endAlt: Double = Double.NaN,
) {
    val durationMs: Long get() = endMs - startMs
}

/** The numbers of a day. Estimated stretches count; gaps, walking and vehicles do not. */
class DayTotals(
    /** "ירידות". */
    val runs: Int,
    /** "עליות ברכבל": every lift ride, named or not, up or down. */
    val lifts: Int,
    /** "ק״מ על המגלשיים", metres. */
    val skiM: Double,
    val skiEstimatedM: Double,
    /** "ירידה מצטברת", metres. */
    val descentM: Double,
    val liftM: Double,
    val liftEstimatedM: Double,
    val liftUpM: Double,
    /** "גלישה נטו". */
    val netSkiMs: Long,
    val restMs: Long,
    /** Ski metres by the grade of the run under them; metres off the runs or with an unsure run are in none. */
    val skiMByGrade: Map<Grade, Double>,
) {
    val estimatedM: Double get() = skiEstimatedM + liftEstimatedM
    /** Spec "יום גלישה": a day with at least one descent. */
    val skiDay: Boolean get() = runs > 0
}

/** Spec "דוח הניקוי": numbers the app never shows, for whoever checks the cleanup. */
class CleanReport(
    val points: Int,
    val usable: Int,
    val displayOnly: Int,
    val unusable: Int,
    val marks: Map<Mark, Int>,
    /** Pairs of consecutive positions that need more than 120 km/h: all recorded ones, and the good ones of the clean day. */
    val fastPairsRaw: Int,
    val fastPairsClean: Int,
    /** Sums of distances, metres: between all recorded positions, between the usable ones, and those after the standing rule. */
    val rawM: Double,
    val usableM: Double,
    val usableAfterStandingM: Double,
    /** Sum of all descents of the clean altitude line, before the level is tied to the map. */
    val descentBeforeLevelM: Double,
    /** Changes of more than 10 m within 2 s, in the recorded altitude and in the clean one. */
    val altStepsRaw: Int,
    val altStepsClean: Int,
    /** Whether the altitude came from pressure, and whether its level could be tied to the map. */
    val baro: Boolean,
    val levelKnown: Boolean,
    /** The level: map height = (pressure altitude - offset) / [levelScale]; the offset at the start and at the end of the day. */
    val levelOffset: Double,
    val levelOffsetEnd: Double,
    val levelScale: Double,
    /** Stands found by the standing rule. */
    val stands: Int,
)

/** A recorded day, read: the clean points, the clean track and the story with its numbers. */
class DayStory(
    val points: List<CleanPoint>,
    val track: List<TrackPart>,
    val legs: List<Leg>,
    val totals: DayTotals,
    val report: CleanReport,
) {
    val descents: List<Leg> get() = legs.filter { it.kind == LegKind.DESCENT && it.counted }
    val lifts: List<Leg> get() = legs.filter { it.kind == LegKind.LIFT }
    val rests: List<Leg> get() = legs.filter { it.kind == LegKind.REST }
}
