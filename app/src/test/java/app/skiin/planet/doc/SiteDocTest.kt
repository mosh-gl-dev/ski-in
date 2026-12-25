package app.skiin.planet.doc

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SiteDocTest {

    private val site = "3e67d6a45d39"
    private fun read(ext: String) = (DocOpsGoldenTest.repo("app/src/main/assets/sitedoc/$site.$ext.json") ?: throw AssertionError("missing $site.$ext.json")).readText()
    private val bindSha by lazy { DocJson.parseObj(read("bind"))["header_sha1"] as String }

    @Test
    fun bindLookupsWithMatchingHeader() {
        val d = SiteDoc.parse(read("doc"), read("bind"), bindSha)
        assertTrue(d.bindProblem ?: "", d.bindEnabled)
        assertEquals("lift:b3", d.resolve("lift:B3"))
        assertEquals("lift:b3", d.resolve("lift:idjochbahn"))
        assertEquals(listOf(25), d.lineIndices("lift:b3"))
        assertEquals(listOf(d.l0 + 25), d.absLineIndices("lift:b3"))
        val a1 = d.lineIndices("lift:a1")!!
        val kids = d.childrenOf.getValue("lift:a1")
        assertEquals(a1.size, kids.size)
        assertEquals(listOf(a1[1]), d.lineIndices(kids[1]))
        assertEquals("lift:a1", d.parentOf[kids[1]])
        assertEquals(2, d.crowdIndex("crowd:alpenhaus"))
        assertEquals(listOf("skiRack" to 2), d.instRows("prop:skirack-restaurant-idalp"))
        assertTrue(d.placeIndex("place:st-nikolaus") == 0)
        assertNull(d.resolve("lift:nope"))
    }

    @Test
    fun headerMismatchDisablesTheBind() {
        val d = SiteDoc.parse(read("doc"), read("bind"), "0".repeat(40))
        assertFalse(d.bindEnabled)
        assertNull(d.lineIndices("lift:b3"))
        assertNull(d.placeIndex("place:st-nikolaus"))
        assertNull(d.crowdIndex("crowd:alpenhaus"))
        assertNull(d.instRows("prop:skirack-restaurant-idalp"))
        assertEquals("lift:b3", d.resolve("lift:B3"))          // the doc itself stays usable
    }
}
