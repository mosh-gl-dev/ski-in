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
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import app.skiin.R
import app.skiin.core.Rules
import app.skiin.core.nav.LegWindow
import app.skiin.core.nav.Level
import app.skiin.core.nav.NavRoute
import app.skiin.core.nav.NoRoute
import app.skiin.core.nav.OptionKind
import app.skiin.core.nav.OptionTag
import app.skiin.core.nav.Plan
import app.skiin.core.nav.RouteOption
import app.skiin.core.sitedoc.Grade
import app.skiin.core.units.Shown
import app.skiin.core.units.Units
import app.skiin.settings.rememberUnitText
import app.skiin.ui.Card
import app.skiin.ui.Dot
import app.skiin.ui.Icons
import app.skiin.ui.Ink
import app.skiin.ui.LineIcon
import app.skiin.ui.Page
import app.skiin.ui.RoundButton
import app.skiin.ui.RowLine
import app.skiin.ui.Tag
import app.skiin.ui.TopBar
import app.skiin.ui.Txt
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.roundToInt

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
    /** The quick destination the current one was picked through: its chip is marked. */
    val quick: Quick? = null,
    /** The user is in a group: the quick destination "חבר" is shown (spec 04). */
    val friends: Boolean = false,
) {
    /** Guidance starts only at my own position, with an option open. */
    val canStart: Boolean get() = open != null && from == null && hasPosition
}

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
    val quick: (Quick) -> Unit = {},
    /** "התחל ניווט" with the open option. */
    val start: () -> Unit = {},
)

/**
 * "תכנון מסלול" (design: NavPlan): from where and to where, the quick destinations, the level, and up to three
 * ways. The open card shows the whole way as its ordered legs over their height profile, and "התחל ניווט"
 * starts guidance along it. A way that does not start at my position can only be looked at on the map.
 */
@Composable
fun NavPlanScreen(v: NavPlanView, act: NavPlanActions) {
    Page(
        pinnedBottom = 20.dp,
        pinned = {
            if (v.open != null && v.from != null) Row(
                Modifier.fillMaxWidth().heightIn(min = 44.dp).padding(bottom = 4.dp),
                horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically,
            ) {
                Txt(stringResource(R.string.nav_start_only_me), 13.5f, Modifier.weight(1f), color = Ink.Dim, line = 19f)
                Txt(
                    stringResource(R.string.nav_show_on_map), 14.5f,
                    Modifier.clip(RoundedCornerShape(12.dp)).clickable(role = Role.Button, onClick = act.show).padding(horizontal = 8.dp, vertical = 12.dp),
                    color = Ink.Primary, weight = 700, maxLines = 1,
                )
            }
            StartButton(v.canStart, act.start)
        },
    ) {
        TopBar(stringResource(R.string.more_nav), act.back)
        Ends(v, act)
        QuickRow(v.quick, v.friends, act.quick)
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
            else -> for (o in plan.options) OptionCard(o, o === v.open, v.nowMs, v.from == null) { act.open(o.kinds.first()) }
        }
    }
}

/** "התחל ניווט", pinned under the options: the one big button of the screen. */
@Composable
private fun StartButton(enabled: Boolean, onClick: () -> Unit) {
    val fg = if (enabled) Ink.OnPrimary else Ink.Dim
    Row(
        Modifier.fillMaxWidth().height(Rules.NAV_START_BUTTON_DP.dp).clip(RoundedCornerShape(20.dp)).background(if (enabled) Ink.Primary else Ink.Chip)
            .clickable(enabled = enabled, role = Role.Button, onClick = onClick),
        horizontalArrangement = Arrangement.spacedBy(10.dp, Alignment.CenterHorizontally), verticalAlignment = Alignment.CenterVertically,
    ) {
        LineIcon(Icons.NavArrow, 24.dp, fg)
        Txt(stringResource(R.string.nav_start), 21f, color = fg, weight = 900, maxLines = 1)
    }
}

