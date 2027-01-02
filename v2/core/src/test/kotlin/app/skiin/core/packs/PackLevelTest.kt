package app.skiin.core.packs

import app.skiin.core.sitedoc.Heights
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Base64

/** The detail levels "קלה" and "מלאה" (spec 10, rule 11), on made-up packs. */
class PackLevelTest {
    private val index = PackIndex.parse(SAMPLE)
    private val shipped = "3e67d6a45d39"

    @Test
    fun theIndexGivesThreeSizesPerSite() {
        val m = index.map("aaaaaaaaaaa1")!!
        assertTrue(m.hasLight)
        assertEquals(1_500_000L, m.bytes(PackLevel.Full))
        assertEquals(600_000L, m.bytes(PackLevel.Light))
        assertEquals(1_200_000L, m.addOnBytes)
        assertEquals(PackLevel.Light, m.served(PackLevel.Light))
        assertEquals(3_500_000L, index.country("AT")!!.bytes(PackLevel.Full))
        assertEquals(1_400_000L, index.country("AT")!!.bytes(PackLevel.Light))
    }

    @Test
    fun aServerWithoutLevelsHasTheFullLevelOnly() {
        val m = PackIndex.parse(PackIndexTest.SAMPLE).map("aaaaaaaaaaa1")!!
        assertFalse(m.hasLight)
        assertEquals(1_500_000L, m.bytes(PackLevel.Light))
        assertEquals(PackLevel.Full, m.served(PackLevel.Light))
        assertEquals(1_500_000L, m.addOnBytes)
        // a light size bigger than the pack is not believed
        val odd = PackIndex.parse(
            """{"maps":"skiin-maps/1","countries":[{"country":"AT","maps":[
               {"id":"aaaaaaaaaaa1","version":"1","bytes":10,"bytes_light":11,"bytes_addon":99}]}]}""",
        ).map("aaaaaaaaaaa1")!!
        assertFalse(odd.hasLight)
        assertEquals(10L, odd.addOnBytes)
    }

    @Test
    fun aNewCountryComesAtTheLevelOfNewDownloads() {
        val light = PackPlan.countries(index, emptyMap(), emptyMap(), emptySet(), shipped).first { it.cc == "AT" }
        assertEquals(PackLevel.Light, light.level)
        assertTrue(light.hasLevels)
        assertEquals(800_000L, light.fetchBytes)
        assertEquals(2_000_000L, light.fetchBytesAt(PackLevel.Full))
        assertEquals(2_000_000L, light.upBytes)
        val full = PackPlan.countries(index, emptyMap(), emptyMap(), emptySet(), shipped, fresh = PackLevel.Full).first { it.cc == "AT" }
        assertEquals(PackLevel.Full, full.level)
        assertEquals(2_000_000L, full.fetchBytes)
        // the level the user chose for the country wins over the picker
        val kept = PackPlan.countries(index, emptyMap(), emptyMap(), emptySet(), shipped, mapOf("AT" to PackLevel.Full), PackLevel.Light)
            .first { it.cc == "AT" }
        assertEquals(2_000_000L, kept.fetchBytes)
    }

    @Test
    fun aLightCountryThatMovesToFullFetchesTheHeightsOnly() {
        val metas = mapOf(
            "aaaaaaaaaaa1" to PackMeta("111111111111", "h", 1, 600_000, PackLevel.Light),
            "aaaaaaaaaaa2" to PackMeta("222222222222", "h", 3, 200_000, PackLevel.Light),
        )
        val light = PackPlan.countries(index, metas, emptyMap(), setOf("AT"), shipped, mapOf("AT" to PackLevel.Light)).first { it.cc == "AT" }
        assertTrue(light.fetch.isEmpty())
        assertFalse(light.hasUpdate)
        assertEquals(1_600_000L, light.upBytes)
        val full = PackPlan.countries(index, metas, emptyMap(), setOf("AT"), shipped, mapOf("AT" to PackLevel.Full)).first { it.cc == "AT" }
        assertEquals(listOf("aaaaaaaaaaa1", "aaaaaaaaaaa2"), full.fetch.map { it.id })
        assertEquals(1_600_000L, full.fetchBytes)
        assertEquals(mapOf("aaaaaaaaaaa1" to 1_200_000L, "aaaaaaaaaaa2" to 400_000L), full.cost)
        // a level move is no update of the map: nothing of it is fetched without the user
        assertEquals(setOf(PackUpdate.None), full.updates.values.toSet())
    }

    @Test
    fun aSiteWithAnOlderDocIsFetchedWholeAtTheCountrysLevel() {
        val metas = mapOf(
            "aaaaaaaaaaa1" to PackMeta("old000000000", "h", 1, 1, PackLevel.Light),
            "aaaaaaaaaaa2" to PackMeta("222222222222", "h", 3, 1, PackLevel.Full),
        )
        val at = PackPlan.countries(index, metas, emptyMap(), setOf("AT"), shipped, mapOf("AT" to PackLevel.Light)).first { it.cc == "AT" }
        assertEquals(mapOf("aaaaaaaaaaa1" to 600_000L), at.cost)
        // a full site in a light country has more than asked: nothing to fetch, and nothing to add for "מלאה"
        assertEquals(1_500_000L, at.upBytes)
    }

