package app.skiin.home

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import app.skiin.R
import app.skiin.core.Rules
import app.skiin.core.units.Units
import app.skiin.settings.rememberUnitText
import app.skiin.ui.Card
import app.skiin.ui.Face
import app.skiin.ui.Figure
import app.skiin.ui.IconBubble
import app.skiin.ui.IconDef
import app.skiin.ui.Icons
import app.skiin.ui.Ink
import app.skiin.ui.LineIcon
import app.skiin.ui.RoundButton
import app.skiin.ui.TabHeader
import app.skiin.ui.Txt

/** The top row of both home screens: the mark, the name and the button to my figure. */
@Composable
fun HomeHeader(onAvatar: () -> Unit) {
    TabHeader(stringResource(R.string.app_name), mark = true) {
        RoundButton(Icons.Person, stringResource(R.string.my_avatar), onAvatar)
    }
}

/**
 * "הקבוצה שלי": always first when the user is in a group. Up to four figures, then "+N".
 * [iAmThere] says whether the user is one of those counted on the mountain.
 */
@Composable
fun GroupStrip(group: GroupLine, iAmThere: Boolean, onClick: () -> Unit) {
    Card(Modifier.fillMaxWidth().height(60.dp), bg = Ink.SurfaceHi, line = Ink.LineHi, onClick = onClick) {
        Row(
            Modifier.fillMaxWidth().fillMaxHeight().padding(horizontal = 12.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically,
        ) {
            val shown = group.faces.take(Rules.GROUP_STRIP_FACES)
            val more = group.faces.size - shown.size
            // the figures always run left to right, me first
            CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
                Row(horizontalArrangement = Arrangement.spacedBy((-10).dp), verticalAlignment = Alignment.CenterVertically) {
                    for (f in shown) Face(f, 38.dp)
                    if (more > 0) {
                        Box(Modifier.size(38.dp).clip(CircleShape).background(Ink.Chip), contentAlignment = Alignment.Center) {
                            Txt(stringResource(R.string.plus_n, more), 12.5f, weight = 700)
                        }
                    }
                }
            }
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(1.dp)) {
                Txt(
                    when {
                        group.onMountain <= 0 -> stringResource(R.string.group_nobody)
                        group.onMountain == 1 && iAmThere -> stringResource(R.string.group_only_me)
                        else -> stringResource(R.string.group_on_mountain, group.onMountain)
                    },
                    15f, weight = 700, maxLines = 1,
                )
                if (group.hidden) Txt(stringResource(R.string.group_hidden), 12.5f, color = Ink.Warn, weight = 700, maxLines = 1)
                else if (group.detail.isNotEmpty()) Txt(group.detail, 12.5f, color = Ink.Dim, maxLines = 1)
            }
            LineIcon(Icons.Chevron, 20.dp, Ink.Dim)
        }
    }
}

/** A wide row card: an icon, a name, a line under it, a chevron. The globe on the resort home is one. */
@Composable
fun WideRow(icon: IconDef, title: String, sub: String, onClick: () -> Unit) {
    Card(Modifier.fillMaxWidth().height(76.dp), onClick = onClick) {
        Row(
            Modifier.fillMaxWidth().fillMaxHeight().padding(horizontal = 14.dp),
            horizontalArrangement = Arrangement.spacedBy(14.dp), verticalAlignment = Alignment.CenterVertically,
        ) {
            IconBubble(icon, size = 48.dp, iconSize = 26.dp)
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Txt(title, 17f, weight = 700, maxLines = 1)
                Txt(sub, 13f, color = Ink.Dim, maxLines = 2)
            }
            LineIcon(Icons.Chevron, 20.dp, Ink.Dim)
        }
    }
}

/** A small tile with an icon and a name, two to a row. */
@Composable
fun SmallTile(icon: IconDef, title: String, onClick: () -> Unit, modifier: Modifier = Modifier) {
    Card(modifier.height(72.dp), onClick = onClick) {
        Row(
            Modifier.fillMaxWidth().fillMaxHeight().padding(horizontal = 12.dp),
            horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically,
        ) {
            IconBubble(icon, size = 40.dp, iconSize = 22.dp)
            Txt(title, 15f, Modifier.weight(1f), weight = 700, line = 18.75f)
        }
    }
}

/** "היום על ההר": three figures of the descents and the day's time line. Shown only on a day with a descent. */
@Composable
fun TodayCard(today: TodayFigures, onTimeline: () -> Unit) {
    Card(Modifier.fillMaxWidth(), pad = PaddingValues(start = 16.dp, end = 16.dp, top = 14.dp, bottom = 16.dp), gap = 12.dp) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
            Txt(stringResource(R.string.today_title), 15f, weight = 700)
            Row(
                Modifier.clip(RoundedCornerShape(8.dp)).clickable(role = Role.Button, onClick = onTimeline),
                horizontalArrangement = Arrangement.spacedBy(4.dp), verticalAlignment = Alignment.CenterVertically,
            ) {
                Txt(stringResource(R.string.today_timeline), 13f, color = Ink.Primary, weight = 500)
                LineIcon(Icons.Chevron, 16.dp, Ink.Primary)
            }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Figure(today.runs.toString(), stringResource(R.string.today_runs), Modifier.weight(1f))
            // in the chosen units ("יחידות", spec 11); metric writes what DayText does: one decimal, the drop rounded
            val units = rememberUnitText()
            val km = Units.total(today.km * 1000.0, units.sys, 1)
            val drop = Units.height(today.dropM.toDouble(), units.sys, Rules.DROP_ROUND_M)
            Figure(km.number, stringResource(R.string.today_km_u, units.word(km.unit)), Modifier.weight(1f))
            Figure(drop.number, stringResource(R.string.today_drop_u, units.word(drop.unit)), Modifier.weight(1f))
        }
        val says = stringResource(R.string.today_line_says)
        // time runs left to right in every language
        CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Row(
                    Modifier.fillMaxWidth().height(12.dp).clip(RoundedCornerShape(6.dp)).semantics { contentDescription = says },
                    horizontalArrangement = Arrangement.spacedBy(2.dp),
                ) {
                    for (s in today.line) {
                        if (!(s.weight > 0f)) continue // a piece with no length has no place on the line
                        val c = when (s.kind) {
                            SegKind.Lift -> Ink.Amber
                            SegKind.Run -> Ink.Primary
                            SegKind.Rest -> Ink.Rest
                        }
                        Box(Modifier.weight(s.weight).fillMaxHeight().background(c))
                    }
                }
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    for (h in today.hours) Txt(h, 11.5f, color = Ink.Dim)
                    Txt(stringResource(R.string.now), 11.5f, color = Ink.Dim)
                }
            }
        }
    }
}
