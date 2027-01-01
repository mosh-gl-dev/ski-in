package app.skiin.site

import app.skiin.core.nav.ClosingHours
import java.time.LocalDate
import java.time.ZoneId

/**
 * The lifts' closing times as the phone keeps them (README "Lift closing times", decision 129). The last ones the
 * site channel brought are saved per site with the site's day they came on, so planning and guidance know them
 * without reception (spec 04, "אין קליטה: ... שעות הסגירה ... לפי המידע האחרון שנשמר"; "שעות פעילות קבועות נשמרות עם
 * המפה"). They go on counting on the days after the one they came on, so a morning without reception has them, and
 * are dropped [SiteRules.HOURS_KEEP_DAYS] days later. The spec asks for no "yesterday's" mark on them: the note of a
 * state older than 15 minutes ("מצב הרכבלים לא מעודכן") already says the site's state is not fresh. Pure: the storage
 * is SiteChannel's.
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

    /**
     * Hours saved on the site's day [savedDay] ("2026-12-27") still count on [today]: that day and the
     * [SiteRules.HOURS_KEEP_DAYS] after it. A day that is no date, or one after today (the clock was moved), does not.
     */
    fun current(savedDay: String?, today: LocalDate): Boolean {
        val d = savedDay?.let { runCatching { LocalDate.parse(it) }.getOrNull() } ?: return false
        return !d.isAfter(today) && !d.plusDays(SiteRules.HOURS_KEEP_DAYS).isBefore(today)
    }

    /** The planner's form; null when nothing usable is known (no closing warning at all, README). */
    fun of(hours: Map<String, String>, zone: ZoneId): ClosingHours? =
        if (hours.isEmpty()) null else ClosingHours.parse(hours, zone).takeIf { !it.isEmpty }

    /**
     * The last answer of "the closing hours of this site today", so the planner (which asks on every plan) gets the
     * same object while nothing changed. The day the hours were saved on is part of the key: the site sends the same
     * times every day, so the saved text does not change when today's state arrives, only its day does. Without it
     * "no hours" worked out from saved ones that were too old would be given all day.
     */
    class Memo {
        private class Kept(val site: String, val day: LocalDate, val text: String?, val savedDay: String?, val hours: ClosingHours?)

        @Volatile private var kept: Kept? = null

        /** [text] and [savedDay] as they are kept now ([encode]d hours and the site's day they came on). */
        fun hours(site: String, today: LocalDate, text: String?, savedDay: String?, zone: ZoneId): ClosingHours? {
            kept?.let { m -> if (m.site == site && m.day == today && m.text == text && m.savedDay == savedDay) return m.hours }
            val hours = if (text != null && current(savedDay, today)) of(decode(text), zone) else null
            kept = Kept(site, today, text, savedDay, hours)
            return hours
        }
    }
}
