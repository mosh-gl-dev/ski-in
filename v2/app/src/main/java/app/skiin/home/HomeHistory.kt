package app.skiin.home

import app.skiin.core.trips.LegType
import app.skiin.core.trips.SkiDay
import app.skiin.core.trips.Trips
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.util.Locale

/**
 * What the home screens show of the processed days (spec 03): "היום על ההר" and "החופשה האחרונה", from the same days
 * as the tab "חופשות" (HistoryHub). Pure, so the rules can be tested on the PC; the words come from the caller.
 */
object HomeHistory {
    /** The ski day of today at its site's clock (spec 03, "'היום' ... לפי אזור הזמן של האתר"); null on a day without a descent. */
    fun today(days: List<SkiDay>, nowMs: Long): SkiDay? {
        val d = days.lastOrNull { it.skiDay } ?: return null
        return d.takeIf { it.date == Instant.ofEpochMilli(nowMs).atZone(zoneOf(d)).toLocalDate() }
    }

    /**
     * "היום על ההר" of [day]: descents only, never a speed (spec 03). The line runs from the first lift or descent to
     * the last point of the day; stretches the day reader names nothing (walking, a gap) are drawn as rest, so every
     * piece is as wide as it was long.
     */
    fun figures(day: SkiDay): TodayFigures {
        val legs = day.legs.filter { it.endMs > it.startMs }.sortedBy { it.startMs }
        val line = ArrayList<DaySeg>()
        var at = legs.firstOrNull { it.type == LegType.LIFT || it.type == LegType.DESCENT }?.startMs ?: legs.firstOrNull()?.startMs ?: 0L
        val start = at
        for (l in legs) {
            if (l.endMs <= at) continue
            if (l.startMs > at) add(line, SegKind.Rest, l.startMs - at)
            val kind = when (l.type) {
                LegType.LIFT -> SegKind.Lift
                LegType.DESCENT -> SegKind.Run
                LegType.REST, LegType.NO_POSITION -> SegKind.Rest
            }
            add(line, kind, l.endMs - maxOf(l.startMs, at))
            at = l.endMs
        }
        val end = maxOf(at, day.lastPointMs)
        if (end > at) add(line, SegKind.Rest, end - at)
        val zone = zoneOf(day)
        // the start and two marks at a third and two thirds of the line; the rightmost label is "עכשיו" (spec 03)
        val hours = if (end <= start) emptyList() else (0 until HomeRules.LINE_MARKS).map { i -> clock(start + (end - start) * i / HomeRules.LINE_MARKS, zone) }
        return TodayFigures(day.sum.runs, day.sum.skiM / 1000.0, Math.round(day.sum.descentM).toInt(), line, hours)
    }

    /**
     * "החופשה האחרונה": the holiday whose last day is the latest (spec 03), named after its site, with its dates as
     * [span] writes them; null without a holiday. [km] is the whole kilometres the holiday's figures show.
     */
    fun lastHoliday(days: List<SkiDay>, span: (LocalDate, LocalDate) -> String, km: (Double) -> Long): Pair<String, LastHoliday>? {
        val t = Trips.group(days).maxByOrNull { it.last } ?: return null
        val name = t.site.nameHe.ifEmpty { t.site.nameEn }
        return t.id to LastHoliday(name, span(t.first, t.last), t.sum.days, km(t.sum.skiM).toInt(), t.sum.runs).also { it.skiM = t.sum.skiM }
    }

    private fun add(line: MutableList<DaySeg>, kind: SegKind, ms: Long) {
        if (ms <= 0L) return
        // two pieces of the same kind side by side are one piece
        val last = line.lastOrNull()
        if (last != null && last.kind == kind) line[line.lastIndex] = DaySeg(kind, last.weight + ms.toFloat())
        else line.add(DaySeg(kind, ms.toFloat()))
    }

    private fun clock(ms: Long, zone: ZoneId): String {
        val t = Instant.ofEpochMilli(ms).atZone(zone).toLocalTime()
        return String.format(Locale.US, "%02d:%02d", t.hour, t.minute)
    }

    private fun zoneOf(d: SkiDay): ZoneId = try { ZoneId.of(d.site.zone) } catch (_: Exception) { ZoneId.systemDefault() }
}
