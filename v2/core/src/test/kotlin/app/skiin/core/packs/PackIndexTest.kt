package app.skiin.core.packs

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The index of `GET /v1/maps/index` (v2/server/README.md, "Map packs per country"), made-up sites. */
class PackIndexTest {
    @Test
    fun readsCountriesAndSites() {
        val i = PackIndex.parse(SAMPLE)
        assertEquals(listOf("AT", "FR"), i.countries.map { it.cc })
        assertEquals(3_500_000L, i.country("AT")!!.bytes)
        val m = i.map("aaaaaaaaaaa1")!!
        assertEquals("Alpha", m.nameEn)
        assertEquals("אלפא", m.nameHe)
        assertEquals("111111111111", m.version)
        assertEquals(1, m.mapVersion)
        assertEquals("FR", i.countryOf("bbbbbbbbbbb1"))
        assertEquals(3, i.map("aaaaaaaaaaa2")!!.mapVersion)
        assertEquals("", i.map("aaaaaaaaaaa2")!!.nameHe)
        assertEquals(4_000_000L, i.bytes)
    }

    @Test
    fun dropsIdsThatAreNotServerIds() {
        val text = """{"maps":"skiin-maps/1","countries":[{"country":"AT","sites":2,"bytes":2,
            "maps":[{"id":"../../etc","version":"x","bytes":1},{"id":"aaaaaaaaaaa1","version":"1","bytes":1}]}]}"""
        val i = PackIndex.parse(text)
        assertNull(i.map("../../etc"))
        assertEquals(1, i.country("AT")!!.maps.size)
    }

    @Test(expected = IllegalArgumentException::class)
    fun refusesAnotherFormat() {
        PackIndex.parse("""{"maps":"skiin-maps/2","countries":[]}""")
    }

    @Test(expected = IllegalArgumentException::class)
    fun refusesABrokenBody() {
        PackIndex.parse("<html>")
    }

    @Test
    fun metaLineRoundTrips() {
        val m = PackMeta("111111111111", "abcabcabcabc", 3, 12345)
        val back = PackMeta.parse(m.line())!!
        assertEquals("111111111111", back.docEtag)
        assertEquals("abcabcabcabc", back.heightsEtag)
        assertEquals(3, back.mapVersion)
        assertEquals(12345L, back.bytes)
        assertNull(PackMeta.parse("only two"))
        assertNull(PackMeta.parse(null))
        assertEquals("5febffc3f900", PackMeta.bare("\"5febffc3f900\""))
        assertEquals("5febffc3f900", PackMeta.bare("W/\"5febffc3f900\""))
        assertTrue(PackMeta.bare(null).isEmpty())
    }

    companion object {
        val SAMPLE = """
            {"maps":"skiin-maps/1","sites":4,"bytes":4000000,"countries":[
             {"country":"AT","sites":3,"bytes":3500000,"maps":[
               {"id":"aaaaaaaaaaa1","name_en":"Alpha","name_he":"אלפא","version":"111111111111","bytes":1500000,"map_version":1},
               {"id":"aaaaaaaaaaa2","name_en":"Beta","version":"222222222222","bytes":500000,"map_version":3},
               {"id":"3e67d6a45d39","name_en":"Shipped","version":"333333333333","bytes":1500000,"map_version":1}]},
             {"country":"FR","sites":1,"bytes":500000,"maps":[
               {"id":"bbbbbbbbbbb1","name_en":"Gamma","version":"444444444444","bytes":500000,"map_version":1}]}]}
        """.trimIndent()
    }
}
