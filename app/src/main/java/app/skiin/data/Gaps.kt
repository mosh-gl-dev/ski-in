package app.skiin.data

import android.content.Context
import java.util.Calendar

/** Helpers that turn fix timestamps into "holes in the recording". */
object Gaps {

    const val DEFAULT_MIN_GAP_MS = 2 * 60 * 1000L

    /**
     * @param timesAsc fix times in ascending order
     * @param minGapMs report only holes longer than this
     * @param windowStartMs if > 0 and the first fix is later than this by more than minGapMs, a leading gap is reported
     * @param windowEndMs if > 0 and the last fix is older than this by more than minGapMs, a trailing gap is reported
     * @param sparseAware far from any ski resort only one fix a minute is requested (logic.Zone.FAR); a
     *        single late or missing fix there is not a hole in the recording. With this flag a hole
     *        after fixes that came about a minute apart counts only when it is longer than 2.5 of
     *        those intervals (at most [SPARSE_MAX_GAP_MS]); dense recordings are judged as before.
     */
    @JvmStatic
    @JvmOverloads
    fun compute(
        timesAsc: List<Long>,
        minGapMs: Long = DEFAULT_MIN_GAP_MS,
        windowStartMs: Long = 0L,
        windowEndMs: Long = 0L,
        sparseAware: Boolean = false,
    ): List<Gap> {
        val out = ArrayList<Gap>()
        if (timesAsc.isEmpty()) {
            if (windowStartMs > 0 && windowEndMs - windowStartMs > minGapMs) out.add(Gap(windowStartMs, windowEndMs))
            return out
        }
        var prev = timesAsc[0]
        if (windowStartMs > 0 && prev - windowStartMs > minGapMs) out.add(Gap(windowStartMs, prev))
        // the interval the fixes just before were arriving at (capped: a hole never widens the next limit)
        var typical = 0L
        for (i in 1 until timesAsc.size) {
            val t = timesAsc[i]
            val d = t - prev
            if (d > limitFor(minGapMs, typical, sparseAware)) out.add(Gap(prev, t)) else if (d > 0) typical = minOf(d, SPARSE_TYPICAL_MAX_MS)
            prev = t
        }
        if (windowEndMs > 0 && windowEndMs - prev > limitFor(minGapMs, typical, sparseAware)) out.add(Gap(prev, windowEndMs))
        return out
    }

    private fun limitFor(minGapMs: Long, typicalMs: Long, sparseAware: Boolean): Long {
        if (!sparseAware || typicalMs < SPARSE_FROM_MS) return minGapMs
        return maxOf(minGapMs, minOf(typicalMs * 5 / 2, SPARSE_MAX_GAP_MS))
    }

    /** Fixes arriving at least this far apart are the sparse heartbeat. */
    const val SPARSE_FROM_MS = 45_000L
    private const val SPARSE_TYPICAL_MAX_MS = 75_000L
    const val SPARSE_MAX_GAP_MS = 5 * 60 * 1000L

    /**
     * Gaps longer than [minGapMs] between consecutive fixes of THIS device during the last
     * [windowMs] (default 24 h). Only holes BETWEEN fixes plus the trailing hole up to now are
     * reported (no leading gap, so a fresh install does not show a 24 h gap). Blocking: call off the main thread.
     */
    @JvmStatic
    @JvmOverloads
    fun recentForThisDevice(
        context: Context,
        windowMs: Long = 24 * 60 * 60 * 1000L,
        minGapMs: Long = DEFAULT_MIN_GAP_MS,
    ): List<Gap> {
        val now = System.currentTimeMillis()
        val times = AppDatabase.get(context).points()
            .timesSince(DeviceIdentity.deviceId(context), now - windowMs)
        if (times.isEmpty()) return emptyList()
        return compute(times, minGapMs, 0L, now, sparseAware = true)
    }

    /** Local midnight of today as UTC epoch ms (for "points today"). */
    @JvmStatic
    fun startOfTodayMs(): Long {
        val c = Calendar.getInstance()
        c.set(Calendar.HOUR_OF_DAY, 0)
        c.set(Calendar.MINUTE, 0)
        c.set(Calendar.SECOND, 0)
        c.set(Calendar.MILLISECOND, 0)
        return c.timeInMillis
    }
}
