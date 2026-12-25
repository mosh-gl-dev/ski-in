package app.skiin.planet.doc

/**
 * One site's map document (assets/sitedoc/<site>.doc.json, sitedoc/1) and its bind sidecar (<site>.bind.json,
 * sitedoc-bind/1). The bind ties doc ids to what is baked in the planet: relative line indices (in child
 * order; absolute = l0 + rel), the place index, the crowd index and instance rows.
 *
 * The bind is only trusted when its header_sha1 equals the header sha of the planet actually loaded. On a
 * mismatch (the planet was re-baked) [bindEnabled] is false and every bind lookup returns null: edits are
 * never applied by a guessed index.
 */
@Suppress("UNCHECKED_CAST")
class SiteDoc private constructor(val doc: JMap, val bind: JMap?, planetHeaderSha1: String?) {

    val site: String = doc["site"] as String
    val rev: Long = (doc["rev"] as? Number)?.toLong() ?: 1L
    val objects: Map<String, JMap> = (doc["objects"] as Map<String, Any?>).mapValues { it.value as JMap }
    val aliases: Map<String, String> = ((doc["aliases"] as? Map<String, Any?>) ?: emptyMap()).mapValues { it.value as String }

    /** Child id (lift section, run segment) -> parent id, and parent -> children in order. */
    val parentOf: Map<String, String>
    val childrenOf: Map<String, List<String>>

    /** Null when the bind is usable, else why not. */
    val bindProblem: String? = when {
        bind == null -> "no bind"
        bind["site"] != site -> "bind is for site ${bind["site"]}"
        planetHeaderSha1 == null -> "no planet header sha"
        bind["header_sha1"] != planetHeaderSha1 -> "planet header ${planetHeaderSha1} != bind ${bind["header_sha1"]} (re-baked; run make_doc.py)"
        else -> null
    }
    val bindEnabled: Boolean get() = bindProblem == null

    val l0: Int = (bind?.get("l0") as? Number)?.toInt() ?: 0
    private val lines: Map<String, List<Int>> = mapInts(bind?.get("lines")) { (it as List<*>).map { x -> (x as Number).toInt() } }
    private val places: Map<String, Int> = mapInts(bind?.get("places")) { (it as Number).toInt() }
    private val crowds: Map<String, Int> = mapInts(bind?.get("crowds")) { (it as Number).toInt() }
    private val inst: Map<String, List<Pair<String, Int>>> = mapInts(bind?.get("inst")) {
        (it as List<*>).map { r -> (r as List<*>).let { p -> p[0] as String to (p[1] as Number).toInt() } }
    }

    init {
        val parent = HashMap<String, String>()
        val children = HashMap<String, List<String>>()
        for ((id, o) in objects) {
            val kids = ArrayList<String>()
            for (k in listOf("sections", "segs")) for (c in (o[k] as? List<*>) ?: emptyList<Any?>()) {
                val cid = (c as Map<String, Any?>)["id"] as? String ?: continue
                kids.add(cid)
                parent[cid] = id
            }
            if (kids.isNotEmpty()) children[id] = kids
        }
        parentOf = parent
        childrenOf = children
    }

    private fun <T> mapInts(v: Any?, f: (Any?) -> T): Map<String, T> =
        ((v as? Map<String, Any?>) ?: emptyMap()).mapValues { f(it.value) }

    fun obj(id: String): JMap? = objects[id]

    /** The child entry (section / segment map) of a child id. */
    fun child(id: String): JMap? {
        val p = objects[parentOf[id] ?: return null] ?: return null
        for (k in listOf("sections", "segs")) for (c in (p[k] as? List<*>) ?: emptyList<Any?>()) if ((c as Map<String, Any?>)["id"] == id) return c as JMap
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

    /** Relative line indices of an object (all its children in order) or of one child; null when disabled or unbound. */
    fun lineIndices(id: String): List<Int>? {
        if (!bindEnabled) return null
        lines[id]?.let { return it }
        val p = parentOf[id] ?: return null
        val all = lines[p] ?: return null
        val kids = childrenOf[p] ?: return null
        val k = kids.indexOf(id)
        return if (all.size == kids.size && k >= 0) listOf(all[k]) else null
    }

    fun absLineIndices(id: String): List<Int>? = lineIndices(id)?.map { l0 + it }
    fun placeIndex(id: String): Int? = if (bindEnabled) places[id] else null
    fun crowdIndex(id: String): Int? = if (bindEnabled) crowds[id] else null
    /** (model name, row within that model's instances). */
    fun instRows(id: String): List<Pair<String, Int>>? = if (bindEnabled) inst[id] else null

    companion object {
        fun parse(docText: String, bindText: String?, planetHeaderSha1: String?): SiteDoc =
            SiteDoc(DocJson.parseObj(docText), bindText?.let { DocJson.parseObj(it) }, planetHeaderSha1)
    }
}
