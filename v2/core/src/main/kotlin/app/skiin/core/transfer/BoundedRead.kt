package app.skiin.core.transfer

import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

/** How a read that was given a time limit ended ([BoundedRead]). */
sealed interface ReadEnd<out T> {
    class Done<T>(val value: T) : ReadEnd<T>
    /** The read itself threw: the file is not there, may not be read, or is no export. */
    class Failed(val error: Throwable) : ReadEnd<Nothing>
    /** The user asked to stop before the read ended. */
    object Stopped : ReadEnd<Nothing>
    /** The other side did not answer in time. */
    object TimedOut : ReadEnd<Nothing>
}

/**
 * A read whose other end is not ours: a file opened from another app is served by that app, and a call into it that
 * never answers cannot be interrupted. So the read runs on a thread of its own and the caller only waits for it, for
 * a limited time and only until the user says stop; a read that is given up is left to end by itself and what it
 * brings then is thrown away. Not in the spec. Plain threads, so a test can hold it.
 */
object BoundedRead {
    /** How often the waiting side looks at [run]'s stopped. */
    const val POLL_MS = 100L

    /**
     * Runs [read] and waits for it at most [timeoutMs], looking at [stopped] meanwhile. [giveUp] is called once when
     * the wait ends before the read did, so the caller can cancel or close what the read is blocked on; whatever it
     * throws is ignored. Blocking: call off the main thread.
     */
    fun <T> run(timeoutMs: Long, stopped: () -> Boolean, giveUp: () -> Unit, read: () -> T): ReadEnd<T> {
        val done = CountDownLatch(1)
        val box = AtomicReference<ReadEnd<T>?>(null)
        val worker = Thread({
            val end: ReadEnd<T> = try { ReadEnd.Done(read()) } catch (t: Throwable) { ReadEnd.Failed(t) }
            box.set(end)
            done.countDown()
        }, "skiin-bounded-read")
        // a read that never returns must not keep the process alive
        worker.isDaemon = true
        worker.start()
        val until = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(timeoutMs)
        while (true) {
            val left = until - System.nanoTime()
            val wait = minOf(TimeUnit.MILLISECONDS.toNanos(POLL_MS), maxOf(left, 0L))
            if (done.await(wait, TimeUnit.NANOSECONDS)) return box.get() ?: ReadEnd.TimedOut
            val end: ReadEnd<T> = when {
                stopped() -> ReadEnd.Stopped
                left <= 0L -> ReadEnd.TimedOut
                else -> continue
            }
            try { giveUp() } catch (_: Throwable) { }
            return end
        }
    }
}
