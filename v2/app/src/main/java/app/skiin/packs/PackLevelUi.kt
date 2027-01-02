package app.skiin.packs

import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import app.skiin.R
import app.skiin.core.packs.PackLevel
import app.skiin.core.packs.PackLevels
import app.skiin.ui.Card
import app.skiin.ui.ChoiceChip
import app.skiin.ui.Ink
import app.skiin.ui.LinkRow
import app.skiin.ui.RowLine
import app.skiin.ui.SkiInTheme
import app.skiin.ui.TextLink
import app.skiin.ui.Txt

/** "קלה" or "מלאה". */
@StringRes
fun levelName(level: PackLevel): Int = if (level == PackLevel.Light) R.string.pack_level_light else R.string.pack_level_full

/**
 * The detail level picker of both screens (spec 11: "בורר רמת פירוט: 'קלה' ו'מלאה'"): its name, the two levels, and
 * one line that says what each holds.
 */
@Composable
fun LevelPicker(title: String, level: PackLevel, onPick: (PackLevel) -> Unit, modifier: Modifier = Modifier) {
    Column(modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Txt(title, 15f, weight = 500, line = 20f)
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            for (l in PackLevel.entries) {
                ChoiceChip(stringResource(levelName(l)), l == level, onClick = { onPick(l) }, modifier = Modifier.weight(1f))
            }
        }
        Txt(stringResource(R.string.pack_level_sub), 12.5f, color = Ink.Dim, line = 18f)
    }
}

/** What the menu of a downloaded country needs to know of it. */
class LevelMenuView(
    val name: String,
    /** The level the country has; null when the server has one size of it: the menu then holds "מחק" alone. */
    val level: PackLevel?,
    /** "עבור לרמה מלאה": the size of the add-on. */
    val upBytes: Long,
    val offline: Boolean,
)

/**
 * The menu of a downloaded country (spec 11: "פותחת תפריט: 'עבור לרמה מלאה' או 'עבור לרמה קלה', 'מחק'"). The move
 * to "מלאה" names the size of its download before it starts and is dead without reception; the move to "קלה" needs
 * none.
 */
@Composable
fun LevelMenu(view: LevelMenuView, onLevel: (PackLevel) -> Unit, onDelete: () -> Unit, onClose: () -> Unit) {
    Dialog(onDismissRequest = onClose) {
        SkiInTheme {
            Card(Modifier.fillMaxWidth(), radius = 26.dp, bg = Ink.SurfaceHi, line = Ink.LineHi, pad = PaddingValues(vertical = 12.dp)) {
                Column(Modifier.padding(horizontal = 20.dp, vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Txt(view.name, 20f, Modifier.semantics { heading() }, weight = 800, line = 26f)
                    view.level?.let { Txt(stringResource(R.string.pack_level_line, stringResource(levelName(it))), 14f, color = Ink.Dim, line = 21f) }
                }
                val level = view.level
                if (level != null) {
                    val to = PackLevels.other(level)
                    if (to == PackLevel.Full) {
                        LinkRow(
                            stringResource(R.string.pack_to_full), onClick = { onLevel(to) }, enabled = !view.offline,
                            sub = if (view.offline) stringResource(R.string.pack_to_full_offline)
                            else stringResource(R.string.pack_to_full_sub, PackText.mb(view.upBytes)),
                        )
                    } else {
                        LinkRow(stringResource(R.string.pack_to_light), onClick = { onLevel(to) }, sub = stringResource(R.string.pack_to_light_sub))
                    }
                    RowLine()
                }
                LinkRow(stringResource(R.string.pack_delete), onClick = onDelete)
                TextLink(stringResource(R.string.pack_menu_close), onClick = onClose, color = Ink.Dim)
            }
        }
    }
}