/** The quick destinations, sharing the width of the row. "חבר" joins them when the user is in a group ([friends]). */
@Composable
private fun QuickRow(chosen: Quick?, friends: Boolean, onPick: (Quick) -> Unit) {
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        for (q in Quick.entries) {
            if (q == Quick.FRIEND && !friends) continue
            val on = q == chosen
            val shape = RoundedCornerShape(16.dp)
            Column(
                Modifier.weight(1f).height(48.dp).clip(shape).background(if (on) Ink.PrimarySoft else Ink.Surface)
                    .border(1.dp, if (on) Ink.Primary else Ink.LineHi, shape).clickable(role = Role.Button) { onPick(q) },
                horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center,
            ) {
                LineIcon(
                    when (q) {
                        Quick.FRIEND -> Icons.Person
                        Quick.FOOD -> Icons.Food
                        Quick.LIFT -> Icons.LiftCabin
                        Quick.TOILETS -> Icons.Toilets
                        Quick.HOTEL -> Icons.Bed
                    },
                    20.dp, if (on) Ink.PrimaryText else Ink.Primary,
                )
                Txt(
                    stringResource(
                        when (q) {
                            Quick.FRIEND -> R.string.nav_quick_friend
                            Quick.FOOD -> R.string.nav_quick_food
                            Quick.LIFT -> R.string.nav_quick_lift
                            Quick.TOILETS -> R.string.nav_quick_toilets
                            Quick.HOTEL -> R.string.nav_quick_hotel
                        },
                    ),
                    12.5f, color = if (on) Ink.PrimaryText else Ink.Text, weight = if (on) 800 else 500, line = 16f, maxLines = 1,
                )
            }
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
                EndRow(
                    stringResource(R.string.nav_from),
                    v.from ?: stringResource(if (v.hasPosition) R.string.nav_my_position else R.string.nav_position_unknown),
                    v.from == null && !v.hasPosition, v.from == null, act.pickFrom,
                )
                RowLine()
                EndRow(stringResource(R.string.nav_to), v.to ?: stringResource(R.string.nav_where), v.to == null, false, act.pickTo)
            }
            // without a destination there is nothing to swap; from my position there must be a position to swap to
            val can = v.to != null && (v.from != null || v.hasPosition)
            RoundButton(Icons.Transfer, stringResource(R.string.nav_swap), { if (can) act.swap() }, Modifier.padding(end = 12.dp).alpha(if (can) 1f else .4f))
        }
    }
}

