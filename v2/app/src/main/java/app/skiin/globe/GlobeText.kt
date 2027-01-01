package app.skiin.globe

import app.skiin.core.units.Shown
import app.skiin.core.units.UnitSystem
import app.skiin.core.units.Units
import kotlin.math.floor

/**
 * The amounts of a site that the globe's cards write, in the chosen units ("יחידות", spec 11; spec 10, rule 15).
 * Kept apart from the screen so that they are checked without a phone.
 */
object GlobeText {
    /**
     * Kilometres of piste as the card writes them: whole from 10 km up (and for a whole figure), one decimal below.
     * The decimals are decided on the km figure, because rule 15 gives the miles the decimals that the km have.
     */
    fun pisteKm(km: Double, sys: UnitSystem): Shown {
        val decimals = if (km >= 10 || km == floor(km)) 0 else 1
        return Units.km(km * 1000.0, sys, decimals)
    }

    /** The height of the top of a site: metres as they are, feet rounded as rule 15 says. */
    fun top(m: Int, sys: UnitSystem): Shown = Units.height(m.toDouble(), sys)
}
