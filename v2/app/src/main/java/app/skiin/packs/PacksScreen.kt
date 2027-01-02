package app.skiin.packs

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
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
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import app.skiin.R
import app.skiin.core.packs.PackLevel
import app.skiin.ui.AskDialog
import app.skiin.ui.DialogText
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

/** Where a country's download stands, as its row says it. */
sealed interface RowLoad {
    /** "מוריד · N%" with "השהה". */
    data class Running(val percent: Int) : RowLoad

    /** "מושהה ב-N%" with "המשך". */
    data class Paused(val percent: Int) : RowLoad

    /** "ממתין ל-Wi-Fi" with "הורד בסלולר". */
    data object WaitingWifi : RowLoad

    /** "ההורדה נעצרה ב-N%": no reception, or the app was closed; it goes on by itself. */
    data class Stopped(val percent: Int) : RowLoad

    /** "ההורדה לא הצליחה" with "נסה שוב". */
    data object Failed : RowLoad

    /** A third download waits for one of the two that run (not in the spec). */
    data object Queued : RowLoad
}

/** One country row. */
class PackRowView(
    val cc: String,
    val name: String,
    val sites: Int,
    /** Under "במכשיר": what it takes on the phone; under "אפשר להוריד": what its download takes. */
    val bytes: Long,
    /** "עודכן [date]", already written; null under "אפשר להוריד". */
    val updated: String?,
    /** "יש עדכון · [X] MB": the bytes of the update, 0 for none. */
    val updateBytes: Long,
    /** A country of "איפה אתה גולש בעיקר". */
    val main: Boolean,
    val load: RowLoad?,
    /**
     * Under "במכשיר": the detail level of the country, null when the server has one size of it (no level is named and
     * its menu holds "מחק" alone).
     */
    val level: PackLevel? = null,
    /** "עבור לרמה מלאה": what the move downloads, shown before it. */
    val upBytes: Long = 0L,
)

/** What "מפות ואחסון" shows. */
class PacksView(
    val usedMb: Long,
    val freeBytes: Long,
    val onPhone: List<PackRowView>,
    val available: List<PackRowView>,
    /** "אין קליטה": "הורד" and "עדכן" are dead and the spec's line says why. */
    val offline: Boolean,
    /** The server's list was never read: nothing to download yet. */
    val noIndex: Boolean,
    val auto: Boolean,
    /** The names of "איפה אתה גולש בעיקר", null when none was chosen. */
    val main: String?,
    /** "אתה באמצע חופשה ב[שם האתר]": the country of the holiday's site and its name, when a holiday is in progress. */
    val tripCc: String? = null,
    val tripSite: String? = null,
    /** "רמת פירוט להורדות חדשות". */
    val fresh: PackLevel = PackLevel.Light,
)

/** What the screen can ask for. */
class PacksActions(
    val back: () -> Unit = {},
    val download: (String) -> Unit = {},
    val update: (String) -> Unit = {},
    val pause: (String) -> Unit = {},
    val resume: (String) -> Unit = {},
    /** "הורד בסלולר" of a row waiting for Wi-Fi, with the bytes it will take. */
    val cellular: (String, Long) -> Unit = { _, _ -> },
    /** After the confirmation. */
    val delete: (String) -> Unit = {},
    val auto: (Boolean) -> Unit = {},
    /** "איפה אתה גולש בעיקר", opened again. */
    val main: () -> Unit = {},
    /** "עבור לרמה מלאה" / "עבור לרמה קלה" of a downloaded country. */
    val level: (String, PackLevel) -> Unit = { _, _ -> },
    /** The picker "רמת פירוט להורדות חדשות". */
    val fresh: (PackLevel) -> Unit = {},
)

/**
 * "מפות ואחסון" (spec 11): what the maps take, the countries on the phone (with their update and their download),
 * the countries to download, the detail level of new downloads and the automatic updates. A tap on a downloaded
 * country opens its menu: the move to the other detail level, and "מחק", which asks first.
 */