@Composable
private fun EndRow(label: String, value: String, empty: Boolean, me: Boolean, onClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().heightIn(min = 46.dp).clickable(role = Role.Button, onClick = onClick).padding(horizontal = 16.dp),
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

/**
 * One way to the destination. A closed card is two rows; the open one adds its legs, the line of a busy lift
 * and the height profile. A card above the chosen level is dim and does not open.
 */
@Composable
private fun OptionCard(o: RouteOption, open: Boolean, nowMs: Long, fromMe: Boolean, onOpen: () -> Unit) {
    val r = o.route
    // in the open card a busy lift is told in full under the legs, in place of its tag
    val busyLine = open && o.tag == OptionTag.LIFT_BUSY
    Card(
        Modifier.fillMaxWidth(), radius = 22.dp,
        bg = if (open) Ink.SurfaceHi else Ink.Surface, line = if (open) Ink.Primary else Ink.Line,
        onClick = if (o.canOpen && !open) onOpen else null, pad = PaddingValues(horizontal = 12.dp, vertical = 7.dp), gap = 3.dp,
    ) {
        // the tags stand beside one name, and under the names when the card carries two or three
        val beside = o.kinds.size == 1
        val tags: @Composable () -> Unit = {
            if (o.recommended) Tag(stringResource(R.string.nav_recommended), Ink.PrimarySoft, Ink.PrimaryText)
            if (o.tag != null && !busyLine) TagLine(o, full = false)
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            Row(Modifier.weight(1f), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                Txt(o.kinds.map { kindName(it) }.joinToString(stringResource(R.string.nav_names_join)), 17f, Modifier.weight(1f, fill = false), weight = 800, maxLines = 2)
                if (beside) tags()
            }
            Txt(stringResource(R.string.nav_minutes, r.totalMinutes), 22f, Modifier.alpha(if (o.canOpen) 1f else .5f), weight = 900, maxLines = 1)
        }
        if (!beside && (o.recommended || (o.tag != null && !busyLine))) {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) { tags() }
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
        if (open) {
            if (r.legs.isEmpty()) Txt(stringResource(R.string.nav_already_there), 14f, color = Ink.Dim)
            else {
                val window = LegWindow.plan(r.legs.size)
                LegStrip(r.legs, window, Modifier.padding(top = 6.dp))
                if (busyLine) TagLine(o, full = true)
                LegProfile(r.legs, window, 46.dp, Modifier.padding(top = 2.dp))
                ProfileLabels(r, fromMe)
            }
        }
    }
}

/**
 * Under the profile: the start, the highest point of the whole way and the destination. The map knows how
 * high one point is above another, not above the sea, so the two heights are told against the start.
 */
@Composable
private fun ProfileLabels(r: NavRoute, fromMe: Boolean) {
    val legs = r.legs
    if (legs.any { it.startH.isNaN() || it.endH.isNaN() }) return
    val start = legs.first().startH
    // in the chosen units ("יחידות", spec 11): whole metres, or feet rounded to 10
    val units = rememberUnitText()
    fun rel(h: Float): Shown {
        val d = (h - start).roundToInt()
        val v = Units.height(kotlin.math.abs(d).toDouble(), units.sys)
        // the sign stays in front of the number inside the Hebrew line; a difference that rounds to nothing has none
        val number = if (d == 0 || v.number == "0") "0" else if (d > 0) "\u200E+${v.number}" else "\u200E\u2212${v.number}"
        return Shown(number, v.unit)
    }
    val peak = rel(legs.maxOf { maxOf(it.startH, it.endH) })
    val end = rel(legs.last().endH)
    Row(verticalAlignment = Alignment.CenterVertically) {
        Txt(stringResource(if (fromMe) R.string.nav_profile_now else R.string.nav_profile_start), 12f, Modifier.weight(1f), color = Ink.Dim, maxLines = 1)
        Txt(stringResource(R.string.nav_profile_peak_u, peak.number, units.word(peak.unit)), 12f, color = Ink.Dim, maxLines = 1)
        Txt(stringResource(R.string.nav_profile_end_u, end.number, units.word(end.unit)), 12f, Modifier.weight(1f), color = Ink.Dim, maxLines = 1, align = TextAlign.End)
    }
}

/** The one warning of a card, in the words of the spec; [full] for the whole line of a busy lift. */
@Composable
private fun TagLine(o: RouteOption, full: Boolean) {
    val leg = o.route.legs.getOrNull(o.tagLeg)
    val sign = leg?.sign ?: ""
    val bad = o.tag == OptionTag.ABOVE_LEVEL
    val text = when (o.tag) {
        OptionTag.ABOVE_LEVEL -> stringResource(R.string.nav_tag_above)
        OptionTag.NO_ALL_BLUE_WAY -> stringResource(R.string.nav_tag_no_blue)
        OptionTag.NO_WAY_WITHOUT_BLACK -> stringResource(R.string.nav_tag_no_red)
        OptionTag.LIFT_CLOSING -> stringResource(R.string.nav_tag_closing, sign, clock(leg?.closingAtMs ?: 0))
        OptionTag.LIFT_BUSY -> if (full) stringResource(R.string.nav_tag_busy, sign, leg?.waitMinutes ?: 0) else stringResource(R.string.nav_tag_busy_short, sign)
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
