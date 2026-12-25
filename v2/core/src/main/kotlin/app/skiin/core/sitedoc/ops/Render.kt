package app.skiin.core.sitedoc.ops

import app.skiin.core.sitedoc.SiteDoc
import app.skiin.core.sitedoc.SiteDocError
import app.skiin.core.sitedoc.SiteDocParser

/**
 * The folded raw doc -> the render model, through the one render parser (SiteDocParser).
 *
 * The parser skips `gone` objects but knows nothing of edits, so objects an edit deleted (`deleted: true`) and
 * lifts set to state `removed` (rules.json enums state.lift: taken down, not closed) are left out of the text it
 * gets. Everything else (props, moved points, reshaped lifts, added u: objects, notes) is passed as folded; the
 * top-level `terrain` list of a fold is ignored by the parser.
 *
 * One object must never take the whole map down. The parser is strict and throws for the whole document, while
 * the ops engine (like ops.py) accepts things it does not know: grade `green` (rules.json allows it, the parser has
 * no GREEN yet) and stored u: ids from a crowd or synced batch that miss the parser's id pattern (`u:Hut_1`).
 * So when the whole text does not parse, each object is checked alone; one that fails is dropped and reported in
 * [RenderResult.dropped], except grade green, which is drawn as blue (rules.json grade_line_cls puts green in blue's
 * line class, as the first app draws it) and reported in [RenderResult.adjusted]. Once the parser knows green,
 * the whole text parses and nothing is adjusted.
 */
fun toRender(folded: Map<String, Any?>): SiteDoc = renderChecked(folded).doc

/** [doc] to draw; [dropped]: id -> the parser's reason it was left out; [adjusted]: ids drawn with green as blue. */
class RenderResult(val doc: SiteDoc, val dropped: Map<String, String>, val adjusted: List<String>)

/** [toRender] with what had to be left out. Throws SiteDocError only when the document itself (not one object) is bad. */
@Suppress("UNCHECKED_CAST")
fun renderChecked(folded: Map<String, Any?>): RenderResult {
    val first = try {
        return RenderResult(SiteDocParser.parse(renderText(folded)), emptyMap(), emptyList())
    } catch (e: SiteDocError) {
        e
    }
    val objs = renderObjects(folded) ?: throw first
    val head = LinkedHashMap<String, Any?>()
    for (k in listOf("doc", "frame")) if (folded.containsKey(k)) head[k] = folded[k]
    fun alone(id: String, o: Any?): String? = try {
        head["objects"] = linkedMapOf(id to o)
        SiteDocParser.parse(DocJson.stringify(head))
        null
    } catch (e: SiteDocError) {
        e.message ?: "?"
    }
    if (alone("place:x", linkedMapOf("kind" to "place", "at" to listOf(0L, 0L))) != null) throw first   // the frame itself
    val keep = LinkedHashMap<String, Any?>(objs.size * 2)
    val dropped = LinkedHashMap<String, String>()
    val adjusted = ArrayList<String>()
    for ((id, o) in objs) {
        val why = alone(id, o)
        if (why == null) { keep[id] = o; continue }
        val alt = greenAsBlue(o)
        if (alt != null && alone(id, alt) == null) { keep[id] = alt; adjusted.add(id) } else dropped[id] = why
    }
    val out = LinkedHashMap<String, Any?>(folded)
    out["objects"] = keep
    val doc = try { SiteDocParser.parse(DocJson.stringify(out)) } catch (e: SiteDocError) { throw first }
    return RenderResult(doc, dropped, adjusted)
}

/** The JSON text [toRender] first gives the parser (insertion order kept, deleted and removed objects dropped). */
fun renderText(folded: Map<String, Any?>): String {
    val objs = renderObjects(folded) ?: return DocJson.stringify(folded)
    val out = LinkedHashMap<String, Any?>(folded)
    out["objects"] = objs
    return DocJson.stringify(out)
}

@Suppress("UNCHECKED_CAST")
private fun renderObjects(folded: Map<String, Any?>): Map<String, Any?>? {
    val objs = folded["objects"] as? Map<String, Any?> ?: return null
    val keep = LinkedHashMap<String, Any?>(objs.size * 2)
    for ((id, o) in objs) if (!(o is Map<*, *> && hidden(o))) keep[id] = o
    return keep
}

private fun hidden(o: Map<*, *>): Boolean =
    DocJson.truthy(o["deleted"]) || o["kind"] == "lift" && (o["props"] as? Map<*, *>)?.get("state") == "removed"

/** A copy of a run / seg with props.grade green -> blue, or null when it has no green grade. */
@Suppress("UNCHECKED_CAST")
private fun greenAsBlue(o: Any?): Map<String, Any?>? {
    if (o !is Map<*, *>) return null
    val props = o["props"] as? Map<String, Any?> ?: return null
    if (props["grade"] != "green") return null
    val c = LinkedHashMap(o as Map<String, Any?>)
    c["props"] = LinkedHashMap(props).also { it["grade"] = "blue" }
    return c
}
