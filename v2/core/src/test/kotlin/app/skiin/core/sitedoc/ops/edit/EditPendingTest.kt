package app.skiin.core.sitedoc.ops.edit

import app.skiin.core.sitedoc.ops.DocCtx
import app.skiin.core.sitedoc.ops.DocTest.Companion.batch
import app.skiin.core.sitedoc.ops.DocTest.Companion.setOp
import app.skiin.core.sitedoc.ops.Fixtures
import app.skiin.core.sitedoc.ops.JMap
import app.skiin.core.sitedoc.ops.Pt
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.File
import java.nio.file.Files

/** Spec 10, rule 21 / spec 11 ("דבר אל המפה"): my own undecided proposals are marked on my map, for 30 days. */
class EditPendingTest {
    private val site = Fixtures.ISCHGL
    private val ops = Fixtures.ops
    private val base = Fixtures.baseDoc(site)
    private val ctx = DocCtx(600.0, heights = Fixtures.heightsOf(site))
    private val day = 24L * 60 * 60_000L
    private lateinit var dir: File
    private lateinit var layer: PersonalLayer
    private lateinit var store: PendingStore

    @Before
    fun setUp() {
        dir = Files.createTempDirectory("pending").toFile()
        layer = PersonalLayer(File(dir, EditConst.personalFileName(site)), site)
        store = PendingStore(File(dir, "$site.sent.jsonl"))
    }

    @After
    fun tearDown() {
        dir.deleteRecursively()
    }

    private fun accept(b: JMap) {
        val p = ops.propose(base, emptyList(), layer.batches(), b, ctx)
        assertTrue("propose ${b["batch"]}: ${p.errors}", p.ok)
        layer.append(p.batch!!)
    }

    private fun marks(sent: List<SentProposal>, nowMs: Long): List<PendingMark> {
        val (eff, rep) = layer.fold(ops, base, ctx)
        return PendingMarks.of(ops, eff, layer.batches(), rep.applied, sent, nowMs)
    }

    @Test
    fun theMarkIsShownForThirtyDaysAndNotADayMore() {
        val p = SentProposal("p-1", "abc", sentMs = 1_000L)
        assertEquals(30 * day, EditConst.PENDING_SHOWN_MS)
        assertTrue(PendingRules.shown(p, 1_000L))
        assertTrue(PendingRules.shown(p, 1_000L + 30 * day))
        assertFalse(PendingRules.shown(p, 1_000L + 30 * day + 1))
    }

    @Test
    fun aSentProposalMarksTheLineOfItsLiftAndThePointOfItsPlace() {
        accept(batch("p-1", setOp("lift:a1", "colour" to "red"), setOp("place:alpenhaus", "name" to "Alpenhaus 2")))
        val got = marks(listOf(SentProposal("p-1", "abc", 0L)), day)
        assertEquals(listOf("lift:a1", "place:alpenhaus"), got.map { it.id })
        val lift = got[0]
        assertNull(lift.point)
        assertTrue("a lift is a line of two points at least", lift.lines.single().size >= 2)
        val place = got[1]
        assertTrue(place.lines.isEmpty())
        assertNotNull(place.point)
        assertEquals(place.point, place.tag)
        // a batch that was never sent (no signal at the accept) gets no mark: nothing waits for an approval
        assertEquals(emptyList<PendingMark>(), marks(emptyList(), day))
        assertEquals(emptyList<PendingMark>(), marks(listOf(SentProposal("p-other", "x", 0L)), day))
    }

    @Test
    fun aDeletedLiftIsMarkedWhereItWas() {
        accept(batch("p-1", linkedMapOf("op" to "delete", "id" to "lift:b10")))
        val got = marks(listOf(SentProposal("p-1", "abc", 0L)), 0L)
        assertEquals(listOf("lift:b10"), got.map { it.id })
        assertTrue(got[0].lines.isNotEmpty())
    }

    @Test
    fun afterThirtyDaysOrAnUndoTheMarkIsGone() {
        accept(batch("p-1", setOp("lift:a1", "colour" to "red")))
        val sent = listOf(SentProposal("p-1", "abc", 0L))
        assertEquals(1, marks(sent, 30 * day).size)
        assertEquals(0, marks(sent, 30 * day + 1).size)
        // undone: the change is off the user's map, so there is nothing to mark
        assertTrue(layer.undoLast(ops, base, ctx, "p-u1")!!.ok)
        assertEquals(0, marks(sent, day).size)
    }

    @Test
    fun aStateReportInTheBatchGetsNoMark() {
        accept(batch("p-1", setOp("lift:b3", "state" to "closed"), setOp("lift:a1", "colour" to "red")))
        val got = marks(listOf(SentProposal("p-1", "abc", 0L, skip = listOf("lift:B3"))), 0L)
        assertEquals(listOf("lift:a1"), got.map { it.id })
    }

    @Test
    fun theStoreKeepsOnlyWhatStillWaits() {
        assertEquals(emptyList<SentProposal>(), store.list())
        store.add(SentProposal("p-1", "aaa", 0L))
        store.add(SentProposal("p-2", "bbb", 10 * day, skip = listOf("lift:b3")))
        // a fresh reader sees the same (the file is all there is)
        assertEquals(
            listOf(SentProposal("p-1", "aaa", 0L), SentProposal("p-2", "bbb", 10 * day, listOf("lift:b3"))),
            PendingStore(store.file).list(),
        )
        // the same batch again replaces its line
        store.add(SentProposal("p-1", "ccc", day))
        assertEquals(listOf("p-2", "p-1"), store.list().map { it.batch })
        // 30 days after it was sent a proposal leaves the file
        assertEquals(listOf("p-2", "p-1"), store.live(31 * day).map { it.batch })
        assertEquals(listOf("p-2"), store.live(31 * day + 1).map { it.batch })
        assertEquals(listOf("p-2"), store.list().map { it.batch })
        // a decision (approved or rejected) takes it out; an unknown id changes nothing
        assertFalse(store.decided("nope"))
        assertFalse(store.decided(""))
        assertTrue(store.decided("bbb"))
        assertEquals(emptyList<SentProposal>(), store.list())
        assertFalse("an empty store leaves no file", store.file.exists())
    }

    @Test
    fun aBrokenLineOfTheStoreIsSkipped() {
        store.add(SentProposal("p-1", "aaa", 5L))
        store.file.appendText("not json\n[1]\n{\"batch\": \"\", \"t\": 1}\n{\"batch\": \"p-9\"}\n", Charsets.UTF_8)
        assertEquals(listOf(SentProposal("p-1", "aaa", 5L)), store.list())
    }

    @Test
    fun theTagOfALineStandsHalfWayAlongIt() {
        assertEquals(Pt(5.0, 0.0), PendingMarks.middle(listOf(Pt(0.0, 0.0), Pt(10.0, 0.0))))
        assertEquals(Pt(10.0, 5.0), PendingMarks.middle(listOf(Pt(0.0, 0.0), Pt(10.0, 0.0), Pt(10.0, 0.0), Pt(10.0, 20.0))))
        assertEquals(Pt(3.0, 4.0), PendingMarks.middle(listOf(Pt(3.0, 4.0), Pt(3.0, 4.0))))
    }
}
