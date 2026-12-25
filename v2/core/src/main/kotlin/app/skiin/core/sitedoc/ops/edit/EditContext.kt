package app.skiin.core.sitedoc.ops.edit

import app.skiin.core.sitedoc.ops.DocCtx
import app.skiin.core.sitedoc.ops.DocHeights
import app.skiin.core.sitedoc.ops.DocJson
import app.skiin.core.sitedoc.ops.DocOps
import app.skiin.core.sitedoc.ops.JMap
import app.skiin.core.sitedoc.ops.Pt
import kotlin.math.hypot

/**
 * What the screen knows at the moment of a request, in site metres only (there is no lat/lon field on purpose:
 * GPS never leaves the phone, only site metres and ids).
 *
 * [focus] is the point the user means ("this / here"): the map's centre mark or a long press. It is sent as both
 * `finger` and `center` of the fixture tools/ai/context.py takes ({heading_deg, span_m, center, finger, me, selected,
 * riding, visible, profile}); the harness computes the rest (finger candidates, visible ids, focus point, recent
 * turns) from it and the doc. [me] is this phone's position already converted to site metres.
 *
 * The phone also validates the answer itself, so [docCtx] builds the same ops context context.build gives the
 * harness: span, heading, finger, me, finger candidates (ranked as context.candidates) and the focus point of the
 * last turn.
 */
