package app.skiin.sitepage

import app.skiin.R
import app.skiin.core.planner.CommunityPage
import app.skiin.core.planner.ItemKind
import app.skiin.core.sites.SiteListRules
import kotlin.math.min

/** The four parts of what skiers added, in the spec's fixed order (spec 07, "מצבים ותנאים", "רגיל"). */
enum class SiteSectionKind(val title: Int, val topic: Int, val item: ItemKind) {
    Food(R.string.site_page_food, R.string.site_page_food_topic, ItemKind.FOOD),
    Rent(R.string.site_page_rent, R.string.site_page_rent_topic, ItemKind.RENT),
    Tips(R.string.site_page_tips, R.string.site_page_tips_topic, ItemKind.TIP),
    // spec 07 recommends a sixth kind "חניה והגעה" (line 153: "עד שיוחלט על סוג נפרד"); the server has it, so the
    // part opens its own kind rather than "טיפ"
    Parking(R.string.site_page_parking, R.string.site_page_parking_topic, ItemKind.PARKING),
}

/**
 * One item of a part: its name, its price as approved (local currency, may be missing), a note, the credit; [pending]
 * for my own item still "בבדיקה" (shown only to me, first in its part).
 */
class SiteItem(val name: String, val price: String?, val note: String, val by: String, val female: Boolean, val pending: Boolean = false)

/** What skiers added to a site, by part (from community/CommunityRepo.kt). */
class SiteCommunity(val parts: Map<SiteSectionKind, List<SiteItem>>) {
    fun of(kind: SiteSectionKind): List<SiteItem> = parts[kind] ?: emptyList()

    companion object {
        val EMPTY = SiteCommunity(emptyMap())

        /** The server's page by part, my pending items first; [price] writes an item's price in the site's money. */
        fun of(page: CommunityPage, price: (Int) -> String): SiteCommunity = SiteCommunity(
            SiteSectionKind.entries.associateWith { k ->
                page.of(k.item).map { SiteItem(it.name, it.price?.let(price), it.detail, it.by, it.female, it.pending) }
            },
        )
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
