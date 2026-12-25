package app.skiin.nav

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import app.skiin.R
import app.skiin.core.nav.Level
import app.skiin.core.nav.NoRoute
import app.skiin.core.nav.OptionKind
import app.skiin.core.nav.OptionTag
import app.skiin.core.nav.Plan
import app.skiin.core.nav.RouteOption
import app.skiin.core.sitedoc.Grade
import app.skiin.ui.Card
import app.skiin.ui.Dot
import app.skiin.ui.Icons
import app.skiin.ui.Ink
import app.skiin.ui.LineIcon
import app.skiin.ui.Page
import app.skiin.ui.PrimaryButton
import app.skiin.ui.RoundButton
import app.skiin.ui.RowLine
import app.skiin.ui.Tag
import app.skiin.ui.TopBar
import app.skiin.ui.Txt
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** Everything "תכנון מסלול" shows. */
class NavPlanView(
    /** The chosen start, or null for "המיקום שלי". */
    val from: String?,
    /** My position is known, so a route can start from it. */
    val hasPosition: Boolean,
    val to: String?,
    val level: Level,
    /** Null while there is nothing to plan or the plan is being computed ([planning]). */
    val plan: Plan?,
    val planning: Boolean,
    /** The option whose card is open. */
    val open: RouteOption?,
    val nowMs: Long,
)

/** What the plan screen can ask for. */
class NavPlanActions(
    val back: () -> Unit = {},
    val pickFrom: () -> Unit = {},
    val pickTo: () -> Unit = {},
    val swap: () -> Unit = {},
    val level: (Level) -> Unit = {},
    val open: (OptionKind) -> Unit = {},
    /** Draw the open option on the map. */
    val show: () -> Unit = {},
)

/**
 * "תכנון מסלול" (design: NavPlan): from where and to where, the level, and up to three ways. The open card
 * shows the whole way as its ordered legs. Guidance is not built yet, so the button draws the way on the map.
 */
@Composable
fun NavPlanScreen(v: NavPlanView, act: NavPlanActions) {
    Page(
        pinned = { PrimaryButton(stringResource(R.string.nav_show_on_map), act.show, enabled = v.open != null, arrow = false) },
    ) {
        TopBar(stringResource(R.string.more_nav), act.back)
        Ends(v, act)
        LevelPicker(v.level, act.level)
        val plan = v.plan
        when {
            v.to == null -> Note(stringResource(R.string.nav_no_destination))
            v.from == null && !v.hasPosition -> Note(stringResource(R.string.nav_no_position))
            v.planning || plan == null -> Note(stringResource(R.string.nav_planning))
            plan.noRoute != null -> Note(
                stringResource(
                    when (plan.noRoute) {
                        NoRoute.START_OFF_MAP -> if (v.from == null) R.string.nav_me_off_map else R.string.nav_point_off_map
                        NoRoute.DESTINATION_OFF_MAP -> R.string.nav_point_off_map
                        else -> R.string.nav_no_way
                    },
                ),
            )
            else -> for (o in plan.options) OptionCard(o, o === v.open, v.nowMs) { act.open(o.kinds.first()) }
        }
    }
}

@Composable
private fun Note(text: String) {
    Card(Modifier.fillMaxWidth(), pad = PaddingValues(16.dp)) { Txt(text, 14.5f, color = Ink.Dim, line = 21f) }
}

/** The two fields, "מ" and "אל", and the button that swaps them. */
@Composable
private fun Ends(v: NavPlanView, act: NavPlanActions) {
    Card(Modifier.fillMaxWidth()) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                EndRow(stringResource(R.string.nav_from), v.from ?: stringResource(R.string.nav_my_position), false, v.from == null, act.pickFrom)
                RowLine()
                EndRow(stringResource(R.string.nav_to), v.to ?: stringResource(R.string.nav_where), v.to == null, false, act.pickTo)
            }
            if (v.from != null && v.to != null) {
                RoundButton(Icons.Transfer, stringResource(R.string.nav_swap), act.swap, Modifier.padding(end = 12.dp))
            }
        }
    }
}

@Composable
private fun EndRow(label: String, value: String, empty: Boolean, me: Boolean, onClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().heightIn(min = 52.dp).clickable(role = Role.Button, onClick = onClick).padding(horizontal = 16.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically,
    ) {
        Txt(label, 13.5f, Modifier.width(22.dp), color = Ink.Dim, weight = 700)
        if (me) Dot(Ink.Primary, 14.dp) else LineIcon(Icons.Pin, 20.dp, Ink.Amber)
        Txt(value, 16.5f, Modifier.weight(1f), color = if (empty) Ink.Dim else Ink.Text, weight = 700, maxLines = 1)
    }
}

/** "רק כחולים", "עד אדום", "הכול": one of the three is always chosen. */
@Composable
private fun LevelPicker(level: Level, onPick: (Level) -> Unit) {
    val shape = RoundedCornerShape(24.dp)
    Row(Modifier.fillMaxWidth().height(48.dp).clip(shape).background(Ink.Surface).border(1.dp, Ink.Line, shape).padding(3.dp)) {
        for (l in Level.entries) {
            val on = l == level
            Row(
                Modifier.weight(1f).height(42.dp).clip(RoundedCornerShape(21.dp)).background(if (on) Ink.PrimarySoft else Color.Transparent)
                    .clickable(role = Role.RadioButton) { onPick(l) },
                horizontalArrangement = Arrangement.spacedBy(6.dp, Alignment.CenterHorizontally),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                GradeDot(
                    when (l) {
                        Level.BLUE_ONLY -> Grade.BLUE
                        Level.UP_TO_RED -> Grade.RED
                        Level.ANY -> Grade.BLACK
                    },
                )
                Txt(
                    stringResource(
                        when (l) {
                            Level.BLUE_ONLY -> R.string.nav_level_blue
                            Level.UP_TO_RED -> R.string.nav_level_red
                            Level.ANY -> R.string.nav_level_any
                        },
                    ),
                    14.5f, color = if (on) Ink.PrimaryText else Ink.Dim, weight = if (on) 800 else 500, maxLines = 1,
                )
            }
        }
    }
}

