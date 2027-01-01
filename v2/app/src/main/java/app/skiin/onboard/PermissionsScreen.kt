package app.skiin.onboard

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import app.skiin.R
import app.skiin.core.Rules
import app.skiin.core.units.UnitSystem
import app.skiin.settings.promiseKm
import app.skiin.settings.rememberUnits
import app.skiin.ui.AskDialog
import app.skiin.ui.Card
import app.skiin.ui.DialogCard
import app.skiin.ui.DialogText
import app.skiin.ui.IconBubble
import app.skiin.ui.IconDef
import app.skiin.ui.Icons
import app.skiin.ui.Ink
import app.skiin.ui.LineIcon
import app.skiin.ui.Page
import app.skiin.ui.PrimaryButton
import app.skiin.ui.StepDots
import app.skiin.ui.Tag
import app.skiin.ui.TextLink
import app.skiin.ui.TopBar
import app.skiin.ui.Txt

private val Perm.icon: IconDef
    get() = when (this) {
        Perm.Fine -> Icons.Pin
        Perm.Always -> Icons.PhonePin
        Perm.Notify -> Icons.Bell
        Perm.Battery -> Icons.Battery
    }

private val Perm.title: Int
    get() = when (this) {
        Perm.Fine -> R.string.perm_fine
        Perm.Always -> R.string.perm_always
        Perm.Notify -> R.string.perm_notify
        Perm.Battery -> R.string.perm_battery
    }

private val Perm.why: Int
    get() = when (this) {
        Perm.Fine -> R.string.perm_fine_why
        Perm.Always -> R.string.perm_always_why
        Perm.Notify -> R.string.perm_notify_why
        Perm.Battery -> R.string.perm_battery_why
    }

/** What to choose in the Android window or screen that "אשר" is about to open. */
private val Perm.hint: Int
    get() = when (this) {
        Perm.Fine -> R.string.perm_fine_hint
        Perm.Always -> R.string.perm_always_hint
        Perm.Notify -> R.string.perm_notify_hint
        Perm.Battery -> R.string.perm_battery_hint
    }

private val Perm.settingsHint: Int
    get() = when (this) {
        Perm.Fine -> R.string.perm_fine_settings
        Perm.Always -> R.string.perm_always_settings
        Perm.Notify -> R.string.perm_notify_settings
        Perm.Battery -> R.string.perm_battery_hint
    }

/** What will not work without this permission, as the "מה לא יעבוד" window says it. */
private val Perm.without: Int
    get() = when (this) {
        Perm.Fine -> R.string.perm_fine_without
        Perm.Always -> R.string.perm_always_without
        Perm.Notify -> R.string.perm_notify_without
        Perm.Battery -> R.string.perm_battery_without
    }

/**
 * Step 3 of the first run: the four permissions, one card each, asked one at a time and only on a tap.
 * The screen shows [state] and reports taps; it never talks to Android itself.
 * "המשך" works only when all four are granted; otherwise "המשך בלי להשלים" first says what will not work.
 * Opened again later ([firstRun] false) it has no step dots and ends with "סגור".
 */
@Composable
fun PermissionsScreen(
    state: PermState, firstRun: Boolean, onBack: () -> Unit, onApprove: (Perm) -> Unit, onSkip: (Perm) -> Unit,
    onReopen: (Perm) -> Unit, onDone: () -> Unit,
) {
    var asking by rememberSaveable { mutableStateOf(false) }
    val current = state.current
    Page(
        gap = 16.dp,
        pinnedBottom = 16.dp,
        pinned = {
            if (firstRun) {
                StepDots(3, Rules.ONBOARDING_STEPS)
                Spacer(Modifier.height(16.dp))
                PrimaryButton(stringResource(R.string.perm_continue), onDone, enabled = state.complete)
                if (!state.complete) {
                    Spacer(Modifier.height(4.dp))
                    TextLink(stringResource(R.string.perm_continue_anyway_link), { asking = true }, color = Ink.Dim)
                }
            } else {
                PrimaryButton(stringResource(R.string.close), onBack, arrow = false)
            }
        },
    ) {
        TopBar(stringResource(R.string.perm_bar), onBack)
        Txt(stringResource(R.string.perm_intro), 14.5f, color = Ink.Dim, line = 21.75f)
        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
            for (p in Perm.entries) PermCard(p, state, onApprove, onSkip, onReopen)
        }
        if (current != null) {
            Row(
                Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(Ink.PrimarySoft).padding(horizontal = 14.dp, vertical = 12.dp),
                horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.Top,
            ) {
                LineIcon(Icons.Info, 20.dp, Ink.PrimaryText)
                Txt(
                    stringResource(if (state.needsSettings(current)) current.settingsHint else current.hint), 13.5f,
                    Modifier.weight(1f), color = Ink.PrimaryText, line = 20.25f,
                )
            }
        }
    }
    if (asking) {
        AskDialog(
            stringResource(R.string.perm_missing_title), stringResource(R.string.perm_missing_back), { asking = false },
            stringResource(R.string.perm_missing_go), {
                asking = false
                onDone()
            },
            onOutside = { asking = false },
        ) { MissingBody(state.missing) }
    }
}

