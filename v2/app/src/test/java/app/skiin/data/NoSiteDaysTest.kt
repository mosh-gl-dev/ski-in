package app.skiin.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * A day stored with no site is computed again when the maps on the phone or the sites the recording was at change
 * (it was computed before the map of its site was downloaded). Made-up site ids and file stamps.
 */
class NoSiteDaysTest {
    private val files = "|2026-12-15.rec.gz:1200:1766052000000|"
    private val a = "aaaaaaaaaaa1"
    private val b = "bbbbbbbbbbb1"

    @Test
    fun theKeyChangesWithThePacksAndWithTheSeenSites() {
        val none = NoSiteDays.key(emptyList(), emptyList())
        assertEquals(NoSiteDays.KEY_HEX, none.length)
        assertNotEquals(none, NoSiteDays.key(listOf(a), emptyList()))
        assertNotEquals(none, NoSiteDays.key(emptyList(), listOf(a)))
        // a pack that is only on the phone is not the same as a site that was only skied at
        assertNotEquals(NoSiteDays.key(listOf(a), emptyList()), NoSiteDays.key(emptyList(), listOf(a)))
        assertNotEquals(NoSiteDays.key(listOf(a), listOf(a)), NoSiteDays.key(listOf(a, b), listOf(a)))
    }

    @Test
    fun theKeyDoesNotDependOnTheOrderAndNamesNoSite() {
        assertEquals(NoSiteDays.key(listOf(a, b), setOf(b, a)), NoSiteDays.key(listOf(b, a), listOf(a, b)))
        val key = NoSiteDays.key(listOf(a), listOf(b))
        assertFalse(key.contains(a) || key.contains(b))
        assertTrue(key.all { it in "0123456789abcdef" })
    }

    @Test
    fun aDayWithNoSiteIsReadAgainWhenTheMapsChanged() {
        val before = NoSiteDays.key(emptyList(), listOf(a))
        val stored = NoSiteDays.stamp(files, noSite = true, key = before)
        assertFalse(NoSiteDays.stale(stored, files, noSite = true, key = before))
        // the country pack of its site came
        assertTrue(NoSiteDays.stale(stored, files, noSite = true, key = NoSiteDays.key(listOf(a), listOf(a))))
        // the recording was seen at another site (an imported day was looked at)
        assertTrue(NoSiteDays.stale(stored, files, noSite = true, key = NoSiteDays.key(emptyList(), listOf(a, b))))
    }

    @Test
    fun aDayWithASiteDoesNotCareForTheMaps() {
        val stored = NoSiteDays.stamp(files, noSite = false, key = "111111111111")
        assertEquals(files, stored)
        assertFalse(NoSiteDays.stale(stored, files, noSite = false, key = "222222222222"))
    }

    @Test
    fun aDayStoredWithNoSiteBeforeThisRuleIsReadAgainOnce() {
        // its stamp is the plain stamp of its files
        val key = NoSiteDays.key(listOf(a), emptyList())
        assertTrue(NoSiteDays.stale(files, files, noSite = true, key = key))
        assertFalse(NoSiteDays.stale(NoSiteDays.stamp(files, true, key), files, noSite = true, key = key))
    }

    @Test
    fun changedFilesMakeAnyDayStale() {
        val key = NoSiteDays.key(emptyList(), emptyList())
        val grown = "|2026-12-15.rec.gz:1900:1766055600000|"
        assertTrue(NoSiteDays.stale(NoSiteDays.stamp(files, true, key), grown, noSite = true, key = key))
        assertTrue(NoSiteDays.stale(NoSiteDays.stamp(files, false, key), grown, noSite = false, key = key))
        // a day that got its site is stored without the maps key, so the next pass leaves it alone
        assertFalse(NoSiteDays.stale(NoSiteDays.stamp(grown, false, key), grown, noSite = false, key = "another"))
    }
}
