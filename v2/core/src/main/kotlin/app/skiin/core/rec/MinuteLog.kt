package app.skiin.core.rec

import app.skiin.core.Rules

/** What one minute of recording gave. This is the number the recording is judged by. */
data class MinuteRow(
    val startMs: Long,
    val points: Int,
    val usable: Int,
    val baro: Int,
    /** How many of the minute's twelve 5-second windows hold a usable position. */
    val windows: Int,
    /** Seconds of this minute with the screen off / in deep doze, as far as the service saw. */
    val screenOffSec: Int,
    val dozeSec: Int,
    val powerSave: Boolean,
) {
    val windowsTotal: Int get() = (60_000L / Rules.TARGET_WINDOW_MS).toInt()
    val onTarget: Boolean get() = windows >= Math.ceil(windowsTotal * Rules.TARGET_WINDOW_SHARE).toInt()
}

/**
 * Collects per-minute quality rows while recording. Not thread-safe: call from one thread.
 * Keeps the last [keep] minutes.
 */
class MinuteLog(private val keep: Int = 240) {
    private val rows = ArrayDeque<MinuteRow>()
    private var start = -1L
    private var points = 0
    private var usable = 0
    private var baro = 0
    private var windowBits = 0
    private var screenOffSec = 0
    private var dozeSec = 0
    private var powerSave = false

    fun onFix(f: Fix) {
        roll(f.timeMs)
        points++
        if (f.usable) {
            usable++
            windowBits = windowBits or (1 shl ((f.timeMs - start) / Rules.TARGET_WINDOW_MS).toInt())
        }
    }

    fun onBaro(timeMs: Long) {
        roll(timeMs)
        baro++
    }

    /** Called about once a second with the state of the phone at that moment. */
    fun onSecond(timeMs: Long, screenOff: Boolean, doze: Boolean, powerSaveOn: Boolean) {
        roll(timeMs)
        if (screenOff) screenOffSec++
        if (doze) dozeSec++
        if (powerSaveOn) powerSave = true
    }

    /** Finished minutes, newest first, then the running one on top. */
    fun snapshot(): List<MinuteRow> {
        val out = ArrayList<MinuteRow>(rows.size + 1)
        if (start >= 0) out.add(current())
        for (i in rows.indices.reversed()) out.add(rows[i])
        return out
    }

    private fun current() = MinuteRow(
        start, points, usable, baro, Integer.bitCount(windowBits),
        screenOffSec.coerceAtMost(60), dozeSec.coerceAtMost(60), powerSave,
    )

    private fun roll(timeMs: Long) {
        val m = timeMs - Math.floorMod(timeMs, 60_000L)
        if (m == start) return
        if (start >= 0) {
            rows.addLast(current())
            while (rows.size > keep) rows.removeFirst()
        }
        start = m
        points = 0; usable = 0; baro = 0; windowBits = 0; screenOffSec = 0; dozeSec = 0; powerSave = false
    }
}