/** The small circle in the colour of a grade; a black run is a dark circle in a light ring. */
@Composable
private fun GradeDot(grade: Grade?) {
    if (grade == Grade.BLACK) Box(Modifier.size(12.dp).clip(CircleShape).background(Ink.PisteBlackCore).border(2.dp, Ink.PisteBlack, CircleShape))
    else Dot(NavDraw.colour(grade), 12.dp)
}

/** One way to the destination. The open card shows its legs; a card above the chosen level is dim and does not open. */
@Composable
private fun OptionCard(o: RouteOption, open: Boolean, nowMs: Long, onOpen: () -> Unit) {
    val r = o.route
    Card(
        Modifier.fillMaxWidth().alpha(if (o.canOpen) 1f else .55f),
        bg = if (open) Ink.SurfaceHi else Ink.Surface, line = if (open) Ink.Primary else Ink.Line,
        onClick = if (o.canOpen && !open) onOpen else null, pad = PaddingValues(14.dp), gap = 8.dp,
    ) {
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            Row(Modifier.weight(1f), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                Txt(o.kinds.map { kindName(it) }.joinToString(stringResource(R.string.nav_names_join)), 17f, Modifier.weight(1f, fill = false), weight = 800, maxLines = 2)
                if (o.recommended) Tag(stringResource(R.string.nav_recommended), Ink.PrimarySoft, Ink.PrimaryText)
            }
            Txt(stringResource(R.string.nav_minutes, r.totalMinutes), 22f, weight = 900, maxLines = 1)
        }
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
            Txt(stringResource(R.string.nav_arrive, clock(r.arrivalMs(nowMs))), 13.5f, color = Ink.Dim, maxLines = 1)
            Row(horizontalArrangement = Arrangement.spacedBy(3.dp), verticalAlignment = Alignment.CenterVertically) {
                LineIcon(Icons.Up, 14.dp, Ink.Lift)
                Txt(liftCount(r.liftCount), 13.5f, color = Ink.Dim, maxLines = 1)
            }
            if (r.hardest != null) Row(horizontalArrangement = Arrangement.spacedBy(5.dp), verticalAlignment = Alignment.CenterVertically) {
                GradeDot(r.hardest)
                Txt(stringResource(R.string.nav_hardest, gradeWord(r.hardest)), 13.5f, color = Ink.Dim, maxLines = 1)
            }
        }
        if (o.tag != null) TagLine(o)
        if (open) {
            if (r.legs.isEmpty()) Txt(stringResource(R.string.nav_already_there), 14f, color = Ink.Dim)
            else LegStrip(r.legs, Modifier.padding(top = 4.dp))
        }
    }
}

/** The one warning of a card, in the words of the spec. */
@Composable
private fun TagLine(o: RouteOption) {
    val leg = o.route.legs.getOrNull(o.tagLeg)
    val sign = leg?.sign ?: ""
    val bad = o.tag == OptionTag.ABOVE_LEVEL
    val text = when (o.tag) {
        OptionTag.ABOVE_LEVEL -> stringResource(R.string.nav_tag_above)
        OptionTag.NO_ALL_BLUE_WAY -> stringResource(R.string.nav_tag_no_blue)
        OptionTag.NO_WAY_WITHOUT_BLACK -> stringResource(R.string.nav_tag_no_red)
        OptionTag.LIFT_CLOSING -> stringResource(R.string.nav_tag_closing, sign, clock(leg?.closingAtMs ?: 0))
        OptionTag.LIFT_BUSY -> stringResource(R.string.nav_tag_busy, sign, leg?.waitMinutes ?: 0)
        OptionTag.BLACK_RUN -> stringResource(R.string.nav_tag_black, sign)
        null -> return
    }
    Tag(text, if (bad) Ink.BadSoft else Ink.AmberSoft, if (bad) Ink.Bad else Ink.Amber, height = 28.dp) {
        LineIcon(if (o.tag == OptionTag.LIFT_CLOSING) Icons.Clock else Icons.Warning, 15.dp, if (bad) Ink.Bad else Ink.Amber)
    }
}

@Composable
private fun kindName(kind: OptionKind): String = stringResource(
    when (kind) {
        OptionKind.EASIEST -> R.string.nav_easiest
        OptionKind.FASTEST -> R.string.nav_fastest
        OptionKind.FEWEST_LIFTS -> R.string.nav_fewest_lifts
    },
)

/** "בלי רכבלים", "רכבל אחד", "2 רכבלים". */
@Composable
fun liftCount(n: Int): String = when (n) {
    0 -> stringResource(R.string.nav_lifts_none)
    1 -> stringResource(R.string.nav_lifts_one)
    else -> stringResource(R.string.nav_lifts_many, n)
}

/** A time of day as the design writes it, 11:54. */
fun clock(ms: Long): String = SimpleDateFormat("HH:mm", Locale.US).format(Date(ms))
