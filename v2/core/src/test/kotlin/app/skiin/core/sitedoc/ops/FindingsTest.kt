package app.skiin.core.sitedoc.ops

import app.skiin.core.sitedoc.Grade
import app.skiin.core.sitedoc.Heights
import app.skiin.core.sitedoc.SiteDocParser
import app.skiin.core.sitedoc.ops.DocTest.Companion.batch
import app.skiin.core.sitedoc.ops.DocTest.Companion.setOp
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.Base64

/**
 * One test per review finding of the ops port (expected values = what tools/sitedoc/ops.py does on the same input;
 * the byte-for-byte versions of most of these are in the differential JSONL, DifferentialTest).
 */
@Suppress("UNCHECKED_CAST")
class FindingsTest {
    private val site = Fixtures.ISCHGL
    private val ops = Fixtures.ops
    private val base = Fixtures.baseDoc(site)
    private val ctx = DocCtx(600.0, heights = Fixtures.heightsOf(site))

    private fun obj(st: Map<String, Any?>, id: String) = DocOps.objects(st)[id] as Map<String, Any?>
    private fun props(st: Map<String, Any?>, id: String) = obj(st, id)["props"] as Map<String, Any?>
    private fun propose(vararg o: JMap, personal: List<Map<String, Any?>> = emptyList(), c: DocCtx = ctx, id: String = "f-1") =
        ops.propose(base, emptyList(), personal, batch(id, *o), c)

    // 1. str.strip() also strips U+0085 (NEL); Kotlin trim() did not
    @Test
    fun stripMatchesPythonStrip() {
        assertEquals("closed", ops.checkProps("lift", mapOf("state" to "closed\u0085"))["state"])
        assertEquals(6L, ops.checkProps("lift", mapOf("seats" to "\u00856"))["seats"])
        assertEquals("#d32f2f", ops.checkProps("lift", mapOf("colour" to "\u0085red"))["colour"])
        val crowdParty = rulesBoolProp()
        if (crowdParty != null) assertEquals(true, ops.checkProps(crowdParty.first, mapOf(crowdParty.second to "\u0085true"))[crowdParty.second])
        val p = propose(setOp("lift:b3", "state" to "closed\u0085"))
        assertTrue("${p.errors}", p.ok)
        assertEquals(listOf("lift:b3"), p.diff!!.getValue("PROPS_REBUILD"))
        for (cp in 0 until 0x10000) {                          // Python: chr(cp).isspace() (CPython 3.12)
            val py = cp in listOf(0x9, 0xa, 0xb, 0xc, 0xd, 0x1c, 0x1d, 0x1e, 0x1f, 0x20, 0x85, 0xa0, 0x1680, 0x2028, 0x2029, 0x202f, 0x205f, 0x3000) || cp in 0x2000..0x200a
            assertEquals("U+%04X".format(cp), py, DocOps.pyIsSpace(cp))
        }
    }

    private fun rulesBoolProp(): Pair<String, String>? {
        for ((kind, ks) in ops.rules.propsByKind) for (k in ks) if (ops.rules.propTypes[k] == "bool") return kind to k
        return null
    }

    // 2. float() takes every Unicode decimal digit
    @Test
    fun floatTakesUnicodeDigits() {
        for ((s, v) in listOf("６" to 6L, "٣" to 3L, "۱۲" to 12L, "୧" to 1L, "1٠" to 10L, "１０" to 10L, "\uD835\uDFD0" to 2L))
            assertEquals(s, v, ops.checkProps("lift", mapOf("seats" to s))["seats"])
        assertEquals(1.5, DocOps.pyFloat("١.٥"))
        assertEquals(1000.0, DocOps.pyFloat("1_000"))
        assertNull(DocOps.pyFloat("1__0"))
        assertNull(DocOps.pyFloat("６ ６"))
        assertNull(DocOps.pyFloat("Ⅵ"))                            // a roman numeral is not a decimal digit (Nl)
        assertNull(DocOps.pyFloat("²"))                            // nor a superscript (No)
        val p = propose(setOp("lift:b3", "seats" to "６"))
        assertTrue("${p.errors}", p.ok)
        assertEquals(6L, props(p.effective!!, "lift:b3")["seats"])
    }

