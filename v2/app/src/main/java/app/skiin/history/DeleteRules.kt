package app.skiin.history

import java.time.LocalDate

/** Where the screens go after a day was deleted from the time line of a day, and what a deleted holiday takes with it (spec 06). */
object DeleteRules {
    /**
     * A holiday is named by the date of its first ski day, so deleting that day renames the holiday, and deleting
     * its only day ends it. [days] are the ski days of the holiday the deleted day was in, [deleted] the day that
     * went. Returns the id of the page to go back to, or null when no day of the holiday is left.
     */
    fun tripAfter(days: List<LocalDate>, deleted: LocalDate): String? = days.filter { it != deleted }.minOrNull()?.toString()

    /**
     * The days whose recordings go when a holiday is deleted: its ski days ([ski]), and every day between its first
     * and its last ski day that has a recording file ([recorded]) though nothing was skied on it (a rest day, a day
     * of bad weather). Such a day is shown on no screen, so left behind its raw positions would stay on the phone
     * with no way to delete them. The days before the first ski day and after the last one are the travel to the
     * holiday and back: they stay (the owner's decision), whatever [recorded] holds. Oldest first, each date once.
     */
    fun tripDates(ski: List<LocalDate>, recorded: Collection<LocalDate>): List<LocalDate> {
        val first = ski.minOrNull() ?: return emptyList()
        val last = ski.maxOrNull() ?: return emptyList()
        return (ski + recorded.filter { !it.isBefore(first) && !it.isAfter(last) }).distinct().sorted()
    }

    /**
     * Every calendar day from the first to the last ski day of a holiday: what must not hold the day being recorded
     * for the holiday to be deleted. The recording makes today's file whether it is listed yet or not.
     */
    fun tripSpan(ski: List<LocalDate>): List<LocalDate> {
        val first = ski.minOrNull() ?: return emptyList()
        val last = ski.maxOrNull() ?: return emptyList()
        return generateSequence(first) { d -> d.plusDays(1).takeIf { !it.isAfter(last) } }.toList()
    }
}
