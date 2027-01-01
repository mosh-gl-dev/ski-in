package app.skiin.nav

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import app.skiin.R
import app.skiin.core.Rules
import app.skiin.core.nav.GuideNotice
import app.skiin.core.nav.GuideSnap
import app.skiin.core.nav.Leg
import app.skiin.core.sitedoc.SiteDoc
import app.skiin.core.units.Units
import app.skiin.map3d.Friend
import app.skiin.settings.rememberUnitText
import app.skiin.ui.AskDialog
import app.skiin.ui.Card
import app.skiin.ui.DialogText
import app.skiin.ui.Icons
import app.skiin.ui.Ink
import app.skiin.ui.LineIcon
import app.skiin.ui.LocalBars
import app.skiin.ui.PrimaryButton
import app.skiin.ui.Tag
import app.skiin.ui.Txt
import kotlin.math.roundToInt

/** What the guidance screen can ask for. */
class NavGoActions(
    /** Back to the screen under this one; guidance goes on. */
    val back: () -> Unit = {},
    /** The voice control was tapped. */
    val voice: () -> Unit = {},
    val dismissNote: () -> Unit = {},
    /** "מסלול אחר": the plan screen with the same destination and level. */
    val other: () -> Unit = {},
    /** "המשך ברמה גבוהה יותר". */
    val harder: () -> Unit = {},
    /** "סיום הניווט", after the question was answered. */
    val end: () -> Unit = {},
    /** The row "[שם] מחכה ביעד": "הקבוצה שלי", over guidance, which goes on. */
    val group: () -> Unit = {},
)

/**
 * "הנחיה בזמן גלישה" (design: NavGo): the whole route at once. On top the map of all the legs, under it the leg
 * the skier is on and the one after it, then every leg in order with the current one framed, the profile, and
 * the sums of what is left. Nothing here is a turn instruction, a distance to a turn or a speed.
 * [doc] gives the rest of the site for the map's background. [friendNote] is "[שם] הפסיק לשתף מיקום" while the
 * friend the way leads to shares no position (spec 05); the way goes on to their last point. [waiting] is the
 * friend who waits at the destination, for the row "[שם] מחכה ביעד" (spec 04). [friends] are their figures on the
 * map ([GuideFriends.figures]); a tap on one hands its id to [onFriend].
 */
