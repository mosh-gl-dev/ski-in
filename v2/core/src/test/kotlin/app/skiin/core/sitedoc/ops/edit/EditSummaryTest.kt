package app.skiin.core.sitedoc.ops.edit

import app.skiin.core.sitedoc.ops.DocCtx
import app.skiin.core.sitedoc.ops.DocTest.Companion.batch
import app.skiin.core.sitedoc.ops.DocTest.Companion.setOp
import app.skiin.core.sitedoc.ops.Fixtures
import app.skiin.core.sitedoc.ops.JMap
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class EditSummaryTest {
    private val site = Fixtures.ISCHGL
    private val ops = Fixtures.ops
    private val base = Fixtures.baseDoc(site)
    private val ctx = DocCtx(600.0, heights = Fixtures.heightsOf(site))

    private fun summary(b: JMap, personal: List<JMap> = emptyList()): List<String> {
        val p = ops.propose(base, emptyList(), personal, b, ctx)
        assertTrue("${p.errors}", p.ok)
        return EditSummary.lines(ops, p.prev, p.effective!!, p.diff!!, p.batch)
    }

    @Test
    fun closeOpenAndRemove() {
        assertEquals(listOf("B3 Idjochbahn ייסגר"), summary(batch("p-1", setOp("lift:B3", "state" to "closed"))))
        assertEquals(listOf("A1 Silvrettabahn יוסר"), summary(batch("p-1", setOp("lift:a1", "state" to "removed"))))
        val closed = ops.propose(base, emptyList(), emptyList(), batch("p-1", setOp("lift:b3", "state" to "closed")), ctx).batch!!
        assertEquals(listOf("B3 Idjochbahn ייפתח"), summary(batch("p-2", setOp("lift:b3", "state" to "open")), listOf(closed)))
        assertEquals(listOf("1 Idalp - Mittelstation Silvrettabahn A1 ייסגר"), summary(batch("p-1", setOp("run:1", "state" to "closed"))))
    }

    @Test
    fun renameColourSeatsInOpOrder() {
        val s = summary(batch("p-1", setOp("lift:b3", "name" to "X", "colour" to "red", "seats" to 10L)))
        assertEquals(listOf("B3 Idjochbahn ייקרא \"X\"", "B3 X: צבע אדום", "B3 X: 10 מקומות"), s)
        assertEquals(listOf("B3 Idjochbahn: צבע כחול"), summary(batch("p-1", setOp("lift:b3", "colour" to "blue"))))
        assertEquals(listOf("B3 Idjochbahn: צבע #123456"), summary(batch("p-1", setOp("lift:b3", "colour" to "#123456"))))
    }

    @Test
    fun deleteRestoreMoveAdd() {
        val del = batch("p-1", linkedMapOf("op" to "delete", "id" to "lift:b10"))
        val sDel = summary(del)
        assertEquals(1, sDel.size)
        assertTrue(sDel[0], sDel[0].endsWith("יימחק מהמפה") && sDel[0].startsWith("B10"))
        val stored = ops.propose(base, emptyList(), emptyList(), del, ctx).batch!!
        val sRes = summary(batch("p-2", linkedMapOf("op" to "restore", "id" to "lift:b10")), listOf(stored))
        assertTrue(sRes[0], sRes[0].endsWith("יחזור למפה"))

        val nudge = batch("p-1", linkedMapOf("op" to "nudge", "id" to "place:alpenhaus", "dir" to "west", "amount" to linkedMapOf("m" to 40L)))
        assertEquals(listOf("Alpenhaus יזוז 40 מ' מערבה"), summary(nudge))

        val add = batch("p-1", linkedMapOf("op" to "add", "kind" to "place", "tmp" to "n1",
            "at" to linkedMapOf("ref" to "lift:b3", "where" to "top"), "props" to linkedMapOf("place_kind" to "food")))
        val sAdd = summary(add)
        assertEquals(1, sAdd.size)
        assertTrue(sAdd[0], sAdd[0].startsWith("חדש במפה: מסעדה ליד "))

        // undo of that add: the new object goes away
        val storedAdd = ops.propose(base, emptyList(), emptyList(), add, ctx).batch!!
        val sUndo = summary(batch("p-2", linkedMapOf("op" to "revert", "batch" to "prev")), listOf(storedAdd))
        assertEquals(listOf("יוסר מהמפה: מסעדה"), sUndo)
    }

    @Test
    fun compassWords() {
        assertEquals("צפונה", EditSummary.compass(0.0, 10.0))
        assertEquals("מזרחה", EditSummary.compass(10.0, 0.0))
        assertEquals("דרום-מערבה", EditSummary.compass(-10.0, -10.0))
        assertEquals("מערבה", EditSummary.compass(-40.0, 0.0))
    }
}
