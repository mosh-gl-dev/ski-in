package app.skiin.community

import app.skiin.core.planner.ItemKind
import app.skiin.core.sitedoc.ops.edit.PendingStore
import app.skiin.core.sitedoc.ops.edit.SentProposal
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files
import java.time.ZoneId

/**
 * My map proposals in "התרומות שלי" (spec 08; spec 11, "דבר אל המפה"): the server's list as read, when it is asked
 * for, the dashed marks that leave with a decision, and the one list of items and proposals.
 */
class MyProposalsTest {
    private val site = "3e67d6a45d39"

    // the shape of mapqueue.py `my_proposals`; the proposals are made up
    private val body = """{"proposals":[
        {"id":"00000000000000a5","site":"3e67d6a45d39","say":"השם של הרכבל הזה אלפא","created":1798500000000,"status":"review","decided":null,"reason":null},
        {"id":"00000000000000a4","site":"3e67d6a45d39","say":"יש כאן מסלול כחול","created":1798400000000,"status":"approved","decided":1798450000000,"reason":null},
        {"id":"00000000000000a3","site":"3e67d6a45d39","say":"המסלול הזה שחור","created":1798300000000,"status":"rejected","decided":1798350000000,"reason":"ראיות לא מספיקות"},
        {"id":"00000000000000a2","site":"3e67d6a45d39","say":"שני שינויים","created":1798200000000,"status":"partial","decided":1798250000000,"reason":"כפילות"},
        {"id":"00000000000000a1","site":"3e67d6a45d39","say":"x","created":1798100000000,"status":"withdrawn","decided":null,"reason":null},
        {"id":"../../etc","site":"3e67d6a45d39","say":"x","created":1,"status":"approved","decided":2,"reason":null},
        {"id":"00000000000000a0","site":"a/b","say":"x","created":1,"status":"approved","decided":2,"reason":null},
        "not a proposal"]}"""

    private fun prop(id: String, state: MyProposalState, reason: String = "", site: String = this.site) =
        MyProposal(id, site, "say", 1_000L, state, if (state == MyProposalState.REVIEW) null else 2_000L, reason)

    private fun item(id: String, state: MyItemState, date: String) =
        MyItemRow(MyItem(id, "s", ItemKind.TIP, "n", date, state, 0, 0, ""), "")

    private fun row(id: String, day: String) = MyProposalRow(prop(id, MyProposalState.REVIEW), "", day)

    @Test
    fun readsTheServersList() {
        val list = MyProposalsJson.proposals(body)
        // a state this version does not know is skipped, and so is an id that could not be a file name
        assertEquals(listOf("00000000000000a5", "00000000000000a4", "00000000000000a3", "00000000000000a2"), list.map { it.id })
        assertEquals(
            listOf(MyProposalState.REVIEW, MyProposalState.APPROVED, MyProposalState.REJECTED, MyProposalState.PARTIAL),
            list.map { it.state },
        )
        assertEquals("השם של הרכבל הזה אלפא", list[0].say)
        assertEquals(site, list[0].site)
        assertEquals(1798500000000L, list[0].createdMs)
        assertNull(list[0].decidedMs)
        assertEquals(1798450000000L, list[1].decidedMs)
        assertEquals("", list[1].reason)
        assertEquals("ראיות לא מספיקות", list[2].reason)
        assertEquals("כפילות", list[3].reason)
        assertEquals(emptyList<MyProposal>(), MyProposalsJson.proposals("""{"proposals":null}"""))
        assertEquals(emptyList<MyProposal>(), MyProposalsJson.proposals("[]"))
        assertEquals(emptyList<MyProposal>(), MyProposalsJson.proposals("not json"))
        // an older server answers the items' shape, or nothing of the kind
        assertEquals(emptyList<MyProposal>(), MyProposalsJson.proposals("""{"items":[]}"""))
    }

    /** A reason and a decision time belong to a decision only, whatever an answer carries. */
    @Test
    fun onlyADecidedProposalHasAReasonAndATime() {
        val list = MyProposalsJson.proposals(
            """{"proposals":[
            {"id":"a1","site":"s1","say":" hi ","created":5,"status":"review","decided":9,"reason":"x"},
            {"id":"a2","site":"s1","created":"7","status":"approved","decided":9,"reason":"x"},
            {"id":"a3","site":"s1","say":null,"status":"rejected","decided":null,"reason":null}]}""",
        )
        assertEquals(3, list.size)
        assertNull(list[0].decidedMs)
        assertEquals("", list[0].reason)
        assertEquals("hi", list[0].say)
        assertEquals("", list[1].reason)
        assertEquals("", list[1].say)
        assertEquals(0L, list[1].createdMs)
        assertEquals(9L, list[1].decidedMs)
        assertEquals("", list[2].reason)
        assertNull(list[2].decidedMs)
    }