@Composable
fun NavGoScreen(
    ui: GuideUi, doc: SiteDoc?, act: NavGoActions, friendNote: String? = null, waiting: Waiting? = null,
    friends: List<Friend> = emptyList(), onFriend: (String) -> Unit = {},
) {
    var askEnd by rememberSaveable { mutableStateOf(false) }
    val bars = LocalBars.current
    val snap = ui.snap
    Column(Modifier.fillMaxSize().background(Ink.Bg).verticalScroll(rememberScrollState())) {
        Box(Modifier.fillMaxWidth().height(MAP_HEIGHT + bars.top)) {
            // a strip ("יצאת מהמסלול", "היעד זז", "המסלול השתנה") covers more of the map: the route is framed under it
            val covered = if (snap.notice != null) BAR_HEIGHT + 8.dp else 0.dp
            RouteMap(snap, doc, bars.top + BAR_HEIGHT + 8.dp + covered, Modifier.fillMaxSize(), friends, onFriend)
            Column(Modifier.padding(start = 12.dp, end = 12.dp, top = bars.top + 8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                TopRow(ui, act)
                when (snap.notice) {
                    GuideNotice.OFF_ROUTE -> NoticeStrip(stringResource(R.string.nav_off_route), stringResource(R.string.nav_off_route_sub))
                    // a right-to-left mark first: the friend's name may be in Latin letters
                    GuideNotice.DEST_MOVED -> NoticeStrip(
                        stringResource(R.string.nav_dest_moved), "‏" + stringResource(R.string.nav_dest_moved_sub, snap.route.to.nameHe ?: snap.route.to.name),
                    )
                    // "רכבל B2 סגור. זה המסלול החדש"; a run without a sign reads "מסלול סגור"
                    GuideNotice.CLOSED -> NoticeStrip(
                        stringResource(R.string.nav_closed),
                        stringResource(if (snap.closedLift) R.string.nav_closed_lift_sub else R.string.nav_closed_run_sub, snap.closedSign).replace("  ", " "),
                    )
                    null -> Unit
                }
            }
        }
        Column(Modifier.padding(start = 16.dp, end = 16.dp, top = 12.dp, bottom = bars.bottom + 16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            if (friendNote != null) FriendNote(friendNote)
            if (ui.voiceNote != null) VoiceNote(ui.voiceNote, act.dismissNote)
            when {
                snap.arrived -> ArrivedCard(snap)
                snap.blocked -> BlockedCard(snap, act.harder)
                else -> NowCard(snap)
            }
            if (snap.route.legs.isNotEmpty()) {
                Card(Modifier.fillMaxWidth(), pad = PaddingValues(start = 2.dp, end = 2.dp, top = 8.dp)) {
                    val current = if (snap.arrived) snap.route.legs.size else snap.current
                    LegStrip(snap.route.legs, snap.window, current = current)
                    LegProfile(snap.route.legs, snap.window, 76.dp, current = current, fraction = snap.fraction)
                }
            }
            if (snap.warningLeg >= 0 && !snap.blocked) WarningRow(snap, act.other)
            if (!snap.arrived) Sums(snap)
            if (waiting != null) WaitingRow(waiting, snap, act.group)
            if (ui.simulated) Tag(stringResource(R.string.nav_sim_tag), Ink.AmberSoft, Ink.Warn)
            EndButton { askEnd = true }
        }
    }
    if (askEnd) AskDialog(
        stringResource(R.string.nav_end_ask), stringResource(R.string.nav_end),
        onConfirm = {
            askEnd = false
            act.end()
        },
        dismiss = stringResource(R.string.nav_end_keep), onDismiss = { askEnd = false },
    ) { DialogText(stringResource(R.string.nav_end_ask_body)) }
}

private val MAP_HEIGHT = 376.dp
private val BAR_HEIGHT = 56.dp

/** Back, the arrival time with what is left, and the voice control: three dark pills over the map. */
@Composable
private fun TopRow(ui: GuideUi, act: NavGoActions) {
    val snap = ui.snap
    val to = snap.route.to.nameHe ?: snap.route.to.name
    val backSaid = stringResource(R.string.back)
    Row(Modifier.fillMaxWidth().height(BAR_HEIGHT), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Box(
            Modifier.size(BAR_HEIGHT).clip(CircleShape).background(Ink.NavBar).border(1.dp, Ink.LineHi, CircleShape)
                .clickable(role = Role.Button, onClick = act.back).semantics { contentDescription = backSaid },
            contentAlignment = Alignment.Center,
        ) { LineIcon(Icons.Back, 24.dp, Ink.Text) }
        val pill = RoundedCornerShape(BAR_HEIGHT / 2)
        Column(
            Modifier.weight(1f).height(BAR_HEIGHT).clip(pill).background(Ink.NavBar).border(1.dp, Ink.LineHi, pill).padding(horizontal = 12.dp)
                .semantics(mergeDescendants = true) { heading() },
            horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center,
        ) {
            if (snap.arrived) {
                Txt(stringResource(R.string.nav_arrived), 20f, weight = 900, line = 25f, maxLines = 1)
                Txt(to, 13f, weight = 500, line = 18f, maxLines = 1)
            } else {
                Txt(stringResource(R.string.nav_arrive, clock(snap.arrivalMs)), 20f, weight = 900, line = 25f, maxLines = 1)
                Txt(stringResource(R.string.nav_left_to, snap.remaining.minutes, to), 13f, weight = 500, line = 18f, maxLines = 1)
            }
        }
        VoiceControl(ui.voice, act.voice)
    }
}

/** One button in three states: "באוזנייה", "ברמקול", "קול כבוי". A tap switches the prompts on or off, never between the two outputs. */
@Composable
private fun VoiceControl(mode: VoiceMode, onClick: () -> Unit) {
    val on = mode != VoiceMode.OFF
    val shape = RoundedCornerShape(BAR_HEIGHT / 2)
    val fg = if (on) Ink.PrimaryText else Ink.Dim
    val label = stringResource(
        when (mode) {
            VoiceMode.EARPHONE -> R.string.nav_voice_earphone
            VoiceMode.SPEAKER -> R.string.nav_voice_speaker
            VoiceMode.OFF -> R.string.nav_voice_off
        },
    )
    val said = stringResource(if (on) R.string.nav_voice_on_said else R.string.nav_voice_off_said, label)
    Column(
        Modifier.width(78.dp).height(BAR_HEIGHT).clip(shape).background(if (on) Ink.PrimarySoft else Ink.NavBar)
            .border(1.dp, if (on) Ink.Primary else Ink.LineHi, shape)
            .clickable(role = Role.Switch, onClick = onClick).semantics(mergeDescendants = true) { contentDescription = said },
        horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(1.dp, Alignment.CenterVertically),
    ) {
        LineIcon(
            when (mode) {
                VoiceMode.EARPHONE -> Icons.Headphones
                VoiceMode.SPEAKER -> Icons.Speaker
                VoiceMode.OFF -> Icons.SpeakerOff
            },
            22.dp, fg,
        )
        Txt(label, 12f, color = fg, weight = 800, line = 15f, maxLines = 1)
    }
}

/**
 * "יצאת מהמסלול" or "היעד זז, המסלול עודכן": shown over the map for half a minute after a new route replaced the
 * old one. It does not move the rest of the screen.
 */
@Composable
private fun NoticeStrip(title: String, sub: String) {
    val shape = RoundedCornerShape(18.dp)
    Row(
        Modifier.fillMaxWidth().height(56.dp).clip(shape).background(Ink.AmberSoft).border(1.dp, Ink.Warn, shape).padding(horizontal = 14.dp)
            .semantics(mergeDescendants = true) {},
        horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically,
    ) {
        LineIcon(Icons.Reroute, 26.dp, Ink.Warn)
        Column(Modifier.weight(1f)) {
            Txt(title, 18f, color = Ink.Warn, weight = 900, line = 23f, maxLines = 1)
            Txt(sub, 13.5f, weight = 500, line = 19f, maxLines = 1)
        }
    }
}

/**
 * "דנה מחכה ביעד" · the destination's name and height (spec 04): a friend who shares their point stands at the
 * destination, or is it. A tap opens "הקבוצה שלי" over guidance.
 */
@Composable
private fun WaitingRow(w: Waiting, snap: GuideSnap, onClick: () -> Unit) {
    val title = "‏" + if (w.more > 0) stringResource(R.string.nav_waiting_more, w.name, w.more) else stringResource(R.string.nav_waiting, w.name)
    val place = snap.route.to.nameHe ?: snap.route.to.name
    val h = snap.route.endH
    val units = rememberUnitText()
    val sub = "‏" + if (h.isNaN()) place else stringResource(R.string.nav_waiting_at_u, place, units.text(Units.height(h.toDouble(), units.sys)))
    val open = stringResource(R.string.nav_waiting_open)
    val shape = RoundedCornerShape(20.dp)
    Row(
        Modifier.fillMaxWidth().height(64.dp).clip(shape).background(Ink.Surface).border(1.dp, Ink.LineHi, shape)
            .clickable(role = Role.Button, onClickLabel = open, onClick = onClick).padding(start = 14.dp, end = 10.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.size(40.dp).clip(CircleShape).background(Ink.GoodSoft), contentAlignment = Alignment.Center) { LineIcon(Icons.Person, 22.dp, Ink.GoodText) }
        Column(Modifier.weight(1f)) {
            Txt(title, 16f, weight = 800, line = 22f, maxLines = 1)
            Txt(sub, 13.5f, color = Ink.Dim, weight = 500, line = 19f, maxLines = 1)
        }
        LineIcon(Icons.Chevron, 20.dp, Ink.Dim)
    }
}

/** The friend the way leads to stopped sharing: stays while they do not share, so it needs no close button. */
@Composable
private fun FriendNote(text: String) {
    Card(Modifier.fillMaxWidth(), bg = Ink.AmberSoft, line = Ink.AmberSoft, pad = PaddingValues(horizontal = 14.dp, vertical = 12.dp)) {
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
            LineIcon(Icons.Person, 22.dp, Ink.Warn)
            Txt(text, 14f, Modifier.weight(1f), line = 20f)
        }
    }
}

/** Why there is no voice: said once by itself when the phone has no Hebrew voice, and whenever the silent control is tapped. */
@Composable
private fun VoiceNote(block: VoiceBlock, onClose: () -> Unit) {
    Card(Modifier.fillMaxWidth(), bg = Ink.AmberSoft, line = Ink.AmberSoft, pad = PaddingValues(start = 14.dp, end = 6.dp, top = 8.dp, bottom = 8.dp)) {
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
            LineIcon(Icons.SpeakerOff, 22.dp, Ink.Warn)
            Txt(
                stringResource(if (block == VoiceBlock.NO_VOICE) R.string.nav_voice_none else R.string.nav_voice_silent),
                14f, Modifier.weight(1f), line = 20f,
            )
            Box(Modifier.size(44.dp).clip(CircleShape).clickable(role = Role.Button, onClick = onClose), contentAlignment = Alignment.Center) {
                LineIcon(Icons.Close, 20.dp, Ink.Warn)
            }
        }
    }
}

