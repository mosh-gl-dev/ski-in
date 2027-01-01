package app.skiin.packs

import app.skiin.core.packs.PackPlan
import app.skiin.sites.SiteText
import java.util.Locale

/**
 * Sizes and percents as the download screens write them. Each is wrapped in a left-to-right isolate, so that inside a
 * Hebrew sentence "12 MB" stays "12 MB" and "40%" stays "40%" (spec 11: "גודל הורדה מוצג ב-MB").
 */
object PackText {
    /** "12 MB": whole MB, rounded up. */
    fun mb(bytes: Long): String = SiteText.ltr("${PackPlan.mb(bytes)} MB")

    /** "12 MB" of a number that is already whole MB ("חסרים [X] MB", the summary of the rows). */
    fun mbWhole(mb: Long): String = SiteText.ltr("$mb MB")

    /** "3.4 GB", one decimal. */
    fun gb(bytes: Long): String = SiteText.ltr(String.format(Locale.US, "%.1f GB", PackPlan.gb(bytes)))

    /** "40%". */
    fun percent(p: Int): String = SiteText.ltr("$p%")
}
