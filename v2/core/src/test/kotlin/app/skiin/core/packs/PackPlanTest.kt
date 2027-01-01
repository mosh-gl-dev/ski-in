package app.skiin.core.packs

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Sizes, space and the update rules of spec 10, rule 11, on made-up packs. */
class PackPlanTest {
    private val index = PackIndex.parse(PackIndexTest.SAMPLE)
    private val shipped = "3e67d6a45d39"

    @Test
    fun aCountryNotDownloadedFetchesEverySiteButTheShippedOne() {
        val at = PackPlan.countries(index, emptyMap(), emptyMap(), emptySet(), shipped).first { it.cc == "AT" }
        assertFalse(at.downloaded)
        assertEquals(listOf("aaaaaaaaaaa1", "aaaaaaaaaaa2"), at.fetch.map { it.id })
        assertEquals(2_000_000L, at.fetchBytes)
        assertEquals(3, at.sites)
        assertFalse(at.hasUpdate)
    }

    @Test
    fun aDownloadedCountryAtTheIndexVersionHasNoUpdate() {
        val metas = mapOf("aaaaaaaaaaa1" to PackMeta("111111111111", "h", 1, 1), "aaaaaaaaaaa2" to PackMeta("222222222222", "h", 3, 1))
        val at = PackPlan.countries(index, metas, mapOf("aaaaaaaaaaa1" to 4_000_000L, "aaaaaaaaaaa2" to 1_000_000L), setOf("AT"), shipped)
            .first { it.cc == "AT" }
        assertTrue(at.downloaded)
        assertFalse(at.hasUpdate)
        assertEquals(2, at.onPhone)
        assertEquals(5_000_000L, at.diskBytes)
    }

    @Test
    fun aPublishedVersionIsASmallUpdateAndARebuildIsAFullOne() {
        val metas = mapOf("aaaaaaaaaaa1" to PackMeta("old000000000", "h", 1, 1), "aaaaaaaaaaa2" to PackMeta("old000000000", "h", 2, 1))
        val at = PackPlan.countries(index, metas, emptyMap(), setOf("AT"), shipped).first { it.cc == "AT" }
        assertTrue(at.hasUpdate)
        // same map version, other doc: the pack was rebuilt
        assertEquals(PackUpdate.Full, at.updates["aaaaaaaaaaa1"])
        // map version 2 -> 3 and 0.5 MB: what the server published
        assertEquals(PackUpdate.Small, at.updates["aaaaaaaaaaa2"])
    }

    @Test
    fun aPublishedVersionOverOneMbIsAFullUpdate() {
        val big = PackMap("aaaaaaaaaaa9", "Big", "", "999999999999", PackRules.SMALL_UPDATE_BYTES + 1, 4)
        assertEquals(PackUpdate.Full, PackPlan.update(big, PackMeta("old000000000", "h", 3, 1)))
        assertEquals(PackUpdate.None, PackPlan.update(big, null))
        assertEquals(PackUpdate.None, PackPlan.update(big, PackMeta("999999999999", "h", 3, 1)))
    }

    @Test
    fun aSiteWhoseMetaLineCannotBeReadIsFetchedWhole() {
        val metas = mapOf("aaaaaaaaaaa1" to null, "aaaaaaaaaaa2" to PackMeta("222222222222", "h", 3, 1))
        val at = PackPlan.countries(index, metas, emptyMap(), setOf("AT"), shipped).first { it.cc == "AT" }
        assertEquals(listOf("aaaaaaaaaaa1"), at.fetch.map { it.id })
        assertEquals(PackUpdate.Full, at.updates["aaaaaaaaaaa1"])
    }

    @Test
    fun aCountryCodeTheQueueCannotKeepIsNotOffered() {
        val text = """{"maps":"skiin-maps/1","countries":[{"country":"at","maps":[{"id":"aaaaaaaaaaa1","version":"1","bytes":1}]},
            {"country":"","maps":[{"id":"aaaaaaaaaaa2","version":"1","bytes":1}]},
            {"country":"FR","maps":[{"id":"aaaaaaaaaaa3","version":"1","bytes":1}]}]}"""
        assertEquals(listOf("FR"), PackIndex.parse(text).countries.map { it.cc })
    }

    @Test
    fun aSiteAddedToADownloadedCountryIsAnUpdate() {
        val metas = mapOf("aaaaaaaaaaa1" to PackMeta("111111111111", "h", 1, 1))
        val at = PackPlan.countries(index, metas, emptyMap(), setOf("AT"), shipped).first { it.cc == "AT" }
        assertTrue(at.hasUpdate)
        assertEquals(listOf("aaaaaaaaaaa2"), at.fetch.map { it.id })
        assertTrue(at.updates.isEmpty())
    }

    @Test
    fun sizesAreWholeMbRoundedUp() {
        assertEquals(0L, PackPlan.mb(0))
        assertEquals(1L, PackPlan.mb(1))
        assertEquals(1L, PackPlan.mb(1_000_000))
        assertEquals(11L, PackPlan.mb(10_040_000))
        assertEquals(12.3, PackPlan.gb(12_345_000_000), 1e-9)
    }

    @Test
    fun spaceNeedsOneAndAHalfTimesTheDownload() {
        assertEquals(0L, PackPlan.shortMb(10_000_000, 15_000_000))
        assertEquals(1L, PackPlan.shortMb(10_000_000, 14_999_999))
        assertEquals(5L, PackPlan.shortMb(10_000_000, 10_000_000))
    }

    @Test
    fun theFirstRunListPutsTheCountryOfHereFirstThenTheBiggest() {
        val order = PackPlan.firstRunOrder(index.countries, null).map { it.cc }
        assertEquals(listOf("AT", "FR"), order)
        assertEquals(listOf("FR", "AT"), PackPlan.firstRunOrder(index.countries, "FR").map { it.cc })
    }
}
