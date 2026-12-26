package app.skiin.core.sitedoc.ops.edit

import app.skiin.core.day.PartKind
import app.skiin.core.day.TrackPart
import app.skiin.core.sitedoc.ops.Pt
import kotlin.math.hypot

/**
 * Spec 10, rule 18: a report weighs 2 when the skier was at the place in the last [EditConst.WEIGHT_WINDOW_MS]:
 * skied the touched run or rode the touched lift, or passed within [EditConst.WEIGHT2_M] of a touched object's
 * anchor (a run's entry, a lift's bottom station, a point object). Only measured parts of the clean track count;
 * estimated parts and gaps never do. Where the phone is now ([me]) counts as a measured point at [nowMs].
 *
 * The track stays on the phone: only the resulting 1 or 2 goes to the server.
 */
object EditWeight {
    class Touched(val id: String, val anchor: Pt?)

    fun of(touched: List<Touched>, me: Pt?, track: List<TrackPart>, nowMs: Long): Int {
        if (touched.isEmpty()) return 1
        val anchors = touched.mapNotNull { it.anchor?.takeIf { a -> a.e.isFinite() && a.n.isFinite() } }
        if (me != null && me.e.isFinite() && me.n.isFinite() && anchors.any { near(it, me.e, me.n) }) return 2
        val ids = touched.map { it.id }.toSet()
        val from = nowMs - EditConst.WEIGHT_WINDOW_MS
        for (p in track) {
            if (p.kind != PartKind.MEASURED || p.t.isEmpty() || p.endMs < from || p.startMs > nowMs) continue
            for (i in p.t.indices) {
                val t = p.t[i]
                if (t < from || t > nowMs) continue
                if (p.liftId != null && p.liftId in ids) return 2
                val run = p.runIds.getOrNull(i)
                if (run != null && run in ids) return 2
                val e = p.e[i]; val n = p.n[i]
                if (e.isFinite() && n.isFinite() && anchors.any { near(it, e, n) }) return 2
            }
        }
        return 1
    }

    private fun near(a: Pt, e: Double, n: Double) = hypot(a.e - e, a.n - n) <= EditConst.WEIGHT2_M
}
