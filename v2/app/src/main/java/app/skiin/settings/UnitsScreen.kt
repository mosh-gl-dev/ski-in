package app.skiin.settings

import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import app.skiin.R
import app.skiin.core.units.UnitRules
import app.skiin.core.units.UnitSystem
import app.skiin.core.units.Units
import app.skiin.ui.Card
import app.skiin.ui.Dot
import app.skiin.ui.InfoRow
import app.skiin.ui.Ink
import app.skiin.ui.Page
import app.skiin.ui.RowGroup
import app.skiin.ui.RowLine
import app.skiin.ui.TopBar
import app.skiin.ui.Txt

/**
 * "יחידות" (spec 11): two systems and no mixing, saved the moment one is tapped. The sample row ("122 ק״מ ·
 * 23,000 מ׳") follows the choice; the values behind it never change, so going back to metric is exact.
 */
@Composable
fun UnitsScreen(sys: UnitSystem, onPick: (UnitSystem) -> Unit, onBack: () -> Unit) {
    Page(gap = 20.dp) {
        TopBar(stringResource(R.string.set_units), onBack)
        RowGroup(stringResource(R.string.set_units)) {
            Choice(stringResource(R.string.set_units_metric), sys == UnitSystem.Metric) { onPick(UnitSystem.Metric) }
            RowLine()
            Choice(stringResource(R.string.units_imperial), sys == UnitSystem.Imperial) { onPick(UnitSystem.Imperial) }
        }
        Card(Modifier.fillMaxWidth(), pad = PaddingValues(16.dp), gap = 6.dp) {
            Txt(stringResource(R.string.units_sample_title), 13f, color = Ink.Dim, weight = 700)
            val km = shown(Units.km(UnitRules.SAMPLE_KM * 1000, sys))
            val drop = shown(Units.height(UnitRules.SAMPLE_DROP_M, sys))
            Txt(stringResource(R.string.units_sample, km, drop), 20f, weight = 800)
        }
        Txt(stringResource(R.string.units_note), 13f, Modifier.padding(horizontal = 4.dp), color = Ink.Dim, line = 19f)
    }
}

@Composable
private fun Choice(title: String, selected: Boolean, onClick: () -> Unit) {
    InfoRow(
        title, Modifier.selectable(selected, role = Role.RadioButton, onClick = onClick), bold = selected,
        lead = {
            Box(Modifier.size(22.dp).border(2.dp, if (selected) Ink.Primary else Ink.Dim, CircleShape), contentAlignment = Alignment.Center) {
                if (selected) Dot(Ink.Primary, 12.dp)
            }
        },
    )
}

/** "יחידות" with the saved choice behind it. */
@Composable
fun UnitsRoute(onBack: () -> Unit) {
    val ctx = LocalContext.current
    UnitsScreen(rememberUnits(), { AppUnits.set(ctx, it) }, onBack)
}
