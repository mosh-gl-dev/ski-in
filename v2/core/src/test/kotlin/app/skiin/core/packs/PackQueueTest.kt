package app.skiin.core.packs

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** The queue of spec 11 ("שתי הורדות לכל היותר", "ממתין ל-Wi-Fi", 3 failures) and resuming a cut file. */
class PackQueueTest {
    private val at = QueueItem(QueueItem.ofCountry("AT"), order = 1, cellular = false)
    private val fr = QueueItem(QueueItem.ofCountry("FR"), order = 2, cellular = true)
    private val it = QueueItem(QueueItem.ofCountry("IT"), order = 3, cellular = true)

    @Test
    fun atMostTwoRunInTheOrderTheyWerePressed() {
        val picked = PackQueue.pick(listOf(it, fr, at), PackNet.Wifi, 0, emptySet())
        assertEquals(listOf(at.target, fr.target), picked.map { it.target })
        assertEquals(listOf(fr.target), PackQueue.pick(listOf(it, fr, at), PackNet.Wifi, 0, setOf(at.target)).map { it.target })
        assertTrue(PackQueue.pick(listOf(it, fr, at), PackNet.Wifi, 0, setOf(at.target, fr.target)).isEmpty())
    }

    @Test
    fun aWifiOnlyDownloadWaitsOnMobileData() {
        assertEquals(QueueState.WaitingWifi, PackQueue.state(at, PackNet.Cellular, 0))
        assertEquals(QueueState.Ready, PackQueue.state(fr, PackNet.Cellular, 0))
        assertEquals(listOf(fr.target, it.target), PackQueue.pick(listOf(at, fr, it), PackNet.Cellular, 0, emptySet()).map { it.target })
    }

    @Test
    fun nothingRunsWithoutReceptionOrWhenPausedOrFailed() {
        assertEquals(QueueState.NoSignal, PackQueue.state(fr, PackNet.None, 0))
        assertTrue(PackQueue.pick(listOf(at, fr), PackNet.None, 0, emptySet()).isEmpty())
        assertEquals(QueueState.Paused, PackQueue.state(fr.copy(paused = true), PackNet.Wifi, 0))
        assertEquals(QueueState.Failed, PackQueue.state(fr.copy(fails = PackRules.MAX_FAILS), PackNet.Wifi, 0))
        assertEquals(QueueState.Backoff, PackQueue.state(fr.copy(fails = 1, retryAt = 100), PackNet.Wifi, 50))
        assertEquals(QueueState.Ready, PackQueue.state(fr.copy(fails = 1, retryAt = 100), PackNet.Wifi, 100))
    }

    @Test
    fun pressingAgainKeepsThePlaceAndClearsFailures() {
        val q = PackQueue.add(listOf(at.copy(fails = 3, paused = true), fr), at.copy(order = 9, cellular = true))
        assertEquals(2, q.size)
        val a = q.first { it.target == at.target }
        assertEquals(1L, a.order)
        assertTrue(a.cellular)
        assertEquals(0, a.fails)
        assertEquals(false, a.paused)
    }

    @Test
    fun theSavedFormRoundTripsAndDropsBadLines() {
        val items = listOf(at, fr.copy(paused = true, fails = 2, retryAt = 77, user = false), QueueItem(QueueItem.ofSite("aaaaaaaaaaa1"), 5, true))
        assertEquals(items, PackQueue.decode(PackQueue.encode(items)))
        assertTrue(PackQueue.decode("c:../x 1 0 0 0 1 0\ns:zz 1 0 0 0 1 0\nnonsense").isEmpty())
        assertTrue(PackQueue.decode(null).isEmpty())
    }

    @Test
    fun retriesWaitLongerEachTime() {
        assertEquals(PackRules.RETRY_FIRST_MS, PackQueue.retryDelay(1))
        assertEquals(PackRules.RETRY_FIRST_MS * 4, PackQueue.retryDelay(3))
    }

    @Test
    fun resumeAsksForTheRestOfTheSameFile() {
        val h = PackResume.headers(1000, "abc", null)
        assertEquals("bytes=1000-", h["Range"])
        assertEquals("\"abc\"", h["If-Range"])
        assertEquals("gzip", h["Accept-Encoding"])
        val fresh = PackResume.headers(0, "", "old")
        assertEquals("\"old\"", fresh["If-None-Match"])
        assertTrue("Range" !in fresh)
    }

    @Test
    fun answersBecomeSteps() {
        assertEquals(PackResume.Step.Append, PackResume.step(206, "bytes 1000-1999/2000", 1000))
        assertEquals(PackResume.Step.Fail, PackResume.step(206, "bytes 0-1999/2000", 1000))
        // the file changed since the first part: the whole new file, never a mixed one
        assertEquals(PackResume.Step.Restart, PackResume.step(200, null, 1000))
        assertEquals(PackResume.Step.Complete, PackResume.step(416, "bytes */2000", 2000))
        assertEquals(PackResume.Step.Fail, PackResume.step(416, "bytes */2000", 2500))
        assertEquals(PackResume.Step.Same, PackResume.step(304, null, 0))
        assertEquals(PackResume.Step.Fail, PackResume.step(500, null, 0))
        assertEquals(2000L, PackResume.total("bytes 1000-1999/2000"))
        assertEquals(-1L, PackResume.total(null))
    }
}
