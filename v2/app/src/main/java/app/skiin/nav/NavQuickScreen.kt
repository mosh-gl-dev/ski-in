package app.skiin.nav

import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import app.skiin.R
import app.skiin.ui.Ink
import app.skiin.ui.InfoRow
import app.skiin.ui.LinkRow
import app.skiin.ui.Page
import app.skiin.ui.RowGroup
import app.skiin.ui.RowLine
import app.skiin.ui.TopBar
import app.skiin.ui.Txt

/** One line of a quick destination list: the place, and the minutes of the easiest way to it when one was looked for. */
class QuickLine(val target: NavTarget, val minutes: Int?, val reachable: Boolean = true)

/**
 * The list behind a quick destination: the restaurants, the lifts or the toilets of the site with the nearest
 * in minutes first, or the places one of which is marked as the hotel. [lines] is null while the ways are
 * being planned. Nothing is chosen until a line is tapped.
 */
@Composable
fun NavQuickScreen(title: String, group: String, sub: String?, lines: List<QuickLine>?, onBack: () -> Unit, onPick: (NavTarget) -> Unit) {
    Page(gap = 16.dp) {
        TopBar(title, onBack)
        if (sub != null) Txt(sub, 14.5f, color = Ink.Dim, line = 21f)
        when {
            lines == null -> Txt(stringResource(R.string.nav_planning), 14.5f, color = Ink.Dim)
            lines.isEmpty() -> Txt(stringResource(R.string.nav_quick_none), 14.5f, color = Ink.Dim, line = 21f)
            else -> RowGroup(group) {
                for ((i, l) in lines.withIndex()) {
                    if (i > 0) RowLine()
                    val name = if (l.target.sign == null) l.target.title else stringResource(R.string.nav_quick_lift_line, l.target.sign, l.target.title)
                    if (!l.reachable) InfoRow(name, sub = stringResource(R.string.nav_quick_no_way), enabled = false)
                    else LinkRow(name, { onPick(l.target) }, value = l.minutes?.let { stringResource(R.string.nav_minutes, it) }, chevron = false)
                }
            }
        }
    }
}
