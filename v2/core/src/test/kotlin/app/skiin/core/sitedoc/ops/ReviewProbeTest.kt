package app.skiin.core.sitedoc.ops

import app.skiin.core.sitedoc.SiteDocError
import app.skiin.core.sitedoc.SiteDocParser
import app.skiin.core.sitedoc.ops.DocTest.Companion.batch
import app.skiin.core.sitedoc.ops.DocTest.Companion.setOp
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Review probes (adversarial review of the ops port). The ones named finding* documented a defect and now pin the
 * fixed behaviour (FindingsTest has one test per finding).
 */
@Suppress("UNCHECKED_CAST")
class ReviewProbeTest {
    private val site = Fixtures.ISCHGL
    private val ops = Fixtures.ops
    private val base = Fixtures.baseDoc(site)
    private val ctx = DocCtx(600.0, heights = Fixtures.heightsOf(site))

    private fun renderError(eff: Map<String, Any?>): String? =
        try { toRender(eff); null } catch (e: SiteDocError) { e.message }

    /** rules.json enums grade.run / grade.seg allow "green"; v2 SiteDocParser.grade() throws on it -> whole map fails. */
    @Test
    fun findingGreenGradeIsValidForOpsButBreaksRender() {
        for (id in listOf("run:1", "seg:osm-w1054180978")) {
            val p = ops.propose(base, emptyList(), emptyList(), batch("g-$id", setOp(id, "grade" to "green")), ctx)
            assertTrue("ops accepts grade=green on $id: ${p.errors}", p.ok)
            val (eff, rep) = ops.fold(base, emptyList(), listOf(p.batch!!), ctx)
            assertTrue(rep.rejected.isEmpty())
            // fixed on the parser side (Grade.GREEN): the strict parser alone reads it now
            assertEquals("the parser reads green", "", try { SiteDocParser.parse(renderText(eff)); "" } catch (e: SiteDocError) { e.message!! })
            assertNull("toRender draws the map anyway (green as blue)", renderError(eff))
        }
    }

    /** A stored/crowd batch carries res[i].u verbatim (batch_schema: any string); fold accepts it, the parser id regex does not. */
    @Test
    fun findingStoredUIdNotMatchingParserRegexBreaksRender() {
        val add = linkedMapOf<String, Any?>("op" to "add", "kind" to "place", "tmp" to "hut",
            "at" to linkedMapOf("ref" to "place:idalp", "where" to "beside", "side" to "right"),
            "props" to linkedMapOf("name" to "Hut", "place_kind" to "food"))
        val p = ops.propose(base, emptyList(), emptyList(), batch("c-1", add), ctx)
        assertTrue(p.ok)
        val stored = DocJson.deepCopy(p.batch!!)
        val res0 = (stored["res"] as MutableList<Any?>)[0] as JMap
        assertTrue(Regex("^u:[a-z0-9-]+$").matches(res0["u"] as String))      // minted ids are fine
        for (bad in listOf("u:Hut_1", "U:abc", "u:hütte")) {
            res0["u"] = bad
            val (eff, rep) = ops.fold(base, listOf(stored), emptyList(), ctx)    // as a crowd batch
            assertEquals("fold applies the batch with u=$bad", listOf("c-1"), rep.applied)
            assertTrue(DocOps.objects(eff).containsKey(bad))
            assertNull("one foreign batch no longer takes down the whole render", renderError(eff))
            assertEquals(setOf(bad), renderChecked(eff).dropped.keys)
        }
    }

    /** add prop / add note (the other kinds ops can create) and NOT_YET lift/run. */
    @Test
    fun addPropAndNoteRender() {
        val b = batch("k-1",
            linkedMapOf("op" to "add", "kind" to "prop", "at" to linkedMapOf("ref" to "place:idalp", "where" to "point"),
                "props" to linkedMapOf("model" to ops.rules.raw.let { (DocOps.objects(base)["prop:deckchairs-alpenhaus"] as Map<String, Any?>)["props"].let { (it as Map<*, *>)["model"] } })),
            linkedMapOf("op" to "note", "text" to "ice here", "at" to linkedMapOf("ref" to "place:idalp", "where" to "point")),
        )
        val p = ops.propose(base, emptyList(), emptyList(), b, ctx)
        assertTrue("${p.errors}", p.ok)
        val before = SiteDocParser.parse(Fixtures.docText(site))
        val r = toRender(p.effective!!)
        assertEquals((before.otherKinds["prop"] ?: 0) + 1, r.otherKinds["prop"])
        assertEquals((before.otherKinds["note"] ?: 0) + 1, r.otherKinds["note"])
        for (k in listOf("lift", "run")) {
            val q = ops.propose(base, emptyList(), emptyList(),
                batch("k-$k", linkedMapOf("op" to "add", "kind" to k, "at" to linkedMapOf("ref" to "place:idalp", "where" to "point"))), ctx)
            assertEquals(listOf("NOT_YET"), q.errors.map { it.code })
        }
    }

