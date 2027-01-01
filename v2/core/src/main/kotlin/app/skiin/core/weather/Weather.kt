package app.skiin.core.weather

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.longOrNull
import java.time.LocalDate
import kotlin.math.roundToInt

/** Every number of the weather on the phone, once, with its spec line or "not in the spec". */
object WeatherRules {
    /** "לכל היותר פעם ב-30 דקות" (spec 12, the table of calls, "מזג אוויר עכשיו ותחזית"), ms. */
    const val FRESH_MS = 30 * 60_000L

    /**
     * "אחרי 3 שעות המפה חוזרת למראה רגיל בלי מזג אוויר" (spec 12, "מה הטלפון מציג כשהשרת לא זמין"), ms: a copy older
     * than this is not shown as the weather now.
     */
    const val SHOW_MAX_MS = 3 * 3600_000L

    /** "תחזית ל-7 ימים" (spec 12, "מזג אוויר"). */
    const val FORECAST_DAYS = 7

    /** Not in the spec: the label says "שלג טרי" from this much new snow in the last 24 hours, cm. */
    const val NEW_SNOW_MIN_CM = 1.0

    /** Not in the spec: a forecast day names its snow from this much, cm. */
    const val DAY_SNOW_MIN_CM = 0.5

    /** Not in the spec: after an ask that failed, the phone asks again after this long, ms. */
    const val RETRY_MS = 60_000L
}

/** The sky in a few words: what a WMO weather code (Open-Meteo's `weather_code`) is shown as. */
enum class Sky { CLEAR, PARTLY, CLOUDY, FOG, DRIZZLE, RAIN, SNOW, SHOWERS, SNOW_SHOWERS, STORM, UNKNOWN;

    companion object {
        /** WMO 4677 as Open-Meteo uses it (open-meteo.com/en/docs, "WMO Weather interpretation codes"). */
        fun of(code: Int?): Sky = when (code) {
            null -> UNKNOWN
            0 -> CLEAR
            1, 2 -> PARTLY
            3 -> CLOUDY
            45, 48 -> FOG
            51, 53, 55, 56, 57 -> DRIZZLE
            61, 63, 65, 66, 67 -> RAIN
            71, 73, 75, 77 -> SNOW
            80, 81, 82 -> SHOWERS
            85, 86 -> SNOW_SHOWERS
            95, 96, 99 -> STORM
            else -> UNKNOWN
        }
    }
}

/** The weather now at a site's centre. Every value may be missing (null). */
class WeatherNow(val tempC: Int?, val sky: Sky, val windKmh: Int?, val snowDepthCm: Int?)

/** One day of the forecast. */
class WeatherDay(val date: LocalDate, val sky: Sky, val minC: Int?, val maxC: Int?, val snowCm: Double?, val windKmh: Int?)

/**
 * What `GET /v1/sites/<site>/weather` says (v2/server/README.md, "Weather"): the weather now, the snow of the last
 * day and the coming days. [atMs] is when the server fetched it; [stale] that the service failed and this is its last
 * copy.
 */
class Forecast(
    val site: String,
    val atMs: Long,
    val stale: Boolean,
    val today: LocalDate?,
    val now: WeatherNow,
    val newSnowCm: Double?,
    val days: List<WeatherDay>,
) {
    /** The forecast of [date], when it is one of the days given. */
    fun day(date: LocalDate): WeatherDay? = days.firstOrNull { it.date == date }

    /** May the screens show it as the weather now at [nowMs] ("אחרי 3 שעות ... בלי מזג אוויר"). */
    fun showable(nowMs: Long): Boolean = nowMs - atMs <= WeatherRules.SHOW_MAX_MS

    /** Does the label say how old it is: a copy older than the server's own refresh, or one it marked stale. */
    fun showAge(nowMs: Long): Boolean = stale || nowMs - atMs > WeatherRules.FRESH_MS

    /** "שלג טרי" of the last 24 hours, rounded to whole cm, or null when there is none worth saying. */
    val freshSnowCm: Int? get() = newSnowCm?.takeIf { it >= WeatherRules.NEW_SNOW_MIN_CM }?.roundToInt()
}

/** Reads the server's weather answer. A broken answer is null, never a crash. */
object WeatherJson {
    fun forecast(text: String): Forecast? = runCatching {
        val o = Json.parseToJsonElement(text) as JsonObject
        val now = o["now"] as? JsonObject ?: JsonObject(emptyMap())
        Forecast(
            site = o.str("site") ?: "",
            atMs = o.long("t") ?: 0L,
            stale = (o["stale"] as? JsonPrimitive)?.booleanOrNull ?: false,
            today = o.str("today")?.let { runCatching { LocalDate.parse(it) }.getOrNull() },
            now = WeatherNow(now.int("temp_c"), Sky.of(now.int("code")), now.int("wind_kmh"), now.int("snow_depth_cm")),
            newSnowCm = o.dbl("new_snow_24h_cm"),
            days = (o["days"] as? JsonArray).orEmpty().mapNotNull { el ->
                val d = el as? JsonObject ?: return@mapNotNull null
                val date = d.str("date")?.let { runCatching { LocalDate.parse(it) }.getOrNull() } ?: return@mapNotNull null
                WeatherDay(date, Sky.of(d.int("code")), d.int("tmin_c"), d.int("tmax_c"), d.dbl("snow_cm"), d.int("wind_kmh"))
            },
        )
    }.getOrNull()

    private fun JsonObject.prim(k: String): JsonPrimitive? = (this[k] as? JsonPrimitive)?.takeIf { it !is JsonNull }
    private fun JsonObject.str(k: String): String? = prim(k)?.takeIf { it.isString }?.content
    private fun JsonObject.int(k: String): Int? = prim(k)?.let { it.intOrNull ?: it.doubleOrNull?.roundToInt() }
    private fun JsonObject.long(k: String): Long? = prim(k)?.longOrNull
    private fun JsonObject.dbl(k: String): Double? = prim(k)?.doubleOrNull
}
