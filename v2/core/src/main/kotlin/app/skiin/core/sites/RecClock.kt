package app.skiin.core.sites

import app.skiin.core.Rules
import java.time.Instant
import java.time.ZoneId

/** The two clock rules of the recording's notifications (spec 10, rule 8). */
object RecClock {
    /** "שעות שקט להתראות": true from [Rules.QUIET_FROM_MIN] to [Rules.QUIET_TO_MIN] of the phone's clock. */
    fun quiet(nowMs: Long, zone: ZoneId): Boolean {
        val t = Instant.ofEpochMilli(nowMs).atZone(zone)
        val min = t.hour * 60 + t.minute
        return min >= Rules.QUIET_FROM_MIN || min < Rules.QUIET_TO_MIN
    }

    /** The end of the quiet hours that [nowMs] is in. */
    fun quietEndMs(nowMs: Long, zone: ZoneId): Long = nextAt(nowMs, zone, Rules.QUIET_TO_MIN)

    /** "שעת התזכורת אחרי עצירה ידנית": the first [Rules.STOP_REMINDER_MIN] after the stop. */
    fun reminderMs(stoppedMs: Long, zone: ZoneId): Long = nextAt(stoppedMs, zone, Rules.STOP_REMINDER_MIN)

    /**
     * When the reminder is shown, asked at [nowMs]: at [reminderMs]; and when that hour was missed (the phone
     * was off) and the quiet hours have begun since, at the next [Rules.STOP_REMINDER_MIN], never in the night.
     */
    fun reminderDueMs(stoppedMs: Long, nowMs: Long, zone: ZoneId): Long {
        val first = reminderMs(stoppedMs, zone)
        return if (first < nowMs && quiet(nowMs, zone)) nextAt(nowMs, zone, Rules.STOP_REMINDER_MIN) else first
    }

    /** The first moment after [fromMs] at which the clock shows [minuteOfDay]. */
    private fun nextAt(fromMs: Long, zone: ZoneId, minuteOfDay: Int): Long {
        val from = Instant.ofEpochMilli(fromMs).atZone(zone)
        var at = from.toLocalDate().atTime(minuteOfDay / 60, minuteOfDay % 60).atZone(zone)
        if (!at.isAfter(from)) at = at.plusDays(1)
        return at.toInstant().toEpochMilli()
    }
}
