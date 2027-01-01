package app.skiin.history

import java.time.LocalDate

/** Where the screens go after a day was deleted from the time line of a day (spec 06). */
object DeleteRules {
    /**
     * A holiday is named by the date of its first ski day, so deleting that day renames the holiday, and deleting
     * its only day ends it. [days] are the ski days of the holiday the deleted day was in, [deleted] the day that
     * went. Returns the id of the page to go back to, or null when no day of the holiday is left.
     */
    fun tripAfter(days: List<LocalDate>, deleted: LocalDate): String? = days.filter { it != deleted }.minOrNull()?.toString()
}