@Composable
fun PacksScreen(view: PacksView, act: PacksActions) {
    var deleting by rememberSaveable { mutableStateOf<String?>(null) }
    var menu by rememberSaveable { mutableStateOf<String?>(null) }
    Page(gap = 16.dp) {
        TopBar(stringResource(R.string.pack_title), act.back)
        Txt(stringResource(R.string.pack_summary, PackText.mbWhole(view.usedMb), PackText.gb(view.freeBytes)), 14f, color = Ink.Dim)
        if (view.offline) Txt(stringResource(R.string.pack_offline), 13.5f, color = Ink.Warn, line = 20f)
        if (view.onPhone.isEmpty()) {
            Txt(stringResource(R.string.pack_none), 14.5f, color = Ink.Dim, line = 21f)
        } else {
            RowGroup(stringResource(R.string.pack_on_phone)) {
                view.onPhone.forEachIndexed { i, r ->
                    if (i > 0) RowLine()
                    CountryRow(r, view.offline, act, onTap = { menu = r.cc })
                }
            }
        }
        if (view.noIndex) {
            Txt(stringResource(R.string.pack_main_no_list), 14f, color = Ink.Dim)
        } else if (view.available.isNotEmpty()) {
            RowGroup(stringResource(R.string.pack_available)) {
                view.available.forEachIndexed { i, r ->
                    if (i > 0) RowLine()
                    CountryRow(r, view.offline, act, onTap = null)
                }
            }
        }
        RowGroup(stringResource(R.string.pack_settings_group)) {
            LevelPicker(stringResource(R.string.pack_level_pick_new), view.fresh, onPick = act.fresh)
            RowLine()
            SwitchRow(stringResource(R.string.pack_auto), view.auto, act.auto, sub = stringResource(R.string.pack_auto_sub))
            RowLine()
            LinkRow(stringResource(R.string.pack_main_row), act.main, value = view.main ?: stringResource(R.string.pack_main_none))
        }
    }
    val open = view.onPhone.firstOrNull { it.cc == menu }
    if (open != null) {
        LevelMenu(
            LevelMenuView(open.name, open.level, open.upBytes, view.offline),
            onLevel = {
                menu = null
                act.level(open.cc, it)
            },
            onDelete = {
                menu = null
                deleting = open.cc
            },
            onClose = { menu = null },
        )
    }
    val cc = deleting
    val row = view.onPhone.firstOrNull { it.cc == cc }
    if (cc != null && row != null) {
        val trip = view.tripSite?.takeIf { view.tripCc == cc }
        AskDialog(
            stringResource(R.string.pack_delete_title, row.name), stringResource(R.string.pack_delete),
            {
                deleting = null
                act.delete(cc)
            },
            stringResource(R.string.pack_cancel), { deleting = null },
        ) {
            DialogText(
                if (trip != null) stringResource(R.string.pack_delete_trip, trip)
                else stringResource(R.string.pack_delete_body, PackText.mb(row.bytes)),
            )
        }
    }
}

