package app.skiin.onboard

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import app.skiin.R
import app.skiin.core.Rules
import app.skiin.core.packs.PackLevel
import app.skiin.core.packs.PackNet
import app.skiin.packs.LevelPicker
import app.skiin.packs.PackText
import app.skiin.ui.Card
import app.skiin.ui.Icons
import app.skiin.ui.InfoRow
import app.skiin.ui.Ink
import app.skiin.ui.LineIcon
import app.skiin.ui.Page
import app.skiin.ui.PrimaryButton
import app.skiin.ui.RowLine
import app.skiin.ui.StepDots
import app.skiin.ui.TextLink
import app.skiin.ui.TopBar
import app.skiin.ui.Txt
import androidx.compose.foundation.layout.fillMaxWidth

/** One country of the list: its name, its sites and the size of its pack. */
class MainRowView(val cc: String, val name: String, val sites: Int, val bytes: Long, val here: Boolean)

/** What "איפה אתה גולש בעיקר" shows. */
class MainCountriesView(
    /** The fourth step of the first run (step dots, "הורד והמשך"), or opened again from "מפות ואחסון". */
    val firstRun: Boolean,
    val rows: List<MainRowView>,
    val chosen: Set<String>,
    /**
     * "נבחרו 2 מדינות · [X] MB": the sum of the whole MB the chosen rows show, so that it always equals them ("סכום
     * שווה לשני הגדלים"), not the rounded sum of their bytes.
     */
    val mb: Long,
    /** "חסרים [X] MB" for the chosen countries, 0 when there is room. */
    val shortMb: Long,
    val net: PackNet,
    /**
     * Nothing to choose from: the server's list was never read and the catalogue of the APK is unreadable. With a
     * healthy APK this is never true: the list shows offline from the bundled catalogue (spec 11).
     */
    val noIndex: Boolean,
    /** The picker: the detail level the marked countries download at; the sizes of the rows are at this level. */
    val level: PackLevel = PackLevel.Light,
)

class MainCountriesActions(
    val back: () -> Unit = {},
    val toggle: (String) -> Unit = {},
    /** "הורד והמשך" / "שמור והורד". */
    val go: () -> Unit = {},
    /** "הורד עכשיו גם בסלולר". */
    val cellular: () -> Unit = {},
    /** "אבחר אחר כך" (first run) or "שמור בלי להוריד". */
    val later: () -> Unit = {},
    /** The picker "קלה" / "מלאה". */
    val level: (PackLevel) -> Unit = {},
)

/**
 * "איפה אתה גולש בעיקר" (spec 11): the countries with a map pack, to mark the ones to download now. The choice is
 * also kept as a preference (the globe opens on the first). The picker "קלה"/"מלאה" sets the detail level of the
 * marked countries, and the sizes of the rows follow it.
 */
@Composable
fun MainCountriesScreen(view: MainCountriesView, act: MainCountriesActions) {
    val any = view.chosen.isNotEmpty()
    val canGo = any && view.net != PackNet.None && view.shortMb == 0L
    Page(
        gap = 14.dp,
        pinnedBottom = 16.dp,
        pinned = {
            if (view.firstRun) {
                StepDots(Rules.ONBOARDING_STEPS, Rules.ONBOARDING_STEPS)
                Spacer(Modifier.height(16.dp))
            }
            PrimaryButton(stringResource(if (view.firstRun) R.string.pack_main_go else R.string.pack_main_save), act.go, enabled = canGo)
            if (any && view.net == PackNet.Cellular && view.shortMb == 0L) {
                TextLink(stringResource(R.string.pack_main_cellular), act.cellular)
            }
            TextLink(stringResource(if (view.firstRun) R.string.pack_main_later else R.string.pack_main_save_only), act.later, color = Ink.Dim)
        },
    ) {
        TopBar(stringResource(R.string.pack_main_title), act.back)
        Txt(stringResource(R.string.pack_main_sub), 14.5f, color = Ink.Dim, line = 21.75f)
        if (view.noIndex) {
            Txt(stringResource(R.string.pack_main_no_list), 14.5f, color = Ink.Dim, line = 21f)
        } else {
            Card(Modifier.fillMaxWidth()) {
                view.rows.forEachIndexed { i, r ->
                    if (i > 0) RowLine()
                    CountryCheck(r, r.cc in view.chosen) { act.toggle(r.cc) }
                }
            }
            Card(Modifier.fillMaxWidth()) {
                LevelPicker(stringResource(R.string.pack_level_pick), view.level, onPick = act.level)
            }
        }
        if (any) {
            Txt(pluralStringResource(R.plurals.pack_main_summary, view.chosen.size, view.chosen.size, PackText.mbWhole(view.mb)), 15f, weight = 700)
        }
        when {
            view.net == PackNet.None -> Txt(stringResource(R.string.pack_offline), 13.5f, color = Ink.Warn, line = 20f)
            any && view.shortMb > 0 -> Txt(stringResource(R.string.pack_no_space, PackText.mbWhole(view.shortMb)), 13.5f, color = Ink.Bad, line = 20f)
            view.net == PackNet.Cellular -> Txt(stringResource(R.string.pack_main_wifi), 13.5f, color = Ink.Dim, line = 20f)
        }
    }
}

/** A country row with its check box; the whole row toggles. */
@Composable
private fun CountryCheck(r: MainRowView, on: Boolean, toggle: () -> Unit) {
    val label = stringResource(R.string.pack_check, r.name)
    val sub = stringResource(R.string.pack_main_row_sub, pluralStringResource(R.plurals.pack_sites, r.sites, r.sites), PackText.mb(r.bytes))
    InfoRow(
        r.name,
        Modifier.toggleable(on, role = Role.Checkbox, onValueChange = { toggle() }).semantics { contentDescription = label },
        sub = if (r.here) stringResource(R.string.pack_main_row_sub, sub, stringResource(R.string.pack_main_here)) else sub,
    ) {
        val shape = RoundedCornerShape(7.dp)
        Box(
            Modifier.size(26.dp).clip(shape).background(if (on) Ink.Primary else Ink.SurfaceHi)
                .border(1.5.dp, if (on) Ink.Primary else Ink.LineHi, shape),
            contentAlignment = Alignment.Center,
        ) { if (on) LineIcon(Icons.Check, 18.dp, Ink.OnPrimary) }
    }
}
