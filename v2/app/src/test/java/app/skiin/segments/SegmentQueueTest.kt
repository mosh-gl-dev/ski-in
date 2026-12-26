package app.skiin.segments

import app.skiin.core.Rules
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files

class SegmentQueueTest {
    private fun dir(): File = Files.createTempDirectory("segq").toFile().also { it.deleteOnExit() }

    private val t0 = 1_797_300_000_000L

    @Test
    fun aSegmentGoesAtOnceAndOnce() {
        val q = SegmentQueue(dir())
        q.add("aaaaaaaaaaaaaaaa", "{\"id\":\"aaaaaaaaaaaaaaaa\"}", t0)
        val posted = ArrayList<String>()
        assertEquals(1, q.send(t0) { posted.add(it.body); SendResult.SENT })
        assertEquals(listOf("{\"id\":\"aaaaaaaaaaaaaaaa\"}"), posted)
        assertEquals(0, q.size)
        assertNull(q.nextDueMs())
    }

    @Test
    fun withoutAConnectionTheTriesFollowRuleNine() {
        val d = dir()
        var q = SegmentQueue(d)
        q.add("bbbbbbbbbbbbbbbb", "{}", t0)
        var now = t0
        val waits = ArrayList<Long>()
        repeat(8) {
            q.send(now) { SendResult.OFFLINE }
            val next = q.nextDueMs()!!
            waits.add((next - now) / 1000)
            // a try before it is due sends nothing
            var asked = false
            q.send(next - 1) { asked = true; SendResult.SENT }
            assertTrue(!asked)
            now = next
            // the queue lives in files: a new process sees the same state
            q = SegmentQueue(d)
        }
        assertEquals(listOf(30L, 60L, 120L, 240L, 480L, 900L, 900L, 900L), waits)
        // when the connection is back the same body, with the same id, goes
        assertEquals(1, q.send(now) { SendResult.SENT })
        assertEquals(0, q.size)
    }

    @Test
    fun withoutAConnectionTheWholeQueueWaitsOneTryNotOneTryPerSegment() {
        val q = SegmentQueue(dir())
        for (k in 0 until 5) q.add("a$k".padEnd(16, '0'), "{}", t0 + k)
        var asked = 0
        q.send(t0 + 10) { asked++; SendResult.OFFLINE }
        assertEquals(1, asked)
        // every segment waits the first wait of rule 9, and nothing is tried before it
        assertEquals(t0 + 10 + Rules.SEG_RETRY_FIRST_MS, q.nextDueMs())
        assertTrue(q.items().all { it.nextMs == t0 + 10 + Rules.SEG_RETRY_FIRST_MS })
        q.send(t0 + 10 + Rules.SEG_RETRY_FIRST_MS - 1) { asked++; SendResult.SENT }
        assertEquals(1, asked)
        // back on line: all of them go, oldest first
        val order = ArrayList<String>()
        assertEquals(5, q.send(t0 + 10 + Rules.SEG_RETRY_FIRST_MS) { order.add(it.id); SendResult.SENT })
        assertEquals((0 until 5).map { "a$it".padEnd(16, '0') }, order)
    }

    @Test
    fun afterFourteenDaysASegmentIsDroppedUnsent() {
        val q = SegmentQueue(dir())
        q.add("cccccccccccccccc", "{}", t0)
        q.add("dddddddddddddddd", "{}", t0 + 3_600_000L)
        var asked = 0
        q.send(t0 + Rules.SEG_MAX_AGE_MS) { asked++; SendResult.SENT }
        assertEquals("only the younger one is sent", 1, asked)
        assertEquals(0, q.size)
    }

    @Test
    fun aFullDayWaitsAndARefusalIsDropped() {
        val q = SegmentQueue(dir())
        q.add("eeeeeeeeeeeeeeee", "{\"n\":1}", t0)
        q.add("ffffffffffffffff", "{\"n\":2}", t0 + 1)
        q.add("0000000000000000", "{\"n\":3}", t0 + 2)
        // the first is refused for good, the second finds the day full: the third is not even tried
        val asked = ArrayList<String>()
        q.send(t0 + 2) { asked.add(it.id); if (it.id == "eeeeeeeeeeeeeeee") SendResult.REFUSED else SendResult.QUOTA }
        assertEquals(listOf("eeeeeeeeeeeeeeee", "ffffffffffffffff"), asked)
        assertEquals(listOf("ffffffffffffffff", "0000000000000000"), q.items().map { it.id })
        // the whole queue waits with it: the third is not tried a second later on its own
        assertEquals(t0 + 2 + Rules.SEG_QUOTA_WAIT_MS, q.nextDueMs())
        assertEquals(listOf(t0 + 2 + Rules.SEG_QUOTA_WAIT_MS, t0 + 2 + Rules.SEG_QUOTA_WAIT_MS), q.items().map { it.nextMs })
        // the oldest goes first once its wait is over
        val order = ArrayList<String>()
        q.send(t0 + 2 + Rules.SEG_QUOTA_WAIT_MS) { order.add(it.id); SendResult.SENT }
        assertEquals(listOf("ffffffffffffffff", "0000000000000000"), order)
    }

    @Test
    fun aDamagedFileIsDroppedAndClearEmptiesTheQueue() {
        val d = dir()
        val q = SegmentQueue(d)
        q.add("1111111111111111", "{}", t0)
        File(d, "2222222222222222.seg").writeText("nonsense")
        assertEquals(listOf("1111111111111111"), q.items().map { it.id })
        assertEquals(1, q.size)
        q.clear()
        assertEquals(0, q.size)
    }
}