    /** kotlinx tree parser vs Python json.loads on edge inputs (expected = Python 3 result). */
    @Test
    fun jsonStrictnessVsPython() {
        val pyOk = mapOf(
            "{\"a\":1,\"a\":2}" to true, "\"a\tb\"" to false, "[1,]" to false, "{'a':1}" to false, "[1 2]" to false,
            "\"\\ud800\"" to true, "{\"a\":1}x" to false, " [1] " to true, "\u00a0[1]" to false, "[1]//c" to false,
            "{\"a\":tru}" to false, "[-]" to false, "[1e05]" to true, "[-01]" to false, "[0x10]" to false,
            "[Infinity1]" to false, "{\"a\" 1}" to false, "[1,,2]" to false, "{\"a\":1,}" to false, "\"\\x41\"" to false,
            "[1E+2]" to true, "\ufeff[1]" to false, "[nul]" to false, "{a:1}" to false, "[\"a\"\u000c]" to false,
        )
        val drift = ArrayList<String>()
        for ((s, ok) in pyOk) {
            val r = try { "OK " + DocJson.parse(s) } catch (e: Exception) { "ERR " + e.javaClass.simpleName }
            if (r.startsWith("OK") != ok) drift.add("${DocJson.canonical(s)} python=${if (ok) "OK" else "ERR"} kotlin=$r")
        }
        assertEquals(2L, (DocJson.parse("{\"a\":1,\"a\":2}") as Map<*, *>)["a"])
        assertEquals("json drift vs Python", emptyList<String>(), drift)
    }

    /** HeightsGrid.at vs ops.Heights.at (values printed by Python on the same fixture). */
    @Test
    fun heightsGridMatchesPython() {
        val h = Fixtures.heightsOf(site)!!
        val want = listOf(
            Triple(0.0, 0.0, 1278.0), Triple(123.4, -567.8, 1148.974), Triple(-12700.0, -12700.0, 311.0),
            Triple(-99999.0, 5.0, 902.4000000000001), Triple(12699.99, 12699.99, 1957.0061000500018),
            Triple(20000.0, 20000.0, 1957.0000610000047), Triple(-3040.5, 3133.25, 372.63749999999993),
            Triple(1.0e-9, -1.0e-9, 1277.99999999994), Triple(5050.0, -7349.9, 293.26650000000006),
        )
        for ((e, n, v) in want) assertEquals("at($e,$n)", v, h.at(e, n), 0.0)
        try { h.at(Double.NaN, 0.0); org.junit.Assert.fail("NaN") } catch (_: IllegalArgumentException) { }   // Python raises ValueError
        // the other session's core Heights reads the same file; compare
        val core = app.skiin.core.sitedoc.Heights.parse(Fixtures.text("data-sources/sitedocs/heights/$site.heights.json"))
        var maxd = 0.0
        for ((e, n, _) in want) maxd = maxOf(maxd, Math.abs(core.at(e, n) - h.at(e, n)))
        println("REVIEW core Heights vs HeightsGrid max |d| on probe points: $maxd m")
    }

    @Test
    fun timingProposeFoldRender() {
        val personal = listOf(
            batch("t-1", setOp("lift:b3", "state" to "closed")),
            batch("t-2", setOp("lift:a1", "colour" to "red"), setOp("place:alpenhaus", "name" to "Alpenhaus 2")),
            batch("t-3", linkedMapOf("op" to "delete", "id" to "lift:b10")),
        )
        val resolved = ArrayList<JMap>()
        for (b in personal) { val p = ops.propose(base, emptyList(), resolved, b, ctx); assertTrue(p.ok); resolved.add(p.batch!!) }
        val nb = batch("t-4", setOp("run:1", "state" to "closed"))
        fun ms(n: Int, f: () -> Unit): Double { repeat(30) { f() }; val t = System.nanoTime(); repeat(n) { f() }; return (System.nanoTime() - t) / 1e6 / n }
        val fold0 = ms(50) { ops.fold(base, emptyList(), emptyList(), ctx) }
        val foldR = ms(50) { ops.fold(base, emptyList(), resolved, ctx) }
        val prop = ms(30) { ops.propose(base, emptyList(), resolved, nb, ctx) }
        val eff = ops.fold(base, emptyList(), resolved, ctx).first
        val text = ms(30) { renderText(eff) }
        val render = ms(30) { toRender(eff) }
        val copy = ms(50) { DocJson.deepCopy(base) }
        val diff = ms(50) { ops.diff(base, eff) }
        println("REVIEW ms: fold(empty)=%.2f fold(3 resolved)=%.2f propose(+1)=%.2f renderText=%.2f toRender=%.2f deepCopy=%.2f diff=%.2f"
            .format(fold0, foldR, prop, text, render, copy, diff))
    }
}
