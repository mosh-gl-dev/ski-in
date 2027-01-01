package app.skiin.core.packs

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull

/** One site's pack in the index: what the phone downloads for it. */
class PackMap(
    val id: String,
    val nameEn: String,
    /** Empty when the server has no Hebrew name. */
    val nameHe: String,
    /** The first 12 hex digits of the sha1 of the doc the server sends now: the doc's ETag. */
    val version: String,
    /** Both `.gz` files, what the phone downloads. */
    val bytes: Long,
    /** The site map version the doc is (1 for the packed doc, N after a publish). */
    val mapVersion: Int,
)

/** One country's pack: every site whose main valley station is in it (spec 10, rule 11). */
class PackCountry(val cc: String, val maps: List<PackMap>) {
    val bytes: Long = maps.sumOf { it.bytes }
}

/**
 * The answer of `GET /v1/maps/index` (v2/server/README.md, "Map packs per country"): the countries, sorted by ISO
 * code, each with its sites. Only the fields this app uses are read; an unknown field is ignored.
 */
class PackIndex(val countries: List<PackCountry>) {
    private val byId: Map<String, PackMap> = countries.flatMap { it.maps }.associateBy { it.id }
    private val countryOf: Map<String, String> = countries.flatMap { c -> c.maps.map { it.id to c.cc } }.toMap()
    private val byCc: Map<String, PackCountry> = countries.associateBy { it.cc }

    /** The pack of site [id], null when the server has none. */
    fun map(id: String): PackMap? = byId[id]

    /** The country whose pack holds site [id], null when none does. */
    fun countryOf(id: String): String? = countryOf[id]

    fun country(cc: String): PackCountry? = byCc[cc]

    val bytes: Long get() = countries.sumOf { it.bytes }

    companion object {
        val EMPTY = PackIndex(emptyList())

        private val json = Json { ignoreUnknownKeys = true }

        /** Reads the index; throws [IllegalArgumentException] for another format or a broken body. */
        fun parse(text: String): PackIndex {
            val root = try {
                json.parseToJsonElement(text).jsonObject
            } catch (e: Exception) {
                throw IllegalArgumentException("not an index", e)
            }
            val format = root["maps"]?.jsonPrimitive?.contentOrNull
            require(format == PackRules.FORMAT) { "index format $format" }
            val countries = root["countries"]?.jsonArray.orEmpty().map { c ->
                val o = c.jsonObject
                val cc = o.str("country")
                PackCountry(cc, o["maps"]?.jsonArray.orEmpty().mapNotNull { m -> map(m.jsonObject) })
            }.filter { CC.matches(it.cc) && it.maps.isNotEmpty() }
            return PackIndex(countries)
        }

        private fun map(o: JsonObject): PackMap? {
            val id = o.str("id")
            val version = o.str("version")
            if (!ID.matches(id) || version.isEmpty()) return null
            return PackMap(
                id = id,
                nameEn = o.str("name_en"),
                nameHe = o.str("name_he"),
                version = version,
                bytes = o["bytes"]?.jsonPrimitive?.longOrNull?.coerceAtLeast(0L) ?: 0L,
                mapVersion = o["map_version"]?.jsonPrimitive?.intOrNull ?: 1,
            )
        }

        private fun JsonObject.str(key: String): String = this[key]?.jsonPrimitive?.contentOrNull ?: ""

        /** A site id of the server: 12 lowercase hex digits. Anything else could name a file outside the packs. */
        val ID = Regex("^[0-9a-f]{12}$")

        /**
         * A country as the queue keeps it (PackQueue.decode): two capital letters. A country of another form would be
         * dropped from the saved queue at the next start, so it is not offered at all.
         */
        val CC = Regex("^[A-Z]{2}$")
    }
}
