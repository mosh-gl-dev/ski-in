package app.skiin.core.sitedoc.ops

import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * Shared test inputs, read from the repo (no build file changes): the repo root is found by walking up from the
 * working directory until tools/sitedoc/golden exists.
 */
object Fixtures {
    const val ISCHGL = "3e67d6a45d39"

    val root: File by lazy {
        var d: File? = File(System.getProperty("user.dir")).absoluteFile
        while (d != null && !File(d, "tools/sitedoc/golden").isDirectory) d = d.parentFile
        d ?: throw AssertionError("tools/sitedoc/golden not found above ${System.getProperty("user.dir")}")
    }

    fun file(rel: String): File? = File(root, rel).takeIf { it.exists() }
    fun text(rel: String): String = (file(rel) ?: throw AssertionError("missing $rel")).readText(Charsets.UTF_8)

    val rules: DocRules by lazy { DocRules.parse(text("tools/sitedoc/rules.json")) }
    val ops: DocOps by lazy {
        DocOps(rules, modelNames(), DocJson.parseObj(text("tools/sitedoc/ops_schema.json")), DocJson.parseObj(text("tools/sitedoc/batch_schema.json")))
    }

    /** models.bin of the first app (rules.models_file): 'SKMD', u32 LE json length, then a JSON object (or list) of model names. */
    fun modelNames(): List<String> {
        val f = file(rules.raw["models_file"] as String) ?: throw AssertionError("missing ${rules.raw["models_file"]}")
        val head = f.inputStream().use { s -> ByteArray(8).also { s.read(it) } }
        val n = ByteBuffer.wrap(head, 4, 4).order(ByteOrder.LITTLE_ENDIAN).int
        val js = f.inputStream().use { s -> s.skip(8); s.readNBytes(n) }
        return when (val j = DocJson.parse(String(js, Charsets.UTF_8))) {
            is Map<*, *> -> j.keys.map { it as String }
            is List<*> -> j.map { it as String }
            else -> throw AssertionError("models.bin")
        }
    }

    /**
     * The doc ops.py reads (ops.load_doc -> sitedoc_common.ASSETS = app/src/main/assets/sitedoc): the golden expectations
     * and the differential JSONL were computed against it, so the engine tests read it too. The v2 asset belongs to
     * another session and may change on its own; it is read only by [v2DocText] (render tests).
     */
    fun docText(site: String): String = text("app/src/main/assets/sitedoc/$site.doc.json")

    /** The v2 app's own asset (v2/app/src/main/assets/maps), for render tests only; null when v2 has none. */
    fun v2DocText(site: String): String? = file("v2/app/src/main/assets/maps/$site.doc.json")?.readText(Charsets.UTF_8)

    private val docs = HashMap<String, JMap>()
    private val heights = HashMap<String, DocHeights?>()

    fun baseDoc(site: String): JMap = docs.getOrPut(site) { DocJson.parseObj(docText(site)) }
    fun heightsOf(site: String): DocHeights? = heights.getOrPut(site) {
        file("data-sources/sitedocs/heights/$site.heights.json")?.let { HeightsGrid.parse(it.readText(Charsets.UTF_8)) }
    }
}
