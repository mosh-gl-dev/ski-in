package app.skiin.core.sitedoc.ops

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.math.BigInteger

@Suppress("UNCHECKED_CAST")
class DocTest {
    private val site = Fixtures.ISCHGL

    @Test
    fun numbersReadAsPythonJson() {
        val v = DocJson.parse("""[1, -0, 1.0, 1e2, 2E-1, -0.0, 12345678901234567890123, 9223372036854775807, NaN, Infinity, -Infinity, 1e400, true, null, "x"]""") as List<*>
        assertEquals(1L, v[0])
        assertEquals(0L, v[1])
        assertEquals(1.0, v[2])
        assertEquals(100.0, v[3])
        assertEquals(0.2, v[4])
        assertEquals(-0.0, v[5] as Double, 0.0)
        assertEquals(BigInteger("12345678901234567890123"), v[6])
        assertEquals(Long.MAX_VALUE, v[7])
        assertTrue((v[8] as Double).isNaN())
        assertEquals(Double.POSITIVE_INFINITY, v[9])
        assertEquals(Double.NEGATIVE_INFINITY, v[10])
        assertEquals(Double.POSITIVE_INFINITY, v[11])     // Python: float('1e400') == inf
        assertEquals(true, v[12])
        assertNull(v[13])
        assertEquals("x", v[14])
        for (bad in listOf("[01]", "[1.]", "[.5]", "[abc]", "[+1]")) {
            try { DocJson.parse(bad); fail("$bad should not parse") } catch (_: Exception) { }
        }
    }

    @Test
    fun canonicalIsSortedCompactAndKeepsIntVsFloat() {
        val v = DocJson.parse("""{"b": [1, 1.0, 2.5e10, "a\"\\\n"], "a": {"z": null, "y": true}, "c": 1e400}""")
        assertEquals("""{"a":{"y":true,"z":null},"b":[1,1.0,2.5E10,"a\"\\\u000a"],"c":Infinity}""", DocJson.canonical(v))
        assertEquals("""{"b":[1,1.0,2.5E10,"a\"\\\u000a"],"a":{"z":null,"y":true},"c":Infinity}""", DocJson.stringify(v))
    }

    @Test
    fun ischglCanonicalRoundTrip() {
        val text = Fixtures.docText(site)
        val d = DocJson.parseObj(text)
        val c = DocJson.canonical(d)
        assertEquals(c, DocJson.canonical(DocJson.parse(c)))                       // canonical is a fixed point
        assertEquals(c, DocJson.canonical(DocJson.parse(DocJson.stringify(d))))     // so is plain text
        assertTrue(DocJson.eq(d, DocJson.parse(DocJson.stringify(d))))
        assertEquals(c, DocJson.canonical(DocJson.deepCopy(d)))
    }

    @Test
    fun ischglFoldTiming() {
        val ops = Fixtures.ops
        val base = Fixtures.baseDoc(site)
        val ctx = DocCtx(600.0, heights = Fixtures.heightsOf(site))
        val personal = listOf(
            batch("t-1", setOp("lift:b3", "state" to "closed")),
            batch("t-2", setOp("lift:a1", "colour" to "red"), setOp("place:alpenhaus", "name" to "Alpenhaus 2")),
            batch("t-3", linkedMapOf("op" to "delete", "id" to "lift:b10")),
        )
        repeat(20) { ops.fold(base, emptyList(), personal, ctx) }     // warm up the JIT
        val n = 50
        val t0 = System.nanoTime()
        var rep: FoldReport? = null
        repeat(n) { rep = ops.fold(base, emptyList(), personal, ctx).second }
        val ms = (System.nanoTime() - t0) / 1e6 / n
        println("Ischgl fold with ${personal.size} batches: %.2f ms".format(ms))
        assertEquals(listOf("t-1", "t-2", "t-3"), rep!!.applied)
        assertTrue(rep!!.rejected.isEmpty())
        assertTrue("fold took $ms ms", ms < 100)
    }

    @Test
    fun rawSiteDocResolvesAliasesAndChildren() {
        val d = RawSiteDoc.parse(Fixtures.docText(site))
        assertEquals(site, d.site)
        assertEquals("lift:b3", d.resolve("lift:B3"))
        assertEquals("lift:b3", d.resolve("lift:idjochbahn"))
        val kids = d.childrenOf.getValue("lift:a1")
        assertEquals("lift:a1", d.parentOf[kids[0]])
        assertEquals(kids[0], d.child(kids[0])!!["id"])
        assertEquals(kids[0], d.resolve(kids[0]))
        assertNull(d.resolve("lift:nope"))
        assertFalse(d.hidden("lift:b3"))
        assertTrue(d.hidden("lift:nope"))
    }

    @Test
    fun heightsGridReadsTheFixture() {
        val h = Fixtures.heightsOf(site) as HeightsGrid
        assertEquals(site, h.site)
        assertEquals(1278.0, h.at(0.0, 0.0), 0.0)                                   // ops.Heights.at(0, 0)
        // the bottom of Idjochbahn is lower than its top: liftReversed is false on the real ground
        val b3 = Fixtures.baseDoc(site).let { DocOps.objects(it)["lift:b3"] as JMap }
        val chain = Fixtures.ops.liftChain(b3)
        assertTrue(h.at(chain.first().e, chain.first().n) < h.at(chain.last().e, chain.last().n))
        assertFalse(Fixtures.ops.liftReversed(b3, h))
    }

    companion object {
        fun setOp(id: String, vararg props: Pair<String, Any?>): JMap =
            linkedMapOf("op" to "set", "id" to id, "props" to linkedMapOf(*props))

        fun batch(id: String, vararg ops: JMap): JMap = linkedMapOf(
            "v" to 1L, "batch" to id, "site" to Fixtures.ISCHGL, "base_rev" to 1L, "device" to "test", "seq" to 1L,
            "t" to 1798000000000L, "via" to "hand", "ops" to arrayListOf<Any?>(*ops),
        )
    }
}
