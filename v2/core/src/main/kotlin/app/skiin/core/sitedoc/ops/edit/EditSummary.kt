package app.skiin.core.sitedoc.ops.edit

import app.skiin.core.sitedoc.ops.DocJson
import app.skiin.core.sitedoc.ops.DocOps
import app.skiin.core.sitedoc.ops.JMap
import kotlin.math.atan2
import kotlin.math.hypot

/**
 * A short Hebrew account of what a proposal changes, from the documents before and after (not from the ops): one
 * line per changed object, named as the brief names it (`B3 Idjochbahn`), e.g. "B3 Idjochbahn תיסגר".
 * Objects come in the order the batch touched them, then any other changed id in diff order.
 */
object EditSummary {

    /** The name an object is spoken of with: ref + name (as tools/ai/brief.py label), else the Hebrew name, else a noun. */
    fun label(o: Map<String, Any?>?, id: String): String {
        if (o == null) return id
        val kind = o["kind"] as? String
        val ref = (o["ref"] as? String)?.takeIf { it.isNotBlank() }
        val name = (o["name"] as? String)?.takeIf { it.isNotBlank() }
        val he = (o["he"] as? String)?.takeIf { it.isNotBlank() }
        val s = listOfNotNull(ref, name).joinToString(" ")
        if (s.isNotEmpty()) return if (kind == "run" && name == null) "מסלול $s" else s
        if (he != null) return he
        val pk = (props(o)["place_kind"] as? String)?.let { EditTexts.PLACE_KIND[it] }
        return pk ?: EditTexts.KIND_NOUN[kind] ?: id
    }

    @Suppress("UNCHECKED_CAST")
    private fun props(o: Map<String, Any?>): Map<String, Any?> = (o["props"] as? Map<String, Any?>) ?: emptyMap()

    @Suppress("UNCHECKED_CAST")
    private fun objs(doc: Map<String, Any?>): Map<String, JMap> = (doc["objects"] as? Map<String, JMap>) ?: emptyMap()

    private fun alive(o: Map<String, Any?>?) = o != null && !DocJson.truthy(o["deleted"]) && !DocJson.truthy(o["gone"])

    /** Ids in the order the batch's ops resolved them (res id / u), without repeats. */
    fun touched(batch: Map<String, Any?>?): List<String> {
        val out = LinkedHashSet<String>()
        for (r in (batch?.get("res") as? List<*>) ?: emptyList<Any?>()) {
            val m = r as? Map<*, *> ?: continue
            (m["id"] as? String)?.let { out.add(it) }
            (m["u"] as? String)?.let { out.add(it) }
        }
        return out.toList()
    }

    /** One Hebrew line per change. [diff] = DocOps.diff(prev, effective). */
    fun lines(ops: DocOps, prev: Map<String, Any?>, effective: Map<String, Any?>, diff: Map<String, List<String>>, batch: Map<String, Any?>?): List<String> {
        val po = objs(prev)
        val eo = objs(effective)
        val ids = LinkedHashSet<String>()
        val changed = diff.filterKeys { it != "TERRAIN" }.values.flatten().toSet()
        for (id in touched(batch)) if (id in changed) ids.add(id)
        for (c in DocOps.CLASSES) for (id in diff[c] ?: emptyList()) if (c != "TERRAIN") ids.add(id)
        val out = ArrayList<String>()
        for (id in ids) out += objectLines(ops, id, po[id], eo[id], effective)
        if (!diff["TERRAIN"].isNullOrEmpty()) out.add(EditTexts.TERRAIN)
        return out
    }

