package app.skiin.core.segments

import app.skiin.core.Rules
import app.skiin.core.day.DayReader
import app.skiin.core.day.DayStory
import app.skiin.core.day.Recording
import app.skiin.core.sitedoc.Heights
import app.skiin.core.sitedoc.SiteDoc
import java.security.SecureRandom
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.util.Locale
import java.util.Random

/** A segment ready to be queued: its random id, what it is on, and the request body of POST /v1/segments. */
class Outgoing(val id: String, val ref: String, val body: String)

/**
 * The day's anonymous segments, from the recording to the bodies that go out (spec 12, spec 10 rule 19):
 * reads the site's day with the day reader, cuts it ([SegmentCutter]), keeps only what the day's quota allows
 * ([DayQuota]: the first segment of a run or lift, one off-map segment per 200 m cell) and writes each one as the
 * body of POST /v1/segments with a fresh random id. Pure, no Android; one caller at a time.
 */
class Segmenter(
    private val doc: SiteDoc,
    heights: Heights,
    inside: (Double, Double) -> Boolean,
    /** The site's clock: its day and the part of the day. */
    private val zone: ZoneId,
    private val random: Random = SecureRandom(),
) {
    private val reader = DayReader(doc, heights)
    private val cutter = SegmentCutter(doc, heights, inside)

    /** The site's day [date] out of a recording that may hold more. */
    fun read(rec: Recording, date: LocalDate): DayStory {
        val (from, to) = SiteDay.window(date, zone)
        return reader.read(rec, from, to)
    }

    /**
     * The segments of [story] (the site's day [date]) that the quota still allows, each taken from [quota] as it
     * is returned. [finishedOnly]: see [SegmentCutter.cut]. [mapVersion]: the version of the map the phone has.
     * [notBefore]: the last time "עזור לשפר את המפה" was seen off; nothing that started by then is sent, so turning
     * the switch on again never sends what was skied while it was off.
     *
     * Every piece is looked at once: a piece that started by the end of the pieces of an earlier call
     * ([DayQuota.doneMs]) is not cut again, even when a later read of the day draws its descent a little
     * differently (another first cell off the map, a stop that the reader now joins to the descent). Without it the
     * same stretch could go twice under two random ids, and the server would count it twice.
     */
    fun next(story: DayStory, date: LocalDate, quota: DayQuota, finishedOnly: Boolean, mapVersion: Int, notBefore: Long = 0L): List<Outgoing> {
        require(quota.date == date && quota.site == doc.site) { "the quota of another day or site" }
        val after = maxOf(quota.doneMs, notBefore)
        val out = ArrayList<Outgoing>()
        var done = after
        for (p in cutter.cut(story, finishedOnly)) {
            if (p.startMs <= after) continue
            done = maxOf(done, p.endMs)
            if (!quota.allows(p)) continue
            val id = SegBody.newId(random)
            val body = SegBody.json(id, doc.site, p, mapVersion, date, SegBody.partOfDay(p.startMs, zone)) ?: continue
            quota.take(p)
            out.add(Outgoing(id, p.ref, body))
        }
        quota.doneMs = done
        return out
    }
}

/**
 * What was already sent of one site's day (spec 10 rule 19): the runs and lifts that had their first segment and
 * the 200 m cells that had their off-map one, and up to when the day was already cut ([doneMs]). Kept on the
 * phone only, never sent.
 */
class DayQuota(
    val site: String,
    val date: LocalDate,
    refs: Collection<String> = emptyList(),
    cells: Collection<Long> = emptyList(),
    /** The end of the last piece already looked at, ms; pieces that start by then are not cut again. */
    var doneMs: Long = 0L,
) {
    private val refs = LinkedHashSet(refs)
    private val cells = LinkedHashSet(cells)

    fun allows(p: SegPiece): Boolean = if (p.ref == SegRef.OFF) p.cell != null && p.cell !in cells else p.ref !in refs

    fun take(p: SegPiece) {
        if (p.ref == SegRef.OFF) p.cell?.let { cells.add(it) } else refs.add(p.ref)
    }

    /** This quota when it is of [site] and [date]; a new, empty one otherwise (a new day starts from nothing). */
    fun forDay(site: String, date: LocalDate): DayQuota = if (site == this.site && date == this.date) this else DayQuota(site, date)

    /** One item a line: the site, the date, then "d <doneMs>", "r <ref>" and "c <cell>", and "end" last. */
    fun encode(): String = buildString {
        append(site).append('\n').append(date).append('\n')
        append("d ").append(doneMs).append('\n')
        for (r in refs) append("r ").append(r).append('\n')
        for (c in cells) append("c ").append(c).append('\n')
        append(END).append('\n')
    }

    companion object {
        private const val END = "end"

        /**
         * What [encode] wrote; null when it cannot be read. A file cut short (no "end") is not read either: a quota
         * that forgot some runs would send their segments a second time.
         */
        fun decode(text: String): DayQuota? {
            val lines = text.split('\n')
            if (lines.size < 3 || lines[0].isEmpty() || END !in lines) return null
            val date = try { LocalDate.parse(lines[1]) } catch (_: Exception) { return null }
            val body = lines.drop(2)
            val refs = body.filter { it.startsWith("r ") }.map { it.substring(2) }
            val cells = body.filter { it.startsWith("c ") }.mapNotNull { it.substring(2).toLongOrNull() }
            val done = body.firstOrNull { it.startsWith("d ") }?.substring(2)?.toLongOrNull() ?: 0L
            return DayQuota(lines[0], date, refs, cells, done)
        }
    }
}

