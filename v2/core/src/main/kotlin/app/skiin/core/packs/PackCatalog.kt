package app.skiin.core.packs

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull

/** One country of the first-run list: how many sites its pack holds and what its download takes. */
class CatalogCountry(
    val cc: String,
    /** Sites in the country's pack, the map the app ships included (the number the row shows). */
    val sites: Int,
    /**
     * The bytes a download of the whole country takes at the level "מלאה": the map the app ships is not counted, it
     * is never fetched.
     */
    val bytes: Long,
    /** The same at the level "קלה"; equal to [bytes] when the catalogue names one size only. */
    val lightBytes: Long = bytes,
) {
    fun bytes(level: PackLevel): Long = if (level == PackLevel.Light) lightBytes else bytes
}

/**
 * The pack catalogue that comes inside the APK (spec 11, "איפה אתה גולש בעיקר": "אין קליטה: רשימת המדינות מוצגת
 * מהקטלוג שבהתקנה, עם הגדלים שנשמרו בו"). It is written by v2/tools/build_map_packs.py from the server's own pack
 * index, and holds the countries only: no site ids and no versions, so nothing can be downloaded from it. A download
 * always reads the server's index first.
 */
object PackCatalog {
    private val json = Json { ignoreUnknownKeys = true }

    /**
     * Reads the bundled catalogue; throws [IllegalArgumentException] for another format or a broken body. A country
     * the queue could not keep ([PackIndex.CC]) or without sites is left out, as [PackIndex.parse] does.
     */
    fun parse(text: String): List<CatalogCountry> {
        val root = try {
            json.parseToJsonElement(text).jsonObject
        } catch (e: Exception) {
            throw IllegalArgumentException("not a catalogue", e)
        }
        val format = root["catalog"]?.jsonPrimitive?.contentOrNull
        require(format == PackRules.CATALOG_FORMAT) { "catalogue format $format" }
        return try {
            root["countries"]?.jsonArray.orEmpty().map { c ->
                val o = c.jsonObject
                val bytes = o["bytes"]?.jsonPrimitive?.longOrNull?.coerceAtLeast(0L) ?: 0L
                CatalogCountry(
                    cc = o["country"]?.jsonPrimitive?.contentOrNull ?: "",
                    sites = o["sites"]?.jsonPrimitive?.intOrNull ?: 0,
                    bytes = bytes,
                    lightBytes = o["bytes_light"]?.jsonPrimitive?.longOrNull?.takeIf { it in 0L..bytes } ?: bytes,
                )
            }.filter { PackIndex.CC.matches(it.cc) && it.sites > 0 }
        } catch (e: IllegalArgumentException) {
            throw IllegalArgumentException("not a catalogue", e)
        }
    }

    /** The same rows from the server's index: its numbers, without the map the app ships ([shipped]). */
    fun of(index: PackIndex, shipped: String): List<CatalogCountry> = index.countries.map { c ->
        val fetched = c.maps.filter { it.id != shipped }
        CatalogCountry(c.cc, c.maps.size, fetched.sumOf { it.bytes }, fetched.sumOf { it.bytes(PackLevel.Light) })
    }

    /**
     * The countries the first-run list shows: the server's index as soon as it was fetched once ("מהשרת: גדלים
     * מעודכנים של החבילות"), the catalogue of the APK until then. The two are never mixed: a country the server
     * dropped must not stay on the list because the APK still names it.
     */
    fun rows(index: PackIndex?, bundled: List<CatalogCountry>, shipped: String): List<CatalogCountry> =
        if (index != null) of(index, shipped) else bundled

    /**
     * The order of the first-run list, as [PackPlan.firstRunOrder]: the country the phone is in now first, then by
     * number of sites, the biggest first; ties by code.
     */
    fun firstRunOrder(rows: List<CatalogCountry>, hereCc: String?): List<CatalogCountry> =
        rows.sortedWith(compareBy<CatalogCountry>({ if (it.cc == hereCc) 0 else 1 }, { -it.sites }, { it.cc }))

    /**
     * What a download of country [cc] takes, for the room check and the mobile-data question: the exact number of
     * the plan made from the server's index ([planBytes], it leaves out what is already on the phone), or the
     * catalogue's number at [level] while there is no index.
     */
    fun fetchBytes(cc: String, planBytes: Long?, rows: List<CatalogCountry>, level: PackLevel = PackLevel.Full): Long =
        planBytes ?: rows.firstOrNull { it.cc == cc }?.bytes(level) ?: 0L
}
