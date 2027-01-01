package app.skiin.packs

import android.content.Context
import app.skiin.Prefs
import app.skiin.core.packs.CountryPlan
import app.skiin.core.packs.PackIndex
import app.skiin.core.packs.PackNet
import app.skiin.core.packs.PackPlan
import app.skiin.core.packs.order
import app.skiin.core.packs.shownMb

/**
 * What the phone has of the country packs, read once for a frame of "מפות ואחסון", the settings row and the download
 * question. Blocking (it looks at files): read it off the main thread.
 */
class PackSummary(
    /** Null when the server never answered for the index: no sizes and nothing to download yet. */
    val index: PackIndex?,
    /** Every country of the index with what the phone has, in the order of the screen ([PackPlan.order]). */
    val plans: List<CountryPlan>,
    /** "עודכן": when each country on the phone was last written (its newest site), ms. */
    val writtenMs: Map<String, Long>,
    /** "המפות תופסות [X] MB", in whole MB: the sum of the rows under "במכשיר". */
    val usedMb: Long,
    val freeBytes: Long,
    val net: PackNet,
    /** "איפה אתה גולש בעיקר", in the order marked. */
    val main: List<String>,
) {
    /** The countries under "במכשיר". */
    val onPhone: List<CountryPlan> get() = plans.filter { it.downloaded }

    /** The countries under "אפשר להוריד". */
    val available: List<CountryPlan> get() = plans.filter { !it.downloaded }

    fun plan(cc: String): CountryPlan? = plans.firstOrNull { it.cc == cc }

    companion object {
        fun read(ctx: Context): PackSummary {
            val c = ctx.applicationContext
            val index = PackLocal.index(c)
            val main = Prefs(c).mainCountries
            val metas = PackLocal.metas(c)
            val plans = if (index == null) emptyList() else PackPlan.order(
                PackPlan.countries(index, metas, PackLocal.disk(c), PackLocal.countries(c), PackStore.SHIPPED), main,
            )
            val written = HashMap<String, Long>()
            if (index != null) {
                for (s in metas.keys) {
                    val cc = index.countryOf(s) ?: continue
                    written[cc] = maxOf(written[cc] ?: 0L, PackLocal.writtenMs(c, s))
                }
            }
            return PackSummary(index, plans, written, PackPlan.shownMb(plans), PackNets.freeBytes(c), PackNets.now(c), main)
        }
    }
}

/** "להורדה · [מדינה] · [X] MB": the country pack a site's map comes in, and what its download takes now. */
class PackOffer(val cc: String, val bytes: Long)
