package app.skiin.sitepage

import app.skiin.R
import app.skiin.core.planner.CommunityPage
import app.skiin.core.planner.ItemKind
import app.skiin.core.planner.PassPrice
import app.skiin.core.sites.SiteListRules
import app.skiin.core.units.UnitRules
import app.skiin.core.units.UnitSystem
import app.skiin.core.units.Units
import app.skiin.sites.SiteText
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToLong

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

/**
 * The site's day pass as the page writes it (spec 11, "מסכי מנהל": "שינוי מחיר הסקי-פס ... מוצג ב'מידע על אתר'"):
 * the adult's and the child's price in the site's money, each missing when the admin did not enter it, and the season
 * the prices are for (may be empty).
 */
class SitePass(val adult: String?, val child: String?, val season: String) {
    companion object {
        /**
         * The server's prices for the page, or null when there is nothing to show: no prices entered, or neither an
         * adult's nor a child's (spec 12: a site whose prices were not entered shows no price). [price] writes a
         * number in the site's money, as for the items.
         */
        fun of(pass: PassPrice?, price: (Int) -> String): SitePass? {
            val adult = pass?.adult?.takeIf { it > 0 }
            val child = pass?.child?.takeIf { it > 0 }
            if (pass == null || (adult == null && child == null)) return null
            return SitePass(adult?.let(price), child?.let(price), pass.season.trim())
        }
    }
}

/** The page's rules that are plain arithmetic and text, apart from Compose so they can be tested on the PC. */
object SitePageRules {
    /**
     * "ק״מ מסלולים" in the chosen units (spec 10, rule 15: miles "באותו מספר ספרות אחרי הנקודה כמו בק״מ", here
     * none). Whole, and never 0, as the km figure (SiteText.km). The value itself stays in km.
     */
    fun pisteLength(km: Double, sys: UnitSystem): String = when (sys) {
        UnitSystem.Metric -> SiteText.km(km)
        UnitSystem.Imperial -> max(1L, (km / UnitRules.KM_PER_MI).roundToLong()).toString()
    }

    /**
     * The altitude range "תחתון–עליון" in the chosen units: metres as SiteText writes them, or feet rounded to 10
     * (rule 15: "גובה ... ברגל, מעוגל ל-10 רגל"). Only the top when the bottom is unknown; null when the top is.
     */
    fun altitudes(low: Int, top: Int, sys: UnitSystem): String? {
        if (sys == UnitSystem.Metric) return SiteText.altitudes(low, top)
        fun ft(m: Int): String = Units.height(m.toDouble(), sys).number
        return when {
            top <= 0 -> null
            low in 1 until top -> ft(low) + "–" + ft(top)
            else -> ft(top)
        }
    }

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
