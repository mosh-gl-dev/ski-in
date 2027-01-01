package app.skiin.site

import app.skiin.core.nav.ClosingHours
import java.time.LocalDate
import java.time.ZoneId

/**
 * The lifts' closing times as the phone keeps them (README "Lift closing times", decision 129). The last ones the
 * site channel brought are saved per site with the site's day they came on, so planning and guidance know them
 * without reception (spec 04, "אין קליטה: ... שעות הסגירה ... לפי המידע האחרון שנשמר"; "שעות פעילות קבועות נשמרות עם
 * המפה"), and are dropped once that day is over ([SiteRules.HOURS_KEEP_DAYS]). Pure: the storage is SiteChannel's.
 */
object SiteHours {
    /** One line per ref, "ref HH:MM": a ref never holds a space or a line break, a time neither. */
    fun encode(hours: Map<String, String>): String =
        hours.entries.filter { (k, v) -> k.none { it.isWhitespace() } && v.none { it.isWhitespace() } }
            .joinToString("\n") { (k, v) -> "$k $v" }

    fun decode(text: String?): Map<String, String> {
        if (text.isNullOrBlank()) return emptyMap()
        val out = LinkedHashMap<String, String>()
        for (line in text.lineSequence()) {
            val at = line.indexOf(' ')
            if (at <= 0) continue
            val v = line.substring(at + 1).trim()
            if (v.isNotEmpty()) out[line.substring(0, at)] = v
        }
        return out
    }

    /** Hours saved on the site's day [savedDay] ("2026-12-27") still count on [today]. */
    fun current(savedDay: String?, today: LocalDate): Boolean {
        val d = savedDay?.let { runCatching { LocalDate.parse(it) }.getOrNull() } ?: return false
        return !d.isAfter(today) && !d.plusDays(SiteRules.HOURS_KEEP_DAYS).isBefore(today)
    }

    /** The planner's form; null when nothing usable is known (no closing warning at all, README). */
    fun of(hours: Map<String, String>, zone: ZoneId): ClosingHours? =
        if (hours.isEmpty()) null else ClosingHours.parse(hours, zone).takeIf { !it.isEmpty }
}
