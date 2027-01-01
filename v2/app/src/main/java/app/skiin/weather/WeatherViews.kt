package app.skiin.weather

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import app.skiin.R
import app.skiin.core.units.UnitSystem
import app.skiin.core.weather.Forecast
import app.skiin.core.weather.Sky
import app.skiin.core.weather.WeatherDay
import app.skiin.core.weather.WeatherRules
import app.skiin.core.weather.WeatherUnits
import app.skiin.settings.rememberUnits
import app.skiin.ui.Card
import app.skiin.ui.Ink
import app.skiin.ui.Txt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.util.Locale

/** The weather of [site] for a screen: the copy kept at once, then the server's answer when it is due. */
@Composable
fun rememberForecast(site: String?): Forecast? {
    val context = LocalContext.current
    val f by produceState<Forecast?>(null, site) {
        if (site == null) return@produceState
        value = withContext(Dispatchers.IO) { WeatherRepo.kept(context, site) }
        value = withContext(Dispatchers.IO) { WeatherRepo.get(context, site) }
    }
    return f
}

/** The words of a sky. */
@Composable
fun skyText(sky: Sky): String = stringResource(
    when (sky) {
        Sky.CLEAR -> R.string.wx_sky_clear
        Sky.PARTLY -> R.string.wx_sky_partly
        Sky.CLOUDY -> R.string.wx_sky_cloudy
        Sky.FOG -> R.string.wx_sky_fog
        Sky.DRIZZLE -> R.string.wx_sky_drizzle
        Sky.RAIN -> R.string.wx_sky_rain
        Sky.SNOW -> R.string.wx_sky_snow
        Sky.SHOWERS -> R.string.wx_sky_showers
        Sky.SNOW_SHOWERS -> R.string.wx_sky_snow_showers
        Sky.STORM -> R.string.wx_sky_storm
        Sky.UNKNOWN -> R.string.wx_sky_unknown
    },
)

/** "לפני N דק׳ / שעות / ימים" for an age in ms. */
@Composable
fun ageText(ms: Long): String {
    val min = (ms / 60_000L).coerceAtLeast(1L).toInt()
    return when {
        min < 60 -> stringResource(R.string.cm_age_min, min)
        min < 48 * 60 -> stringResource(R.string.cm_age_hours, min / 60)
        else -> stringResource(R.string.cm_age_days, min / (24 * 60))
    }
}

/**
 * The site's weather label (spec 07, open question: "להוסיף אז תווית קבועה מתחת לכותרת"; spec 12: the state now and
 * the snow): the sky and the temperature, new snow and the snow on the ground, its age when it is not fresh, and the
 * source the licence asks to name. Nothing when there is no weather or it is over 3 hours old.
 *
 * [units] is the choice of "יחידות" (spec 11): with "רגל ומייל לשעה" the snow is written in inches
 * ([WeatherUnits]). The temperature stays in Celsius: the choice names feet, miles and miles an hour only.
 */
@Composable
fun WeatherCard(f: Forecast?, nowMs: Long, modifier: Modifier = Modifier, units: UnitSystem = rememberUnits()) {
    if (f == null || !f.showable(nowMs)) return
    Card(modifier.fillMaxWidth(), pad = PaddingValues(horizontal = 16.dp, vertical = 12.dp), gap = 4.dp) {
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
            f.now.tempC?.let { Txt(stringResource(R.string.wx_temp, it), 24f, weight = 900) }
            Column(Modifier.weight(1f)) {
                Txt(skyText(f.now.sky), 15f, weight = 700)
                val snow = listOfNotNull(
                    f.freshSnowCm?.let {
                        if (units == UnitSystem.Imperial) stringResource(R.string.wx_fresh_in, WeatherUnits.inches(it.toDouble()))
                        else stringResource(R.string.wx_fresh, it)
                    },
                    f.now.snowDepthCm?.takeIf { it > 0 }?.let {
                        if (units == UnitSystem.Imperial) stringResource(R.string.wx_depth_in, WeatherUnits.inches(it.toDouble()))
                        else stringResource(R.string.wx_depth, it)
                    },
                ).joinToString(" · ")
                if (snow.isNotEmpty()) Txt(snow, 13f, color = Ink.Dim)
            }
        }
        if (f.showAge(nowMs)) Txt(stringResource(R.string.wx_age, ageText(nowMs - f.atMs)), 12f, color = Ink.Dim)
        Txt(stringResource(R.string.wx_source), 11f, color = Ink.Dim)
    }
}

/** One day of the forecast in a line: sky, low to high, and the snow that falls (in inches with "רגל ומייל לשעה"). */
@Composable
fun WeatherDayLine(d: WeatherDay, modifier: Modifier = Modifier, units: UnitSystem = rememberUnits()) {
    val parts = listOfNotNull(
        skyText(d.sky),
        if (d.minC != null && d.maxC != null) stringResource(R.string.wx_range, d.minC!!, d.maxC!!) else null,
        d.snowCm?.takeIf { it >= WeatherRules.DAY_SNOW_MIN_CM }?.let {
            if (units == UnitSystem.Imperial) stringResource(R.string.wx_day_snow_in, WeatherUnits.inches(it))
            else stringResource(R.string.wx_day_snow, String.format(Locale.US, "%.0f", it))
        },
    )
    Txt(parts.joinToString(" · "), 13f, modifier, color = Ink.Dim)
}