    @Test
    fun theReasonIsShownForWhatWasRejected() {
        assertEquals("שגוי", MyProposalsRules.reasonShown(prop("a", MyProposalState.REJECTED, " שגוי ")))
        assertEquals("כפילות", MyProposalsRules.reasonShown(prop("a", MyProposalState.PARTIAL, "כפילות")))
        assertEquals("", MyProposalsRules.reasonShown(prop("a", MyProposalState.REJECTED)))
        assertEquals("", MyProposalsRules.reasonShown(prop("a", MyProposalState.APPROVED, "x")))
        assertEquals("", MyProposalsRules.reasonShown(prop("a", MyProposalState.REVIEW, "x")))
    }

    @Test
    fun theServerIsAskedOnceInTenMinutes() {
        val t = 1_000_000L
        val min = 60_000L
        assertEquals(10 * min, MyProposalsRules.REFRESH_MS)
        // never asked in this run of the app
        assertTrue(MyProposalsRules.due(0L, t, emptySet(), emptySet()))
        assertFalse(MyProposalsRules.due(t, t + 1, emptySet(), emptySet()))
        assertFalse(MyProposalsRules.due(t, t + 10 * min - 1, setOf("a"), setOf("a")))
        assertTrue(MyProposalsRules.due(t, t + 10 * min, setOf("a"), setOf("a")))
        // the clock of the phone went back
        assertTrue(MyProposalsRules.due(t, t - 1, emptySet(), emptySet()))
        // a proposal sent since the last answer is asked about at once; one that was already known is not
        assertTrue(MyProposalsRules.due(t, t + min, setOf("a"), setOf("a", "b")))
        assertFalse(MyProposalsRules.due(t, t + min, setOf("a", "b"), setOf("b")))
        assertFalse(MyProposalsRules.due(t, t + min, setOf("a", "b"), emptySet()))
    }

