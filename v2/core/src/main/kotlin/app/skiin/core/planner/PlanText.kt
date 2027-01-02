package app.skiin.core.planner

import java.time.LocalDate

/**
 * A plan kept on the phone: what the user set, when it was saved (0 for the draft) and the content it was built on.
 * [body] is the plan as it goes to the server and to its shared page ([PlanWire]: the day cards, the gear and the
 * budget as they were at the save); empty for the draft and for a plan saved before the app sent plans.
 */
data class SavedPlan(val trip: Trip, val savedMs: Long = 0L, val rev: String = "", val body: String = "")

/**
 * The planner's small text format (the app keeps JSON for maps and server bodies only). One `key=value` a line under
 * a first line naming the format; unknown keys are skipped and a missing one takes its default, so an older or newer
 * app reads what it can:
 *
 *     skiin-plan/1
 *     site=3e67d6a45d39
 *     from=2026-12-15
 *     to=2026-12-17
 *     days=3
 *     adults=2
 *     children=0
 *     level=intermediate
 *     saved=1798275600000
 *     rev=4be1c0de99aa
 *     body={"v":1,"site":"3e67d6a45d39",...}
 *
 * `body` is the one value that is JSON: it is the server body of the plan ([PlanWire]), kept as it is sent, on one
 * line.
 */
object PlanText {
    private const val HEAD = "skiin-plan/1"

    fun write(p: SavedPlan): String = buildString {
        appendLine(HEAD)
        p.trip.site?.let { appendLine("site=${clean(it)}") }
        p.trip.from?.let { appendLine("from=$it") }
        p.trip.to?.let { appendLine("to=$it") }
        appendLine("days=${p.trip.skiDays}")
        appendLine("adults=${p.trip.adults}")
        appendLine("children=${p.trip.children}")
        appendLine("level=${p.trip.level.key}")
        appendLine("saved=${p.savedMs}")
        if (p.rev.isNotEmpty()) appendLine("rev=${clean(p.rev)}")
        if (p.body.isNotEmpty()) appendLine("body=${clean(p.body)}")
    }

    /** Null when [text] is not a plan of this format. Values outside the rules are brought back inside them. */
    fun read(text: String): SavedPlan? {
        val lines = text.lineSequence().map { it.trim() }.toList()
        if (lines.firstOrNull() != HEAD) return null
        val kv = lines.drop(1).mapNotNull { l -> l.indexOf('=').takeIf { it > 0 }?.let { l.substring(0, it) to l.substring(it + 1) } }.toMap()
        fun day(k: String): LocalDate? = kv[k]?.let { runCatching { LocalDate.parse(it) }.getOrNull() }
        val from = day("from")
        var to = day("to")
        if (from == null || (to != null && to.isBefore(from))) to = null
        if (from != null && to != null && to.toEpochDay() - from.toEpochDay() >= PlannerRules.MAX_RANGE_DAYS) {
            to = from.plusDays(PlannerRules.MAX_RANGE_DAYS - 1L)
        }
        var trip = Trip(
            site = kv["site"]?.takeIf { it.isNotBlank() },
            from = from,
            to = to,
            level = Level.of(kv["level"]),
        ).withAdults(kv["adults"]?.toIntOrNull() ?: PlannerRules.ADULTS_DEFAULT)
            .withChildren(kv["children"]?.toIntOrNull() ?: PlannerRules.CHILDREN_DEFAULT)
        val range = trip.rangeDays
        trip = trip.copy(skiDays = if (range == 0) 0 else (kv["days"]?.toIntOrNull() ?: range).coerceIn(1, range))
        return SavedPlan(trip, kv["saved"]?.toLongOrNull() ?: 0L, kv["rev"] ?: "", kv["body"] ?: "")
    }

    /** A value never holds a line break or a stray "=" of its own. */
    private fun clean(s: String) = s.filter { it != '\n' && it != '\r' }
}