    @Test
    fun aCountryFromBeforeTheLevelsIsFull() {
        val old = listOf(PackMeta.parse("111111111111 h 1 5"), PackMeta.parse("222222222222 h 1 5"))
        assertEquals(PackLevel.Full, PackLevels.ofCountry(null, old, PackLevel.Light))
        assertEquals(PackLevel.Light, PackLevels.ofCountry(null, emptyList(), PackLevel.Light))
        assertEquals(PackLevel.Full, PackLevels.ofCountry(null, emptyList(), PackLevel.Full))
        assertEquals(PackLevel.Light, PackLevels.ofCountry(PackLevel.Light, old, PackLevel.Full))
        val light = listOf(PackMeta.parse("111111111111 h 1 5 light"))
        assertEquals(PackLevel.Light, PackLevels.ofCountry(null, light, PackLevel.Full))
        // one site whose line cannot be read: not known to be light
        assertEquals(PackLevel.Full, PackLevels.ofCountry(null, light + null, PackLevel.Light))
    }

    @Test
    fun whatASiteNeeds() {
        val m = index.map("aaaaaaaaaaa1")!!
        assertEquals(600_000L, PackPlan.need(m, false, null, PackLevel.Light))
        assertEquals(1_500_000L, PackPlan.need(m, false, null, PackLevel.Full))
        assertEquals(1_500_000L, PackPlan.need(m, true, null, PackLevel.Full))
        val light = PackMeta("111111111111", "h", 1, 1, PackLevel.Light)
        val full = PackMeta("111111111111", "h", 1, 1)
        assertNull(PackPlan.need(m, true, light, PackLevel.Light))
        assertEquals(1_200_000L, PackPlan.need(m, true, light, PackLevel.Full))
        assertNull(PackPlan.need(m, true, full, PackLevel.Full))
        assertNull(PackPlan.need(m, true, full, PackLevel.Light))
        // a server without levels: a site marked light is never asked to add what the server cannot name
        val plain = PackIndex.parse(PackIndexTest.SAMPLE).map("aaaaaaaaaaa1")!!
        assertEquals(1_500_000L, PackPlan.need(plain, false, null, PackLevel.Light))
        assertEquals(1_500_000L, PackPlan.need(plain, true, light, PackLevel.Full))
    }

    @Test
    fun theMetaLineKeepsTheLevel() {
        val full = PackMeta("111111111111", "abcabcabcabc", 3, 12345)
        assertEquals("111111111111 abcabcabcabc 3 12345", full.line())
        assertEquals(PackLevel.Full, PackMeta.parse(full.line())!!.level)
        val light = PackMeta("111111111111", "abcabcabcabc", 3, 777, PackLevel.Light)
        assertEquals("111111111111 abcabcabcabc 3 777 light", light.line())
        val back = PackMeta.parse(light.line())!!
        assertEquals(PackLevel.Light, back.level)
        assertEquals(777L, back.bytes)
        // heights thinned on the phone have no ETag; the line keeps its words
        val thinned = PackMeta("111111111111", "", 3, 777, PackLevel.Light)
        assertEquals("111111111111 - 3 777 light", thinned.line())
        assertEquals("", PackMeta.parse(thinned.line())!!.heightsEtag)
        assertNull(PackMeta.parse("111111111111 h 3 777 huge"))
        assertNull(PackMeta.parse("111111111111 h 3 777 light more"))
    }

    @Test
    fun theLevelCodes() {
        assertEquals(PackLevel.Light, PackLevel.of("light"))
        assertEquals(PackLevel.Full, PackLevel.of("full"))
        assertNull(PackLevel.of("LIGHT"))
        assertNull(PackLevel.of(null))
        assertEquals(PackLevel.Light, PackRules.DEFAULT_LEVEL)
        assertEquals(PackLevel.Full, PackLevels.other(PackLevel.Light))
        assertEquals(PackLevel.Light, PackLevels.other(PackLevel.Full))
        // "בלי קליטה עובדים: ... מעבר ל'קלה'. לא עובדים: ... מעבר ל'מלאה'"
        assertTrue(PackLevels.canSwitchTo(PackLevel.Light, PackNet.None))
        assertFalse(PackLevels.canSwitchTo(PackLevel.Full, PackNet.None))
        assertTrue(PackLevels.canSwitchTo(PackLevel.Full, PackNet.Cellular))
    }