data class EditContext(
    val focus: Pt? = null,
    val me: Pt? = null,
    val spanM: Double = EditConst.SPAN_M_DEFAULT,
    val headingDeg: Double = 0.0,
    val selected: String? = null,
    val riding: String? = null,
    /** Ids on screen, nearest first; null lets the harness compute them from [focus] and [spanM]. */
    val visible: List<String>? = null,
) {
    /** The `context` object of POST /edit. Points are whole metres (half up, as ops.rnd). */
    fun requestJson(): JMap {
        val m = linkedMapOf<String, Any?>("heading_deg" to whole(headingDeg), "span_m" to whole(spanM))
        focus?.let { m["center"] = pt(it); m["finger"] = pt(it) }
        me?.let { m["me"] = pt(it) }
        selected?.let { m["selected"] = it }
        riding?.let { m["riding"] = it }
        visible?.let { m["visible"] = ArrayList<Any?>(it) }
        m["profile"] = EditConst.PROFILE
        return m
    }

    /**
     * The ops context for validating an answer on [effective] (the doc of this turn: base + personal layer),
     * as context.build makes it. [lastFocus] = the focus ids of the last turn when it applied (else empty).
     */
    fun docCtx(ops: DocOps, effective: Map<String, Any?>, heights: DocHeights?, lastFocus: List<String>): DocCtx =
        docCtxAt(ops, effective, heights, focusPoint(ops, effective, heights, lastFocus))

    /** As [docCtx], with the focus point given (the one the request carried, so both sides use one value). */
    fun docCtxAt(ops: DocOps, effective: Map<String, Any?>, heights: DocHeights?, focusPoint: Pt?): DocCtx {
        val finger = focus?.let { Pt(DocOps.rnd(it.e).toDouble(), DocOps.rnd(it.n).toDouble()) }
        val meW = me?.let { Pt(DocOps.rnd(it.e).toDouble(), DocOps.rnd(it.n).toDouble()) }
        return DocCtx(
            spanM = whole(spanM).toDouble(), headingDeg = whole(headingDeg).toDouble(),
            finger = finger, me = meW, focusPoint = focusPoint,
            fingerCandidates = finger?.let { candidates(ops, effective, heights, it) } ?: emptyList(),
            profile = EditConst.PROFILE, heights = heights,
        )
    }

    /**
     * The same context with every value usable: a point that is NaN, infinite or absurdly far ([EditConst.COORD_MAX_M])
     * is unknown (null), a span that is not a positive finite number is the default, a heading that is not finite
     * is 0. A screen with no GPS fix yet or a camera at an odd zoom then still gets an answer, never an exception.
     */
    fun finite(): EditContext {
        fun ok(p: Pt?) = p?.takeIf { it.e.isFinite() && it.n.isFinite() && kotlin.math.abs(it.e) <= EditConst.COORD_MAX_M &&
            kotlin.math.abs(it.n) <= EditConst.COORD_MAX_M }
        val sp = spanM.takeIf { it.isFinite() && it > 0.0 && it <= EditConst.COORD_MAX_M } ?: EditConst.SPAN_M_DEFAULT
        val hd = headingDeg.takeIf { it.isFinite() && kotlin.math.abs(it) <= 1e6 } ?: 0.0
        val f = ok(focus)
        val m = ok(me)
        return if (f === focus && m === me && sp == spanM && hd == headingDeg) this else copy(focus = f, me = m, spanM = sp, headingDeg = hd)
    }

    companion object {
        private fun whole(v: Double): Long = DocOps.rnd(v)
        private fun pt(p: Pt): MutableList<Any?> = arrayListOf(DocOps.rnd(p.e), DocOps.rnd(p.n))

        @Suppress("UNCHECKED_CAST")
        private fun objs(doc: Map<String, Any?>): Map<String, JMap> = (doc["objects"] as? Map<String, JMap>) ?: emptyMap()

        private fun alive(o: Map<String, Any?>) = !DocJson.truthy(o["deleted"]) && !DocJson.truthy(o["gone"])

        /**
         * context.candidates: alive objects of the candidate kinds within 80 m of p, sorted by (round(d), id), the
         * first 6 plus up to 4 more lifts. round() is Python's (half to even).
         */
        fun candidates(ops: DocOps, doc: Map<String, Any?>, heights: DocHeights?, p: Pt): List<String> {
            val out = ArrayList<Pair<Long, String>>()
            for ((oid, o) in objs(doc)) {
                if (o["kind"] !in EditConst.CAND_KINDS || !alive(o)) continue
                val d = try { distance(ops, o, heights, p) } catch (_: Exception) { null } ?: continue
                if (d <= EditConst.CAND_LINE_M) out.add(Math.rint(d).toLong() to oid)
            }
            val cmp = compareBy<Pair<Long, String>>({ it.first }, { it.second })
            out.sortWith(cmp)
            val keep = ArrayList(out.take(EditConst.CAND_MAX))
            keep += out.drop(EditConst.CAND_MAX).filter { it.second.startsWith("lift:") }.take(EditConst.CAND_EXTRA_LIFTS)
            keep.sortWith(cmp)
            return keep.map { it.second }
        }

        private fun distance(ops: DocOps, o: Map<String, Any?>, h: DocHeights?, p: Pt): Double? {
            if (o["kind"] in ops.rules.pointKinds) {
                val at = o["at"] as List<*>
                return hypot(DocOps.pyFloatOf(at[0]) - p.e, DocOps.pyFloatOf(at[1]) - p.n)
            }
            val polys = if (o["kind"] == "lift") listOf(ops.liftOriented(o, h)) else ops.runPolys(o)
            var best: Double? = null
            for (poly in polys) {
                if (poly.isEmpty()) continue
                val q = ops.nearestOn(poly, p)
                val d = hypot(q.e - p.e, q.n - p.n)
                if (best == null || d < best) best = d
            }
            return best
        }

        /** context.build focus_point: the point of the first alive focus id of the last turn, whole metres. */
        fun focusPoint(ops: DocOps, doc: Map<String, Any?>, heights: DocHeights?, focus: List<String>): Pt? {
            val all = objs(doc)
            for (f in focus) {
                val o = all[f] ?: continue
                if (!alive(o)) continue
                val q = try { ops.objPoint(o, heights) } catch (_: Exception) { return null }
                return Pt(DocOps.rnd(q.e).toDouble(), DocOps.rnd(q.n).toDouble())
            }
            return null
        }
    }
}
