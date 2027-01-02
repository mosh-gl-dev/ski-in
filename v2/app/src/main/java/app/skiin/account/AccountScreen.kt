package app.skiin.account

import androidx.compose.foundation.clickable
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.res.stringArrayResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import app.skiin.R
import app.skiin.ui.AskDialog
import app.skiin.ui.Card
import app.skiin.ui.DialogText
import app.skiin.ui.Icons
import app.skiin.ui.LineIcon
import app.skiin.ui.Ink
import app.skiin.ui.LinkRow
import app.skiin.ui.Page
import app.skiin.ui.PrimaryButton
import app.skiin.ui.RowGroup
import app.skiin.ui.RowLine
import app.skiin.ui.TextLink
import app.skiin.ui.TopBar
import app.skiin.ui.Txt

/** What "החשבון שלי" knows right now. */
data class AccountFacts(
    /** False until the server answered, or while there is no signal. */
    val loaded: Boolean = false,
    val offline: Boolean = false,
    val name: String? = null,
    val backupDays: Int = 0,
    /** "מה שמור עליי בשרת", once asked for. */
    val stored: Stored? = null,
    /** The account moved to another phone and no new one was started here: nothing is asked of the server. */
    val moved: Boolean = false,
)

/** What "החשבון שלי" can ask the route to do. */
class AccountActions(
    val back: () -> Unit = {},
    /** "השם שלי" and "הדמות שלי" both open "הדמות שלי". */
    val avatar: () -> Unit = {},
    val stored: () -> Unit = {},
    val closeStored: () -> Unit = {},
    /** "אמצעי שחזור" (not built yet), "העברה לטלפון חדש", "העברה מטלפון ישן" (app.skiin.handover). */
    val recovery: () -> Unit = {},
    val toNew: () -> Unit = {},
    val fromOld: () -> Unit = {},
    val deleteBackup: () -> Unit = {},
    val deleteAccount: () -> Unit = {},
    /** "התחל חשבון חדש בטלפון הזה", on a phone whose account moved to another phone. */
    val startNew: () -> Unit = {},
)

/**
 * "החשבון שלי" (spec 11): how the app knows the user without a sign-up, what the server keeps, and the two deletions.
 * Without signal the explanation and the deletion of the account still work; the rest says "אין קליטה".
 */
@Composable
fun AccountScreen(f: AccountFacts, act: AccountActions) {
    var askBackup by rememberSaveable { mutableStateOf(false) }
    var askNew by rememberSaveable { mutableStateOf(false) }
    val offline = stringResource(R.string.acc_offline)
    // without an account of this phone there is nothing on the server to show, recover or move out
    val server = !f.offline && !f.moved
    Page(gap = 20.dp) {
        TopBar(stringResource(R.string.set_account), act.back)
        Txt(stringResource(R.string.acc_intro), 14.5f, Modifier.padding(horizontal = 4.dp), color = Ink.Dim, line = 21f)
        if (f.offline) Txt(offline, 13f, Modifier.padding(horizontal = 4.dp), color = Ink.Warn, weight = 700)
        if (f.moved) {
            Card(Modifier.fillMaxWidth(), pad = PaddingValues(16.dp), gap = 8.dp, line = Ink.Warn) {
                Txt(stringResource(R.string.mv_moved_title), 17f, weight = 800, line = 24f)
                Txt(stringResource(R.string.mv_parked_text), 14.5f, color = Ink.Dim, line = 21f)
                TextLink(stringResource(R.string.mv_start_new), onClick = { askNew = true })
            }
        }

        RowGroup(stringResource(R.string.set_account)) {
            LinkRow(
                stringResource(R.string.acc_name), act.avatar,
                value = when {
                    !f.loaded -> null
                    else -> f.name ?: stringResource(R.string.acc_name_none)
                },
                sub = if (!f.loaded && server) stringResource(R.string.acc_loading) else null,
            )
            RowLine()
            LinkRow(stringResource(R.string.more_avatar), act.avatar)
            RowLine()
            LinkRow(stringResource(R.string.acc_stored), act.stored, enabled = server)
        }

        RowGroup(stringResource(R.string.acc_recovery)) {
            LinkRow(stringResource(R.string.acc_recovery), act.recovery, sub = stringResource(R.string.acc_recovery_none), enabled = server)
            RowLine()
            LinkRow(stringResource(R.string.acc_to_new), act.toNew, enabled = server)
            RowLine()
            LinkRow(stringResource(R.string.acc_from_old), act.fromOld, enabled = !f.offline)
        }

        RowGroup(stringResource(R.string.set_data)) {
            if (f.backupDays > 0) {
                LinkRow(stringResource(R.string.acc_delete_backup), { askBackup = true }, enabled = !f.offline)
                RowLine()
            }
            DangerRow(stringResource(R.string.acc_delete), act.deleteAccount)
        }
    }

    if (askBackup) {
        AskDialog(stringResource(R.string.acc_delete_backup), stringResource(R.string.acc_delete_server), {
            askBackup = false
            act.deleteBackup()
        }, stringResource(R.string.cancel), { askBackup = false }) { DialogText(stringResource(R.string.acc_delete_backup_ask)) }
    }
    if (askNew) {
        AskDialog(
            title = stringResource(R.string.mv_start_new), confirm = stringResource(R.string.mv_start_new_go),
            onConfirm = {
                askNew = false
                act.startNew()
            },
            dismiss = stringResource(R.string.cancel), onDismiss = { askNew = false },
        ) { DialogText(stringResource(R.string.mv_start_new_ask)) }
    }
    f.stored?.let { s ->
        AskDialog(stringResource(R.string.acc_stored), stringResource(R.string.close), act.closeStored, null, act.closeStored) {
            StoredList(s)
        }
    }
}

