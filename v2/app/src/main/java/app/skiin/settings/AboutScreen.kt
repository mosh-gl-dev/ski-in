package app.skiin.settings

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.widget.Toast
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import app.skiin.BuildConfig
import app.skiin.R
import app.skiin.ui.Card
import app.skiin.ui.Ink
import app.skiin.ui.LinkRow
import app.skiin.ui.Page
import app.skiin.ui.RowGroup
import app.skiin.ui.RowLine
import app.skiin.ui.TopBar
import app.skiin.ui.Txt

/** One part the app is made of, and its licence. Names of projects and licences are proper names: not translated. */
data class Licence(val name: String, val licence: String, val url: String)

/** The sources and the links of the about screen (spec 11, "אודות"). */
object AboutRules {
    /** "מקור המפות": the page of the OpenStreetMap licence (ODbL). */
    const val MAPS_URL = "https://www.openstreetmap.org/copyright"

    /** "מקור מזג האוויר": the server asks Open-Meteo (v2/server/README.md, "Weather"). */
    const val WEATHER_URL = "https://open-meteo.com/"

    /** Not in the spec ("כתובת הדוא״ל לפניות עוד לא נקבעו"): empty until it is decided; the row says so. */
    const val CONTACT_EMAIL = ""

    /** "רישיונות קוד פתוח": what the app ships and the data it shows. */
    val LICENCES = listOf(
        Licence("OpenStreetMap", "Open Database License (ODbL) 1.0", "https://opendatacommons.org/licenses/odbl/1-0/"),
        Licence("OpenSkiMap", "Open Database License (ODbL) 1.0", "https://openskimap.org/"),
        Licence("Open-Meteo", "CC BY 4.0", "https://creativecommons.org/licenses/by/4.0/"),
        // the cities and the airports of assets/places/places.bin (the travel of a holiday)
        Licence("GeoNames", "CC BY 4.0", "https://creativecommons.org/licenses/by/4.0/"),
        Licence("OurAirports", "Public Domain", "https://ourairports.com/data/"),
        // the ground heights of every map (assets/maps/*.heights.json and the map packs); SRTM where the DEM has none
        Licence("Copernicus DEM GLO-30", "© DLR e.V. 2010-2014, © Airbus Defence and Space GmbH 2014-2018", "https://spacedata.copernicus.eu/collections/copernicus-digital-elevation-model"),
        Licence("SRTM (NASA)", "Public Domain", "https://www.earthdata.nasa.gov/data/instruments/srtm"),
        // the land of the globe (assets/globe/globe.webp, v2/tools/build_globe.py)
        Licence("Natural Earth", "Public Domain", "https://www.naturalearthdata.com/about/terms-of-use/"),
        Licence("Kotlin, kotlinx.coroutines", "Apache License 2.0", "https://www.apache.org/licenses/LICENSE-2.0"),
        Licence("Android Jetpack (Compose, Room, AndroidX)", "Apache License 2.0", "https://www.apache.org/licenses/LICENSE-2.0"),
        Licence("Heebo", "SIL Open Font License 1.1", "https://openfontlicense.org/"),
    )
}

/** "אודות ומקורות מידע": the version (a long press copies it), the sources of maps and weather, the licences, contact. */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun AboutScreen(onBack: () -> Unit, onLicences: () -> Unit) {
    val ctx = LocalContext.current
    val version = BuildConfig.VERSION_NAME
    Page(gap = 20.dp) {
        TopBar(stringResource(R.string.set_about_row), onBack)
        Card(
            Modifier.fillMaxWidth().combinedClickable(onClick = {}, onLongClick = { copy(ctx, version) }),
            pad = PaddingValues(16.dp), gap = 4.dp,
        ) {
            Txt(stringResource(R.string.app_name), 22f, weight = 900)
            Txt(stringResource(R.string.about_version, version, BuildConfig.VERSION_CODE), 15f, color = Ink.Text, weight = 500)
            Txt(stringResource(R.string.about_version_hint), 12.5f, color = Ink.Dim)
        }
        RowGroup(stringResource(R.string.set_about)) {
            LinkRow(stringResource(R.string.about_maps), { browse(ctx, AboutRules.MAPS_URL) }, value = stringResource(R.string.about_maps_value))
            RowLine()
            LinkRow(stringResource(R.string.about_weather), { browse(ctx, AboutRules.WEATHER_URL) }, value = stringResource(R.string.about_weather_value))
            RowLine()
            LinkRow(stringResource(R.string.about_licences), onLicences)
            RowLine()
            val mail = AboutRules.CONTACT_EMAIL
            val subject = stringResource(R.string.about_mail_subject, version)
            LinkRow(
                stringResource(R.string.about_write), { write(ctx, mail, subject) }, enabled = mail.isNotEmpty(),
                value = mail.ifEmpty { null }, sub = if (mail.isEmpty()) stringResource(R.string.about_write_none) else null,
            )
        }
        Txt(stringResource(R.string.about_maps_credit), 12.5f, Modifier.padding(horizontal = 4.dp), color = Ink.Dim, line = 18f)
        Txt(stringResource(R.string.about_weather_credit), 12.5f, Modifier.padding(horizontal = 4.dp), color = Ink.Dim, line = 18f)
        // CC BY 4.0 asks for the source, the licence and a word that the data was changed
        Txt(stringResource(R.string.about_places_credit), 12.5f, Modifier.padding(horizontal = 4.dp), color = Ink.Dim, line = 18f)
        // the Copernicus DEM licence asks for its notice wherever the heights are used
        Txt(stringResource(R.string.w7_about_ground_credit), 12.5f, Modifier.padding(horizontal = 4.dp), color = Ink.Dim, line = 18f)
    }
}

/** "רישיונות קוד פתוח": a list inside the app; a row opens the licence's text in the browser. */
@Composable
fun LicencesScreen(onBack: () -> Unit) {
    val ctx = LocalContext.current
    Page(gap = 20.dp) {
        TopBar(stringResource(R.string.licences_title), onBack)
        Txt(stringResource(R.string.licences_intro), 13f, Modifier.padding(horizontal = 4.dp), color = Ink.Dim, line = 19f)
        RowGroup(stringResource(R.string.about_licences)) {
            AboutRules.LICENCES.forEachIndexed { i, l ->
                if (i > 0) RowLine()
                LinkRow(l.name, { browse(ctx, l.url) }, sub = l.licence)
            }
        }
    }
}

private fun copy(ctx: Context, text: String) {
    val cm = ctx.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager ?: return
    cm.setPrimaryClip(ClipData.newPlainText(ctx.getString(R.string.app_name), text))
    Toast.makeText(ctx, R.string.about_copied, Toast.LENGTH_SHORT).show()
}

/** Without signal the browser shows its own error (spec 11). */
private fun browse(ctx: Context, url: String) {
    try {
        ctx.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    } catch (_: Throwable) {
    }
}

private fun write(ctx: Context, to: String, subject: String) {
    if (to.isEmpty()) return
    try {
        val i = Intent(Intent.ACTION_SENDTO, Uri.parse("mailto:")).putExtra(Intent.EXTRA_EMAIL, arrayOf(to)).putExtra(Intent.EXTRA_SUBJECT, subject)
        ctx.startActivity(i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    } catch (_: Throwable) {
    }
}
