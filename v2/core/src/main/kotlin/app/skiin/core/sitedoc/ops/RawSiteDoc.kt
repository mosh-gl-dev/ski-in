package app.skiin.core.sitedoc.ops

/**
 * A light read-only view of one raw `sitedoc/1` tree (the base doc or a folded one): objects by id, child entries
 * (lift sections, run segments) and id resolution with the same alias rules as [DocOps.resolveId].
 *
 * Unlike the first app's planet.doc.SiteDoc there is no bind sidecar: v2 has no baked planet, it draws the doc
 * itself (see [toRender]). Not to be confused with app.skiin.core.sitedoc.SiteDoc, the render model.
 */
@Suppress("UNCHECKED_CAST")
class RawSiteDoc(val doc: JMap) {

    val site: String = doc["site"] as? String ?: ""
    val rev: Long = (doc["rev"] as? Number)?.toLong() ?: 1L
    val objects: Map<String, JMap> = ((doc["objects"] as? Map<String, Any?>) ?: emptyMap()).mapValues { it.value as JMap }
    val aliases: Map<String, String> = ((doc["aliases"] as? Map<String, Any?>) ?: emptyMap()).mapValues { it.value as String }

    /** Child id (lift section, run segment) -> parent id, and parent -> children in order. */
    val parentOf: Map<String, String>
    val childrenOf: Map<String, List<String>>

    init {
        val parent = HashMap<String, String>()
        val children = HashMap<String, List<String>>()
        for ((id, o) in objects) {
            val kids = ArrayList<String>()
            for (k in listOf("sections", "segs")) for (c in (o[k] as? List<*>) ?: emptyList<Any?>()) {
                val cid = (c as? Map<String, Any?>)?.get("id") as? String ?: continue
                kids.add(cid)
                parent[cid] = id
            }
            if (kids.isNotEmpty()) children[id] = kids
        }
        parentOf = parent
        childrenOf = children
    }

    fun obj(id: String): JMap? = objects[id]

    /** Deleted by an edit (personal or crowd) or gone from the source: not drawn. */
    fun hidden(id: String): Boolean = objects[id]?.let { DocJson.truthy(it["deleted"]) || DocJson.truthy(it["gone"]) } ?: true

    /** The child entry (section / segment map) of a child id. */
    fun child(id: String): JMap? {
        val p = objects[parentOf[id] ?: return null] ?: return null
        for (k in listOf("sections", "segs")) for (c in (p[k] as? List<*>) ?: emptyList<Any?>()) {
            if ((c as? Map<String, Any?>)?.get("id") == id) return c as JMap
        }
        return null
    }

    /** An id as written (alias, any case, child id) -> the canonical id, or null. Same alias rules as DocOps.resolveId. */
    fun resolve(raw: String): String? {
        if (parentOf.containsKey(raw)) return raw
        var x = raw
        for (i in 0 until 5) {
            if (objects[x]?.let { DocJson.truthy(it["gone"]) } == false) return x
            x = aliases[x] ?: break
        }
        val low = raw.lowercase()
        if (objects[low]?.let { DocJson.truthy(it["gone"]) } == false) return low
        if (parentOf.containsKey(low)) return low
        return null
    }

    companion object {
        fun parse(text: String): RawSiteDoc = RawSiteDoc(DocJson.parseObj(text))
    }
}
