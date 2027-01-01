package app.skiin.core.packs

import org.junit.Assert.assertNull
import org.junit.Assert.assertEquals
import org.junit.Test

/** The rows of "מפות ואחסון": their order, and the summary that must equal them (spec 11). */
class PackOrderTest {
    private val index = PackIndex.parse(PackIndexTest.SAMPLE)
    private val shipped = "3e67d6a45d39"

    @Test
    fun theSummaryIsTheSumOfTheRowsInWholeMb() {
        val metas = mapOf("aaaaaaaaaaa1" to PackMeta("111111111111", "h", 1, 1), "bbbbbbbbbbb1" to PackMeta("444444444444", "h", 1, 1))
        // 1.2 MB and 0.3 MB: each row says it rounded up (2 MB, 1 MB), and so does the summary (3 MB, not 2)
        val disk = mapOf("aaaaaaaaaaa1" to 1_200_000L, "bbbbbbbbbbb1" to 300_000L)
        val plans = PackPlan.countries(index, metas, disk, setOf("AT", "FR"), shipped)
        assertEquals(3L, PackPlan.shownMb(plans))
        assertEquals(0L, PackPlan.shownMb(PackPlan.countries(index, emptyMap(), emptyMap(), emptySet(), shipped)))
    }

    @Test
    fun theCountriesWhereISkiComeFirst() {
        val plans = PackPlan.countries(index, emptyMap(), emptyMap(), emptySet(), shipped)
        assertEquals(listOf("AT", "FR"), PackPlan.order(plans, emptyList()).map { it.cc })
        assertEquals(listOf("FR", "AT"), PackPlan.order(plans, listOf("FR")).map { it.cc })
    }

    @Test
    fun theCountryOfThePhoneIsMarkedWhenItBecomesKnown() {
        // the list shows before the index or the first position came: nothing to mark yet, and nothing is used up
        assertNull(PackPlan.preCheck(firstRun = true, hereCc = null, seeded = false, touched = false))
        assertEquals("AT", PackPlan.preCheck(firstRun = true, hereCc = "AT", seeded = false, touched = false))
        // once only, never over the user's own choice, and not when opened again from "מפות ואחסון"
        assertNull(PackPlan.preCheck(firstRun = true, hereCc = "AT", seeded = true, touched = false))
        assertNull(PackPlan.preCheck(firstRun = true, hereCc = "AT", seeded = false, touched = true))
        assertNull(PackPlan.preCheck(firstRun = false, hereCc = "AT", seeded = false, touched = false))
    }
}
