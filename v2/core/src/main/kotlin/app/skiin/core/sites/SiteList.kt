package app.skiin.core.sites

import app.skiin.core.globe.GlobeRules
import app.skiin.core.globe.GlobeSearch

/** Every number of "רשימת אתרים" and "מידע על אתר" (spec 07), once, by name. */
object SiteListRules {
    /** The four country chips, in the spec's order: "אוסטריה", "צרפת", "איטליה", "שווייץ" (spec 07, line 19). */
    val CHIPS = listOf("AT", "FR", "IT", "CH")

    /** "אם אין, 'אוסטריה'": the chip marked without a holiday and without a map (spec 07, line 27). */
    const val FALLBACK_COUNTRY = "AT"

    /** "אורך מרבי בשדה החיפוש: 40 תווים (הצעה)" (spec 07, line 39). */
    const val SEARCH_MAX = 40

    /** "מונה שגילו מעל 5 דקות: התג לא מוצג" (spec 07, line 42; spec 10, line 220), ms. */
    const val COUNT_FRESH_MS = 5 * 60_000L

    /** "המונים... מתרעננים כל 60 שניות כשהמסך פתוח" (spec 07, lines 51 and 140; spec 10, line 219), ms. */
    const val COUNT_REFRESH_MS = 60_000L

    /** "עד 8 דמויות, השאר בתג" (spec 07, line 93). */
    const val FACES_MAX = 8

    /** "בכל חלק מוצגים עד 3 פריטים (הצעה)" (spec 07, line 128). */
    const val SECTION_ROWS = 3
}

/**
 * What "רשימת אתרים" shows (spec 07, "### רשימת אתרים"): which country chip is marked first, the sites of a
 * country in the spec's order, and the search over every country. Plain logic over the catalogue: no Android.
 */
object SiteList {
    /**
     * "ברירת המחדל היא המדינה של החופשה האחרונה שהוקלטה. אם אין חופשה, המדינה הראשונה שהמפה שלה הורדה. אם אין,
     * 'אוסטריה'." Empty or unknown codes are skipped.
     */
    fun defaultCountry(lastHoliday: String?, mapCountries: List<String>): String =
        lastHoliday?.takeIf { it.length == 2 } ?: mapCountries.firstOrNull { it.length == 2 } ?: SiteListRules.FALLBACK_COUNTRY

    /** Every country of the catalogue (a site counts for each country it crosses), the one with the most sites first. */
    fun countries(sites: List<Site>): List<String> {
        val n = HashMap<String, Int>()
        for (s in sites) for (c in s.countries) n[c] = (n[c] ?: 0) + 1
        return n.entries.sortedWith(compareByDescending<Map.Entry<String, Int>> { it.value }.thenBy { it.key }).map { it.key }
    }

    /** The indices of the sites in country [cc]: a site across a border is in the list of both countries. */
    fun inCountry(sites: List<Site>, cc: String): List<Int> = sites.indices.filter { cc in sites[it].countries }

    /**
     * "קודם אתרים שהמשתמש גלש בהם, אחריהם לפי אזור ובתוכו לפי א״ב (הצעה)". The catalogue has no region yet, so after
     * my sites it is the alphabet of the shown name ([name], compared by [collator]); never the skiers now.
     */
    fun order(sites: List<Site>, indices: List<Int>, mine: (Int) -> Boolean, name: (Site) -> String, collator: Comparator<in String>): List<Int> {
        val names = HashMap<Int, String>(indices.size * 2)
        for (i in indices) names[i] = name(sites[i])
        return indices.sortedWith(
            compareBy<Int> { if (mine(it)) 0 else 1 }.thenComparator { a, b -> collator.compare(names[a]!!, names[b]!!) }.thenBy { it },
        )
    }

    /**
     * The search of the list: from [GlobeRules.SEARCH_MIN] characters, over every country. Site names (Hebrew and
     * Latin, accents, case, geresh and gershayim ignored) come first in [GlobeSearch]'s order; then the sites of every
     * country whose name ([countryNames]: code to its names, e.g. "AT" to "אוסטריה", "Austria") starts with what was
     * typed, the bigger site first. Empty under the minimum.
     */
    fun search(sites: List<Site>, query: String, countryNames: Map<String, List<String>>): List<Int> {
        if (query.trim().length < GlobeRules.SEARCH_MIN) return emptyList()
        val byName = GlobeSearch.find(sites, query, sites.size)
        val q = GlobeSearch.fold(query, dropQuotes = true)
        if (q.isEmpty()) return byName
        val hitCountries = countryNames.filter { (_, names) ->
            names.any { n -> val f = GlobeSearch.fold(n, dropQuotes = true); f.startsWith(q) || f.split(' ').any { it.startsWith(q) } }
        }.keys
        if (hitCountries.isEmpty()) return byName
        val seen = byName.toHashSet()
        val more = sites.indices.filter { it !in seen && sites[it].countries.any { c -> c in hitCountries } }
            .sortedWith(compareByDescending<Int> { sites[it].km }.thenBy { it })
        return byName + more
    }
}
