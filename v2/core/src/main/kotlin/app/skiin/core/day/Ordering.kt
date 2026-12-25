package app.skiin.core.day

import app.skiin.core.Rules
import app.skiin.core.sitedoc.SiteDoc

/**
 * Stages 1 to 3 of the cleanup: one time order over restarts of the phone, the worse of two points at the
 * same moment taken out, and every position classed by what it is good for.
 */
internal object Ordering {
    /** All points of a recording, cleaned as far as stage 3 and sorted by [CleanPoint.t]. */
    fun order(raw: List<RawPoint>, site: SiteDoc): ArrayList<CleanPoint> {
        val out = ArrayList<CleanPoint>(raw.size)
        var boot = 0
        var prevEl = 0L
        var prevWall = Long.MIN_VALUE
        for (r in raw) {
            val p = CleanPoint(r)
            if (r.elapsedNs > 0) {
                if (prevEl > 0 && r.elapsedNs < prevEl) {
                    val back = (prevEl - r.elapsedNs) / 1_000_000 - (prevWall - r.timeMs)
                    if (back > Rules.DAY_RESTART_MS) boot++ else p.mark = Mark.OUT_OF_ORDER
                }
                if (p.mark == Mark.NONE) {
                    prevEl = r.elapsedNs; prevWall = r.timeMs
                }
            } else if (r.timeMs < prevWall && prevEl == 0L) p.mark = Mark.OUT_OF_ORDER
            else if (prevEl == 0L) prevWall = r.timeMs
            p.boot = boot
            out.add(p)
        }
        // inside one boot the time is the boot clock, shifted to the wall clock once for the whole boot
        var from = 0
        while (from < out.size) {
            var to = from
            while (to < out.size && out[to].boot == out[from].boot) to++
            val shifts = ArrayList<Long>()
            for (i in from until to) out[i].raw.let { if (it.elapsedNs > 0) shifts.add(it.timeMs - it.elapsedNs / 1_000_000) }
            if (shifts.isNotEmpty()) {
                shifts.sort()
                val shift = shifts[shifts.size / 2]
                for (i in from until to) out[i].raw.let { if (it.elapsedNs > 0) out[i].t = shift + it.elapsedNs / 1_000_000 }
            }
            from = to
        }
        out.sortWith(compareBy<CleanPoint> { it.t }.thenBy { it.raw.index })

        var last: CleanPoint? = null
        for (p in out) {
            val r = p.raw
            if (!r.hasPosition) continue
            p.e = site.east(r.lon); p.n = site.north(r.lat)
            p.accuracy = classOf(r)
            if (p.mark != Mark.NONE) continue
            val q = last
            if (q != null && p.t - q.t < Rules.DAY_DUPLICATE_MS && p.boot == q.boot) {
                // the one with the better reported accuracy stays
                if (acc(p) < acc(q)) {
                    q.mark = Mark.DUPLICATE; last = p
                } else p.mark = Mark.DUPLICATE
            } else last = p
        }
        return out
    }

    fun classOf(r: RawPoint): Accuracy {
        if (!r.hasPosition || r.mock) return Accuracy.UNUSABLE
        val measuredSpeed = !r.speed.isNaN()
        val satellites = r.provider == "gps"
        return when {
            r.hAcc.isNaN() -> if (measuredSpeed) Accuracy.DISPLAY_ONLY else Accuracy.UNUSABLE
            r.hAcc <= Rules.USABLE_ACCURACY_M -> if (satellites || measuredSpeed) Accuracy.USABLE else Accuracy.DISPLAY_ONLY
            r.hAcc <= Rules.DAY_DISPLAY_ACCURACY_M && measuredSpeed -> Accuracy.DISPLAY_ONLY
            else -> Accuracy.UNUSABLE
        }
    }

    private fun acc(p: CleanPoint): Float = if (p.raw.hAcc.isNaN()) Float.MAX_VALUE else p.raw.hAcc
}
