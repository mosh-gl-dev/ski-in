package app.skiin.globe

import app.skiin.R
import app.skiin.core.units.Shown
import app.skiin.core.units.UnitName
import app.skiin.core.units.UnitSystem
import app.skiin.nav.TestStrings
import app.skiin.settings.unitRes
import org.junit.Assert.assertEquals
import org.junit.Test

/** The amounts on the globe's cards follow the chosen units ("יחידות", spec 11; spec 10, rule 15). */
class GlobeTextTest {
    private fun s(id: Int, vararg args: Any) = TestStrings.text(id, args)

    /** A number and its unit as a line of text, without the direction marks of R.string.unit_amount. */
    private fun amount(v: Shown) = v.number + " " + s(unitRes(v.unit))

    @Test
    fun metricPisteIsWrittenAsBefore() {
        // whole from 10 km up and for a whole figure, one decimal below
        assertEquals(Shown("239", UnitName.Km), GlobeText.pisteKm(239.0, UnitSystem.Metric))
        assertEquals(Shown("240", UnitName.Km), GlobeText.pisteKm(239.5, UnitSystem.Metric))
        assertEquals(Shown("7", UnitName.Km), GlobeText.pisteKm(7.0, UnitSystem.Metric))
        assertEquals(Shown("7.5", UnitName.Km), GlobeText.pisteKm(7.5, UnitSystem.Metric))
        assertEquals("239 ק״מ מסלולים", s(R.string.sites_km_u, amount(GlobeText.pisteKm(239.0, UnitSystem.Metric))))
    }

    @Test
    fun imperialPisteIsInMilesWithTheDecimalsOfTheKm() {
        // rule 15: "במייל באותו מספר ספרות אחרי הנקודה כמו בק״מ"
        assertEquals(Shown("149", UnitName.Mi), GlobeText.pisteKm(239.0, UnitSystem.Imperial))
        assertEquals(Shown("4.7", UnitName.Mi), GlobeText.pisteKm(7.5, UnitSystem.Imperial))
        assertEquals(Shown("4", UnitName.Mi), GlobeText.pisteKm(7.0, UnitSystem.Imperial))
        assertEquals("149 מייל מסלולים", s(R.string.sites_km_u, amount(GlobeText.pisteKm(239.0, UnitSystem.Imperial))))
    }

    @Test
    fun theTopInMetresOrFeet() {
        // rule 15: a height in feet is rounded to 10
        assertEquals(Shown("2,872", UnitName.M), GlobeText.top(2872, UnitSystem.Metric))
        assertEquals(Shown("9,420", UnitName.Ft), GlobeText.top(2872, UnitSystem.Imperial))
        assertEquals("פסגה 2,872 מ׳", s(R.string.sites_top_u, amount(GlobeText.top(2872, UnitSystem.Metric))))
        assertEquals("פסגה 9,420 רגל", s(R.string.sites_top_u, amount(GlobeText.top(2872, UnitSystem.Imperial))))
    }
}