/** The request body of POST /v1/segments (spec 12, the contract): no account, no device, no time but the date and the part of the day. */
object SegBody {
    /** 16 random hex characters: never derived from the account or the phone, and never used for anything else. */
    fun newId(random: Random = SecureRandom()): String {
        val b = ByteArray(8)
        random.nextBytes(b)
        return b.joinToString("") { "%02x".format(it) }
    }

    /** "am" before 11:00, "mid" from 11:00 to 14:00, "pm" from 14:00, by the site's clock. */
    fun partOfDay(ms: Long, zone: ZoneId): String {
        val h = Instant.ofEpochMilli(ms).atZone(zone).hour
        return when {
            h < Rules.SEG_MID_FROM_HOUR -> "am"
            h < Rules.SEG_PM_FROM_HOUR -> "mid"
            else -> "pm"
        }
    }

    /**
     * The body, at most [maxBytes] in UTF-8. A line that makes it heavier is thinned: every k-th position is kept,
     * always the first and the last, and each keeps its own height. Null when even two positions do not fit.
     */
    fun json(id: String, site: String, p: SegPiece, mapVersion: Int, date: LocalDate, part: String, maxBytes: Int = Rules.SEG_MAX_BODY_BYTES): String? {
        if (p.size < 2) return null
        val head = buildString {
            append("{\"id\":").append(quote(id))
            append(",\"site\":").append(quote(site))
            append(",\"ref\":").append(quote(p.ref))
            append(",\"kind\":").append(quote(p.kind.wire))
            append(",\"map_version\":").append(mapVersion)
            append(",\"date\":").append(quote(date.toString()))
            append(",\"part\":").append(quote(part))
            append(",\"line\":[")
        }
        val headBytes = head.toByteArray(Charsets.UTF_8).size
        // (a height the server cannot take would make it refuse the whole segment as "bad_segment")
        val points = Array(p.size) { i ->
            val alt = if (p.alt[i].isNaN()) 0.0 else p.alt[i].coerceIn(Rules.SEG_ALT_MIN_M, Rules.SEG_ALT_MAX_M)
            String.format(Locale.US, "[%.6f,%.6f,%.1f]", p.lat[i], p.lon[i], alt)
        }
        var step = 1
        while (true) {
            val keep = ArrayList<Int>()
            var i = 0
            while (i < p.size - 1) {
                keep.add(i); i += step
            }
            keep.add(p.size - 1)
            // (the positions are ASCII, so their characters are their bytes)
            var bytes = headBytes + 2
            for (k in keep) bytes += points[k].length + 1
            if (bytes <= maxBytes) return buildString {
                append(head)
                keep.forEachIndexed { n, k -> if (n > 0) append(','); append(points[k]) }
                append("]}")
            }
            if (keep.size <= 2) return null
            // what is too much tells about how far to thin
            step = maxOf(step + 1, (step * bytes.toDouble() / maxBytes).toInt() + 1)
        }
    }

    private fun quote(s: String): String = buildString {
        append('"')
        for (c in s) when {
            c == '"' -> append("\\\"")
            c == '\\' -> append("\\\\")
            c < ' ' -> append(String.format(Locale.US, "\\u%04x", c.code))
            else -> append(c)
        }
        append('"')
    }
}

/** The calendar day of a site by its clock (spec 10 rule 7), and where its lines are among the phone's files. */
object SiteDay {
    /** [from, to) of the site's day [date], ms. */
    fun window(date: LocalDate, zone: ZoneId): Pair<Long, Long> =
        date.atStartOfDay(zone).toInstant().toEpochMilli() to date.plusDays(1).atStartOfDay(zone).toInstant().toEpochMilli()

    /**
     * The lines of the recording files that may hold the site's day [date]: one file per day of the phone's clock
     * ([fileZone]); when the site's clock differs, the day before or after is read too (as DayBuilder does).
     */
    fun lines(date: LocalDate, siteZone: ZoneId, fileZone: ZoneId, files: (LocalDate) -> Sequence<String>?): Sequence<String> {
        val (from, to) = window(date, siteZone)
        val (fileFrom, fileTo) = window(date, fileZone)
        return sequence {
            if (from < fileFrom) files(date.minusDays(1))?.let { yieldAll(it) }
            files(date)?.let { yieldAll(it) }
            if (to > fileTo) files(date.plusDays(1))?.let { yieldAll(it) }
        }
    }
}
