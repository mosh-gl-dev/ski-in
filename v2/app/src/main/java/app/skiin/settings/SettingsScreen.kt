package app.skiin.settings

import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import app.skiin.R
import app.skiin.core.Rules
import app.skiin.ui.AskDialog
import app.skiin.ui.ChoiceChip
import app.skiin.ui.DialogText
import app.skiin.ui.Dot
import app.skiin.ui.IconBubble
import app.skiin.ui.Icons
import app.skiin.ui.InfoRow
import app.skiin.ui.Ink
import app.skiin.ui.LineIcon
import app.skiin.ui.LinkRow
import app.skiin.ui.Page
import app.skiin.ui.PillButton
import app.skiin.ui.RowGroup
import app.skiin.ui.RowLine
import app.skiin.ui.SwitchRow
import app.skiin.ui.Tag
import app.skiin.ui.TextLink
import app.skiin.ui.TopBar
import app.skiin.ui.Txt

/** Every saved choice of the settings screen. The defaults are those of the spec. */
data class SettingsValues(
    val mapFirst: Boolean = true,
    val autoStart: Boolean = true,
    val selfOpen: Boolean = false,
    val fullSampling: Boolean = false,
    val hideMe: Boolean = false,
    val walkie: Boolean = true,
    val improveMap: Boolean = true,
    val autoBackup: Boolean = true,
    /** he, en, de or fr. */
    val language: String = "he",
    /** "הנחיות קול בניווט". */
    val navVoice: Boolean = true,
)

/** The three things the recording row can say. */
enum class RecRow { Recording, Stopped, Idle }

/** What the settings screen shows that is not a saved choice. */
data class SettingsFacts(
    val rec: RecRow = RecRow.Idle,
    val resort: String = "",
    val inGroup: Boolean = false,
    val missingPerms: Int = 0,
    /** Countries and size of the downloaded maps; null when there are none. */
    val maps: String? = null,
    val partner: Boolean = false,
    val hasSkiDays: Boolean = false,
    val version: String = "",
    /** "יחידות" is "רגל ומייל לשעה". */
    val imperial: Boolean = false,
    /** The line under "גיבוי אוטומטי": "גובה לאחרונה: ...", or "הגיבוי כבוי ...". */
    val backupStatus: String = "",
    /** "N ימים עוד לא גובו. התחבר ל-Wi-Fi", shown in the warning colour with "גבה עכשיו בסלולר"; null when all is well. */
    val backupWarn: String? = null,
)

/** What the settings screen can ask the shell to do. */
class SettingsActions(
    val back: () -> Unit = {},
    val change: (SettingsValues) -> Unit = {},
    val stopRec: () -> Unit = {},
    val resumeRec: () -> Unit = {},
    /** The user agreed to the explanation of "פתיחה לבד": open Android's "display over other apps" screen. */
    val askOverlay: () -> Unit = {},
    val checklist: () -> Unit = {},
    val units: () -> Unit = {},
    /** "התראות": its switches, "שאלות על מצב מסלול" among them, are on that screen (spec 11, line 430). */
    val notifications: () -> Unit = {},
    val maps: () -> Unit = {},
    val account: () -> Unit = {},
    val restore: () -> Unit = {},
    val export: () -> Unit = {},
    val import: () -> Unit = {},
    val sync: () -> Unit = {},
    /** "גבה עכשיו בסלולר". */
    val backupCell: () -> Unit = {},
    /** "כיבוי הגיבוי" answered: "מחק מהשרת" (true) or "השאר"; the switch is off in both. */
    val backupOff: (deleteServer: Boolean) -> Unit = {},
    val partner: () -> Unit = {},
    val about: () -> Unit = {},
    /** The row "תנאי שימוש ופרטיות": opens the document itself (spec 11, "מסכי המשנה של ההגדרות"). */
    val privacy: () -> Unit = {},
)

private val languages = listOf("he" to "עברית", "en" to "English", "de" to "Deutsch", "fr" to "Français")

/**
 * "הגדרות": how the app behaves. Every change is reported the moment it is made; there is no save button.
 * Two switches ask before they turn on: "דגימה מלאה בכל מקום" and "פתיחה לבד בלי לגעת בהתראה".
 */