    // 3. add: op.get('props') or {}
    @Test
    fun addWithFalsyPropsHasNoProps() {
        for (pv in listOf<Any?>("", false, 0L, 0.0, arrayListOf<Any?>(), null)) {
            val add = linkedMapOf<String, Any?>("op" to "add", "kind" to "place", "tmp" to "h",
                "at" to linkedMapOf("ref" to "place:idalp", "where" to "beside"), "props" to pv)
            val p = propose(add, id = "pa0")
            assertTrue("props=$pv: ${p.errors}", p.ok)
            assertEquals("u:727033c3-31a7-3099-bbd8-473f539bd1b0", (p.batch!!["res"] as List<Map<String, Any?>>)[0]["u"])
            assertEquals(listOf(-1857L, 1672L), obj(p.effective!!, "u:727033c3-31a7-3099-bbd8-473f539bd1b0")["at"])
        }
    }

    // 4. revert of a batch that is not a string: UNKNOWN_ID (live) / that batch rejected (fold), never a crash
    @Test
    fun revertOfNonStringBatch() {
        val c1 = batch("c1", setOp("lift:b3", "colour" to "red"))
        for (bad in listOf<Any?>(5L, true, arrayListOf<Any?>("prev"), linkedMapOf("a" to 1L), 1.5)) {
            val p = ops.propose(base, emptyList(), listOf(c1), batch("rv0", linkedMapOf("op" to "revert", "batch" to bad)), ctx)
            assertFalse(p.ok)
            assertEquals("batch=$bad", listOf("UNKNOWN_ID" to 0), p.errors.map { it.code to it.op })
        }
        for (bad in listOf<Any?>(5L, true, linkedMapOf("a" to 1L), 1.5)) {   // a list here makes ops.py raise (unhashable)
            val (eff, rep) = ops.fold(base, emptyList(), listOf(c1, batch("r1", linkedMapOf("op" to "revert", "batch" to bad))), ctx)
            assertEquals(listOf<Any?>("c1"), rep.applied)
            assertEquals(listOf("r1"), rep.rejected.map { it.batch })
            assertEquals(listOf("UNKNOWN_ID"), rep.rejected[0].errors.map { it.code })
            assertEquals("#d32f2f", obj(eff, "lift:b3")["colour"] ?: props(eff, "lift:b3")["colour"])
        }
    }

    // 5. envelope "v": true passes the const 1 check (Python True == 1)
    @Test
    fun envelopeVTrueIsOne() {
        val b = batch("env0", setOp("lift:b3", "state" to "closed")).also { it["v"] = true }
        val p = ops.propose(base, emptyList(), emptyList(), b, ctx)
        assertTrue("${p.errors}", p.ok)
        assertTrue(DocJson.eq(true, 1L))
        assertTrue(DocJson.eq(false, 0.0))
        assertFalse(DocJson.eq(true, 2L))
        assertFalse(DocJson.eq(java.math.BigInteger.TWO.pow(63).add(java.math.BigInteger.ONE), Math.pow(2.0, 63.0)))
        assertTrue(DocJson.eq(java.math.BigInteger.TWO.pow(63), Math.pow(2.0, 63.0)))
    }

    // 6. json.loads strictness: raw control characters in strings, nesting depth
    @Test
    fun parseRefusesWhatJsonLoadsRefuses() {
        for (s in listOf("{\"a\":\"x\ty\"}", "[\"a\nb\"]", "[\"\u001f\"]", "[\"\u0000\"]")) {
            try { DocJson.parse(s); fail("parsed ${DocJson.canonical(s)}") } catch (_: IllegalArgumentException) { }
        }
        assertEquals("x\ty", (DocJson.parse("{\"a\":\"x\\ty\"}") as Map<*, *>)["a"])     // escaped is fine
        assertEquals("\\\"\t", DocJson.parse("\"\\\\\\\"\\t\""))
        val n = DocJson.MAX_DEPTH
        assertTrue(DocJson.parse("[".repeat(n) + "]".repeat(n)) is List<*>)
        for (k in listOf(n + 1, 5000, 100_000)) {
            try { DocJson.parse("[".repeat(k) + "]".repeat(k)); fail("depth $k") } catch (_: IllegalArgumentException) { }
        }
        assertEquals("[\"[{\"]", DocJson.canonical(DocJson.parse("[\"[{\"]")))            // brackets in strings do not count
    }