/** "מחיקת החשבון והנתונים": a row in red (spec 11). */
@Composable
private fun DangerRow(title: String, onClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().heightIn(min = 56.dp).clickable(role = Role.Button, onClick = onClick).padding(horizontal = 16.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Txt(title, 15f, Modifier.weight(1f), color = Ink.Bad, weight = 700)
        LineIcon(Icons.Chevron, 18.dp, Ink.Bad)
    }
}

/**
 * One row of "מה שמור עליי בשרת" for each kind the server keeps, with its count ([StoredRules.rows]). The list is
 * longer than a small screen leaves for a dialog, so it scrolls inside it.
 */
@Composable
private fun StoredList(s: Stored) {
    Column(Modifier.heightIn(max = 360.dp).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        for (row in StoredRules.rows(s)) {
            val value = when (row.say) {
                StoredSay.ALWAYS -> stringResource(R.string.stored_always_value)
                StoredSay.YES -> stringResource(R.string.stored_yes)
                StoredSay.NO -> stringResource(R.string.stored_no)
                StoredSay.ON -> stringResource(R.string.stored_on)
                StoredSay.OFF -> stringResource(R.string.stored_off)
                StoredSay.PHONE_ONLY -> stringResource(R.string.stored_phone_only)
                StoredSay.COUNT -> row.count.toString()
            }
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Txt(stringResource(storedTitle(row.kind)), 14f, Modifier.weight(1f), line = 20f)
                Txt(value, 14f, color = Ink.Dim, weight = 700)
            }
        }
    }
}

/** The name of a kind of "מה שמור עליי בשרת", from the string files. */
private fun storedTitle(k: StoredKind): Int = when (k) {
    StoredKind.ALWAYS -> R.string.stored_always
    StoredKind.NAME -> R.string.stored_name
    StoredKind.AVATAR -> R.string.stored_avatar
    StoredKind.GROUP -> R.string.stored_group
    StoredKind.DAYS -> R.string.stored_days
    StoredKind.ITEMS -> R.string.stored_items
    StoredKind.PROPOSALS -> R.string.stored_proposals
    StoredKind.POINTS -> R.string.stored_points
    StoredKind.LANGUAGE -> R.string.stored_language
    StoredKind.PUSH -> R.string.stored_push
    StoredKind.HIDE -> R.string.stored_hide
    StoredKind.WALKIE -> R.string.stored_walkie
    StoredKind.NOTES_OFF -> R.string.stored_notes_off
    StoredKind.TERMS -> R.string.stored_terms
    StoredKind.PLANS -> R.string.stored_plans
}

/**
 * The one confirmation of "מחיקת החשבון והנתונים" (spec 11; spec 10, rule 13): what will be deleted, the sentence on
 * the anonymous routes, and "ייצא קודם את ימי הגלישה", "מחק הכול", "בטל". For a registered partner ([partner]) it adds
 * "אתה שותף רשום. המחיקה מוותרת על הנקודות שלך; מסמכי ההסכם נשמרים כנדרש בחוק".
 */
@Composable
fun AccountDeleteScreen(working: Boolean, onExport: () -> Unit, onDelete: () -> Unit, onCancel: () -> Unit, partner: Boolean = false) {
    // while "מוחק…" shows nothing leaves the screen: the deletion is already on its way and cannot be cancelled
    val nothing: () -> Unit = {}
    val export: () -> Unit = if (working) nothing else onExport
    val cancel: () -> Unit = if (working) nothing else onCancel
    Page(
        gap = 16.dp,
        pinned = {
            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                PrimaryButton(stringResource(if (working) R.string.del_working else R.string.del_all), onDelete, enabled = !working, arrow = false)
                TextLink(stringResource(R.string.del_export), export, color = if (working) Ink.Dim else Ink.Primary)
                TextLink(stringResource(R.string.cancel), cancel, color = Ink.Dim)
            }
        },
    ) {
        TopBar(stringResource(R.string.acc_delete), cancel)
        Card(Modifier.fillMaxWidth(), pad = PaddingValues(16.dp), gap = 8.dp) {
            Txt(stringResource(R.string.del_intro), 15f, weight = 700)
            for (item in stringArrayResource(R.array.del_items)) Txt("• $item", 14.5f, line = 21f)
        }
        if (partner) Txt(stringResource(R.string.del_partner), 14f, Modifier.padding(horizontal = 4.dp), color = Ink.Warn, weight = 700, line = 21f)
        Txt(stringResource(R.string.del_anon), 14f, Modifier.padding(horizontal = 4.dp), color = Ink.Text, weight = 700, line = 21f)
        Txt(stringResource(R.string.del_content), 13f, Modifier.padding(horizontal = 4.dp), color = Ink.Dim, line = 19f)
    }
}
