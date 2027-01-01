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
    fun aDayKeepsItsStoryWhenTheMapOfItsSiteIsGone() {
        // the day before it was deleted, so it is computed again; the pack of its site was deleted long ago
        assertTrue(NoSiteDays.kept(oldSite = a, newSite = "", maps = listOf("shipped")))
        assertTrue(NoSiteDays.kept(oldSite = a, newSite = "", maps = emptyList()))
        // the map is there and the day still came out empty: the recording itself changed, and the result is taken
        assertFalse(NoSiteDays.kept(oldSite = a, newSite = "", maps = listOf("shipped", a)))
        // it was read at a site: the new result is taken
        assertFalse(NoSiteDays.kept(oldSite = a, newSite = b, maps = listOf(b)))
        assertFalse(NoSiteDays.kept(oldSite = a, newSite = a, maps = listOf(a)))
        // a day that never had a site has no story to keep
        assertFalse(NoSiteDays.kept(oldSite = "", newSite = "", maps = emptyList()))
    }

    @Test
    fun aKeptDayIsNotReadAgainInEveryPassButIsWhenItsMapComesBack() {
        // 14 to 16 January at a site whose pack is gone; the 15th was deleted, so the files of the 14th changed
        val before = "|2030-01-14.csv:900:1|2030-01-15.csv:800:2"
        val after = "|2030-01-14.csv:900:1|"
        val gone = NoSiteDays.key(emptyList(), listOf(a))
        // stored with a site, so with the plain stamp: stale once the neighbour is gone
        assertFalse(NoSiteDays.keyed(before))
        assertTrue(NoSiteDays.stale(before, after, noSite = NoSiteDays.keyed(before), key = gone))
        // kept: stored with the new files and the maps key, and the next pass leaves it alone
        val kept = NoSiteDays.stamp(after, noSite = true, key = gone)
        assertTrue(NoSiteDays.keyed(kept))
        assertFalse(NoSiteDays.stale(kept, after, noSite = NoSiteDays.keyed(kept), key = gone))
        // the pack is downloaded again: the day is read with its map
        assertTrue(NoSiteDays.stale(kept, after, noSite = NoSiteDays.keyed(kept), key = NoSiteDays.key(listOf(a), listOf(a))))
        // and is then stored with the plain stamp again, whatever the maps do later
        assertFalse(NoSiteDays.stale(after, after, noSite = NoSiteDays.keyed(after), key = gone))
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
