package app.skiin.core.sitedoc.ops

import app.skiin.core.sitedoc.SiteDocParser
import app.skiin.core.sitedoc.ops.DocTest.Companion.batch
import app.skiin.core.sitedoc.ops.DocTest.Companion.setOp
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** fold (raw tree) -> toRender -> the v2 render model of SiteDocParser: edits show up in what is drawn. */
@Suppress("UNCHECKED_CAST")
class RenderIntegrationTest {
    private val site = Fixtures.ISCHGL
    private val ops = Fixtures.ops
    private val base = Fixtures.baseDoc(site)
    private val ctx = DocCtx(600.0, heights = Fixtures.heightsOf(site))

    private val editBatch = batch(
        "p-1",
        setOp("lift:B3", "state" to "closed"),                                   // an alias spelling on purpose
        linkedMapOf(
            "op" to "move", "id" to "place:alpenhaus",
            "to" to linkedMapOf("ref" to "place:restaurant-idalp", "where" to "point",
                "offset" to linkedMapOf("dir" to "west", "amount" to linkedMapOf("m" to 40L))),
        ),
        linkedMapOf(
            "op" to "add", "kind" to "place", "tmp" to "hut",
            "at" to linkedMapOf("ref" to "place:idalp", "where" to "beside", "side" to "right"),
            "props" to linkedMapOf("name" to "Hütte", "place_kind" to "food"),
        ),
    )

    @Test
    fun personalEditsReachTheRenderModel() {
        val before = SiteDocParser.parse(Fixtures.docText(site))
        assertTrue(before.lifts.first { it.id == "lift:b3" }.open)

        val p = ops.propose(base, emptyList(), emptyList(), editBatch, ctx)
        assertTrue("propose: ${p.errors}", p.ok)
        assertEquals(listOf("lift:b3"), p.diff!!.getValue("PROPS_REBUILD"))
        assertEquals(listOf("place:alpenhaus"), p.diff!!.getValue("GEOM"))
        val u = ((p.batch!!["res"] as List<*>)[2] as Map<String, Any?>)["u"] as String
        assertEquals(listOf(u), p.diff!!.getValue("NEW"))

        // the stored (resolved) batch folded from the base, as the app does on start
        val (eff, rep) = ops.fold(base, emptyList(), listOf(p.batch!!), ctx)
        assertEquals(listOf("p-1"), rep.applied)
        val r = toRender(eff)

        val b3 = r.lifts.first { it.id == "lift:b3" }
        assertFalse("lift:b3 is closed", b3.open)
        assertTrue(r.lifts.first { it.id == "lift:a1" }.open)
        assertEquals(before.lifts.size, r.lifts.size)

        val alp = r.places.first { it.id == "place:alpenhaus" }
        assertEquals(-1950, alp.e)
        assertEquals(1648, alp.n)

        val hut = r.places.firstOrNull { it.id == u }
        assertNotNull("added place $u is drawn", hut)
        assertEquals("Hütte", hut!!.name)
        assertEquals("food", hut.kind)
        assertEquals(before.places.size + 1, r.places.size)
        val at = (DocOps.objects(eff)[u] as Map<String, Any?>)["at"] as List<*>
        assertEquals((at[0] as Number).toInt(), hut.e)
        assertEquals((at[1] as Number).toInt(), hut.n)

        // the base tree was not touched
        assertTrue(SiteDocParser.parse(Fixtures.docText(site)).lifts.first { it.id == "lift:b3" }.open)
        assertTrue((DocOps.objects(base)["lift:b3"] as Map<String, Any?>).let { (it["props"] as Map<*, *>)["state"] == "open" })
    }

    @Test
    fun deleteHidesTheObjectAndRestoreBringsItBack() {
        val before = SiteDocParser.parse(Fixtures.docText(site))
        assertNotNull(before.lifts.firstOrNull { it.id == "lift:b10" })
        val placeId = before.places.first().id

        val del = batch("p-del", linkedMapOf("op" to "delete", "id" to "lift:b10"), linkedMapOf("op" to "delete", "id" to placeId))
        val (eff, rep) = ops.fold(base, emptyList(), listOf(del), ctx)
        assertEquals(listOf("p-del"), rep.applied)
        assertEquals(true, (DocOps.objects(eff)["lift:b10"] as Map<String, Any?>)["deleted"])
        val r = toRender(eff)
        assertNull(r.lifts.firstOrNull { it.id == "lift:b10" })
        assertNull(r.places.firstOrNull { it.id == placeId })
        assertEquals(before.lifts.size - 1, r.lifts.size)
        assertEquals(before.places.size - 1, r.places.size)
        assertTrue(ops.diff(base, eff).getValue("HIDE").containsAll(listOf("lift:b10", placeId)))

        // a revert of that batch (the next personal batch) brings both back
        val rv = batch("p-rv", linkedMapOf("op" to "revert", "batch" to "prev"))
        val (eff2, rep2) = ops.fold(base, emptyList(), listOf(del, rv), ctx)
        assertEquals(listOf("p-del"), rep2.reverted)
        val r2 = toRender(eff2)
        assertNotNull(r2.lifts.firstOrNull { it.id == "lift:b10" })
        assertEquals(before.places.size, r2.places.size)
    }

    @Test
    fun renderTextIsTheFoldedDocMinusDeleted() {
        val del = batch("p-del", linkedMapOf("op" to "delete", "id" to "lift:b10"))
        val (eff, _) = ops.fold(base, emptyList(), listOf(del), ctx)
        val back = DocJson.parseObj(renderText(eff))
        assertFalse(DocOps.objects(back).containsKey("lift:b10"))
        assertEquals(DocOps.objects(eff).size - 1, DocOps.objects(back).size)
        assertEquals(DocJson.canonical(DocOps.objects(eff)["lift:b3"]), DocJson.canonical(DocOps.objects(back)["lift:b3"]))
    }
}