/** The "מה לא יעבוד" window as it stands on the screen, for a picture of it. */
@Composable
fun MissingCard(missing: List<Perm>) {
    DialogCard(
        stringResource(R.string.perm_missing_title), stringResource(R.string.perm_missing_back), {},
        dismiss = stringResource(R.string.perm_missing_go),
    ) { MissingBody(missing) }
}

/** One line for every permission that is missing, and where to complete them later. */
@Composable
private fun MissingBody(missing: List<Perm>) {
    for (p in missing) {
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.Top) {
            LineIcon(p.icon, 20.dp, Ink.Warn)
            Column(Modifier.weight(1f)) {
                Txt(stringResource(p.title), 14f, weight = 700, line = 21f)
                Txt(stringResource(p.without), 13.5f, color = Ink.Dim, line = 20.25f)
            }
        }
    }
    DialogText(stringResource(R.string.perm_missing_later), dim = true)
}

@Composable
private fun PermCard(p: Perm, state: PermState, onApprove: (Perm) -> Unit, onSkip: (Perm) -> Unit, onReopen: (Perm) -> Unit) {
    val tag = state.tag(p)
    val isCurrent = p == state.current
    Card(
        Modifier.fillMaxWidth(),
        bg = if (isCurrent) Ink.SurfaceHi else Ink.Surface,
        line = if (isCurrent) Ink.Primary else Ink.Line,
        onClick = if (state.canReopen(p)) ({ onReopen(p) }) else null,
        pad = PaddingValues(14.dp), gap = 12.dp,
    ) {
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.Top) {
            when {
                tag == PermTag.Granted -> IconBubble(p.icon, bg = Ink.GoodSoft, tint = Ink.Good)
                isCurrent -> IconBubble(p.icon)
                else -> IconBubble(p.icon, bg = Ink.SurfaceHi, tint = Ink.Dim)
            }
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Row(
                    Modifier.fillMaxWidth().heightIn(min = 26.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically,
                ) {
                    Txt(stringResource(p.title), 16f, Modifier.weight(1f), weight = 700)
                    PermTagView(tag)
                }
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Txt(stringResource(p.why), 13.5f, color = Ink.Dim, line = 20.25f)
                    if (p == Perm.Always) {
                        // a promise: in imperial units "62 מייל (100 ק״מ)" (spec 11, "יחידות"); metric keeps its words
                        val rule = if (rememberUnits() == UnitSystem.Imperial) stringResource(R.string.perm_always_rule_imperial, promiseKm(Rules.RECORDING_RANGE_KM))
                        else stringResource(R.string.perm_always_rule, Rules.RECORDING_RANGE_KM)
                        Txt(rule, 13.5f, weight = 500, line = 20.25f)
                    }
                    if (p == Perm.Fine && state.coarseOnly && tag != PermTag.Granted) {
                        Txt(stringResource(R.string.perm_fine_coarse), 13.5f, color = Ink.Warn, weight = 500, line = 20.25f)
                    }
                }
            }
        }
        if (isCurrent) {
            PrimaryButton(
                stringResource(if (state.needsSettings(p)) R.string.perm_open_settings else R.string.perm_approve),
                { onApprove(p) }, height = 56.dp, textSize = 17f, arrow = false,
            )
            if (state.canSkip(p)) TextLink(stringResource(R.string.perm_skip), { onSkip(p) }, color = Ink.Dim)
        }
    }
}

@Composable
private fun PermTagView(tag: PermTag) {
    when (tag) {
        PermTag.Granted -> Tag(stringResource(R.string.perm_tag_granted), Ink.GoodSoft, Ink.GoodText, lead = { LineIcon(Icons.Check, 15.dp, Ink.Good) })
        PermTag.Now -> Tag(stringResource(R.string.perm_tag_now), Ink.PrimarySoft, Ink.PrimaryText)
        PermTag.Waiting -> Tag(stringResource(R.string.perm_tag_waiting), Ink.SurfaceHi, Ink.Dim)
        PermTag.Refused -> Tag(stringResource(R.string.perm_tag_refused), Ink.BadSoft, Ink.Bad)
    }
}