/** The big sign of the leg the skier is on, with its arrow inside. */
@Composable
private fun BigSign(leg: Leg) {
    Box(contentAlignment = Alignment.Center) {
        LegSign(leg, 92.dp, edge = 4.dp, label = "")
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            val fg = if (leg.isLift) Ink.OnWarn else Ink.SnowLight
            if (leg.isLift && !leg.down) LineIcon(Icons.Up, 34.dp, fg)
            Txt(leg.sign, if (leg.sign.length > 2) 26f else 34f, color = fg, weight = 900, line = 36f, maxLines = 1)
            if (!leg.isLift || leg.down) LineIcon(Icons.Down, 26.dp, fg)
        }
    }
}

/** "אדום · 5 דק׳ · 1.2 ק״מ" for a run; "7 דק׳ · 440 מ׳ למעלה" for a lift (the climb, when the heights are known). */
@Composable
private fun legDetail(leg: Leg, then: Boolean): String {
    val minutes = stringResource(R.string.nav_minutes, leg.minutes)
    // in the chosen units ("יחידות", spec 11): a length with one decimal as the design writes it (1.4), a climb whole
    val units = rememberUnitText()
    if (!leg.isLift) {
        return stringResource(
            if (then) R.string.nav_run_detail_then_u else R.string.nav_run_detail_u,
            gradeWord(leg.grade), minutes, units.text(Units.km(leg.meters.toDouble(), units.sys, 1)),
        )
    }
    val climb = (leg.endH - leg.startH).let { if (it.isNaN()) 0 else it.roundToInt() }
    val height = units.text(Units.height(kotlin.math.abs(climb).toDouble(), units.sys))
    return when {
        leg.busy && then -> stringResource(R.string.nav_lift_detail_queue, leg.waitMinutes, leg.minutes)
        climb > 0 -> stringResource(R.string.nav_lift_detail_up_u, minutes, height)
        climb < 0 -> stringResource(R.string.nav_lift_detail_down_u, minutes, height)
        else -> minutes
    }
}

