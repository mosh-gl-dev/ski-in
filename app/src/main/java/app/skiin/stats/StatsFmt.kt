package app.skiin.stats

import android.content.Context
import app.skiin.R
import app.skiin.viewer.MapPalette
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * How the statistics are written: metric units, Hebrew labels, western numerals. Every number is
 * wrapped in a left-to-right isolate, so "12:31", "1,240" or "-3" keep their order inside right-to-left text.
 */
internal object StatsFmt {
    private const val LRI = "⁦"
    private const val PDI = "⁩"

    fun ltr(s: String): String = LRI + s + PDI

    fun int(v: Float): String = ltr(String.format(Locale.US, "%,d", Math.round(v)))

    fun int(v: Int): String = ltr(String.format(Locale.US, "%,d", v))

    fun dec1(v: Float): String = ltr(String.format(Locale.US, "%.1f", v))

    /** m/s -> "54" (km/h, whole). */
    fun kmh(ms: Float): String = int(SkiStats.kmh(ms))

    /** m/s -> "54.3" (km/h). */
    fun kmh1(ms: Float): String = dec1(SkiStats.kmh(ms))

    /** Metres -> "850 מ׳" or "12.4 ק״מ". */
    fun dist(c: Context, m: Float): String =
        if (m < 1000f) c.getString(R.string.stats_val_m, int(m)) else c.getString(R.string.stats_val_km, dec1(m / 1000f))

    fun metres(c: Context, m: Float): String = if (m.isNaN()) c.getString(R.string.ui_dash) else c.getString(R.string.stats_val_m, int(m))

    /** "4:32" (minutes:seconds) for a run, "1:05:10" beyond an hour. */
    fun clockDur(ms: Long): String {
        val s = (ms + 500L) / 1000L
        return ltr(
            if (s >= 3600L) String.format(Locale.US, "%d:%02d:%02d", s / 3600L, (s % 3600L) / 60L, s % 60L)
            else String.format(Locale.US, "%d:%02d", s / 60L, s % 60L),
        )
    }

    /** "42 דק׳" or "3:20 שע׳" for the totals of a day. */
    fun span(c: Context, ms: Long): String {
        val min = (ms + 30_000L) / 60_000L
        return if (min < 60L) c.getString(R.string.stats_val_min, int(min.toInt()))
        else c.getString(R.string.stats_val_hours, ltr(String.format(Locale.US, "%d:%02d", min / 60L, min % 60L)))
    }

    fun time(ms: Long): String = if (ms <= 0L) "—" else ltr(SimpleDateFormat("HH:mm", Locale.US).format(Date(ms)))

    /** Gradient -> "33°" (the sign stays on the right of the number, also in right-to-left text). */
    fun degrees(grade: Float): String = ltr(String.format(Locale.US, "%d°", Math.round(SkiStats.degrees(grade))))

    /** "היום", "אתמול" or "יום ו׳ 11.12". */
    fun day(c: Context, dayStartMs: Long, nowMs: Long = System.currentTimeMillis()): String {
        val today = StatsRepo.dayStartOf(nowMs)
        return when (dayStartMs) {
            today -> c.getString(R.string.stats_today)
            StatsRepo.dayStartOf(today - 3_600_000L * 12) -> c.getString(R.string.stats_yesterday)
            else -> {
                val d = Date(dayStartMs + 12 * 3_600_000L)
                SimpleDateFormat("EEE", Locale("he")).format(d) + " " + ltr(SimpleDateFormat("d.M", Locale.US).format(d))
            }
        }
    }

    fun difficultyColor(diff: Int): Int = MapPalette.argb(
        when (diff) {
            SkiStats.DIFF_BLACK -> MapPalette.BLACK
            SkiStats.DIFF_RED -> MapPalette.RED
            else -> MapPalette.BLUE
        },
    )

    fun difficultyName(c: Context, diff: Int): String = c.getString(
        when (diff) {
            SkiStats.DIFF_BLACK -> R.string.stats_diff_hard
            SkiStats.DIFF_RED -> R.string.stats_diff_medium
            else -> R.string.stats_diff_easy
        },
    )
}