    /** Spec 11: "והסימון המקווקו נעלם": a decision of any kind takes the waiting proposal out of the site's file. */
    @Test
    fun aDecisionTakesTheMarkOffAndAReviewKeepsIt() {
        val dir = Files.createTempDirectory("myprops").toFile()
        try {
            fun store(s: String) = PendingStore(File(dir, "$s.sent.jsonl"))
            val other = "aaaaaaaaaaaa"
            store(site).add(SentProposal("b1", "p-review", 1L))
            store(site).add(SentProposal("b2", "p-approved", 2L))
            store(site).add(SentProposal("b3", "p-rejected", 3L))
            store(other).add(SentProposal("b4", "p-partial", 4L))
            store(other).add(SentProposal("b5", "p-unknown", 5L))
            val asked = ArrayList<String>()
            val list = listOf(
                prop("p-review", MyProposalState.REVIEW), prop("p-approved", MyProposalState.APPROVED),
                prop("p-rejected", MyProposalState.REJECTED), prop("p-partial", MyProposalState.PARTIAL, site = other),
                // decided long ago, on another phone: nothing waits for it here
                prop("p-old", MyProposalState.APPROVED),
            )
            val gone = MyProposalsRules.settle(list, drop = { s, p ->
                asked.add(p)
                store(s).decided(p)
            })
            assertEquals(3, gone)
            // a proposal in review is not even looked up
            assertEquals(listOf("p-approved", "p-rejected", "p-partial", "p-old"), asked)
            assertEquals(listOf("p-review"), store(site).list().map { it.proposal })
            // a proposal the answer does not name (older than its 90 days) keeps its mark until its own 30 days pass
            assertEquals(listOf("p-unknown"), store(other).list().map { it.proposal })
            // the same answer again changes nothing
            assertEquals(0, MyProposalsRules.settle(list, drop = { s, p -> store(s).decided(p) }))
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun theKeptCopyBelongsToOneAccount() {
        val body = """{"proposals":[{"id":"p1","site":"val-thorens","say":"x","created":5,"status":"review"}]}"""
        val text = MyProposalsCopy.write(1700000000000L, "acc-A", body)
        val mine = MyProposalsCopy.read(text, "acc-A")
        assertEquals(1700000000000L, mine?.first)
        assertEquals(body, mine?.second)
        assertEquals(1, MyProposalsJson.proposals(mine!!.second).size)
        // another account on this phone (a move in, or a new one after a move away) is not shown it
        assertNull(MyProposalsCopy.read(text, "acc-B"))
        assertNull(MyProposalsCopy.read(text, "acc-A2"))
        assertNull(MyProposalsCopy.read(text, "acc"))
        assertNull(MyProposalsCopy.read(text, ""))
        // a copy that does not say whose it is (the first line was the time alone) is nobody's
        assertNull(MyProposalsCopy.read("1700000000000\n$body", "acc-A"))
        assertNull(MyProposalsCopy.read("1700000000000 \n$body", ""))
        assertNull(MyProposalsCopy.read("soon acc-A\n$body", "acc-A"))
        assertNull(MyProposalsCopy.read(" acc-A\n$body", "acc-A"))
        assertNull(MyProposalsCopy.read("1700000000000 acc-A", "acc-A"))
        assertNull(MyProposalsCopy.read("", "acc-A"))
        // a body of several lines stays whole
        assertEquals("a\nb", MyProposalsCopy.read(MyProposalsCopy.write(7L, "acc-A", "a\nb"), "acc-A")?.second)
    }

    @Test
    fun anAnswerIsKeptOnlyWhileItsAccountIsThePhones() {
        assertTrue(MyProposalsRules.mine("acc-A", "acc-A"))
        // "מחק הכול" while the server was asked: no account any more
        assertFalse(MyProposalsRules.mine("acc-A", null))
        // a move in, or a new account made meanwhile
        assertFalse(MyProposalsRules.mine("acc-A", "acc-B"))
        assertFalse(MyProposalsRules.mine("", ""))
    }

    @Test
    fun theDayOfAProposal() {
        // 2026-12-27 23:30 UTC is already the 28th in Vienna
        val ms = 1798414200000L
        assertEquals("2026-12-27", MyProposalsRules.day(ms, ZoneId.of("UTC")))
        assertEquals("2026-12-28", MyProposalsRules.day(ms, ZoneId.of("Europe/Vienna")))
        assertEquals("28.12.2026", MyItemsRules.dateText(MyProposalsRules.day(ms, ZoneId.of("Europe/Vienna"))))
    }

    @Test
    fun itemsAndProposalsMakeOneListNewestFirst() {
        val items = listOf(
            item("q:1", MyItemState.QUEUED, ""),
            item("i3", MyItemState.REVIEW, "2026-12-27"),
            item("i2", MyItemState.APPROVED, ""),
            item("i1", MyItemState.REJECTED, "2026-12-20"),
        )
        val props = listOf(row("p4", "2026-12-28"), row("p3", "2026-12-27"), row("p2", "2026-12-22"), row("p1", "2026-12-01"))
        val all = MyProposalsRules.merge(items, props)
        // what waits to be sent stays on top; on the same day the proposal is first; an item without a day keeps its place
        assertEquals(listOf("q:1", "p:p4", "p:p3", "i3", "i2", "p:p2", "i1", "p:p1"), all.map { it.key })
        assertTrue(all[1] is MyRow.Proposal && all[3] is MyRow.Item)
        assertEquals(listOf("q:1", "i3", "i2", "i1"), MyProposalsRules.merge(items, emptyList()).map { it.key })
        assertEquals(listOf("p:p4", "p:p3", "p:p2", "p:p1"), MyProposalsRules.merge(emptyList(), props).map { it.key })
        assertEquals(emptyList<String>(), MyProposalsRules.merge(emptyList(), emptyList()).map { it.key })
        // the pages count both kinds: 15 items and 10 proposals are 25 rows
        val many = MyProposalsRules.merge(
            (1..15).map { item("i$it", MyItemState.APPROVED, "2026-12-10") }, (1..10).map { row("p$it", "2026-12-11") },
        )
        assertEquals(20, MyItemsRules.shown(many.size, pages = 1))
        assertTrue(MyItemsRules.more(many.size, pages = 1))
        assertEquals(many.size, many.map { it.key }.toSet().size)
    }
}