/** "עכשיו": the biggest thing on the screen, readable at a glance with gloves on; under it "ואז". */
@Composable
private fun NowCard(snap: GuideSnap) {
    val legs = snap.route.legs
    val cur = legs.getOrNull(snap.current)
    val next = legs.getOrNull(snap.current + 1)
    val to = snap.route.to.nameHe ?: snap.route.to.name
    Card(Modifier.fillMaxWidth(), radius = 26.dp, bg = Ink.SurfaceHi, line = Ink.LineHi, pad = PaddingValues(horizontal = 14.dp, vertical = 12.dp), gap = 10.dp) {
        if (cur != null) {
            Row(horizontalArrangement = Arrangement.spacedBy(14.dp), verticalAlignment = Alignment.CenterVertically) {
                BigSign(cur)
                Column(Modifier.weight(1f)) {
                    Txt(
                        stringResource(
                            if (snap.searching) R.string.nav_now_searching else if (snap.estimated) R.string.nav_now_estimated else R.string.nav_now_leg,
                            snap.current + 1, legs.size,
                        ),
                        15f, color = Ink.PrimaryText, weight = 700, line = 22f, maxLines = 1,
                    )
                    Txt(
                        stringResource(if (!cur.isLift) R.string.nav_skiing_down else if (cur.down) R.string.nav_riding_down else R.string.nav_riding_up),
                        36f, weight = 900, line = 44f, spacing = -0.5f, maxLines = 1,
                    )
                    Txt(legDetail(cur, false), 18f, weight = 700, line = 26f, maxLines = 1)
                }
            }
            Box(Modifier.fillMaxWidth().height(1.dp).background(Ink.LineHi))
        }
        Row(horizontalArrangement = Arrangement.spacedBy(14.dp), verticalAlignment = Alignment.CenterVertically) {
            Row(Modifier.width(92.dp), horizontalArrangement = Arrangement.spacedBy(4.dp, Alignment.CenterHorizontally), verticalAlignment = Alignment.CenterVertically) {
                if (next != null) {
                    LegSign(next, 58.dp, edge = 3.dp)
                    LineIcon(if (next.isLift && !next.down) Icons.Up else Icons.Down, 24.dp, if (next.isLift) Ink.Lift else Ink.Text)
                } else Box(Modifier.size(58.dp).clip(CircleShape).background(Ink.Amber), contentAlignment = Alignment.Center) { LineIcon(Icons.Pin, 30.dp, Ink.OnWarn) }
            }
            Column(Modifier.weight(1f)) {
                Txt(
                    when {
                        next == null -> stringResource(R.string.nav_then_destination)
                        next.isLift -> stringResource(R.string.nav_then_lift, next.sign)
                        else -> stringResource(R.string.nav_then_run, next.sign)
                    },
                    28f, weight = 900, line = 36f, maxLines = 1,
                )
                Txt(
                    if (next == null) to else legDetail(next, true), 16f,
                    color = if (next != null && next.busy) Ink.Warn else Ink.PrimaryText, weight = 500, line = 22f, maxLines = 1,
                )
            }
        }
    }
}