    private fun objectLines(ops: DocOps, id: String, a: Map<String, Any?>?, b: Map<String, Any?>?, eff: Map<String, Any?>): List<String> {
        val kind = (a ?: b ?: return emptyList())["kind"] as? String
        val f = EditTexts.feminine(kind)
        val label = label(a ?: b, id)
        val aa = alive(a)
        val bb = alive(b)
        if (a == null) return if (bb) listOf(EditTexts.added(newWhat(b!!), nearName(ops, b, eff, id))) else emptyList()
        if (b == null) return if (aa) listOf(EditTexts.goneNew(label)) else emptyList()
        if (aa && !bb) return listOf(if (id.startsWith("u:")) EditTexts.goneNew(label) else EditTexts.deleted(label, f))
        if (!aa && bb) return listOf(EditTexts.restored(label, f))
        if (!aa) return emptyList()
        val out = ArrayList<String>()
        val fa = ops.flatProps(a)
        val fb = ops.flatProps(b)
        var name = label
        if (!DocJson.eq(fa["name"], fb["name"]) && fb["name"] is String) {
            out.add(EditTexts.renamed(label, f, fb["name"] as String))
            name = label(b, id)
        }
        for (k in (fa.keys + fb.keys).distinct()) {
            if (k == "name" || DocJson.eq(fa[k], fb[k])) continue
            val v = fb[k]
            out.add(
                when {
                    k == "state" -> when (v) {
                        "closed" -> EditTexts.closes(name, f)
                        "open" -> EditTexts.opens(name, f)
                        "removed" -> EditTexts.removed(name, f)
                        else -> EditTexts.prop(name, k, v)
                    }
                    k == "colour" || k == "station.colour" -> EditTexts.colour(name, colourName(ops, v))
                    k == "seats" -> EditTexts.seats(name, v)
                    k == "grade" || k.startsWith("grade@") -> EditTexts.grade(name, v.toString())
                    k == "lift_kind" -> EditTexts.liftKind(name, v.toString())
                    k == "he" -> EditTexts.heName(name, v.toString())
                    k == "ref" -> EditTexts.ref(name, v.toString())
                    k == "text" -> EditTexts.text(name, v.toString())
                    k == "place_kind" -> EditTexts.prop(name, "סוג", EditTexts.PLACE_KIND[v] ?: v)
                    else -> EditTexts.prop(name, k, v)
                },
            )
        }
        val pa = a["at"] as? List<*>
        val pb = b["at"] as? List<*>
        if (pa != null && pb != null && !DocJson.eq(pa, pb)) {
            val de = DocOps.pyFloatOf(pb[0]) - DocOps.pyFloatOf(pa[0])
            val dn = DocOps.pyFloatOf(pb[1]) - DocOps.pyFloatOf(pa[1])
            out.add(EditTexts.moved(name, f, DocOps.rnd(hypot(de, dn)), compass(de, dn)))
        } else if (DocJson.canonical(listOf(a["sections"], a["segs"], a["line"])) != DocJson.canonical(listOf(b["sections"], b["segs"], b["line"]))) {
            out.add(EditTexts.reshaped(name))
        }
        return out
    }

    private fun newWhat(o: Map<String, Any?>): String {
        val p = props(o)
        val noun = (p["place_kind"] as? String)?.let { EditTexts.PLACE_KIND[it] } ?: EditTexts.KIND_NOUN[o["kind"]] ?: "?"
        val name = (o["name"] as? String)?.takeIf { it.isNotBlank() } ?: (o["he"] as? String)?.takeIf { it.isNotBlank() }
        val text = (o["text"] as? String)?.takeIf { it.isNotBlank() }
        return when {
            name != null -> "$noun \"$name\""
            text != null -> "$noun \"$text\""
            else -> noun
        }
    }

    /** The nearest named lift or place within 250 m of a new point object (brief.py NEAR_M), for "ליד ...". */
    private fun nearName(ops: DocOps, o: Map<String, Any?>, eff: Map<String, Any?>, self: String): String? {
        val at = o["at"] as? List<*> ?: return null
        val p = app.skiin.core.sitedoc.ops.Pt(DocOps.pyFloatOf(at[0]), DocOps.pyFloatOf(at[1]))
        var best: Pair<Double, String>? = null
        for ((id, x) in objs(eff)) {
            if (id == self || !alive(x) || id.startsWith("u:")) continue
            val d = when (x["kind"]) {
                "lift" -> ops.liftChain(x).takeIf { it.isNotEmpty() }?.let { val q = ops.nearestOn(it, p); hypot(q.e - p.e, q.n - p.n) }
                "place" -> (x["at"] as? List<*>)?.let { hypot(DocOps.pyFloatOf(it[0]) - p.e, DocOps.pyFloatOf(it[1]) - p.n) }
                else -> null
            } ?: continue
            if (d <= 250 && (best == null || d < best.first)) best = d to label(x, id)
        }
        return best?.second
    }

    private fun colourName(ops: DocOps, v: Any?): String {
        val s = v?.toString() ?: return "?"
        val key = ops.rules.palette.entries.firstOrNull { it.value.equals(s, ignoreCase = true) && it.key != "gray" }?.key
            ?: s.lowercase().takeIf { it in EditTexts.COLOUR }
        return key?.let { EditTexts.COLOUR[it] } ?: s
    }

    /** Compass word of a move (8 sectors, east = +e, north = +n). */
    fun compass(de: Double, dn: Double): String {
        val ang = (Math.toDegrees(atan2(de, dn)) + 360.0) % 360.0
        return EditTexts.COMPASS[((ang + 22.5) / 45.0).toInt() % 8]
    }
}
