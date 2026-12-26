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
        val q = fold(q0)
        if (q.isEmpty()) return emptyList()
        val names = names(sites)
        val hits = ArrayList<Int>()
        val rank = IntArray(sites.size)
        for (i in sites.indices) {
            val en = names[i * 2]
            val he = names[i * 2 + 1]
            val r = when {
                en.startsWith(q) || he.startsWith(q) -> PREFIX
                en.contains(q) || he.contains(q) -> INSIDE
                else -> continue
            }
            rank[i] = r
            hits.add(i)
        }
        return hits.sortedWith(compareBy<Int> { rank[it] }.thenByDescending { sites[it].km }.thenBy { it }).take(limit)
    }

    /** A name as the search compares it: lower case, no marks, letters and digits split by single spaces. */
    fun fold(s: String): String {
        val d = Normalizer.normalize(s, Normalizer.Form.NFD)
        val b = StringBuilder(d.length)
        var space = true
        for (ch in d) {
            if (Character.getType(ch) == Character.NON_SPACING_MARK.toInt()) continue
            val lower = ch.lowercaseChar()
            val swap = SWAP[lower]
            when {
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

    private const val PREFIX = 0
    private const val INSIDE = 1

    /** The folded names of the last catalogue searched, en and he side by side: folding 3,000 names per key is waste. */
    @Volatile private var cache: Pair<List<Site>, Array<String>>? = null

    private fun names(sites: List<Site>): Array<String> {
        cache?.let { if (it.first === sites && it.second.size == sites.size * 2) return it.second }
        val a = Array(sites.size * 2) { "" }
        for (i in sites.indices) {
            a[i * 2] = fold(sites[i].en)
            a[i * 2 + 1] = fold(sites[i].he)
        }
        cache = sites to a
        return a
    }
}