@Composable
fun SettingsScreen(v: SettingsValues, f: SettingsFacts, act: SettingsActions) {
    var askFull by rememberSaveable { mutableStateOf(false) }
    var askSelfOpen by rememberSaveable { mutableStateOf(false) }
    var showWho by rememberSaveable { mutableStateOf(false) }
    var askBackupOff by rememberSaveable { mutableStateOf(false) }
    val account = app.skiin.group.rememberStartNewGate()
    // the range is a promise: "100 ק״מ", and "62 מייל (100 ק״מ)" in imperial (spec 10, rule 15), as on the privacy screen
    val km = promiseKm(Rules.RECORDING_RANGE_KM)

    Page(gap = 20.dp) {
        TopBar(stringResource(R.string.more_settings), act.back, backIcon = 22.dp)

        RowGroup(stringResource(R.string.set_at_resort)) {
            SwitchRow(stringResource(R.string.set_map_first), v.mapFirst, { act.change(v.copy(mapFirst = it)) }, sub = stringResource(R.string.set_map_first_sub))
            RowLine()
            SwitchRow(stringResource(R.string.set_auto_start), v.autoStart, { act.change(v.copy(autoStart = it)) }, sub = stringResource(R.string.set_auto_start_sub))
            RowLine()
            SwitchRow(
                stringResource(R.string.set_self_open), v.selfOpen,
                { if (it) askSelfOpen = true else act.change(v.copy(selfOpen = false)) },
                sub = stringResource(R.string.set_self_open_sub),
            )
        }

        RowGroup(stringResource(R.string.set_recording)) {
            RecordingRow(f, act)
            RowLine()
            SwitchRow(
                stringResource(R.string.set_full), v.fullSampling,
                { if (it) askFull = true else act.change(v.copy(fullSampling = false)) },
                sub = stringResource(R.string.set_full_sub_u, km),
                below = if (v.fullSampling) ({ Txt(stringResource(R.string.set_full_on), 12.5f, color = Ink.Warn, weight = 700, line = 18f) }) else null,
            )
            RowLine()
            LinkRow(
                stringResource(R.string.set_checklist), act.checklist,
                tag = if (f.missingPerms > 0) ({ Tag(stringResource(R.string.set_missing_n, f.missingPerms), Ink.AmberSoft, Ink.Warn) }) else null,
            )
        }

        RowGroup(stringResource(R.string.set_group)) {
            SwitchRow(
                stringResource(R.string.set_hide), v.hideMe, { act.change(v.copy(hideMe = it)) },
                sub = stringResource(if (!f.inGroup) R.string.set_no_group else if (v.hideMe) R.string.set_hide_on else R.string.set_hide_off),
                subColor = if (v.hideMe && f.inGroup) Ink.Warn else Ink.Dim, subWeight = if (v.hideMe && f.inGroup) 700 else 400,
                warn = true, enabled = f.inGroup,
            )
            RowLine()
            LinkRow(stringResource(R.string.set_who), { showWho = true }, value = stringResource(R.string.set_who_value), enabled = f.inGroup)
            RowLine()
            SwitchRow(
                stringResource(R.string.set_walkie), v.walkie, { act.change(v.copy(walkie = it)) },
                sub = stringResource(R.string.set_walkie_sub), enabled = f.inGroup,
            )
        }

        RowGroup(stringResource(R.string.set_general)) {
            Column(Modifier.padding(start = 16.dp, end = 16.dp, bottom = 16.dp)) {
                Row(Modifier.height(56.dp), horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
                    Txt(stringResource(R.string.set_language), 15f, Modifier.weight(1f), weight = 500)
                    Txt(languages.firstOrNull { it.first == v.language }?.second ?: "", 14f, color = Ink.Dim)
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    for ((tag, name) in languages) {
                        ChoiceChip(name, tag == v.language, { act.change(v.copy(language = tag)) }, Modifier.weight(1f))
                    }
                }
            }
            RowLine()
            SwitchRow(
                stringResource(R.string.settings_nav_voice), v.navVoice, { act.change(v.copy(navVoice = it)) },
                sub = stringResource(R.string.settings_nav_voice_sub),
            )
            RowLine()
            LinkRow(stringResource(R.string.set_units), act.units, value = stringResource(if (f.imperial) R.string.units_imperial else R.string.set_units_metric))
            RowLine()
            LinkRow(stringResource(R.string.set_notifications), act.notifications)
        }

        RowGroup(stringResource(R.string.set_data)) {
            LinkRow(stringResource(R.string.set_maps), act.maps, value = f.maps ?: stringResource(R.string.set_maps_none))
            RowLine()
            SwitchRow(stringResource(R.string.set_improve), v.improveMap, { act.change(v.copy(improveMap = it)) }, sub = stringResource(R.string.set_improve_sub))
            RowLine()
            LinkRow(stringResource(R.string.set_account), act.account)
            RowLine()
            SwitchRow(
                stringResource(R.string.set_backup), v.autoBackup,
                // switching off asks what to do with the backup already on the server (spec 11)
                // and on a phone whose account moved to another phone, switching on asks for a new account first
                { if (it) account.go { act.change(v.copy(autoBackup = true)) } else askBackupOff = true },
                sub = f.backupStatus.ifEmpty { null },
                below = {
                    if (v.autoBackup && f.backupWarn != null) {
                        Txt(f.backupWarn, 12.5f, color = Ink.Warn, weight = 700, line = 18f)
                        TextLink(stringResource(R.string.tr_backup_cell), act.backupCell)
                    }
                    // no recovery method can be set yet, so the hint stands while the backup is on
                    if (v.autoBackup) TextLink(stringResource(R.string.tr_add_recovery), act.account, color = Ink.Dim)
                },
            )
            RowLine()
            LinkRow(stringResource(R.string.set_restore), act.restore)
            RowLine()
            LinkRow(
                stringResource(R.string.set_export), act.export, enabled = f.hasSkiDays,
                sub = if (f.hasSkiDays) null else stringResource(R.string.set_export_none),
            )
            RowLine()
            LinkRow(stringResource(R.string.set_import), act.import)
            RowLine()
            LinkRow(stringResource(R.string.set_sync), act.sync)
        }

        RowGroup(stringResource(R.string.set_partners)) {
            InfoRow(
                stringResource(if (f.partner) R.string.more_partner_board else R.string.set_partner_join),
                Modifier.clickable(role = Role.Button, onClick = act.partner),
                sub = stringResource(R.string.more_partner_sub), bold = true,
                lead = { IconBubble(Icons.Star, size = 40.dp, iconSize = 22.dp, bg = Ink.AmberSoft, tint = Ink.Amber) },
            ) { LineIcon(Icons.Chevron, 18.dp, Ink.Amber) }
        }

        RowGroup(stringResource(R.string.set_about)) {
            LinkRow(stringResource(R.string.set_about_row), act.about)
            RowLine()
            LinkRow(stringResource(R.string.set_terms), act.privacy)
            RowLine()
            Row(Modifier.fillMaxWidth().height(56.dp).padding(horizontal = 16.dp), verticalAlignment = Alignment.CenterVertically) {
                Txt(stringResource(R.string.set_version), 14f, Modifier.weight(1f), color = Ink.Dim)
                Txt(f.version, 14f, color = Ink.Dim)
            }
        }
        Spacer(Modifier.height(4.dp))
    }

    if (askFull) {
        AskDialog(
            stringResource(R.string.set_full), stringResource(R.string.set_full_confirm),
            {
                askFull = false
                act.change(v.copy(fullSampling = true))
            },
            stringResource(R.string.cancel), { askFull = false },
        ) { DialogText(stringResource(R.string.set_full_ask_u, km)) }
    }
    if (askSelfOpen) {
        AskDialog(
            stringResource(R.string.set_self_open), stringResource(R.string.set_self_open_confirm),
            {
                askSelfOpen = false
                act.askOverlay()
            },
            stringResource(R.string.cancel), { askSelfOpen = false },
        ) { DialogText(stringResource(R.string.set_self_open_ask)) }
    }
    if (askBackupOff) {
        AskDialog(
            stringResource(R.string.set_backup), stringResource(R.string.acc_delete_server),
            {
                askBackupOff = false
                act.backupOff(true)
            },
            stringResource(R.string.tr_keep),
            {
                askBackupOff = false
                act.backupOff(false)
            },
            onOutside = { askBackupOff = false },
        ) { DialogText(stringResource(R.string.tr_backup_off_ask)) }
    }
    if (showWho) {
        AskDialog(stringResource(R.string.set_who), stringResource(R.string.close), { showWho = false }, null, { showWho = false }) {
            DialogText(stringResource(R.string.set_who_1))
            DialogText(stringResource(R.string.set_who_2))
            DialogText(stringResource(R.string.set_who_3))
        }
    }
}

/** The first row of "הקלטה": recording with "עצור", stopped with "המשך", or not recording and why. */
@Composable
private fun RecordingRow(f: SettingsFacts, act: SettingsActions) {
    val lead: @Composable () -> Unit = {
        if (f.rec == RecRow.Recording) Dot(Ink.Good, 10.dp) else Box(Modifier.size(10.dp).border(2.dp, Ink.Dim, CircleShape))
    }
    when (f.rec) {
        RecRow.Recording -> InfoRow(
            stringResource(R.string.set_rec_on), sub = stringResource(R.string.set_rec_on_sub, f.resort), bold = true, lead = lead,
        ) { PillButton(stringResource(R.string.stop), Ink.BadSoft, Ink.Bad, act.stopRec) }
        RecRow.Stopped -> InfoRow(
            stringResource(R.string.set_rec_stopped), sub = stringResource(R.string.set_rec_stopped_sub), bold = true, lead = lead,
        ) { PillButton(stringResource(R.string.resume), Ink.PrimarySoft, Ink.PrimaryText, act.resumeRec) }
        RecRow.Idle -> InfoRow(stringResource(R.string.set_rec_idle), sub = stringResource(R.string.set_rec_idle_sub), bold = true, lead = lead)
    }
}
