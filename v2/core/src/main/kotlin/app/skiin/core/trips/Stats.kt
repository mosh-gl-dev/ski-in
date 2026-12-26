package app.skiin.core.trips

import app.skiin.core.Rules
import java.time.LocalDate

/** The three ranges of the statistics screen. Exactly one is chosen. */
enum class StatsRange { ALL, SEASON, LAST_TRIP }

/** One bar of "לפי עונה". */
class SeasonBar(
    val season: Season,
    val skiM: Double,
    /** The site with the most kilometres in the season, and how many other sites were skied at. */
    val site: SiteRef,
    val otherSites: Int,
    val current: Boolean,
)

/** Everything the statistics screen shows, worked out from the stored days. */
class Stats(
    val range: StatsRange,
    /** The numbers of the chosen range. */
    val sum: Sum,
    /** How many holidays have a ski day inside the range. */
    val trips: Int,
    /** The current season, for the caption of the range "העונה". */
    val season: Season,
    /** The last holiday; null when there is none, and then its range cannot be chosen. */
    val lastTrip: Trip?,
    /** The fastest and the longest descent of the range, for the tiles. */
    val fastest: RunRecord?,
    val longest: RunRecord?,
    /** Always of all time, whatever the range. */
    val records: PersonalRecords,
    val seasons: List<SeasonBar>,
    /** No ski day was ever recorded. */
    val empty: Boolean,
) {
    /** "ירדת יותר מ-N פעמים את גובה האוורסט": N, or 0 when the strip is not shown. */
    val everests: Int get() = (sum.descentM / Rules.EVEREST_M).toInt()

    companion object {
        fun of(days: List<SkiDay>, range: StatsRange, today: LocalDate): Stats {
            val ski = days.filter { it.skiDay }.sortedBy { it.date }
            val trips = Trips.group(ski)
            val now = Season.of(today)
            val last = trips.lastOrNull()
            val inRange = when (range) {
                StatsRange.ALL -> ski
                StatsRange.SEASON -> ski.filter { Season.of(it.date) == now }
                StatsRange.LAST_TRIP -> last?.days ?: emptyList()
            }
            val dates = inRange.map { it.date }.toSet()
            val bars = ski.groupBy { Season.of(it.date) }.toSortedMap().map { (season, ds) ->
                val bySite = ds.groupBy { it.site.key }.values.sortedWith(compareByDescending<List<SkiDay>> { g -> g.sumOf { it.sum.skiM } }.thenBy { g -> g.first().date })
                SeasonBar(season, ds.sumOf { it.sum.skiM }, bySite.first().first().site, bySite.size - 1, season == now)
            }
            return Stats(
                range, inRange.fold(Sum()) { a, d -> a + d.sum }, trips.count { t -> t.days.any { it.date in dates } }, now, last,
                Records.fastest(inRange), Records.longest(inRange), PersonalRecords.of(ski), bars, ski.isEmpty(),
            )
        }
    }
}