/** A country: its name, what it is, and the one button its state offers. */
@Composable
private fun CountryRow(r: PackRowView, offline: Boolean, act: PacksActions, onTap: (() -> Unit)?) {
    val sites = pluralStringResource(R.plurals.pack_sites, r.sites, r.sites)
    val sub = when (val l = r.load) {
        is RowLoad.Running -> stringResource(R.string.pack_downloading, PackText.percent(l.percent))
        is RowLoad.Paused -> stringResource(R.string.pack_paused, PackText.percent(l.percent))
        is RowLoad.Stopped -> stringResource(R.string.pack_stopped, PackText.percent(l.percent))
        RowLoad.WaitingWifi -> stringResource(R.string.pack_waiting_wifi)
        RowLoad.Failed -> stringResource(R.string.pack_failed)
        RowLoad.Queued -> stringResource(R.string.pack_queued)
        null -> if (r.updated != null && r.level != null) stringResource(R.string.pack_row_done_level, stringResource(levelName(r.level)), PackText.mb(r.bytes), r.updated)
        else if (r.updated != null) stringResource(R.string.pack_row_done, PackText.mb(r.bytes), r.updated)
        else stringResource(R.string.pack_main_row_sub, sites, PackText.mb(r.bytes))
    }
    val warn = r.load == RowLoad.Failed
    InfoRow(
        r.name,
        if (onTap != null) Modifier.clickable(role = Role.Button, onClick = onTap) else Modifier,
        sub = sub, subColor = if (warn) Ink.Bad else Ink.Dim,
        below = {
            val l = r.load
            if (l is RowLoad.Running || l is RowLoad.Paused || l is RowLoad.Stopped) Bar(percentOf(l))
            if (r.load == null && r.updateBytes > 0) {
                Tag(stringResource(R.string.pack_update_tag, PackText.mb(r.updateBytes)), Ink.PrimarySoft, Ink.PrimaryText, Modifier.padding(top = 4.dp))
            }
            if (r.load == RowLoad.WaitingWifi) {
                TextLink(stringResource(R.string.pack_on_cellular), { act.cellular(r.cc, r.bytes) }, Modifier.padding(top = 2.dp))
            }
        },
        lead = if (r.main) ({ LineIcon(Icons.Star, 18.dp, Ink.Amber) }) else null,
    ) {
        RowButton(r, offline, act)
    }
}

@Composable
private fun RowButton(r: PackRowView, offline: Boolean, act: PacksActions) {
    when (r.load) {
        is RowLoad.Running, RowLoad.Queued, is RowLoad.Stopped ->
            PillButton(stringResource(R.string.pack_pause), Ink.Chip, Ink.Text, { act.pause(r.cc) }, height = 40.dp, pad = 14.dp)
        is RowLoad.Paused -> PillButton(stringResource(R.string.pack_resume), Ink.Primary, Ink.OnPrimary, { act.resume(r.cc) }, height = 40.dp, pad = 14.dp)
        RowLoad.Failed -> PillButton(stringResource(R.string.pack_retry), Ink.Primary, Ink.OnPrimary, { act.resume(r.cc) }, height = 40.dp, pad = 14.dp)
        RowLoad.WaitingWifi -> Unit
        null -> when {
            r.updated == null -> ActionPill(stringResource(R.string.pack_download), !offline) { act.download(r.cc) }
            r.updateBytes > 0 -> ActionPill(stringResource(R.string.pack_update), !offline) { act.update(r.cc) }
            else -> LineIcon(Icons.Chevron, 18.dp, Ink.Dim)
        }
    }
}

/** "הורד" and "עדכן": dead without reception (spec 11). */
@Composable
private fun ActionPill(text: String, enabled: Boolean, onClick: () -> Unit) {
    if (enabled) PillButton(text, Ink.Primary, Ink.OnPrimary, onClick, height = 40.dp, pad = 16.dp)
    else Box(Modifier.height(40.dp).clip(RoundedCornerShape(20.dp)).background(Ink.Chip).padding(horizontal = 16.dp), contentAlignment = Alignment.Center) {
        Txt(text, 14.5f, color = Ink.Dim, weight = 700)
    }
}

private fun percentOf(l: RowLoad): Int = when (l) {
    is RowLoad.Running -> l.percent
    is RowLoad.Paused -> l.percent
    is RowLoad.Stopped -> l.percent
    else -> 0
}

/** The progress bar of a download. */
@Composable
private fun Bar(percent: Int) {
    Row(Modifier.fillMaxWidth().padding(top = 6.dp).height(6.dp).clip(RoundedCornerShape(3.dp)).background(Ink.Chip)) {
        val f = (percent.coerceIn(0, 100) / 100f)
        if (f > 0f) Box(Modifier.fillMaxHeight().weight(f).background(Ink.Primary))
        if (f < 1f) Box(Modifier.fillMaxHeight().weight(1f - f))
    }
}
