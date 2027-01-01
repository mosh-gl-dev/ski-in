package app.skiin.core.planner

import app.skiin.core.sitedoc.Grade
import java.time.LocalDate
import java.time.temporal.ChronoUnit

/**
 * "רמת הגלישה" (spec 07, line 223): "'מתחיל' בונה ממסלולים כחולים בלבד, 'בינוני' עד אדום, 'מתקדם' כל הצבעים. אותה
 * חלוקה כמו מסנן הרמה בניווט." [key] is how it is saved.
 */
enum class Level(val key: String) {
    BEGINNER("beginner"), INTERMEDIATE("intermediate"), ADVANCED("advanced");

    /** May a run of [grade] be in a plan of this level. Green counts as blue; links and ungraded pieces never decide. */
    fun allows(grade: Grade): Boolean = when (grade) {
        Grade.GREEN, Grade.BLUE -> true
        Grade.RED -> this != BEGINNER
        Grade.BLACK -> this == ADVANCED
        Grade.LINK, Grade.OTHER -> false
    }

    companion object {
        val DEFAULT = INTERMEDIATE
        fun of(key: String?): Level = entries.firstOrNull { it.key == key } ?: DEFAULT
    }
}

/**
 * What the user set in the three steps of "תכנון טיול": where, when and who. Immutable; every change makes a new one
 * through the rules below, so a value outside the spec's ranges can never be shown.
 */
data class Trip(
    val site: String? = null,
    val from: LocalDate? = null,
    val to: LocalDate? = null,
    /** "מספר ימי גלישה"; 0 while there are no dates. */
    val skiDays: Int = 0,
    val adults: Int = PlannerRules.ADULTS_DEFAULT,
    val children: Int = PlannerRules.CHILDREN_DEFAULT,
    val level: Level = Level.DEFAULT,
) {
    /** "מתוך N ימים בתאריכים": the days of the range, both ends counted; 0 without two dates. */
    val rangeDays: Int get() = if (from == null || to == null) 0 else (ChronoUnit.DAYS.between(from, to) + 1).toInt()

    /** "כשיש אתר ותאריכים תקינים": the plan, the gear, the budget and the actions show. */
    val ready: Boolean get() = site != null && rangeDays in 1..PlannerRules.MAX_RANGE_DAYS && skiDays in 1..rangeDays

    val people: Int get() = adults + children

    /** "ימי הגלישה הם הימים הראשונים ברצף מ'מתאריך' (הצעה)" (spec 07, line 221). */
    fun skiDates(): List<LocalDate> = if (from == null) emptyList() else (0 until skiDays).map { from.plusDays(it.toLong()) }

    /** The key a saved plan is kept under: "תוכנית אחת לכל צירוף של אתר ו'מתאריך'" (spec 07, line 233). */
    val saveKey: String? get() = if (site == null || from == null) null else "${site}_$from"

    fun withSite(id: String): Trip = copy(site = id)

    /**
     * "'מתאריך' לא לפני היום ... הזזת 'מתאריך' אחרי 'עד תאריך' מזיזה את 'עד תאריך' לאותו יום" (spec 07, line 219),
     * and the range never grows past [PlannerRules.MAX_RANGE_DAYS].
     */
    fun withFrom(day: LocalDate, today: LocalDate): Trip {
        val f = if (day.isBefore(today)) today else day
        var t = to
        if (t != null && t.isBefore(f)) t = f
        if (t != null && ChronoUnit.DAYS.between(f, t) >= PlannerRules.MAX_RANGE_DAYS) t = f.plusDays(PlannerRules.MAX_RANGE_DAYS - 1L)
        return reDays(f, t)
    }

    /**
     * "'מתאריך' לא לפני היום" (spec 07, line 219) for a trip that was not just picked: a draft or a saved plan opened
     * again after its dates passed. The same rule as a pick of its own "מתאריך" today ([withFrom]), so the screen
     * has one behaviour: "מתאריך" becomes today, "עד תאריך" stays when it is still ahead (a holiday in progress keeps
     * its end and shows the days left) and moves to today when it passed too, and the ski days follow the shorter
     * range. A trip without dates, or one that starts today or later, is returned as it is.
     */
    fun notBefore(today: LocalDate): Trip {
        val f = from ?: return this
        return if (f.isBefore(today)) withFrom(f, today) else this
    }

    /** "'עד תאריך' לא לפני 'מתאריך'" and at most [PlannerRules.MAX_RANGE_DAYS] from it. Without "מתאריך" it sets both. */
    fun withTo(day: LocalDate, today: LocalDate): Trip {
        val f = from ?: (if (day.isBefore(today)) today else day)
        var t = if (day.isBefore(f)) f else day
        if (ChronoUnit.DAYS.between(f, t) >= PlannerRules.MAX_RANGE_DAYS) t = f.plusDays(PlannerRules.MAX_RANGE_DAYS - 1L)
        return reDays(f, t)
    }

    /**
     * "ברירת המחדל שווה למספר הימים בטווח. קיצור הטווח מוריד את הערך למרב החדש" (spec 07, line 220). A value the
     * user lowered stays when the range grows; one that was the whole range follows it.
     */
    private fun reDays(f: LocalDate, t: LocalDate?): Trip {
        val next = copy(from = f, to = t)
        val n = next.rangeDays
        val days = when {
            n == 0 -> 0
            skiDays == 0 || skiDays == rangeDays -> n
            else -> skiDays.coerceIn(1, n)
        }
        return next.copy(skiDays = days)
    }

    /** "משנים ב-1", within 1 and the days of the range ("כבויים בקצה הטווח"). */
    fun withSkiDays(n: Int): Trip = if (rangeDays == 0) this else copy(skiDays = n.coerceIn(1, rangeDays))

    fun withAdults(n: Int): Trip = copy(adults = n.coerceIn(PlannerRules.ADULTS_MIN, PlannerRules.ADULTS_MAX))

    fun withChildren(n: Int): Trip = copy(children = n.coerceIn(PlannerRules.CHILDREN_MIN, PlannerRules.CHILDREN_MAX))

    /** Did the change from [before] need a new plan, or only a new budget ("שינוי מבוגרים וילדים מעדכן את התקציב במקום"). */
    fun needsRebuild(before: Trip): Boolean =
        site != before.site || from != before.from || to != before.to || skiDays != before.skiDays || level != before.level
}

/**
 * "הטיוטה נשמרת בכל שינוי" (spec 07): says when the draft is to be written. The trip the screen [opened] with is not
 * a change: opened from another site's page and left at once, it must not replace the draft the user was editing.
 * After the first change every value is written, the opened one too (a count raised and lowered back again).
 */
class DraftGate(private val opened: Trip) {
    private var changed = false

    fun keeps(trip: Trip): Boolean {
        if (!changed && trip == opened) return false
        changed = true
        return true
    }
}
