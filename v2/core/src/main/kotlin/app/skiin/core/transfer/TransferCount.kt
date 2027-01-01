package app.skiin.core.transfer

import app.skiin.core.Rules
import java.time.temporal.ChronoUnit

/** Counts that the questions of restore and import show before anything is downloaded or read. */
object TransferCount {
    /**
     * "נמצאו N ימי גלישה ב-M חופשות": the holidays [days] fall into, by the rule of "חופשות" (more than
     * [Rules.TRIP_MAX_IDLE_DAYS] days without skiing, or another site, starts a new holiday). Only the date and the
     * site key are known before the days are downloaded, so a site change stands for the distance rule.
     */
    fun holidays(days: List<ExportDay>): Int {
        var n = 0
        var last: ExportDay? = null
        for (d in days.sortedBy { it.date }) {
            val prev = last
            val apart = prev == null || ChronoUnit.DAYS.between(prev.date, d.date) - 1 > Rules.TRIP_MAX_IDLE_DAYS ||
                (prev.site.isNotEmpty() && d.site.isNotEmpty() && prev.site != d.site)
            if (apart) n++
            last = d
        }
        return n
    }

    /** Whole megabytes for "הגודל ב-MB", never 0 for something that is not empty. */
    fun mb(bytes: Long): Long = if (bytes <= 0) 0 else ((bytes + MB - 1) / MB)

    private const val MB = 1024L * 1024
}
