package app.skiin.sitepage

import app.skiin.R
import app.skiin.core.sites.SiteListRules
import kotlin.math.min

/** The four parts of what skiers added, in the spec's fixed order (spec 07, "מצבים ותנאים", "רגיל"). */
enum class SiteSectionKind(val title: Int, val topic: Int) {
    Food(R.string.site_page_food, R.string.site_page_food_topic),
    Rent(R.string.site_page_rent, R.string.site_page_rent_topic),
    Tips(R.string.site_page_tips, R.string.site_page_tips_topic),
    Parking(R.string.site_page_parking, R.string.site_page_parking_topic);

    /**
     * The kind "הוספת מידע" opens with: "חניה והגעה" has no kind of its own there yet, so it opens "טיפ" ("עד
     * שיוחלט על סוג נפרד", spec 07, line 153).
     */
    val addKind: SiteSectionKind get() = if (this == Parking) Tips else this
}

/** One approved item of a part: its name, its price as approved (local currency, may be missing), a note, the credit. */
class SiteItem(val name: String, val price: String?, val note: String, val by: String, val female: Boolean)

/**
 * What skiers added to a site, by part. The server has no endpoint for it yet, so today every part is empty and the
 * page shows the spec's empty state; the endpoint, the 30-day copy and the loading, offline and error states of
 * spec 07 come with it.
 */
class SiteCommunity(val parts: Map<SiteSectionKind, List<SiteItem>>) {
    fun of(kind: SiteSectionKind): List<SiteItem> = parts[kind] ?: emptyList()

    companion object {
        val EMPTY = SiteCommunity(emptyMap())
    }
}

/** The page's rules that are plain arithmetic and text, apart from Compose so they can be tested on the PC. */
object SitePageRules {
    /**
     * "מוצגות עד 8, והיתר כתג '+N' כך שהסכום שווה למונה": how many figures and the number of the tag (0 for no tag).
     */
    fun faces(count: Int): Pair<Int, Int> {
        val n = count.coerceAtLeast(0)
        val shown = min(n, SiteListRules.FACES_MAX)
        return shown to (n - shown)
    }

    /** "בכל חלק מוצגים עד 3 פריטים (הצעה)": how many items a part shows, all when it was opened with "הצג הכול". */
    fun shownItems(total: Int, expanded: Boolean): Int = if (expanded) total else min(total, SiteListRules.SECTION_ROWS)

    /** Does "הצג הכול (N)" show: "בחלק שיש בו יותר מ-3 פריטים", until it was pressed. */
    fun showAll(total: Int, expanded: Boolean): Boolean = !expanded && total > SiteListRules.SECTION_ROWS

    /** Does a name start with a Hebrew letter: "לאישגל" is joined, "ל-Ischgl" takes a hyphen. */
    fun hebrew(name: String): Boolean = name.firstOrNull { it.isLetter() }?.let { it in 'א'..'ת' } ?: false
}
