package app.skiin.partner

import java.time.LocalDate
import java.util.Locale

/** The rules of the partner tab that are plain arithmetic and text, apart from Compose and the phone, for the tests. */
object PartnerRules {
    /** "מה להוסיף עכשיו": "עד 3 הצעות" (spec 08). */
    const val SUGGEST_MAX = 3

    /**
     * The sites to suggest adding to: those I skied at, the latest skied first, each once, at most [SUGGEST_MAX]
     * (spec 08: "מוצגות הצעות על אתרים שגלשו בהם בעבר", built on the phone from the local history). [days] are the
     * ski days as site id and date; a site the catalogue does not know ([known]) has no page to add to and is left
     * out.
     */
    fun suggested(days: List<Pair<String, LocalDate>>, known: (String) -> Boolean): List<String> =
        days.filter { it.first.isNotEmpty() && known(it.first) }
            .sortedByDescending { it.second }
            .map { it.first }
            .distinct()
            .take(SUGGEST_MAX)

    /** "סך הנקודות מוצג כמספר שלם עם מפריד אלפים" (spec 08); never below 0. */
    fun points(n: Int): String = String.format(Locale.US, "%,d", n.coerceAtLeast(0))

    /**
     * Does the row "התרומות שלי · N נקודות" show: "למי ששלח תרומה אחת לפחות" (spec 08). An item still waiting in
     * the phone's send queue counts: it is listed in "התרומות שלי" too. So does an item in the copy of my list kept
     * for this account ([keptItems]): an account that came to this phone (a move, a restore) has no mark of a
     * sending on it.
     */
    fun showMine(everSent: Boolean, queued: Boolean, keptItems: Int = 0): Boolean = everSent || queued || keptItems > 0
}
