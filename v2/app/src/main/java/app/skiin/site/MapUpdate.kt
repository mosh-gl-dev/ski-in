package app.skiin.site

import app.skiin.core.sitedoc.SiteDocParser
import app.skiin.core.sitedoc.ops.DocCtx
import app.skiin.core.sitedoc.ops.DocHeights
import app.skiin.core.sitedoc.ops.DocJson
import app.skiin.core.sitedoc.ops.DocOps
import app.skiin.core.sitedoc.ops.DocRules
import app.skiin.core.sitedoc.ops.JMap
import app.skiin.core.sitedoc.ops.renderText

/** One published change of the map: version [v] and its ops, in the format of the map-edit batches. */
class MapChange(
    val v: Int,
    val ops: List<Any?>,
    /** The batch id the server applied the ops under: it names the u: ids an "add" makes, so both sides get the same. */
    val batch: String?,
    /** The server's resolved results of the ops (as a stored batch keeps them), when it sends them. */
    val res: List<Any?>?,
)

/** The answer of `GET /v1/site/<site>/map?version=N` (spec 12; the contract of this stage, call 5). */
sealed class MapAnswer(val version: Int) {
    /** The phone has the current version. */
    class Same(version: Int) : MapAnswer(version)
    class Changes(version: Int, val changes: List<MapChange>, val count: Int) : MapAnswer(version)
    /** The change list since N was too long, or N unknown: the whole document. */
    class Full(version: Int, val doc: JMap) : MapAnswer(version)
}

/** The result of an update: the raw document to keep and how many changes it brought (null: not known). */
class UpdatedDoc(val raw: JMap, val version: Int, val count: Int?)

/**
 * Applies a map update to the document the phone has, with the core ops engine the map edit already uses (DocOps,
 * the port of tools/sitedoc/ops.py that the server applies the same ops with). All or nothing: one change that does
 * not apply cleanly (an error, an orphaned op) makes the whole update fail, and the caller asks for the full document
 * instead. Pure, no Android.
 */
object MapUpdate {
    /** The ops engine from the texts of the app's assets `edit/rules.json` (required), the schemas and models.json. */
    fun engine(asset: (String) -> String?): DocOps? {
        val rules = asset("edit/rules.json") ?: return null
        return try {
            val names = asset("edit/models.json")?.let { modelNames(it) } ?: emptyList()
            DocOps(DocRules.parse(rules), names, asset("edit/ops_schema.json")?.let { DocJson.parseObj(it) }, asset("edit/batch_schema.json")?.let { DocJson.parseObj(it) })
        } catch (_: Exception) {
            null
        }
    }

    private fun modelNames(text: String): List<String> = when (val j = DocJson.parse(text)) {
        is Map<*, *> -> (j["names"] as? List<*>)?.filterIsInstance<String>() ?: j.keys.filterIsInstance<String>()
        is List<*> -> j.filterIsInstance<String>()
        else -> emptyList()
    }

    @Suppress("UNCHECKED_CAST")
    fun parse(text: String): MapAnswer {
        val j = DocJson.parseObj(text)
        val version = (j["version"] as? Number)?.toInt() ?: throw IllegalArgumentException("no version")
        if (j["same"] == true) return MapAnswer.Same(version)
        (j["full"] as? Map<String, Any?>)?.let { return MapAnswer.Full(version, it as JMap) }
        val list = j["changes"] as? List<*> ?: throw IllegalArgumentException("neither same, changes nor full")
        val changes = list.map { c ->
            val m = c as? Map<String, Any?> ?: throw IllegalArgumentException("a change is not an object")
            MapChange(
                (m["v"] as? Number)?.toInt() ?: throw IllegalArgumentException("a change without v"),
                m["ops"] as? List<Any?> ?: throw IllegalArgumentException("a change without ops"),
                m["batch"] as? String,
                m["res"] as? List<Any?>,
            )
        }.sortedBy { it.v }
        return MapAnswer.Changes(version, changes, (j["count"] as? Number)?.toInt() ?: changes.size)
    }

    /**
     * [base] (the raw document the phone has) with [changes] applied in order, its "rev" set to [version]. Throws
     * when a change does not apply or the result is not a map the app can draw.
     */
    fun apply(ops: DocOps, base: JMap, changes: List<MapChange>, version: Int, heights: DocHeights?): JMap {
        var st: JMap = DocJson.deepCopy(base)
        val ctx = DocCtx(ops.rules.spanMDefault, heights = heights)
        for (c in changes) {
            val batch = linkedMapOf<String, Any?>(
                "batch" to (c.batch ?: "map:v${c.v}"),
                "base_rev" to ((st["rev"] as? Number)?.toLong() ?: 1L),
                "ops" to c.ops,
            )
            if (c.res != null) batch["res"] = c.res
            // replayed as a stored batch, exactly as the server applies it (skiin/mapversions.py: apply_batch with
            // live=False and the phone's context): its res holds the resolved points and the minted u: ids
            val r = ops.applyBatch(st, batch, ctx, live = false)
            if (r.errors.isNotEmpty()) throw IllegalStateException("version ${c.v}: " + r.errors.joinToString { "${it.code} ${it.msg}" })
            if (r.orphans.isNotEmpty()) throw IllegalStateException("version ${c.v}: orphaned ops " + r.orphans.joinToString { it.code })
            st = r.state
            st["rev"] = c.v.toLong()
        }
        st["rev"] = version.toLong()
        check(st)
        return st
    }

    /** The whole document the server sent, with its "rev" set to [version]. Throws when the app cannot draw it. */
    fun full(doc: JMap, version: Int): JMap {
        val st: JMap = DocJson.deepCopy(doc)
        st["rev"] = version.toLong()
        check(st)
        return st
    }

    /** The JSON the map is read from: deleted objects and removed lifts left out, as the map edit shows a fold. */
    fun shownText(raw: Map<String, Any?>): String = renderText(raw)

    private fun check(st: JMap) {
        SiteDocParser.parse(renderText(st))
    }
}