    // 7. malformed res of a stored batch: float(True) = 1, target 5 is a target
    @Test
    fun malformedStoredRes() {
        val mv = linkedMapOf<String, Any?>("v" to 1L, "batch" to "x", "site" to site, "base_rev" to 1L,
            "ops" to arrayListOf<Any?>(linkedMapOf("op" to "move", "id" to "place:alpenhaus", "to" to linkedMapOf("ref" to "finger"))),
            "res" to arrayListOf<Any?>(linkedMapOf("id" to "place:alpenhaus", "at_m" to arrayListOf<Any?>(true, 0L))))
        val (eff, rep) = ops.fold(base, emptyList(), listOf(mv), ctx)
        assertEquals(listOf<Any?>("x"), rep.applied)
        assertEquals(listOf(1L, 0L), obj(eff, "place:alpenhaus")["at"])
        // a value float() cannot take: only that batch is refused, the fold goes on
        (mv["res"] as MutableList<Any?>)[0] = linkedMapOf("at_m" to arrayListOf<Any?>("x", 0L))
        val (_, rep2) = ops.fold(base, emptyList(), listOf(mv, batch("y", setOp("lift:b3", "state" to "closed"))), ctx)
        assertEquals(listOf<Any?>("y"), rep2.applied)
        assertEquals(listOf("SCHEMA"), rep2.rejected.single().errors.map { it.code })

        val c1 = batch("c1", setOp("lift:b3", "colour" to "red"))
        val r1 = batch("r1", linkedMapOf("op" to "revert", "batch" to "prev")).also { it["res"] = arrayListOf<Any?>(linkedMapOf("target" to 5L)) }
        val (eff3, rep3) = ops.fold(base, emptyList(), listOf(c1, r1), ctx)
        assertEquals(listOf<Any?>("c1"), rep3.applied)
        assertEquals(listOf("r1"), rep3.rejected.map { it.batch })
        assertEquals(emptyList<Any?>(), rep3.reverted)
        assertEquals("#d32f2f", obj(eff3, "lift:b3")["colour"] ?: props(eff3, "lift:b3")["colour"])
    }

    // 8. a NaN / infinite context value is an error, never the site centre
    @Test
    fun nonFiniteContextIsAnError() {
        val add = linkedMapOf<String, Any?>("op" to "add", "kind" to "place", "tmp" to "h",
            "at" to linkedMapOf("ref" to "finger", "where" to "beside", "offset" to linkedMapOf("dir" to "uphill", "amount" to "some")))
        for (c in listOf(
            DocCtx(600.0, finger = Pt(Double.NaN, 0.0), heights = ctx.heights),
            DocCtx(Double.NaN, finger = Pt(0.0, 0.0), heights = ctx.heights),
            DocCtx(600.0, headingDeg = Double.NaN, finger = Pt(0.0, 0.0), heights = ctx.heights),
            DocCtx(600.0, finger = Pt(Double.POSITIVE_INFINITY, 0.0), heights = ctx.heights),
        )) {
            val p = propose(add, c = c)
            assertEquals("span ${c.spanM} heading ${c.headingDeg} finger ${c.finger}", listOf("PROP"), p.errors.map { it.code })
        }
        try { DocOps.rnd(Double.NaN); fail() } catch (e: OpError) { assertEquals("PROP", e.code) }
        assertEquals(3L, DocOps.rnd(2.5))
        assertEquals(-2L, DocOps.rnd(-2.5))
    }

    // 9. grade green (valid in rules.json) does not break the render
    @Test
    fun greenGradeRenders() {
        for (id in listOf("run:1", "seg:osm-w1054180978")) {
            val p = propose(setOp(id, "grade" to "green"), id = "g-$id")
            assertTrue(p.ok)
            val r = renderChecked(p.effective!!)
            // SiteDocParser knows GREEN now (2026-12-25): the whole text parses, nothing is adjusted or dropped
            assertEquals(emptyList<String>(), r.adjusted)
            assertTrue(r.dropped.isEmpty())
            assertEquals(Grade.GREEN, r.doc.runs.first { it.id == id }.grade)
            assertEquals("green", props(p.effective!!, id)["grade"])    // the folded doc keeps green
        }
    }

