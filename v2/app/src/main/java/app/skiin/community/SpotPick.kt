package app.skiin.community

import android.content.Context
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import app.skiin.R
import app.skiin.core.planner.MapSpot
import app.skiin.core.planner.MapSpots
import app.skiin.core.planner.SpotKind
import app.skiin.core.planner.foldName
import app.skiin.core.sitedoc.SiteDocParser
import app.skiin.map.MapFiles
import app.skiin.ui.Card
import app.skiin.ui.Ink
import app.skiin.ui.RowLine
import app.skiin.ui.SkiInTheme
import app.skiin.ui.TextInput
import app.skiin.ui.TextLink
import app.skiin.ui.Txt

/**
 * What a point picked on the map is for (spec 10, rule 12, "בחירת נקודה": "איפה על ההר" בהוספת מידע, "נקודה במפה"
 * בבחירת יעד). The screen that opens the map names it, and only the same purpose takes the point back.
 */
enum class PickFor {
    /** "איפה על ההר" of "הוספת מידע" (spec 07). */
    INFO,
    /** "בחר נקודה במפה" of the list a destination is picked from. */
    NAV_DEST,
    /** The same row of the list a start is picked from. */
    NAV_START;

    /** A point of a route: it must be one the planner can lead to or from. */
    val route: Boolean get() = this != INFO
}

/**
 * The hook for the map's "בחירת נקודה" mode, the same way as SitePick: the map opened by Dest.MapPick sets [chosen]
 * (lat, lon) for the caller's site and purpose ([PickFor]) with "בחר נקודה זו" and goes back; the caller takes it when
 * it is shown again. [near] is the run, lift station or place nearest the point with its kind ("מסלול · 81"), as the
 * map's card showed it, or "נקודה במפה" when the map names nothing: the form shows it on the button, and the plan
 * screen as the name of the start or the destination. [SpotPickDialog] is the list the form picked from before the
 * map had the mode.
 */
object PointPick {
    @Volatile
    var chosen: Pair<Double, Double>? = null
    /** The name that goes with [chosen]; null when nobody set one, and then the caller names the point itself. */
    @Volatile
    var near: String? = null
    /** The site [chosen] was picked on. */
    @Volatile
    var site: String? = null
    /** What [chosen] was picked for. */
    @Volatile
    var purpose: PickFor = PickFor.INFO

    /** The map's "בחר נקודה זו". */
    fun choose(site: String, lat: Double, lon: Double, near: String, purpose: PickFor = PickFor.INFO) {
        this.site = site
        this.near = near
        this.purpose = purpose
        chosen = lat to lon
    }

    /**
     * The point picked for [site] and [purpose], taken once: its latitude, longitude and name (null: not named by
     * the map). Null when there is none. A point picked for another purpose is left for the screen that asked for
     * it; one of the same purpose picked on another site is dropped.
     */
    fun take(site: String, purpose: PickFor = PickFor.INFO): Triple<Double, Double, String?>? {
        val p = chosen ?: return null
        if (this.purpose != purpose) return null
        val of = this.site
        val name = near
        chosen = null
        near = null
        this.site = null
        this.purpose = PickFor.INFO
        return if (of == null || of == site) Triple(p.first, p.second, name) else null
    }
}

/** The named spots of a site's map on the phone; empty without the map or when it cannot be read. Blocking. */
internal fun spotsOf(ctx: Context, site: String): List<MapSpot> = runCatching {
    MapFiles.docText(ctx, site)?.let { MapSpots.of(SiteDocParser.parse(it)) }
}.getOrNull().orEmpty()

/** A spot as the list and the form's button name it. */
@Composable
internal fun spotLabel(s: MapSpot): String = when (s.kind) {
    SpotKind.LIFT_BOTTOM -> stringResource(R.string.spot_lift_bottom, s.name)
    SpotKind.LIFT_TOP -> stringResource(R.string.spot_lift_top, s.name)
    SpotKind.RUN -> stringResource(R.string.spot_run, s.name)
    SpotKind.PLACE -> stringResource(R.string.spot_place, s.name)
}

/** The list of the map's named spots with a search over their names. */
@Composable
internal fun SpotPickDialog(spots: List<MapSpot>, pick: (MapSpot) -> Unit, close: () -> Unit) {
    var q by remember { mutableStateOf("") }
    Dialog(onDismissRequest = close) {
        SkiInTheme {
            Card(Modifier.fillMaxWidth(), radius = 26.dp, bg = Ink.SurfaceHi, line = Ink.LineHi, pad = PaddingValues(16.dp), gap = 10.dp) {
                Txt(stringResource(R.string.spot_title), 20f, weight = 800)
                TextInput(q, { q = it }, stringResource(R.string.spot_search), maxLength = 40)
                val f = foldName(q)
                val shown = if (f.isEmpty()) spots else spots.filter { foldName(it.name).contains(f) }
                Column(Modifier.fillMaxWidth().heightIn(max = 380.dp).verticalScroll(rememberScrollState())) {
                    if (shown.isEmpty()) Txt(stringResource(R.string.spot_none), 14f, Modifier.padding(12.dp), color = Ink.Dim)
                    shown.forEachIndexed { i, s ->
                        if (i > 0) RowLine()
                        Txt(
                            spotLabel(s), 15f,
                            Modifier.fillMaxWidth().heightIn(min = 48.dp).clickable(role = Role.Button) { pick(s) }.padding(horizontal = 8.dp, vertical = 13.dp),
                            maxLines = 1,
                        )
                    }
                }
                TextLink(stringResource(R.string.plan_mine_close), close, color = Ink.Dim)
            }
        }
    }
}
