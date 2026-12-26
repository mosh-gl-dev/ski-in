package app.skiin.settings

import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import app.skiin.R
import app.skiin.ui.Card
import app.skiin.ui.InfoRow
import app.skiin.ui.Ink
import app.skiin.ui.Page
import app.skiin.ui.PillButton
import app.skiin.ui.RowLine
import app.skiin.ui.SwitchRow
import app.skiin.ui.TopBar

/** What the notifications screen shows besides the saved switches: what Android allows right now. */
data class NoteFacts(
    /** Android's notification permission (and the app's notifications not off as a whole). */
    val permission: Boolean = true,
    /** The switches whose channel is blocked in the system settings. */
    val blocked: Set<NoteSwitch> = emptySet(),
)

/** What the notifications screen can ask the shell to do. */
class NoteActions(
    val back: () -> Unit = {},
    val change: (NoteSwitch, Boolean) -> Unit = { _, _ -> },
    /** Android's screen of one channel: the tap on a switch whose channel is blocked. */
    val openChannel: (NoteSwitch) -> Unit = {},
    /** Android's notification settings of the app: "פתח הגדרות". */
    val openSettings: () -> Unit = {},
)

/**
 * "התראות" (spec 11, "מסכי המשנה של ההגדרות"; the list is spec 10, rule 8): the permanent notification of the
 * recording as a row without a switch, then one switch per group of notifications, in the order of the spec.
 * A change is saved at once, like everywhere in the settings.
 */
@Composable
fun NotificationsScreen(on: (NoteSwitch) -> Boolean, f: NoteFacts, act: NoteActions) {
    Page(gap = 20.dp) {
        TopBar(stringResource(R.string.set_notifications), act.back, backIcon = 22.dp)

        if (!f.permission) {
            Card(Modifier.fillMaxWidth(), bg = Ink.AmberSoft) {
                InfoRow(stringResource(R.string.notes_blocked), bold = true) {
                    PillButton(stringResource(R.string.notes_open_settings), Ink.Surface, Ink.Warn, act.openSettings)
                }
            }
        }

        Card(Modifier.fillMaxWidth()) {
            InfoRow(stringResource(R.string.notes_fixed), sub = stringResource(R.string.notes_fixed_sub))
            for (s in NoteSwitch.entries) {
                RowLine()
                SwitchLine(s, NoteRow.of(on(s), f.permission, s in f.blocked), act)
            }
        }
        Spacer(Modifier.height(4.dp))
    }
}

@Composable
private fun SwitchLine(s: NoteSwitch, row: NoteRow, act: NoteActions) {
    val sub = when {
        row.offInPhone -> stringResource(R.string.notes_off_in_phone)
        s.sub != null -> stringResource(s.sub)
        else -> null
    }
    SwitchRow(
        stringResource(s.title), row.checked,
        {
            when (row.tap) {
                NoteTap.Toggle -> act.change(s, it)
                NoteTap.OpenChannel -> act.openChannel(s)
                NoteTap.Nothing -> {}
            }
        },
        sub = sub,
        subColor = if (row.offInPhone) Ink.Warn else Ink.Dim, subWeight = if (row.offInPhone) 700 else 400,
        enabled = row.enabled,
    )
}
