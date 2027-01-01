package app.skiin.avatar

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import app.skiin.R
import app.skiin.core.avatar.Age
import app.skiin.core.avatar.Avatar
import app.skiin.core.avatar.Choice
import app.skiin.core.avatar.Gloves
import app.skiin.core.avatar.Helmet
import app.skiin.core.avatar.Jacket
import app.skiin.core.avatar.Lens
import app.skiin.core.avatar.Pants
import app.skiin.core.avatar.Shade
import app.skiin.core.avatar.Skin
import app.skiin.core.avatar.Skis
import app.skiin.core.avatar.Who
import app.skiin.ui.Card
import app.skiin.ui.ChoiceChip
import app.skiin.ui.DialogText
import app.skiin.ui.Ink
import app.skiin.ui.Page
import app.skiin.ui.PillButton
import app.skiin.ui.PrimaryButton
import app.skiin.ui.RowLine
import app.skiin.ui.SkiInTheme
import app.skiin.ui.TextInput
import app.skiin.ui.TextLink
import app.skiin.ui.TopBar
import app.skiin.ui.Txt

/** What the screen reports; the route decides what each means. */
class AvatarActions(
    val back: () -> Unit,
    val name: (String) -> Unit,
    val pick: (Avatar) -> Unit,
    val surprise: () -> Unit,
    val save: () -> Unit,
)

/**
 * "הדמות שלי" (spec 05): "השם שלי" at the top, the turning figure with "הפתע אותי" over it, the nine rows, and "שמור"
 * at the bottom. Every row has exactly one choice, ringed and named beside the row's title. [preview] draws the
 * figure (the 3D view on a phone, anything in a picture test).
 */
@Composable
fun AvatarScreen(
    edit: AvatarEdit,
    nameError: Boolean,
    saveFailed: Boolean,
    act: AvatarActions,
    nameFocus: FocusRequester? = null,
    /** The screen was opened to give a name (spec 10, rule 2): an empty one is an error too. */
    nameNeeded: Boolean = false,
    preview: @Composable (Modifier) -> Unit,
) {
    val a = edit.avatar
    Page(
        pinned = {
            if (saveFailed) Txt(stringResource(R.string.av_save_failed), 14f, Modifier.padding(bottom = 8.dp), color = Ink.Bad, weight = 700)
            PrimaryButton(stringResource(R.string.av_save), act.save, arrow = false)
        },
    ) {
        TopBar(stringResource(R.string.av_title), act.back)
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Txt(stringResource(R.string.av_name), 13f, Modifier.padding(horizontal = 4.dp), color = Ink.Dim, weight = 700)
            TextInput(
                edit.name, act.name, stringResource(R.string.av_name_hint),
                if (nameFocus != null) Modifier.focusRequester(nameFocus) else Modifier,
                maxLength = app.skiin.core.avatar.AvatarRules.NAME_MAX,
            )
            if (nameError && !edit.nameOkFor(nameNeeded)) Txt(stringResource(R.string.av_name_bad), 13f, Modifier.padding(horizontal = 4.dp), color = Ink.Bad)
        }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
            PillButton(stringResource(R.string.av_surprise), Ink.SurfaceHi, Ink.Text, act.surprise)
        }
        preview(Modifier.fillMaxWidth().height(AvatarUi.PREVIEW_DP.dp))
        Card(Modifier.fillMaxWidth()) {
            ChipRow(R.string.av_row_who, Who.entries, a.who) { act.pick(a.copy(who = it)) }
            RowLine()
            ChipRow(R.string.av_row_age, Age.entries, a.age) { act.pick(a.copy(age = it)) }
            RowLine()
            ShadeRow(R.string.av_row_skin, Skin.entries, a.skin) { act.pick(a.copy(skin = it)) }
            RowLine()
            ShadeRow(R.string.av_row_helmet, Helmet.entries, a.helmet) { act.pick(a.copy(helmet = it)) }
            RowLine()
            ShadeRow(R.string.av_row_lens, Lens.entries, a.lens) { act.pick(a.copy(lens = it)) }
            RowLine()
            ShadeRow(R.string.av_row_jacket, Jacket.entries, a.jacket) { act.pick(a.copy(jacket = it)) }
            RowLine()
            ShadeRow(R.string.av_row_gloves, Gloves.entries, a.gloves) { act.pick(a.copy(gloves = it)) }
            RowLine()
            ShadeRow(R.string.av_row_pants, Pants.entries, a.pants) { act.pick(a.copy(pants = it)) }
            RowLine()
            ShadeRow(R.string.av_row_skis, Skis.entries, a.skis) { act.pick(a.copy(skis = it)) }
        }
    }
}

