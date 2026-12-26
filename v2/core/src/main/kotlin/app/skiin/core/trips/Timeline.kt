package app.skiin.core.trips

import app.skiin.core.Rules
import app.skiin.core.day.Estimated
import java.time.Instant
import java.time.ZoneId

/** What a piece of a day's strip shows. */
enum class StripKind { RUN, LIFT, REST, GAP }

/** One piece of the strip of a day: as wide as it was long. [striped] marks an estimated stretch; a gap has no colour. */
data class StripSeg(val kind: StripKind, val weight: Float, val striped: Boolean = false)

/** One line of the time line of a day. */
sealed interface TimeRow {
    val startMs: Long

    /** A lift ride, a descent, a rest or an unexplained gap. */
    data class Of(val leg: DayLeg) : TimeRow {
        override val startMs: Long get() = leg.startMs
    }

    /** "עוד X ירידות ו-Y עליות": rows that are hidden until "הצג" is tapped. */
    data class Folded(val rows: List<DayLeg>) : TimeRow {
        override val startMs: Long get() = rows.first().startMs
        val runs: Int get() = rows.count { it.type == LegType.DESCENT }
        val lifts: Int get() = rows.count { it.type == LegType.LIFT }
    }
}

/** How a rest is called (spec "מנוחה"). */
enum class RestName { LUNCH, COFFEE, BREAK }

/**
 * The time line of one day (spec "ציר זמן של יום"): from the first lift ride or descent to the end of the last
 * one. What happened before and after (the hotel, the valley) is not part of it.
 */
class Timeline(day: SkiDay) {
    /** Lift rides and descents, with the rests and the unexplained gaps between them, in order. */
    val legs: List<DayLeg>
    val startMs: Long
    val endMs: Long

    init {
        val sorted = day.legs.sortedBy { it.startMs }
        val first = sorted.indexOfFirst { it.type == LegType.LIFT || it.type == LegType.DESCENT }
        val last = sorted.indexOfLast { it.type == LegType.LIFT || it.type == LegType.DESCENT }
        legs = if (first < 0) emptyList() else sorted.subList(first, last + 1).filter {
            it.type != LegType.NO_POSITION || it.durationMs >= Rules.DAY_REST_MIN_MS
        }
        startMs = legs.firstOrNull()?.startMs ?: 0L
        endMs = legs.lastOrNull()?.endMs ?: 0L
    }

    /** "על ההר": from the first row to the end of the last. */
    val durationMs: Long get() = endMs - startMs

    /**
     * "על ההר" as it is written: the difference between the first and the last hour under the strip, which are
     * shown without their seconds. So the words and the two clocks always agree.
     */
    val clockDurationMs: Long get() = Math.floorDiv(endMs, MINUTE_MS) * MINUTE_MS - Math.floorDiv(startMs, MINUTE_MS) * MINUTE_MS

    /** Some stretch of the day was worked out from the map: the legend gets its "משוער" item. */
    val hasEstimated: Boolean get() = legs.any { it.estimated != Estimated.NONE }

    /**
     * The strip: every row as wide as it lasted, an estimated share striped, and time that no row covers
     * (a gap, a walk) left empty.
     */
    fun strip(): List<StripSeg> {
        val out = ArrayList<StripSeg>()
        var at = startMs
        for (l in legs) {
            if (l.startMs > at) out.add(StripSeg(StripKind.GAP, (l.startMs - at).toFloat()))
            val w = (l.endMs - maxOf(l.startMs, at)).toFloat()
            if (w <= 0f) continue
            val kind = when (l.type) {
                LegType.DESCENT -> StripKind.RUN
                LegType.LIFT -> StripKind.LIFT
                LegType.REST -> StripKind.REST
                LegType.NO_POSITION -> StripKind.GAP
            }
            val share = when {
                kind == StripKind.GAP || kind == StripKind.REST -> 0f
                l.estimated == Estimated.ALL -> 1f
                l.estimated == Estimated.PART -> if (l.lengthM > 0) (l.estimatedM / l.lengthM).toFloat().coerceIn(0.1f, 0.9f) else 0.5f
                else -> 0f
            }
            if (share < 1f) out.add(StripSeg(kind, w * (1 - share)))
            if (share > 0f) out.add(StripSeg(kind, w * share, striped = true))
            at = maxOf(at, l.endMs)
        }
        return out
    }

    /** The four times under the strip: the start, a third and two thirds rounded to five minutes, and the end. */
    fun hours(): LongArray {
        val step = Rules.STRIP_HOUR_ROUND_MIN * MINUTE_MS
        fun round(t: Long) = (t + step / 2) / step * step
        return longArrayOf(startMs, round(startMs + durationMs / 3), round(startMs + durationMs * 2 / 3), endMs)
    }

    /**
     * The rows as they are first shown. Always open: the first [Rules.TIMELINE_OPEN_RUNS] descents with the lift
     * rides before them, the first descent after every rest with the lift rides before it, the descent [record],
     * the last descent, every rest and every gap. [Rules.TIMELINE_FOLD_MIN_ROWS] or more other rows in a row fold
     * into one; fewer stay as they are.
     */
    fun rows(record: DayLeg? = null): List<TimeRow> {
        val open = BooleanArray(legs.size)
        fun openWithLifts(i: Int) {
            open[i] = true
            var j = i - 1
            while (j >= 0 && legs[j].type == LegType.LIFT) open[j--] = true
        }
        var seen = 0
        var afterRest = false
        for ((i, l) in legs.withIndex()) {
            when (l.type) {
                LegType.REST -> {
                    open[i] = true
                    afterRest = true
                }
                LegType.NO_POSITION -> open[i] = true
                LegType.DESCENT -> {
                    if (seen < Rules.TIMELINE_OPEN_RUNS || afterRest) openWithLifts(i)
                    if (record != null && l.startMs == record.startMs) open[i] = true
                    seen++
                    afterRest = false
                }
                LegType.LIFT -> {}
            }
        }
        val lastRun = legs.indexOfLast { it.type == LegType.DESCENT }
        if (lastRun >= 0) open[lastRun] = true

        val out = ArrayList<TimeRow>()
        var i = 0
        while (i < legs.size) {
            if (open[i]) {
                out.add(TimeRow.Of(legs[i++]))
                continue
            }
            var j = i
            while (j < legs.size && !open[j]) j++
            if (j - i >= Rules.TIMELINE_FOLD_MIN_ROWS) out.add(TimeRow.Folded(legs.subList(i, j).toList()))
            else for (k in i until j) out.add(TimeRow.Of(legs[k]))
            i = j
        }
        return out
    }

    companion object {
        private const val MINUTE_MS = 60_000L

        /** A rest of half an hour or more that starts in the lunch window is lunch; a shorter one is coffee. */
        fun restName(rest: DayLeg, zone: ZoneId): RestName {
            val start = Instant.ofEpochMilli(rest.startMs).atZone(zone).toLocalTime()
            val minute = start.hour * 60 + start.minute
            return when {
                rest.durationMs >= Rules.LUNCH_MIN_MS && minute >= Rules.LUNCH_FROM_MIN && minute <= Rules.LUNCH_TO_MIN -> RestName.LUNCH
                rest.durationMs < Rules.LUNCH_MIN_MS -> RestName.COFFEE
                else -> RestName.BREAK
            }
        }
    }
}
