package app.skiin.core.sitedoc

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.intOrNull

/** The document cannot be used. [message] says where and why, for the person editing the JSON. */
class SiteDocError(message: String) : Exception(message)

/**
 * Reads a `sitedoc/1` document. Strict about what the map needs (ids, lines, grades) so a typo in a
 * hand-edited file is reported with the id it sits in, and tolerant about everything else.
 */
object SiteDocParser {
    /** props.state of a lift that no longer exists. */
    private const val STATE_REMOVED = "removed"
    private val idRe = Regex("^(lift|run|seg|place|prop|crowd|u):[a-z0-9-]+(/[a-z0-9.-]+)?$")

    fun parse(text: String): SiteDoc {
        val root = try {
            Json.parseToJsonElement(text)
        } catch (e: Exception) {
            throw SiteDocError("JSON לא תקין: " + (e.message ?: "").lineSequence().first().take(160))
        }
        val o = root as? JsonObject ?: throw SiteDocError("המסמך חייב להיות אובייקט")
        val doc = o.str("doc")
        if (doc != "sitedoc/1") throw SiteDocError("סוג מסמך לא מוכר: $doc (נדרש sitedoc/1)")
        val frame = o["frame"] as? JsonObject ?: throw SiteDocError("חסר frame")
        val ll = frame["origin_ll"] as? JsonArray
        if (ll == null || ll.size != 2) throw SiteDocError("frame.origin_ll חייב להיות [lat, lon]")
        val lat = ll[0].dbl() ?: throw SiteDocError("frame.origin_ll[0] אינו מספר")
        val lon = ll[1].dbl() ?: throw SiteDocError("frame.origin_ll[1] אינו מספר")
        val title = o["title"] as? JsonObject
        val objects = o["objects"] as? JsonObject ?: throw SiteDocError("חסר objects")

        val runs = ArrayList<Run>()
        val lifts = ArrayList<Lift>()
        val places = ArrayList<Place>()
        val other = HashMap<String, Int>()
        for ((id, el) in objects) {
            if (!idRe.matches(id)) throw SiteDocError("מזהה לא חוקי: $id")
            val ob = el as? JsonObject ?: throw SiteDocError("$id: חייב להיות אובייקט")
            // an object an edit took away stays in the file under its id, marked; it is not part of the map
            if (ob["gone"].flag() || ob["deleted"].flag()) continue
            val props = ob["props"] as? JsonObject ?: JsonObject(emptyMap())
            // a lift that was taken down is not drawn at all; a closed one still is, as closed
            if (ob.str("kind") == "lift" && props.str("state") == STATE_REMOVED) continue
            val open = (props.str("state") ?: "open") == "open"
            when (val kind = ob.str("kind")) {
                "run" -> runs.add(
                    Run(id, ob.str("ref"), ob.str("name"), grade(id, props), open, children(id, ob, "segs")),
                )
                "seg" -> runs.add(
                    Run(id, null, ob.str("name"), grade(id, props), open, listOf(Line(id, line(id, ob["line"])))),
                )
                "lift" -> lifts.add(
                    Lift(
                        id, ob.str("ref"), ob.str("name"), ob.str("he"),
                        props.str("lift_kind") ?: "chair", props["seats"].int(), open, children(id, ob, "sections"),
                    ),
                )
                "place" -> {
                    val at = point(id, ob["at"])
                    places.add(
                        Place(id, ob.str("name") ?: "", ob.str("he"), props.str("place_kind") ?: "landmark", at[0], at[1]),
                    )
                }
                null -> throw SiteDocError("$id: חסר kind")
                else -> other[kind] = (other[kind] ?: 0) + 1
            }
        }
        return SiteDoc(
            site = o.str("site") ?: "",
            key = o.str("key") ?: "",
            titleHe = title?.str("he") ?: title?.str("en") ?: "",
            titleEn = title?.str("en") ?: "",
            rev = o["rev"].int() ?: 0,
            originLat = lat,
            originLon = lon,
            radiusKm = frame["r_km"].dbl() ?: 5.0,
            runs = runs, lifts = lifts, places = places, otherKinds = other,
        )
    }

    private fun grade(id: String, props: JsonObject): Grade = when (val g = props.str("grade")) {
        "green" -> Grade.GREEN
        "blue" -> Grade.BLUE
        "red" -> Grade.RED
        "black" -> Grade.BLACK
        "link" -> Grade.LINK
        "other", null -> Grade.OTHER
        else -> throw SiteDocError("$id: דרגה לא מוכרת \"$g\" (green, blue, red, black, link, other)")
    }

    private fun children(id: String, ob: JsonObject, field: String): List<Line> {
        val arr = ob[field] as? JsonArray ?: throw SiteDocError("$id: חסר $field")
        if (arr.isEmpty()) throw SiteDocError("$id: $field ריק")
        return arr.mapIndexed { i, c ->
            val co = c as? JsonObject ?: throw SiteDocError("$id: $field[$i] חייב להיות אובייקט")
            val cid = co.str("id") ?: "$id/$i"
            Line(cid, line(cid, co["line"]))
        }
    }

    private fun line(id: String, el: JsonElement?): IntArray {
        val arr = el as? JsonArray ?: throw SiteDocError("$id: חסר line")
        if (arr.size < 2) throw SiteDocError("$id: קו צריך לפחות 2 נקודות")
        val out = IntArray(arr.size * 2)
        for (i in arr.indices) {
            val p = point("$id נקודה ${i + 1}", arr[i])
            out[i * 2] = p[0]; out[i * 2 + 1] = p[1]
        }
        return out
    }

    private fun point(where: String, el: JsonElement?): IntArray {
        val a = el as? JsonArray
        if (a == null || a.size != 2) throw SiteDocError("$where: נקודה חייבת להיות [מזרח, צפון] במטרים")
        val e = a[0].dbl() ?: throw SiteDocError("$where: ערך שאינו מספר")
        val n = a[1].dbl() ?: throw SiteDocError("$where: ערך שאינו מספר")
        if (Math.abs(e) > 100_000 || Math.abs(n) > 100_000) throw SiteDocError("$where: רחוק יותר מ-100 ק״מ ממרכז האתר")
        return intArrayOf(Math.round(e).toInt(), Math.round(n).toInt())
    }

    private fun JsonObject.str(k: String): String? = (this[k] as? JsonPrimitive)?.takeIf { it.isString }?.content
    private fun JsonElement?.dbl(): Double? = (this as? JsonPrimitive)?.takeIf { !it.isString }?.doubleOrNull
    private fun JsonElement?.int(): Int? = (this as? JsonPrimitive)?.takeIf { !it.isString }?.intOrNull
    /** A mark on an object: true, or a number that is not zero (the edit operations read the marks the same way). */
    private fun JsonElement?.flag(): Boolean {
        val p = (this as? JsonPrimitive)?.takeIf { !it.isString } ?: return false
        return p.booleanOrNull ?: (p.doubleOrNull?.let { it != 0.0 } ?: false)
    }
}