/** "הגעת": the destination was reached; the screen closes by itself ten seconds later. */
@Composable
private fun ArrivedCard(snap: GuideSnap) {
    Card(Modifier.fillMaxWidth(), radius = 26.dp, bg = Ink.GoodSoft, line = Ink.Good, pad = PaddingValues(horizontal = 14.dp, vertical = 16.dp)) {
        Row(horizontalArrangement = Arrangement.spacedBy(14.dp), verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(92.dp).clip(CircleShape).background(Ink.Good), contentAlignment = Alignment.Center) { LineIcon(Icons.Check, 52.dp, Ink.GoodSoft) }
            Column(Modifier.weight(1f)) {
                Txt(stringResource(R.string.nav_arrived), 40f, color = Ink.GoodText, weight = 900, line = 46f, maxLines = 1)
                Txt(snap.route.to.nameHe ?: snap.route.to.name, 18f, weight = 700, line = 26f, maxLines = 2)
            }
        }
    }
}

/** "אין דרך מכאן ליעד ברמה שבחרת": the skier decides; the app never takes a harder way by itself. */
@Composable
private fun BlockedCard(snap: GuideSnap, onHarder: () -> Unit) {
    val harder = snap.harder
    Card(Modifier.fillMaxWidth(), radius = 26.dp, bg = Ink.AmberSoft, line = Ink.Warn, pad = PaddingValues(16.dp), gap = 10.dp) {
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
            LineIcon(Icons.Warning, 28.dp, Ink.Warn)
            Txt(stringResource(if (harder == null) R.string.nav_no_way_from_here else R.string.nav_no_way_at_level), 20f, Modifier.weight(1f), color = Ink.Warn, weight = 900, line = 26f)
        }
        if (harder == null) Txt(stringResource(R.string.nav_no_way_from_here_sub), 14.5f, line = 21f)
        else {
            Txt(
                stringResource(R.string.nav_harder_offer, gradeWord(harder.hardest), harder.totalMinutes, liftCount(harder.liftCount)),
                14.5f, line = 21f,
            )
            PrimaryButton(stringResource(R.string.nav_go_harder), onHarder, height = 56.dp, textSize = 17f, arrow = false)
        }
    }
}

