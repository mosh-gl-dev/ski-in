package app.skiin.core.transfer

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

/**
 * A file opened from another app is read through that app; one that never answers must not hold the transfer flows
 * for the life of the process. The "provider" here is a latch that is only opened when the test ends.
 */
class BoundedReadTest {
    @Test
    fun aReadThatAnswersGivesItsValue() {
        val gaveUp = AtomicInteger(0)
        val end = BoundedRead.run(timeoutMs = 5_000, stopped = { false }, giveUp = { gaveUp.incrementAndGet() }) { "manifest" }
        assertTrue(end is ReadEnd.Done<*>)
        assertEquals("manifest", (end as ReadEnd.Done<String>).value)
        assertEquals(0, gaveUp.get())
    }

    @Test
    fun aReadThatThrowsSaysWhy() {
        val why = IOException("no such file")
        val end = BoundedRead.run<String>(timeoutMs = 5_000, stopped = { false }, giveUp = {}) { throw why }
        assertTrue(end is ReadEnd.Failed)
        assertSame(why, (end as ReadEnd.Failed).error)
    }

    @Test
    fun aProviderThatNeverAnswersIsGivenUpAfterTheTimeout() {
        val never = CountDownLatch(1)
        val gaveUp = AtomicInteger(0)
        val began = System.nanoTime()
        try {
            val end = BoundedRead.run(timeoutMs = 300, stopped = { false }, giveUp = { gaveUp.incrementAndGet() }) {
                never.await()
                "late"
            }
            val tookMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - began)
            assertSame(ReadEnd.TimedOut, end)
            assertEquals(1, gaveUp.get())
            assertTrue("gave up too early: $tookMs ms", tookMs >= 250)
            assertTrue("waited far past the limit: $tookMs ms", tookMs < 5_000)
        } finally {
            never.countDown()
        }
    }

    @Test
    fun stopEndsTheWaitLongBeforeTheTimeout() {
        val never = CountDownLatch(1)
        val stop = AtomicBoolean(false)
        val gaveUp = AtomicInteger(0)
        val began = System.nanoTime()
        try {
            // "עצור" is pressed a moment after the read began
            Thread {
                Thread.sleep(200)
                stop.set(true)
            }.start()
            val end = BoundedRead.run(timeoutMs = 60_000, stopped = { stop.get() }, giveUp = { gaveUp.incrementAndGet() }) {
                never.await()
                "late"
            }
            val tookMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - began)
            assertSame(ReadEnd.Stopped, end)
            assertEquals(1, gaveUp.get())
            assertTrue("stop was not heard: $tookMs ms", tookMs < 10_000)
        } finally {
            never.countDown()
        }
    }

    @Test
    fun whatAGivenUpReadBringsLaterIsThrownAway() {
        val hold = CountDownLatch(1)
        val ended = CountDownLatch(1)
        val end = BoundedRead.run(timeoutMs = 200, stopped = { false }, giveUp = { throw IllegalStateException("closing failed") }) {
            try {
                hold.await()
                "late"
            } finally {
                ended.countDown()
            }
        }
        // a failure of the give-up itself does not come out either
        assertSame(ReadEnd.TimedOut, end)
        assertFalse(end is ReadEnd.Done<*>)
        // the read is left to end by itself, and does once its other side lets go
        hold.countDown()
        assertTrue(ended.await(5, TimeUnit.SECONDS))
    }
}
