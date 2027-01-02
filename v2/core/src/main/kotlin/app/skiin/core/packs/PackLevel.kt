package app.skiin.core.packs

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.intOrNull
import java.util.Base64

/**
 * The detail level of a country's map pack (spec 10, rule 11: "לכל חבילה שתי רמות פירוט"). The level is chosen per
 * country. What the two levels hold in this app:
 *
 *  - [Light], "קלה": the site document (pistes, lifts, places) and the ground heights on a grid of every second
 *    node ([PackRules.LIGHT_EVERY]: 200 m between nodes where the full grid has 100 m).
 *  - [Full], "מלאה": the same document and the whole height grid.
 *
 * So the level "קלה" lacks the fine shape of the ground between the kept nodes: the terrain is drawn smoother, and
 * a height read between nodes (which way is downhill on a short stretch) is the straight line between them. Pistes,
 * lifts, names and places are the same at both levels.
 */
enum class PackLevel(val code: String) {
    Light("light"),
    Full("full");

    companion object {
        /** The level of a saved [code]; null for anything else. */
        fun of(code: String?): PackLevel? = entries.firstOrNull { it.code == code }
    }
}

/** The plain rules of the detail levels. Tested on the PC. */
object PackLevels {
    /**
     * The level of country [cc]: the one the user chose for it ([saved]); else, for a country with maps on the phone
     * and no saved level (downloaded before the levels existed), what those maps are: "מלאה" unless every one of them
     * says "קלה"; else the level of new downloads ([fresh]).
     */
    fun ofCountry(saved: PackLevel?, onPhone: List<PackMeta?>, fresh: PackLevel): PackLevel = when {
        saved != null -> saved
        onPhone.isEmpty() -> fresh
        onPhone.all { it?.level == PackLevel.Light } -> PackLevel.Light
        else -> PackLevel.Full
    }

    /**
     * What the menu of a downloaded country offers beside "מחק": the other level. "עבור לרמה מלאה" needs a download
     * ([PackNet.None]: it cannot start); "עבור לרמה קלה" needs none and always works (spec 11: "בלי קליטה עובדים:
     * צפייה, מחיקה, מעבר ל'קלה'").
     */
    fun other(level: PackLevel): PackLevel = if (level == PackLevel.Light) PackLevel.Full else PackLevel.Light

    fun canSwitchTo(level: PackLevel, net: PackNet): Boolean = level == PackLevel.Light || net != PackNet.None

    /**
     * The height grid [text] (`sitedoc-heights/1`) with every [PackRules.LIGHT_EVERY]-th node: the file of the level
     * "קלה", made on the phone when a country moves from "מלאה" to "קלה" ("מוחק ... מיד, בלי הורדה"). It is the
     * grid the server sends for the level (v2/server/skiin/maps.py, light_heights): the same nodes, the same origin,
     * twice the step, every other field as it was. Null when the grid cannot be thinned (too small, or already
     * thinned: a step that is not [PackRules.FULL_STEP_M]); throws [IllegalArgumentException] for a text that is not
     * a height grid.
     */
    fun thin(text: String): String? {
        val o = try {
            Json.parseToJsonElement(text) as? JsonObject
        } catch (e: Exception) {
            null
        } ?: throw IllegalArgumentException("heights: not a JSON object")
        fun int(k: String) = (o[k] as? JsonPrimitive)?.intOrNull ?: throw IllegalArgumentException("heights: missing $k")
        val nx = int("nx")
        val ny = int("ny")
        val step = int("step_m")
        val k = PackRules.LIGHT_EVERY
        if (step != PackRules.FULL_STEP_M) return null
        require(nx >= 2 && ny >= 2 && nx.toLong() * ny <= MAX_NODES) { "heights: bad grid $nx x $ny" }
        val mx = (nx - 1) / k + 1
        val my = (ny - 1) / k + 1
        if (mx < 2 || my < 2) return null
        val b64 = (o["i16le_b64"] as? JsonPrimitive)?.takeIf { it.isString }?.content ?: throw IllegalArgumentException("heights: missing i16le_b64")
        val raw = Base64.getDecoder().decode(b64)
        require(raw.size.toLong() == nx.toLong() * ny * 2) { "heights: ${raw.size} bytes for $nx x $ny nodes" }
        val out = ByteArray(mx * my * 2)
        var at = 0
        for (j in 0 until my) {
            for (i in 0 until mx) {
                val from = (j * k * nx + i * k) * 2
                out[at++] = raw[from]
                out[at++] = raw[from + 1]
            }
        }
        val next = sortedMapOf<String, JsonElement>()
        next.putAll(o)
        next["nx"] = JsonPrimitive(mx)
        next["ny"] = JsonPrimitive(my)
        next["step_m"] = JsonPrimitive(step * k)
        next["i16le_b64"] = JsonPrimitive(Base64.getEncoder().encodeToString(out))
        return JsonObject(next).toString() + "\n"
    }

    /** As core Heights.parse: a file that claims more nodes is refused before memory is asked for. */
    private const val MAX_NODES = 4_000_000L
}
