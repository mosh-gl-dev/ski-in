package app.skiin.core.trips

import app.skiin.core.Rules
import app.skiin.core.day.DayReader
import app.skiin.core.day.RecReader
import app.skiin.core.day.Recording
import app.skiin.core.sitedoc.Heights
import app.skiin.core.sitedoc.SiteDoc
import java.time.LocalDate
import java.time.ZoneId

/** A site the phone has a map of: what a day is read with. */
class SiteMap(val ref: SiteRef, val doc: SiteDoc, val heights: Heights)

/**
 * Builds the stored form of one recorded day from the raw recording files: finds the site the day was at,
 * cuts the day by the clock of that site and reads it with the day reader. The files are only read.
 *
 * A recording file holds one calendar day by the clock of the phone ([fileZone]). When the site's clock differs,
 * the site's day reaches into the file before or after, so those are read as well.
 */
class DayBuilder(
    /** The sites the phone has maps of. Asked again for every day, so a new map is used at once. */
    private val sites: () -> List<SiteMap>,
    private val fileZone: ZoneId,
    /** The lines of the recording file of a date, or null when there is none. */
    private val lines: (LocalDate) -> Sequence<String>?,
) {
    fun build(date: LocalDate): SkiDay {
        val main = RecReader.read(lines(date) ?: emptySequence())
        val site = siteOf(main, sites()) ?: return SkiDay(date, SiteRef.NONE, Sum(), emptyList(), main.points.lastOrNull()?.timeMs ?: 0L)
        val zone = ZoneId.of(site.ref.zone)
        val from = date.atStartOfDay(zone).toInstant().toEpochMilli()
        val to = date.plusDays(1).atStartOfDay(zone).toInstant().toEpochMilli()
        val fileFrom = date.atStartOfDay(fileZone).toInstant().toEpochMilli()
        val fileTo = date.plusDays(1).atStartOfDay(fileZone).toInstant().toEpochMilli()
        val rec = if (from >= fileFrom && to <= fileTo) main else {
            val all = sequence {
                if (from < fileFrom) lines(date.minusDays(1))?.let { yieldAll(it) }
                lines(date)?.let { yieldAll(it) }
                if (to > fileTo) lines(date.plusDays(1))?.let { yieldAll(it) }
            }
            RecReader.read(all)
        }
        val story = DayReader(site.doc, site.heights).read(rec, from, to)
        return DayDigest.of(story, site.doc, site.ref, date)
    }

    companion object {
        /**
         * The site a recording was at: the one whose ground holds the middle of its usable positions. Null when
         * there are none, or when they are at no site of [sites].
         */
        fun siteOf(rec: Recording, sites: List<SiteMap>): SiteMap? {
            val good = rec.points.filter { it.hasPosition && it.hAcc <= Rules.USABLE_ACCURACY_M }
            if (good.isEmpty()) return null
            val step = maxOf(1, good.size / Rules.DAY_SITE_SAMPLE)
            val sample = good.filterIndexed { i, _ -> i % step == 0 }
            val lat = sample.map { it.lat }.sorted()[sample.size / 2]
            val lon = sample.map { it.lon }.sorted()[sample.size / 2]
            val here = SiteRef("", "", "", "", lat, lon, "UTC")
            return sites.map { it to Trips.km(here, it.ref) }
                .filter { (s, km) -> km <= s.ref.radiusKm + Rules.DAY_SITE_MARGIN_KM }
                .minByOrNull { it.second }?.first
        }
    }
}