/** The one warning ahead: of the earliest leg that has one, a closing before a queue; with it "מסלול אחר". */
@Composable
private fun WarningRow(snap: GuideSnap, onOther: () -> Unit) {
    val leg = snap.route.legs.getOrNull(snap.warningLeg) ?: return
    val closing = leg.closingAtMs
    val shape = RoundedCornerShape(18.dp)
    Row(
        Modifier.fillMaxWidth().height(64.dp).clip(shape).background(Ink.AmberSoft).padding(start = 14.dp, end = 10.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically,
    ) {
        LineIcon(if (closing != null) Icons.Clock else Icons.Warning, 26.dp, Ink.Warn)
        Column(Modifier.weight(1f)) {
            Txt(
                if (closing != null) stringResource(R.string.nav_warn_closing, snap.warningLeg + 1, leg.sign, clock(closing))
                else stringResource(R.string.nav_warn_busy, snap.warningLeg + 1, leg.sign),
                16f, color = Ink.Warn, weight = 800, line = 22f, maxLines = 1,
            )
            if (closing == null) Txt(stringResource(R.string.nav_warn_queue, leg.waitMinutes), 13.5f, weight = 500, line = 19f, maxLines = 1)
        }
        val pill = RoundedCornerShape(22.dp)
        Box(
            Modifier.height(44.dp).clip(pill).border(1.5.dp, Ink.Warn, pill).clickable(role = Role.Button, onClick = onOther).padding(horizontal = 12.dp),
            contentAlignment = Alignment.Center,
        ) { Txt(stringResource(R.string.nav_other_route), 14f, color = Ink.Warn, weight = 800, maxLines = 1) }
    }
}

/** The four sums of what is left: minutes, kilometres of skiing, lifts, the hardest grade. */
@Composable
private fun Sums(snap: GuideSnap) {
    val r = snap.remaining
    val units = rememberUnitText()
    val ski = Units.km(r.skiMeters.toDouble(), units.sys, 1)
    Card(Modifier.fillMaxWidth().height(78.dp), pad = PaddingValues(horizontal = 14.dp)) {
        Row(Modifier.fillMaxSize(), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            Sum(stringResource(R.string.nav_sum_to_go), Modifier.weight(1f)) {
                Txt(r.minutes.toString(), 26f, weight = 900, line = 30f, maxLines = 1)
                Txt(stringResource(R.string.nav_unit_minutes), 14f, weight = 700, maxLines = 1)
            }
            Sum(stringResource(R.string.nav_sum_ski), Modifier.weight(1f)) {
                Txt(ski.number, 26f, weight = 900, line = 30f, maxLines = 1)
                Txt(units.word(ski.unit), 14f, weight = 700, maxLines = 1)
            }
            Sum(stringResource(R.string.nav_sum_lifts), Modifier.weight(1f)) {
                Txt(r.lifts.toString(), 26f, weight = 900, line = 30f, maxLines = 1)
                LineIcon(Icons.Up, 20.dp, Ink.Lift)
            }
            Sum(stringResource(R.string.nav_sum_hardest), Modifier.weight(1f)) {
                if (r.hardest == null) Txt(stringResource(R.string.nav_sum_none), 22f, weight = 900, line = 30f, maxLines = 1)
                else {
                    Box(Modifier.size(18.dp).clip(CircleShape).background(NavDraw.colour(r.hardest)).border(2.dp, Ink.SnowLight, CircleShape))
                    Txt(gradeWord(r.hardest), 22f, weight = 900, line = 30f, maxLines = 1)
                }
            }
        }
    }
}

@Composable
private fun Sum(name: String, modifier: Modifier, value: @Composable () -> Unit) {
    Column(modifier.semantics(mergeDescendants = true) {}) {
        Row(Modifier.height(30.dp), horizontalArrangement = Arrangement.spacedBy(4.dp), verticalAlignment = Alignment.CenterVertically) { value() }
        Txt(name, 12.5f, color = Ink.Dim, line = 18f, maxLines = 1)
    }
}

/** "סיום הניווט": 56 high like the other action buttons of guidance; it asks before it ends. */
@Composable
private fun EndButton(onClick: () -> Unit) {
    val shape = RoundedCornerShape(20.dp)
    Row(
        Modifier.fillMaxWidth().height(Rules.NAV_END_BUTTON_DP.dp).clip(shape).background(Ink.Surface).border(1.dp, Ink.LineHi, shape).clickable(role = Role.Button, onClick = onClick),
        horizontalArrangement = Arrangement.spacedBy(10.dp, Alignment.CenterHorizontally), verticalAlignment = Alignment.CenterVertically,
    ) {
        LineIcon(Icons.Close, 24.dp, Ink.Bad)
        Txt(stringResource(R.string.nav_end), 20f, weight = 800, maxLines = 1)
    }
}
