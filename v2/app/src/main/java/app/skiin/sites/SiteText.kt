package app.skiin.sites

import app.skiin.core.sites.Site
import java.text.NumberFormat
import java.util.Locale
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * How a catalogue site is written on the screens of spec 07 and on the globe's card: its names, its country and
 * its numbers. Plain text, no resources, so the rules can be tested on the PC.
 */
object SiteText {
    /** The name as the spec shows it: Hebrew when there is one, else the Latin. */
    fun title(s: Site): String = s.name(hebrew = true)

    /** The Latin name under the Hebrew one; null when there is no Hebrew name or they are the same. */
    fun latin(s: Site): String? = s.en.takeIf { s.he.isNotEmpty() && it.isNotEmpty() && it != s.he }

    /** A country in Hebrew ("אוסטריה"); the code itself when Android does not know it. */
    fun country(cc: String): String = name(cc, HEBREW)

    /** The main country of a site in Hebrew, empty when it has none. */
    fun country(s: Site): String = s.countries.firstOrNull()?.let { country(it) } ?: ""

    /** The names a country is searched by: Hebrew and English ("שווייץ", "Switzerland"). */
    fun countryNames(codes: Collection<String>): Map<String, List<String>> =
        codes.associateWith { cc -> listOf(name(cc, HEBREW), name(cc, Locale.ENGLISH)).filter { it.isNotEmpty() && it != cc }.distinct() }

    /** "אורך מסלולים בק״מ שלמים" (spec 07, line 131); a site under one kilometre still shows 1, never 0. */
    fun km(km: Double): String = max(1, km.roundToInt()).toString()

    /** Metres with a thousands separator: 2,872 (spec 07, line 131). */
    fun metres(m: Int): String = NumberFormat.getIntegerInstance(Locale.US).format(m)

    /**
     * "גובה מוצג כטווח 'תחתון–עליון' במטרים עם מפריד אלפים" (spec 07, line 131): "1,377–2,872". Only the top when the
     * bottom is unknown; null when the top is.
     */
    fun altitudes(low: Int, top: Int): String? = when {
        top <= 0 -> null
        low in 1 until top -> metres(low) + "–" + metres(top)
        else -> metres(top)
    }

    /**
     * [altitudes] as a Hebrew screen shows it: inside a left-to-right isolate, or the RTL paragraph turns
     * "1,349–2,868" round and it reads top first. The range itself stays "low–high".
     */
    fun altitudesShown(low: Int, top: Int): String? = altitudes(low, top)?.let { ltr(it) }

    /**
     * [s] wrapped in a left-to-right isolate (U+2066 ... U+2069): numbers, ranges and units keep their order inside
     * Hebrew text and do not pull the words around them.
     */
    fun ltr(s: String): String = "\u2066$s\u2069"

    private val HEBREW = Locale("he")

    private fun name(cc: String, lang: Locale): String = try {
        Locale("", cc).getDisplayCountry(lang).ifEmpty { cc }
    } catch (_: Throwable) {
        cc
    }
}
