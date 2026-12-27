package app.skiin.core.globe

import app.skiin.core.sites.Site
import java.text.Normalizer
import java.util.Locale

/**
 * Finds sites by name for "הגלובוס", in English or Hebrew, the way people type them: no accents
 * ("solden" finds "Sölden"), no niqqud, any case, punctuation as spaces ("st anton" finds "St. Anton").
 * Names that start with what was typed come first, then names that hold it; the bigger site first within each.
 */
object GlobeSearch {
    /** Indices into [sites] of the best [limit] matches; empty under [GlobeRules.SEARCH_MIN] characters. */
    fun find(sites: List<Site>, query: String, limit: Int = GlobeRules.SEARCH_ROWS): List<Int> {
        val q0 = query.trim()
        if (q0.length < GlobeRules.SEARCH_MIN || limit <= 0) return emptyList()
        // geresh and apostrophes are ignored (spec 07: "מתעלם... מגרש וגרשיים"): "צרמט" finds "צ'רמט". The names are
        // also kept with them as spaces, so "l alpe" still finds "L'Alpe d'Huez" as it did
        val q = fold(q0, dropQuotes = true)
        val qs = fold(q0)
        if (q.isEmpty() && qs.isEmpty()) return emptyList()
        val names = names(sites)
        val hits = ArrayList<Int>()
        val rank = IntArray(sites.size)
        for (i in sites.indices) {
            val b = i * NAMES
            val r = when {
                starts(names[b], names[b + 1], qs) || starts(names[b + 2], names[b + 3], q) -> PREFIX
                holds(names[b], names[b + 1], qs) || holds(names[b + 2], names[b + 3], q) -> INSIDE
                else -> continue
            }
            rank[i] = r
            hits.add(i)
        }
        return hits.sortedWith(compareBy<Int> { rank[it] }.thenByDescending { sites[it].km }.thenBy { it }).take(limit)
    }

    /** Folds the names of [sites] ahead, off the main thread, so the first key typed does not wait for it. */
    fun prepare(sites: List<Site>) {
        names(sites)
    }

    private fun starts(en: String, he: String, q: String) = q.isNotEmpty() && (en.startsWith(q) || he.startsWith(q))
    private fun holds(en: String, he: String, q: String) = q.isNotEmpty() && (en.contains(q) || he.contains(q))

    /**
     * A name as the search compares it: lower case, no marks, letters and digits split by single spaces. With
     * [dropQuotes], apostrophes, geresh and gershayim vanish instead of splitting ("צ'רמט" is "צרמט").
     */
    fun fold(s: String, dropQuotes: Boolean = false): String {
        val d = Normalizer.normalize(s, Normalizer.Form.NFD)
        val b = StringBuilder(d.length)
        var space = true
        for (ch in d) {
            if (Character.getType(ch) == Character.NON_SPACING_MARK.toInt()) continue
            val lower = ch.lowercaseChar()
            val swap = SWAP[lower]
            when {
                dropQuotes && lower in QUOTES -> {}
                swap != null -> { b.append(swap); space = false }
                lower.isLetterOrDigit() -> { b.append(lower); space = false }
                !space -> { b.append(' '); space = true }
            }
        }
        if (b.isNotEmpty() && b[b.length - 1] == ' ') b.setLength(b.length - 1)
        return b.toString().lowercase(Locale.ROOT)
    }

    /** Letters NFD does not take apart, as people type them on a plain keyboard. */
    private val SWAP = mapOf('ø' to "o", 'ł' to "l", 'đ' to "d", 'ß' to "ss", 'æ' to "ae", 'œ' to "oe", 'ı' to "i")

    /** Apostrophes, geresh and gershayim as they are typed or written in names. */
    private const val QUOTES = "'\"`\u00B4\u2018\u2019\u201C\u201D\u02BC\u05F3\u05F4"

    private const val PREFIX = 0
    private const val INSIDE = 1

    /** Folded names kept per site: en and he with quotes as spaces, then en and he with quotes dropped. */
    private const val NAMES = 4

    /** The folded names of the last catalogue searched, [NAMES] per site: folding 3,000 names per key is waste. */
    @Volatile private var cache: Pair<List<Site>, Array<String>>? = null

    private fun names(sites: List<Site>): Array<String> {
        cache?.let { if (it.first === sites && it.second.size == sites.size * NAMES) return it.second }
        val a = Array(sites.size * NAMES) { "" }
        for (i in sites.indices) {
            a[i * NAMES] = fold(sites[i].en)
            a[i * NAMES + 1] = fold(sites[i].he)
            a[i * NAMES + 2] = fold(sites[i].en, dropQuotes = true)
            a[i * NAMES + 3] = fold(sites[i].he, dropQuotes = true)
        }
        cache = sites to a
        return a
    }
}
