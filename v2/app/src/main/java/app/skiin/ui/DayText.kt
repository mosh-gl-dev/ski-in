package app.skiin.ui

import app.skiin.core.Rules
import java.util.Locale

/**
 * How the figures of a ski day are written (ruling 11 of the rules file): kilometres with one digit after the
 * point, metres of drop rounded to [Rules.DROP_ROUND_M]. A value that is not a real amount is written as zero.
 */
object DayText {
    fun km(km: Double): String = String.format(Locale.US, "%.1f", if (km.isFinite() && km > 0) km else 0.0)

    fun drop(m: Int): String {
        val step = Rules.DROP_ROUND_M
        return String.format(Locale.US, "%,d", Math.round(maxOf(m, 0).toDouble() / step) * step)
    }
}
