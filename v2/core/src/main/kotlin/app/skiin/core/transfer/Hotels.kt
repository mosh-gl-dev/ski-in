package app.skiin.core.transfer

import java.time.LocalDate

/**
 * The hotel of a holiday (spec 04: "חזרה למלון ... נשמרת לכל החופשה"): the place of [site]'s map that was marked,
 * by its id in the site document (`place:alpenhaus`), and when it was marked. A holiday is at one site, so the site
 * and the time say which holiday it is; nothing else is kept, and no position.
 */
data class HotelPoint(
    /** The catalogue id of the site, the same text as [ExportDay.site]. */
    val site: String,
    /** The id of the marked place in the site document. */
    val place: String,
    /** When it was marked, ms; 0 when not known. */
    val savedMs: Long,
)

/**
 * The hotel points in the export file and in the backup (spec 11: "בנוסף 9 ערכי הדמות ונקודת המלון של כל חופשה").
 *
 * In the export file each is one line of the table of contents, `hotel=<site>,<ms>,<place id>`. In the backup,
 * which keeps one packed copy a day and no table of contents, the hotel of a day's site is the first line of that
 * day's copy, `#hotel=<site>,<ms>,<place id>`: no recording line starts with `#`, so a reader that does not know
 * it drops it with the other lines that are no record (RecLines.isRecord), and the server stores the copy as it
 * came. The format version stays 1 both ways.
 */
object Hotels {
    /** The key of a hotel line in the table of contents of an export file. */
    const val KEY = "hotel"

    /** What the hotel line of a day's copy in the backup starts with. */
    const val DAY_PREFIX = "#hotel="

    /** Not in the spec: an id longer than this is no id of a site or a place. */
    const val MAX_ID = 200

    /** `<site>,<ms>,<place id>`; null for a point that cannot be written (an empty id, a comma in the site, a line break). */
    fun value(h: HotelPoint): String? {
        if (!valid(h)) return null
        return h.site + "," + h.savedMs.coerceAtLeast(0L) + "," + h.place
    }

    /** Reads [value]'s text; null for anything else. The place comes last, so a comma in it is part of it. */
    fun parse(v: String): HotelPoint? {
        val p = v.trimEnd('\r').split(',', limit = 3)
        if (p.size < 3) return null
        val ms = p[1].toLongOrNull() ?: return null
        return HotelPoint(p[0], p[2], ms.coerceAtLeast(0L)).takeIf { valid(it) }
    }

    private fun valid(h: HotelPoint): Boolean =
        h.site.isNotEmpty() && h.place.isNotEmpty() && h.site.length <= MAX_ID && h.place.length <= MAX_ID &&
            ',' !in h.site && h.site.none { it == '\n' || it == '\r' } && h.place.none { it == '\n' || it == '\r' }

    /** The hotel line that goes first in a day's copy in the backup; null when [h] cannot be written. */
    fun dayLine(h: HotelPoint): String? = value(h)?.let { DAY_PREFIX + it }

    /** The hotel of a line of a day's copy; null for every other line. */
    fun ofDayLine(line: String): HotelPoint? = if (line.startsWith(DAY_PREFIX)) parse(line.substring(DAY_PREFIX.length)) else null

    /**
     * [lines] of a day's copy from the backup without its hotel lines; [onHotel] is told of each as the lines are
     * read. Lines that are never read tell nothing.
     */
    fun tap(lines: Sequence<String>, onHotel: (HotelPoint) -> Unit): Sequence<String> = lines.filter { line ->
        if (!line.startsWith(DAY_PREFIX)) return@filter true
        ofDayLine(line)?.let(onHotel)
        false
    }

    /** The hotel of [site] in [list]: the one marked last. */
    fun of(list: List<HotelPoint>, site: String): HotelPoint? = list.filter { it.site == site }.maxByOrNull { it.savedMs }

    /**
     * [mine] with [incoming] (a file, the backup): one hotel a site, the one marked later. The phone's own stays
     * when the times are the same, and a site only one side knows is kept, as import and restore take nothing away.
     * Sorted by site, so the same points always give the same text.
     */
    fun merge(mine: List<HotelPoint>, incoming: List<HotelPoint>): List<HotelPoint> {
        val out = LinkedHashMap<String, HotelPoint>()
        for (h in mine + incoming) {
            if (!valid(h)) continue
            val have = out[h.site]
            if (have == null || h.savedMs > have.savedMs) out[h.site] = h
        }
        return out.values.sortedBy { it.site }
    }

    /**
     * [mine] after [place] was marked as the hotel at [site] at [nowMs]. The same place again changes nothing: the
     * time of the first marking stays, so a copy of it in a file is not "later" than the phone's.
     */
    fun marked(mine: List<HotelPoint>, site: String, place: String, nowMs: Long): List<HotelPoint> {
        val h = HotelPoint(site, place, nowMs.coerceAtLeast(1L))
        if (!valid(h)) return mine
        if (of(mine, site)?.place == place) return mine
        return (mine.filter { it.site != site } + h).sortedBy { it.site }
    }

    /** The points as text, one a line, for the phone's own storage; [decode] reads it back. */
    fun encode(list: List<HotelPoint>): String = list.mapNotNull { value(it) }.joinToString("\n")

    fun decode(text: String?): List<HotelPoint> = merge(emptyList(), (text ?: "").lineSequence().mapNotNull { parse(it) }.toList())

    /** What the phone notes when the copy of [date] went up with [h] in it; [resend] reads it. */
    fun carried(date: LocalDate, h: HotelPoint): String = "$date|${value(h).orEmpty()}"

    /**
     * The days that go up again only to carry a hotel the backup does not hold yet. [hotels] are the phone's;
     * [sent] is, for each site, what [carried] gave when its hotel last went up; [days] are the phone's ski days;
     * [uploading] the days that go up anyway; [mine] the days whose copy in the backup is the one this phone sent,
     * as it is now. A site needs its hotel sent when the hotel is new or changed, or when the day that carried it
     * is no longer on the phone (it was deleted, and its copy in the backup with it). When a day of the site goes
     * up anyway, that day carries it. Else the site's last day among [mine] is given: sending it again changes
     * nothing but the hotel line. A day that another phone backed up is never sent over for a hotel, so a site
     * with no day among [mine] waits.
     */
    fun resend(
        hotels: List<HotelPoint>, sent: Map<String, String>, days: List<ExportDay>, uploading: Set<LocalDate>, mine: Set<LocalDate>,
    ): List<LocalDate> {
        val out = ArrayList<LocalDate>()
        for (h in merge(emptyList(), hotels)) {
            val at = days.filter { it.site == h.site }.map { it.date }
            if (at.any { sent[h.site] == carried(it, h) }) continue
            if (at.any { it in uploading }) continue
            at.filter { it in mine }.maxOrNull()?.let { out.add(it) }
        }
        return out.sorted()
    }
}
