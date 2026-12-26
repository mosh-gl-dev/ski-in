package app.skiin.nav

import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import app.skiin.R
import app.skiin.core.Rules
import app.skiin.core.nav.LegWindow
import app.skiin.core.nav.NavRoute
import app.skiin.ui.Card
import app.skiin.ui.Ink
import app.skiin.ui.LinkRow
import app.skiin.ui.Page
import app.skiin.ui.RowGroup
import app.skiin.ui.RowLine
import app.skiin.ui.TopBar
import app.skiin.ui.Txt

/** What the simulation screen shows: the way that will be replayed, or why there is none. */
class NavSimView(val loading: Boolean, val from: String?, val to: String?, val route: NavRoute?)

/**
 * "הדמיית ניווט", under More > "פיתוח": replays a way as if someone skied it, twenty times faster than life,
 * through the same guidance as a real day: the screen, the voice and the line on the lock screen. The way is
 * the one chosen on the plan screen, or one of this site when nothing was chosen.
 */
@Composable
fun NavSimScreen(v: NavSimView, onBack: () -> Unit, onStart: (SimKind) -> Unit) {
    Page(gap = 16.dp) {
        TopBar(stringResource(R.string.nav_sim_title), onBack)
        Txt(stringResource(R.string.nav_sim_sub), 14.5f, color = Ink.Dim, line = 21f)
        val route = v.route
        when {
            v.loading -> Txt(stringResource(R.string.nav_sim_loading), 14.5f, color = Ink.Dim)
            route == null || route.legs.isEmpty() -> Txt(stringResource(R.string.nav_sim_no_route), 14.5f, color = Ink.Dim, line = 21f)
            else -> {
                Card(Modifier.fillMaxWidth(), radius = 22.dp, bg = Ink.SurfaceHi, pad = PaddingValues(horizontal = 12.dp, vertical = 12.dp), gap = 6.dp) {
                    Txt(stringResource(R.string.nav_sim_ends, v.from ?: "", v.to ?: ""), 16f, weight = 800, line = 22f, maxLines = 2)
                    Txt(
                        stringResource(R.string.nav_sim_sums, route.totalMinutes, liftCount(route.liftCount), route.totalMinutes * 60 / Rules.NAV_SIM_SPEEDUP),
                        13.5f, color = Ink.Dim, maxLines = 1,
                    )
                    val window = LegWindow.plan(route.legs.size)
                    LegStrip(route.legs, window, Modifier.padding(top = 4.dp))
                    LegProfile(route.legs, window, 46.dp)
                }
                RowGroup(stringResource(R.string.nav_sim_route)) {
                    LinkRow(stringResource(R.string.nav_sim_plain), { onStart(SimKind.PLAIN) }, sub = stringResource(R.string.nav_sim_plain_sub))
                    RowLine()
                    LinkRow(stringResource(R.string.nav_sim_wrong), { onStart(SimKind.WRONG_TURN) }, sub = stringResource(R.string.nav_sim_wrong_sub))
                }
            }
        }
    }
}
