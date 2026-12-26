package app.skiin.core.sitedoc.ops.edit

import app.skiin.core.day.PartKind
import app.skiin.core.day.TrackPart
import app.skiin.core.sitedoc.ops.Pt
import kotlin.math.hypot

/**
 * Spec 10, rule 18 (and rule 21: a state report counts as an answer weighed by rule 18), from the measured parts of
 * the clean track in the last [EditConst.WEIGHT_WINDOW_MS] and where the phone is now ([me], a fresh usable fix or
 * null; MapScreen passes it only so):
 * - 2: skied the touched run or rode the touched lift, or passed within [EditConst.WEIGHT2_M] of its anchor (a run's
 *   entry, a lift's bottom station, a point object);
 * - 1: passed within [EditConst.WEIGHT1_M] of the object, or rode a lift whose top station is within
 *   [EditConst.WEIGHT1_M] of a touched run's entry (a lift leading to it);
 * - 0: none of these. A state report with 0 is not sent (rule 18 would not even ask this skier).
 * Estimated parts and gaps never count. The track stays on the phone: only the resulting number goes to the server.
 */
object EditWeight {
    /**
     * A touched object: [anchor] for weight 2, [line] (its run sections or lift line; may be empty) for the
     * [EditConst.WEIGHT1_M] check, [isRun] so a ridden lift can lead to it.
     */
    class Touched(val id: String, val anchor: Pt?, val line: List<List<Pt>> = emptyList(), val isRun: Boolean = false)

    /** [liftTop]: a lift id's top station, or null when unknown (then riding it leads nowhere). */
    fun of(touched: List<Touched>, me: Pt?, track: List<TrackPart>, nowMs: Long, liftTop: (String) -> Pt? = { null }): Int {
        if (touched.isEmpty()) return 0
        val anchors = touched.mapNotNull { it.anchor?.takeIf(::finite) }
        val ids = touched.map { it.id }.toSet()
        val from = nowMs - EditConst.WEIGHT_WINDOW_MS
        val points = ArrayList<Pt>()
        if (me != null && finite(me)) points.add(me)
        val ridden = LinkedHashSet<String>()
        for (p in track) {
            if (p.kind != PartKind.MEASURED || p.t.isEmpty() || p.endMs < from || p.startMs > nowMs) continue
            val n = minOf(p.t.size, p.e.size, p.n.size)
            for (i in 0 until n) {
                val t = p.t[i]
                if (t < from || t > nowMs) continue
                if (p.liftId != null) { if (p.liftId in ids) return 2; ridden.add(p.liftId) }
                val run = p.runIds.getOrNull(i)
                if (run != null && run in ids) return 2
                val pt = Pt(p.e[i], p.n[i])
                if (finite(pt)) points.add(pt)
            }
        }
        if (points.any { q -> anchors.any { near(it, q, EditConst.WEIGHT2_M) } }) return 2
        for (o in touched) {
            val a = o.anchor?.takeIf(::finite)
            if (points.any { q -> (a != null && near(a, q, EditConst.WEIGHT1_M)) || o.line.any { lineNear(it, q, EditConst.WEIGHT1_M) } }) return 1
            if (o.isRun && a != null && ridden.any { l -> liftTop(l)?.takeIf(::finite)?.let { near(it, a, EditConst.WEIGHT1_M) } == true }) return 1
        }
        return 0
    }

    private fun finite(p: Pt) = p.e.isFinite() && p.n.isFinite()

    private fun near(a: Pt, b: Pt, m: Double) = hypot(a.e - b.e, a.n - b.n) <= m

    /** Within [m] of the polyline [l] (a single point counts as one). */
    private fun lineNear(l: List<Pt>, q: Pt, m: Double): Boolean {
        if (l.isEmpty()) return false
        if (l.size == 1) return near(l[0], q, m)
        for (i in 0 until l.size - 1) if (segDist(l[i], l[i + 1], q) <= m) return true
        return false
    }

    private fun segDist(a: Pt, b: Pt, q: Pt): Double {
        val dx = b.e - a.e; val dy = b.n - a.n
        val len2 = dx * dx + dy * dy
        val t = if (len2 <= 0.0) 0.0 else (((q.e - a.e) * dx + (q.n - a.n) * dy) / len2).coerceIn(0.0, 1.0)
        return hypot(a.e + t * dx - q.e, a.n + t * dy - q.n)
    }
}

/** Spec 12 ("שלוש רמות של שינוי"), as v2/server/skiin/mapfacts.py (_split_reports/_without_report) splits a batch. */
object EditReport {
    private val STATES = setOf("open", "closed")

    /** The batch's state reports, as the server will see them, and whether nothing else is in it. */
    class Reports(
        /** Object id (the resolved one, lowercase) -> "open" | "closed". */
        val states: Map<String, String>,
        /** True when every op is a state report and nothing else: the server stores no proposal. */
        val pure: Boolean,
    )

    /**
     * A report is a `set` (any case) of state open/closed (any case) on a run or lift of the map. The object is the
     * one the phone resolved (`res[i].id`) else the op's id, lowercased; it must be a run, or a lift that is not
     * "removed", in [doc] (the doc before the batch), and not deleted or gone (the server's sitegeo.Geo). A `seg:`
     * piece, a place, or a lift's "removed" stay in the proposal.
     */
    fun of(batch: Map<String, Any?>?, doc: Map<String, Any?>): Reports {
        val ops = batch?.get("ops") as? List<*> ?: return Reports(emptyMap(), false)
        val res = batch["res"] as? List<*> ?: emptyList<Any?>()
        val objs = doc["objects"] as? Map<*, *> ?: emptyMap<Any?, Any?>()
        val states = LinkedHashMap<String, String>()
        var pure = ops.isNotEmpty()
        for ((i, op) in ops.withIndex()) {
            val o = op as? Map<*, *>
            val props = o?.let { flat(it["props"]) }
            val state = (props?.get("state") as? String)?.trim()?.lowercase()
            val id = ((res.getOrNull(i) as? Map<*, *>)?.get("id") as? String ?: o?.get("id") as? String)?.trim()?.lowercase()
            val target = id?.let { objs[it] as? Map<*, *> }
            val isReport = o != null && (o["op"] as? String)?.lowercase() == "set" && state in STATES && target != null &&
                isRunOrLift(target)
            if (isReport) states[id!!] = state!!
            if (!isReport || props!!.keys != setOf("state")) pure = false
        }
        return Reports(states, pure && states.isNotEmpty())
    }

    private fun isRunOrLift(o: Map<*, *>): Boolean {
        if (truthy(o["deleted"]) || truthy(o["gone"])) return false
        return when (o["kind"]) {
            "run" -> true
            "lift" -> ((o["props"] as? Map<*, *>)?.get("state") as? String) != "removed"
            else -> false
        }
    }

    private fun truthy(v: Any?) = v == true || (v is Number && v.toDouble() != 0.0) || (v is String && v.isNotEmpty())

    private fun flat(p: Any?): Map<String, Any?>? = when (p) {
        is List<*> -> p.mapNotNull { kv -> (kv as? Map<*, *>)?.let { m -> (m["k"] as? String)?.lowercase()?.let { it to m["v"] } } }.toMap()
        is Map<*, *> -> p.entries.associate { (it.key as? String ?: "").lowercase() to it.value }
        else -> null
    }
}
