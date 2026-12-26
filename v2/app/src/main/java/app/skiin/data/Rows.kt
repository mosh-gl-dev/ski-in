package app.skiin.data

import app.skiin.core.Rules
import app.skiin.core.day.Estimated
import app.skiin.core.sitedoc.Grade
import app.skiin.core.trips.DayLeg
import app.skiin.core.trips.LegType
import app.skiin.core.trips.SiteRef
import app.skiin.core.trips.SkiDay
import app.skiin.core.trips.Sum
import app.skiin.core.trips.Trip
import java.time.LocalDate

/** The rows one day is stored as. */
class StoredDay(val day: DayRow, val legs: List<LegRow>, val pauses: List<PauseRow>)

/** Between a day as the app works with it and the rows it is stored as. No Android here, so it is tested on the PC. */
object Rows {
    fun of(d: SkiDay, stamp: String, computedMs: Long): StoredDay {
        val date = d.date.toString()
        val s = d.sum
        val day = DayRow(
            date, d.site.key, d.site.nameHe, d.site.nameEn, d.site.country, d.site.lat, d.site.lon, d.site.zone,
            stamp, Rules.DAY_RULES_VERSION, computedMs, d.lastPointMs, d.skiDay, s.runs, s.lifts, s.skiM, s.descentM, s.liftM,
            s.estimatedM, s.netSkiMs, s.blueM, s.redM, s.blackM, s.topAltM, holiday = null,
        )
        val legs = d.legs.filter { it.type == LegType.LIFT || it.type == LegType.DESCENT }.map {
            LegRow(
                0, date, it.type.name, it.startMs, it.endMs, it.refId, it.sign, it.name, it.grade?.name, it.down, it.lengthM,
                it.estimatedM, it.verticalM, it.unknownVerticalM, it.movingMs, it.avgKmh, it.estimated.name, it.routeUnknown,
            )
        }
        val pauses = d.legs.filter { it.type == LegType.REST || it.type == LegType.NO_POSITION }.map {
            PauseRow(0, date, it.type.name, it.startMs, it.endMs, it.refId, it.name, it.hasPoints)
        }
        return StoredDay(day, legs, pauses)
    }

    fun day(r: DayRow, legs: List<LegRow>, pauses: List<PauseRow>): SkiDay {
        val all = legs.map {
            DayLeg(
                LegType.valueOf(it.kind), it.startMs, it.endMs, it.refId, it.sign, it.name, it.grade?.let(Grade::valueOf), it.down,
                it.lengthM, it.estimatedM, it.verticalM, it.unknownVerticalM, it.movingMs, it.avgKmh, Estimated.valueOf(it.estimated), it.routeUnknown,
            )
        } + pauses.map { DayLeg(LegType.valueOf(it.kind), it.startMs, it.endMs, refId = it.placeId, name = it.placeName, hasPoints = it.hasPoints) }
        return SkiDay(
            LocalDate.parse(r.date),
            if (r.siteKey.isEmpty()) SiteRef.NONE else SiteRef(r.siteKey, r.siteHe, r.siteEn, r.country, r.siteLat, r.siteLon, r.zone),
            Sum(if (r.skiDay) 1 else 0, r.runs, r.lifts, r.skiM, r.descentM, r.liftM, r.estimatedM, r.netSkiMs, r.blueM, r.redM, r.blackM, r.topAltM,
                unknownRuns = all.count { it.type == LegType.DESCENT && it.routeUnknown }),
            all.sortedBy { it.startMs }, r.lastPointMs,
        )
    }

    /** Every stored day, from the three tables as they were read. */
    fun days(days: List<DayRow>, legs: List<LegRow>, pauses: List<PauseRow>): List<SkiDay> {
        val l = legs.groupBy { it.date }
        val p = pauses.groupBy { it.date }
        return days.map { day(it, l[it.date] ?: emptyList(), p[it.date] ?: emptyList()) }
    }

    fun holiday(t: Trip): HolidayRow {
        val s = t.sum
        return HolidayRow(t.id, t.first.toString(), t.last.toString(), t.site.key, t.site.nameHe, s.days, s.runs, s.lifts, s.skiM, s.descentM, s.liftM, s.netSkiMs)
    }
}
