package app.skiin.core.trips

import app.skiin.core.Rules
import java.time.LocalDate
import java.time.temporal.ChronoUnit
import kotlin.math.asin
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Spec "חופשה": a row of ski days in which no more than [Rules.TRIP_MAX_IDLE_DAYS] days without a descent pass
 * between two ski days, at sites within [Rules.TRIP_MAX_SITE_KM] of the site of the first day.
 */
class Trip(
    /** Its ski days, first to last. Never empty. */
    val days: List<SkiDay>,
) {
    val first: LocalDate get() = days.first().date
    val last: LocalDate get() = days.last().date

    /** What names it everywhere: the date of its first ski day. */
    val id: String get() = first.toString()

    val sum: Sum by lazy { days.fold(Sum()) { a, d -> a + d.sum } }

    /** The site most of the kilometres were skied at; the holiday is named after it. */
    val site: SiteRef by lazy {
        days.groupBy { it.site.key }.values.maxWith(compareBy<List<SkiDay>>({ g -> g.sumOf { it.sum.skiM } }).thenBy { g -> -g.first().date.toEpochDay() }).first().site
    }

    val season: Season get() = Season.of(last)

    /** "היום הראשון" is 1. */
    fun dayNumber(date: LocalDate): Int = days.indexOfFirst { it.date == date } + 1

    val records: TripRecords by lazy { TripRecords.of(days) }
}

object Trips {
    /** Great-circle distance between two sites, km. */
    fun km(a: SiteRef, b: SiteRef): Double {
        val p1 = Math.toRadians(a.lat)
        val p2 = Math.toRadians(b.lat)
        val dp = p2 - p1
        val dl = Math.toRadians(b.lon - a.lon)
        val h = sin(dp / 2) * sin(dp / 2) + cos(p1) * cos(p2) * sin(dl / 2) * sin(dl / 2)
        return 2 * 6371.0 * asin(sqrt(h.coerceIn(0.0, 1.0)))
    }

    /** The holidays of [days], oldest first. Days without a descent belong to none and close none by themselves. */
    fun group(days: List<SkiDay>): List<Trip> {
        val out = ArrayList<Trip>()
        var cur = ArrayList<SkiDay>()
        for (d in days.filter { it.skiDay }.sortedBy { it.date }) {
            if (cur.isNotEmpty()) {
                val idle = ChronoUnit.DAYS.between(cur.last().date, d.date) - 1
                if (idle > Rules.TRIP_MAX_IDLE_DAYS || km(cur.first().site, d.site) > Rules.TRIP_MAX_SITE_KM) {
                    out.add(Trip(cur))
                    cur = ArrayList()
                }
            }
            cur.add(d)
        }
        if (cur.isNotEmpty()) out.add(Trip(cur))
        return out
    }

    /**
     * Spec "חופשה בתהליך": the last holiday, while fewer than [Rules.TRIP_CLOSE_AFTER_DAYS] whole calendar days
     * have passed since its last ski day. [today] is the date by the clock of the site.
     */
    fun inProgress(trip: Trip, all: List<Trip>, today: LocalDate): Boolean =
        trip === all.lastOrNull() && ChronoUnit.DAYS.between(trip.last, today) <= Rules.TRIP_CLOSE_AFTER_DAYS
}

/** Spec "עונה": from 1 July to 30 June, written "2026/27". */
data class Season(val startYear: Int) : Comparable<Season> {
    val label: String get() = "$startYear/" + ((startYear + 1) % 100).toString().padStart(2, '0')

    override fun compareTo(other: Season): Int = startYear.compareTo(other.startYear)

    companion object {
        fun of(date: LocalDate): Season = Season(if (date.monthValue >= Rules.SEASON_START_MONTH) date.year else date.year - 1)
    }
}