    @Test
    fun theCatalogueOfTheApkHasBothSizes() {
        val rows = PackCatalog.parse(
            """{"catalog":"skiin-pack-catalog/1","countries":[
               {"bytes":9886340,"bytes_light":3943191,"country":"AT","sites":113},
               {"bytes":8271068,"country":"FR","sites":96}]}""",
        )
        assertEquals(3_943_191L, rows[0].bytes(PackLevel.Light))
        assertEquals(9_886_340L, rows[0].bytes(PackLevel.Full))
        // a catalogue with one size shows it at both levels
        assertEquals(8_271_068L, rows[1].bytes(PackLevel.Light))
        assertEquals(3_943_191L, PackCatalog.fetchBytes("AT", null, rows, PackLevel.Light))
        assertEquals(9_886_340L, PackCatalog.fetchBytes("AT", null, rows))
        assertEquals(5L, PackCatalog.fetchBytes("AT", 5L, rows, PackLevel.Light))
        // from the server's index: without the shipped map, at both levels
        val at = PackCatalog.of(index, shipped).first { it.cc == "AT" }
        assertEquals(2_000_000L, at.bytes)
        assertEquals(800_000L, at.lightBytes)
    }

    @Test
    fun thinningKeepsEverySecondNode() {
        val text = grid(5, 7) { i, j -> i * 10 + j * 1000 - 3000 }
        val thin = PackLevels.thin(text)!!
        val h = Heights.parse(thin)
        assertEquals(listOf(3, 4, 200, -500, 700), listOf(h.nx, h.ny, h.stepM, h.e0, h.n0))
        assertEquals("aaaaaaaaaaa1", h.site)
        val full = Heights.parse(text)
        for (j in 0 until 4) for (i in 0 until 3) assertEquals(full.node(i * 2, j * 2), h.node(i, j))
        // a node of the light grid reads the same height at both levels
        assertEquals(full.at(-100.0, 1100.0), h.at(-100.0, 1100.0), 0f)
        // the form of the file the server sends: sorted keys, no spaces, a newline; the other fields as they were
        assertTrue(thin.startsWith("{\"e0\":-500,\"header_sha1\":\"x\",\"heights\":\"sitedoc-heights/1\",\"i16le_b64\":\""))
        assertTrue(thin.endsWith("\"n0\":700,\"nx\":3,\"ny\":4,\"planet\":\"p\",\"site\":\"aaaaaaaaaaa1\",\"step_m\":200,\"unit\":\"m\"}\n"))
    }

    @Test
    fun thinningTwiceOrTooSmallDoesNothing() {
        val thin = PackLevels.thin(grid(9, 9) { i, j -> i + j })!!
        assertNull(PackLevels.thin(thin))
        assertNull(PackLevels.thin(grid(2, 2) { i, j -> i + j }))
        assertEquals(2, Heights.parse(PackLevels.thin(grid(3, 4) { i, j -> i + j })!!).nx)
    }

    @Test(expected = IllegalArgumentException::class)
    fun thinningRefusesAGridThatLiesAboutItsSize() {
        PackLevels.thin(grid(5, 5) { _, _ -> 0 }.replace("\"nx\":5", "\"nx\":7"))
    }

    @Test(expected = IllegalArgumentException::class)
    fun thinningRefusesAnotherText() {
        PackLevels.thin("<html>")
    }

    private fun grid(nx: Int, ny: Int, f: (Int, Int) -> Int): String {
        val raw = ByteArray(nx * ny * 2)
        for (j in 0 until ny) for (i in 0 until nx) {
            val v = f(i, j)
            raw[(j * nx + i) * 2] = (v and 0xFF).toByte()
            raw[(j * nx + i) * 2 + 1] = ((v shr 8) and 0xFF).toByte()
        }
        return "{\"e0\":-500,\"header_sha1\":\"x\",\"heights\":\"sitedoc-heights/1\",\"i16le_b64\":\"" +
            Base64.getEncoder().encodeToString(raw) +
            "\",\"n0\":700,\"nx\":$nx,\"ny\":$ny,\"planet\":\"p\",\"site\":\"aaaaaaaaaaa1\",\"step_m\":100,\"unit\":\"m\"}\n"
    }

    companion object {
        /** The index of a server with levels: bytes (doc + heights), bytes_light (doc + thinned heights), bytes_addon (heights). */
        val SAMPLE = """
            {"maps":"skiin-maps/1","sites":4,"bytes":4000000,"bytes_light":1600000,"countries":[
             {"country":"AT","sites":3,"bytes":3500000,"bytes_light":1400000,"bytes_addon":2800000,"maps":[
               {"id":"aaaaaaaaaaa1","name_en":"Alpha","version":"111111111111","bytes":1500000,"bytes_light":600000,"bytes_addon":1200000,"map_version":1},
               {"id":"aaaaaaaaaaa2","name_en":"Beta","version":"222222222222","bytes":500000,"bytes_light":200000,"bytes_addon":400000,"map_version":3},
               {"id":"3e67d6a45d39","name_en":"Shipped","version":"333333333333","bytes":1500000,"bytes_light":600000,"bytes_addon":1200000,"map_version":1}]},
             {"country":"FR","sites":1,"bytes":500000,"bytes_light":200000,"bytes_addon":400000,"maps":[
               {"id":"bbbbbbbbbbb1","name_en":"Gamma","version":"444444444444","bytes":500000,"bytes_light":200000,"bytes_addon":400000,"map_version":1}]}]}
        """.trimIndent()
    }
}
