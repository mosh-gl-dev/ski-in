package app.skiin.nav

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import app.skiin.R
import app.skiin.ui.Dot
import app.skiin.ui.InfoRow
import app.skiin.ui.Ink
import app.skiin.ui.LinkRow
import app.skiin.ui.Page
import app.skiin.ui.RowGroup
import app.skiin.ui.RowLine
import app.skiin.ui.TopBar
import app.skiin.ui.Txt

/**
 * The list a start or a destination is picked from: every open lift of the site (its bottom station) and every
 * place of the map, grouped by kind. [withMe] puts "המיקום שלי" first, for the start. A place that is not near
 * any run is listed and cannot be picked.
 */
@Composable
fun NavPickScreen(title: String, targets: List<NavTarget>, withMe: Boolean, onBack: () -> Unit, onMe: () -> Unit, onPick: (NavTarget) -> Unit, onMap: (() -> Unit)? = null) {
    Page(gap = 16.dp) {
        TopBar(title, onBack)
        if (withMe) RowGroup(stringResource(R.string.nav_pick_me_group)) {
            LinkRow(stringResource(R.string.nav_my_position), onMe, chevron = false, tag = { Dot(Ink.Primary, 14.dp) })
        }
        if (onMap != null) RowGroup(stringResource(R.string.w9_pick_nav_title)) { LinkRow(stringResource(R.string.w9_pick_nav_row), onMap) }
        if (targets.isEmpty()) Txt(stringResource(R.string.nav_planning), 14.5f, color = Ink.Dim)
        for (kind in TargetKind.entries) {
            val group = targets.filter { it.kind == kind }
            if (group.isEmpty()) continue
            RowGroup(
                stringResource(
                    when (kind) {
                        TargetKind.LIFT -> R.string.nav_pick_lifts
                        TargetKind.FOOD -> R.string.nav_pick_food
                        TargetKind.TOILETS -> R.string.nav_quick_toilets
                        TargetKind.VILLAGE -> R.string.nav_pick_villages
                        TargetKind.PEAK -> R.string.nav_pick_peaks
                        TargetKind.OTHER -> R.string.nav_pick_other
                    },
                ),
            ) {
                for ((i, t) in group.withIndex()) {
                    if (i > 0) RowLine()
                    if (!t.onMap) InfoRow(t.title, sub = stringResource(R.string.nav_point_off_map), enabled = false)
                    else LinkRow(
                        t.title, { onPick(t) }, chevron = false,
                        tag = if (t.sign == null) null else { { LiftSign(t.sign) } },
                    )
                }
            }
        }
    }
}

/** A lift's code as on its sign: dark letters on amber. */
@Composable
private fun LiftSign(sign: String) {
    Box(Modifier.size(width = 40.dp, height = 28.dp).clip(RoundedCornerShape(8.dp)).background(Ink.Lift), contentAlignment = Alignment.Center) {
        Txt(sign, 13f, color = Ink.OnWarn, weight = 900, maxLines = 1)
    }
}
