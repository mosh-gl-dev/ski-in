package app.skiin.transfer

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import app.skiin.R
import app.skiin.core.transfer.TransferRules
import app.skiin.ui.AskDialog
import app.skiin.ui.Card
import app.skiin.ui.DialogText
import app.skiin.ui.InfoRow
import app.skiin.ui.Ink
import app.skiin.ui.LinkRow
import app.skiin.ui.Page
import app.skiin.ui.PillButton
import app.skiin.ui.RowGroup
import app.skiin.ui.RowLine
import app.skiin.ui.TextLink
import app.skiin.ui.TopBar
import app.skiin.ui.Txt

/** What the transfer screen can ask the route to do. */
class TransferActions(
    val back: () -> Unit = {},
    val sync: () -> Unit = {},
    /** After the privacy warning: open Android's save dialog. */
    val export: () -> Unit = {},
    /** Android's file picker. */
    val import: () -> Unit = {},
    val restore: () -> Unit = {},
    val backupCell: () -> Unit = {},
    val stop: () -> Unit = {},
    val dismiss: () -> Unit = {},
    val importGo: () -> Unit = {},
    val restoreGo: () -> Unit = {},
    val cellular: (Boolean) -> Unit = {},
    /** "הוסף אמצעי שחזור": "החשבון שלי". */
    val account: () -> Unit = {},
    /** Development builds only: the first app's recording file (Dest.DevImport). */
    val firstApp: (() -> Unit)? = null,
)

/**
 * "ייצוא, ייבוא, גיבוי ושחזור" (spec 11) on one screen: the backup line, "סנכרון", "שחזור מגיבוי", "ייצוא" and
 * "ייבוא", the progress of the running flow with "עצור", its result, and the questions before export, import and a
 * transfer on mobile data. [exportWarn] opens the privacy warning at once (from the settings row "ייצוא").
 */
@Composable
fun TransferScreen(t: TransferState, b: BackupFacts, act: TransferActions, exportWarn: Boolean = false) {
    var warn by rememberSaveable { mutableStateOf(exportWarn) }
    val idle = t.busy == null
    Page(gap = 20.dp) {
        TopBar(stringResource(R.string.tr_title), act.back)
        if (!idle || t.note != null) Progress(t, act)

        RowGroup(stringResource(R.string.set_backup)) {
            InfoRow(
                b.status, below = {
                    if (b.warn != null) {
                        Txt(b.warn, 12.5f, color = Ink.Warn, weight = 700, line = 18f)
                        TextLink(stringResource(R.string.tr_backup_cell), act.backupCell, color = Ink.Primary)
                    }
                },
            )
            RowLine()
            LinkRow(
                stringResource(R.string.set_sync), act.sync, enabled = idle,
                sub = stringResource(if (t.busy == Flow.Sync) R.string.tr_syncing else R.string.tr_sync_sub),
            )
            RowLine()
            LinkRow(stringResource(R.string.set_restore), act.restore, enabled = idle, sub = stringResource(R.string.tr_restore_sub))
        }
        TextLink(stringResource(R.string.tr_add_recovery), act.account, color = Ink.Dim)

        RowGroup(stringResource(R.string.more_transfer)) {
            LinkRow(
                stringResource(R.string.set_export), { warn = true }, enabled = idle && b.hasSkiDays,
                sub = stringResource(if (b.hasSkiDays) R.string.tr_export_sub else R.string.set_export_none),
            )
            RowLine()
            LinkRow(stringResource(R.string.set_import), act.import, enabled = idle, sub = stringResource(R.string.tr_import_sub))
            act.firstApp?.let {
                RowLine()
                LinkRow(stringResource(R.string.tr_first_app), it, enabled = idle)
            }
        }
    }

    if (warn && b.hasSkiDays) {
        AskDialog(stringResource(R.string.set_export), stringResource(R.string.tr_continue), {
            warn = false
            act.export()
        }, stringResource(R.string.cancel), { warn = false }) { DialogText(stringResource(R.string.tr_export_warn)) }
    }
    when (val ask = t.ask) {
        is Ask.Import -> AskDialog(stringResource(R.string.set_import), stringResource(R.string.tr_import_go), act.importGo, stringResource(R.string.cancel), act.dismiss) {
            DialogText(stringResource(R.string.tr_import_ask, ask.days, ask.first.toString(), ask.last.toString()))
        }
        is Ask.Restore -> AskDialog(stringResource(R.string.set_restore), stringResource(R.string.tr_restore_go), act.restoreGo, stringResource(R.string.cancel), act.dismiss) {
            DialogText(stringResource(R.string.tr_restore_found, ask.days, ask.holidays))
        }
        is Ask.Cellular -> if (ask.flow == Flow.Restore) {
            AskDialog(stringResource(R.string.tr_cell_restore), stringResource(R.string.tr_download), { act.cellular(true) }, stringResource(R.string.tr_wait_wifi), { act.cellular(false) }) {
                DialogText(stringResource(R.string.tr_cell_size, ask.mb.toInt()))
            }
        } else {
            AskDialog(stringResource(R.string.set_sync), stringResource(R.string.tr_continue), { act.cellular(true) }, stringResource(R.string.cancel), { act.cellular(false) }) {
                DialogText(stringResource(R.string.tr_cell_sync, ask.mb.toInt()))
            }
        }
        // the route leaves for the identification of the account; nothing is asked on this screen
        Ask.Identify -> {}
        null -> {}
    }
}

/** The running flow and its "עצור", or the result of the last one and "סגור". */
@Composable
private fun Progress(t: TransferState, act: TransferActions) {
    Card(Modifier.fillMaxWidth(), pad = PaddingValues(16.dp), gap = 8.dp) {
        val busy = t.busy
        if (busy != null) {
            val text = when {
                t.reading -> stringResource(R.string.tr_reading)
                busy == Flow.Sync || busy == Flow.BackupNow -> stringResource(R.string.tr_syncing)
                t.of == 0 -> stringResource(if (busy == Flow.Restore) R.string.tr_restore_checking else R.string.tr_preparing)
                busy == Flow.Export -> stringResource(R.string.tr_exporting, minOf(t.done + 1, t.of), t.of)
                else -> stringResource(R.string.tr_importing, minOf(t.done + 1, t.of), t.of)
            }
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
                Txt(text, 15f, Modifier.weight(1f), color = Ink.Primary, weight = 700, line = 21f)
                if (!t.reading && busy != Flow.Sync && busy != Flow.BackupNow) PillButton(stringResource(R.string.stop), Ink.BadSoft, Ink.Bad, act.stop)
            }
            if (busy == Flow.Export && t.of > TransferRules.EXPORT_LEFT_FROM_DAYS) {
                Txt(stringResource(R.string.tr_exporting_left, t.of - t.done), 13f, color = Ink.Dim)
            }
            return@Card
        }
        val text = when (val n = t.note) {
            is Note.Result -> stringResource(R.string.tr_result, n.count.added, n.count.updated, n.count.kept)
            is Note.Exported -> stringResource(R.string.tr_export_done, n.days)
            is Note.Say -> if (n.arg != null) stringResource(n.text, n.arg.toInt()) else stringResource(n.text)
            null -> ""
        }
        if ((t.note as? Note.Result)?.flow == Flow.Sync) Txt(stringResource(R.string.tr_synced), 13f, color = Ink.Good, weight = 700)
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
            Txt(text, 15f, Modifier.weight(1f), weight = 700, line = 21f)
            PillButton(stringResource(R.string.close), Ink.PrimarySoft, Ink.PrimaryText, act.dismiss)
        }
    }
}