/** A row's title with the name of its choice beside it ("מעיל · סגול": the colour is never the only sign). */
@Composable
private fun RowTitle(title: Int, chosen: Choice) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Txt(stringResource(title), 15f, weight = 700)
        Spacer(Modifier.width(8.dp))
        Txt(stringResource(AvatarText.of(chosen)), 14f, color = Ink.Dim, weight = 500)
    }
}

@Composable
private fun <T : Choice> ChipRow(title: Int, row: List<T>, chosen: T, pick: (T) -> Unit) {
    Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        RowTitle(title, chosen)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            for (c in row) ChoiceChip(stringResource(AvatarText.of(c)), c == chosen, { pick(c) }, Modifier.weight(1f))
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun <T : Shade> ShadeRow(title: Int, row: List<T>, chosen: T, pick: (T) -> Unit) {
    val rowName = stringResource(title)
    Column(Modifier.padding(PaddingValues(start = 14.dp, end = 14.dp, top = 14.dp, bottom = 8.dp)), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        RowTitle(title, chosen)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(2.dp)) {
            for (c in row) Swatch(c, c == chosen, stringResource(R.string.av_choice_a11y, rowName, stringResource(AvatarText.of(c)))) { pick(c) }
        }
    }
}

/** One colour of a row: a circle in a 44 dp touch area, ringed when chosen. The clear lens is a glass circle. */
@Composable
private fun Swatch(c: Shade, selected: Boolean, label: String, onClick: () -> Unit) {
    val clear = c is Lens && c.clear
    val fill = Color(c.argb).let { if (clear) it.copy(alpha = AvatarUi.CLEAR_SWATCH_ALPHA) else it }
    Box(
        Modifier.size(AvatarUi.SWATCH_TOUCH_DP.dp).clip(CircleShape)
            .clickable(role = Role.RadioButton, onClick = onClick)
            .semantics {
                contentDescription = label
                this.selected = selected
            },
        contentAlignment = Alignment.Center,
    ) {
        if (selected) Box(Modifier.size(AvatarUi.SWATCH_RING_DP.dp).border(AvatarUi.SWATCH_RING_STROKE_DP.dp, Ink.Primary, CircleShape))
        // the hairline lets the white and the black circles read on the dark card
        Box(Modifier.size(AvatarUi.SWATCH_DP.dp).clip(CircleShape).background(fill).border(1.dp, Ink.LineHi, CircleShape))
    }
}

/** "לצאת בלי לשמור?" (spec 05; spec 10, rule 10) with its three answers. Back and a tap outside keep editing. */
@Composable
fun LeaveAsk(save: () -> Unit, discard: () -> Unit, stay: () -> Unit) {
    Dialog(onDismissRequest = stay) {
        SkiInTheme {
            Card(Modifier.fillMaxWidth(), radius = 26.dp, bg = Ink.SurfaceHi, line = Ink.LineHi, pad = PaddingValues(20.dp), gap = 14.dp) {
                Txt(stringResource(R.string.av_leave_title), 20f, weight = 800, line = 26f)
                DialogText(stringResource(R.string.av_leave_body))
                Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    PrimaryButton(stringResource(R.string.av_leave_save), save, height = 56.dp, textSize = 17f, arrow = false)
                    TextLink(stringResource(R.string.av_leave_discard), discard, color = Ink.Bad)
                    TextLink(stringResource(R.string.av_leave_stay), stay, color = Ink.Dim)
                }
            }
        }
    }
}