    // 10. a foreign stored u: id the parser refuses drops that object, not the map
    @Test
    fun foreignUIdDropsOnlyThatObject() {
        val add = linkedMapOf<String, Any?>("op" to "add", "kind" to "place", "tmp" to "hut",
            "at" to linkedMapOf("ref" to "place:idalp", "where" to "beside", "side" to "right"),
            "props" to linkedMapOf("name" to "Hut", "place_kind" to "food"))
        val stored = DocJson.deepCopy(propose(add, id = "c-1").batch!!)
        val before = SiteDocParser.parse(Fixtures.docText(site))
        for (bad in listOf("u:Hut_1", "U:abc", "u:hütte")) {
            ((stored["res"] as MutableList<Any?>)[0] as JMap)["u"] = bad
            val (eff, rep) = ops.fold(base, listOf(stored), emptyList(), ctx)
            assertEquals(listOf<Any?>("c-1"), rep.applied)                   // as ops.py
            val r = renderChecked(eff)
            assertEquals(setOf(bad), r.dropped.keys)
            assertEquals(before.places.size, r.doc.places.size)
            assertEquals(before.lifts.size, r.doc.lifts.size)
            assertEquals(before.runs.size, r.doc.runs.size)
        }
    }

    // 11. one heights reader: HeightsGrid is built from core Heights and keeps ops.Heights.at exactly
    @Test
    fun heightsGridIsTheCoreGridNodeForNode() {
        val text = Fixtures.text("data-sources/sitedocs/heights/$site.heights.json")
        val d = DocJson.parseObj(text)
        val nx = (d["nx"] as Number).toInt()
        val ny = (d["ny"] as Number).toInt()
        val raw = ByteBuffer.wrap(Base64.getDecoder().decode(d["i16le_b64"] as String)).order(ByteOrder.LITTLE_ENDIAN)
        val g = HeightsGrid.of(Heights.parse(text))
        val step = (d["step_m"] as Number).toDouble()
        val e0 = (d["e0"] as Number).toDouble()
        val n0 = (d["n0"] as Number).toDouble()
        for (j in 0 until ny) for (i in 0 until nx) {
            val want = raw.short.toDouble()
            if (i < nx - 1 && j < ny - 1) assertEquals("node $i,$j", want, g.at(e0 + i * step, n0 + j * step), 0.0)
        }
        assertEquals(1278.0, g.at(0.0, 0.0), 0.0)
        assertEquals(1957.0000610000047, g.at(20000.0, 20000.0), 0.0)        // ops.Heights clamps at nx - 1.000001
        try { g.at(Double.NaN, 0.0); fail("NaN") } catch (_: IllegalArgumentException) { }
    }

    // 12. the engine tests read the doc ops.py reads; the v2 asset still folds and renders
    @Test
    fun engineFixtureIsPythonsDocAndV2AssetRenders() {
        assertEquals(Fixtures.text("app/src/main/assets/sitedoc/$site.doc.json"), Fixtures.docText(site))
        val v2 = Fixtures.v2DocText(site) ?: return
        val (eff, rep) = ops.fold(DocJson.parseObj(v2), emptyList(), emptyList(), ctx)
        assertTrue(rep.rejected.isEmpty())
        val r = renderChecked(eff)
        assertTrue(r.dropped.isEmpty())
        assertEquals(SiteDocParser.parse(v2).lifts.size, r.doc.lifts.size)
    }

    // nits
    @Test
    fun canonicalKeepsNonFiniteApart() {
        val c = listOf(Double.NaN, Double.POSITIVE_INFINITY, Double.NEGATIVE_INFINITY).map { DocJson.canonical(listOf(it)) }
        assertEquals(listOf("[NaN]", "[Infinity]", "[-Infinity]"), c)
        assertNotEquals(ops.objHash(mapOf("t" to Double.POSITIVE_INFINITY)), ops.objHash(mapOf("t" to Double.NaN)))
    }

    @Test
    fun removedLiftIsNotDrawn() {
        val p = propose(setOp("lift:b3", "state" to "removed"))
        assertTrue(p.ok)
        val r = toRender(p.effective!!)
        assertNull(r.lifts.firstOrNull { it.id == "lift:b3" })
        assertEquals(SiteDocParser.parse(Fixtures.docText(site)).lifts.size - 1, r.lifts.size)
        assertFalse(toRender(propose(setOp("lift:b3", "state" to "closed")).effective!!).lifts.first { it.id == "lift:b3" }.open)
    }
}
