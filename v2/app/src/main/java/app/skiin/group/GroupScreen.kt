package app.skiin.group

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import app.skiin.R
import app.skiin.core.units.Units
import app.skiin.settings.rememberUnitText
import app.skiin.ui.AskDialog
import app.skiin.ui.Card
import app.skiin.ui.DialogText
import app.skiin.ui.Face
import app.skiin.ui.IconBubble
import app.skiin.ui.Icons
import app.skiin.ui.Ink
import app.skiin.ui.LineIcon
import app.skiin.ui.LinkRow
import app.skiin.ui.Page
import app.skiin.ui.PillButton
import app.skiin.ui.PrimaryButton
import app.skiin.ui.RoundButton
import app.skiin.ui.RowLine
import app.skiin.ui.SkiSwitch
import app.skiin.ui.Tag
import app.skiin.ui.TextInput
import app.skiin.ui.TextLink
import app.skiin.ui.TopBar
import app.skiin.ui.Txt
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

/** Where I am, for the availability card and the distances. */
data class MyPlace(val lat: Double?, val lon: Double?, val atSite: Boolean, val recording: Boolean)

class GroupActions(
    val back: () -> Unit = {},
    /**
     * Runs [then] when I have a name. Without one the action is cut: "הדמות שלי" opens on the name field (spec 10,
     * rule 2), and after "שמור" the screen is given the action back as [GroupScreen]'s `resume`.
     */
    val needName: (what: NameFor, then: () -> Unit) -> Unit = { _, then -> then() },
    val create: (String) -> Unit = {},
    val haveCode: (String) -> Unit = {},
    val invite: () -> Unit = {},
    val setHidden: (Boolean) -> Unit = {},
    val leave: () -> Unit = {},
    val rename: (String) -> Unit = {},
    val remove: (String) -> Unit = {},
    val retry: () -> Unit = {},
    val removedSeen: () -> Unit = {},
    /** "הראה את [שם] במפה". */
    val showOnMap: (Member) -> Unit = {},
    /** "נווט אל [שם]"; offered only when I have a position. */
    val navigateTo: (Member, Point) -> Unit = { _, _ -> },
)

private enum class Ask { None, Create, Code, Leave, Rename, RemovePick }

/** "הקבוצה שלי" (spec 05). No speed of anyone, and no ranking, anywhere on it. */
@Composable
fun GroupScreen(
    ui: GroupUi, me: MyPlace, nowMs: Long, act: GroupActions, busy: Boolean = false, error: String? = null,
    walkie: @Composable () -> Unit = {},
    /** The action that was cut to give a name, now that there is one: its question opens; then [resumed] is called. */
    resume: NameFor? = null,
    resumed: () -> Unit = {},
) {
    var ask by remember { mutableStateOf(Ask.None) }
    // on a phone whose account moved to another phone, a group starts with "התחל חשבון חדש בטלפון הזה" (spec 11)
    val account = rememberStartNewGate()
    LaunchedEffect(resume) {
        // only the two questions of someone without a group; anything else is not this screen's to go on with
        val next = when (resume) {
            NameFor.CreateGroup -> Ask.Create
            NameFor.JoinGroup -> Ask.Code
            else -> null
        }
        if (next != null && ui.group == null) ask = next
        if (resume != null) resumed()
    }
    var removeWho by remember { mutableStateOf<Member?>(null) }
    var menu by remember { mutableStateOf(false) }
    val g = ui.group
    val iAmAdmin = g != null && g.admin == ui.me
    val hidden = g?.members?.firstOrNull { it.id == ui.me }?.hidden ?: false

    Page(gap = 14.dp) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.weight(1f)) { TopBar(stringResource(R.string.grp_title), act.back) }
            if (g != null) RoundButton(Icons.Dots, stringResource(R.string.grp_menu_leave), { menu = !menu })
        }
        if (menu && g != null) {
            Card(Modifier.fillMaxWidth(), bg = Ink.SurfaceHi, line = Ink.LineHi) {
                if (iAmAdmin) {
                    LinkRow(stringResource(R.string.grp_menu_rename), { menu = false; ask = Ask.Rename }, enabled = !ui.offline, chevron = false)
                    RowLine()
                    LinkRow(stringResource(R.string.grp_menu_remove), { menu = false; ask = Ask.RemovePick },
                        enabled = !ui.offline && g.members.size > 1, chevron = false)
                    RowLine()
                }
                LinkRow(stringResource(R.string.grp_menu_leave), { menu = false; ask = Ask.Leave }, chevron = false)
            }
        }
        if (ui.offline) Banner(stringResource(if (ui.loaded) R.string.grp_offline else R.string.grp_offline_first), Ink.AmberSoft, Ink.Amber)
        if (error != null) Banner(error, Ink.BadSoft, Ink.Bad)

        when {
            !ui.loaded && ui.offline -> TextLink(stringResource(R.string.grp_retry), act.retry)
            !ui.loaded -> Skeleton()
            g == null -> NoGroup(busy, onCreate = { account.go { act.needName(NameFor.CreateGroup) { ask = Ask.Create } } },
                onCode = { account.go { act.needName(NameFor.JoinGroup) { ask = Ask.Code } } })
            else -> InGroup(ui, g, me, nowMs, hidden, act, walkie)
        }
    }

    when (ask) {
        Ask.Create -> TextAsk(stringResource(R.string.grp_create_title), stringResource(R.string.grp_name_hint), 24, "",
            ok = { act.create(it); ask = Ask.None }, cancel = { ask = Ask.None }, valid = { it.trim().length >= 2 })
        Ask.Code -> TextAsk(stringResource(R.string.grp_link_title), stringResource(R.string.grp_link_hint), 300, "",
            ok = { act.haveCode(it); ask = Ask.None }, cancel = { ask = Ask.None }, valid = { GroupRepo.codeOf(it).length == 6 }, ltr = true)
        Ask.Rename -> TextAsk(stringResource(R.string.grp_menu_rename), stringResource(R.string.grp_name_hint), 24, g?.name ?: "",
            ok = { act.rename(it); ask = Ask.None }, cancel = { ask = Ask.None }, valid = { it.trim().length >= 2 })
        Ask.Leave -> AskDialog(
            stringResource(R.string.grp_leave_q, g?.name ?: ""), stringResource(R.string.grp_leave_yes), { act.leave(); ask = Ask.None },
            stringResource(R.string.grp_cancel), { ask = Ask.None },
        ) { DialogText(stringResource(R.string.grp_leave_body)) }
        Ask.RemovePick -> AskDialog(stringResource(R.string.grp_remove_pick), stringResource(R.string.grp_cancel), { ask = Ask.None }, null, {}) {
            for (m in g?.members.orEmpty().filter { it.id != ui.me }) {
                LinkRow(m.name, { removeWho = m; ask = Ask.None }, chevron = false)
            }
        }
        Ask.None -> {}
    }
    removeWho?.let { m ->
        AskDialog(stringResource(R.string.grp_remove_q, m.name), stringResource(R.string.grp_remove_yes), { act.remove(m.id); removeWho = null },
            stringResource(R.string.grp_cancel), { removeWho = null }) {}
    }
    ui.removedFrom?.let { name ->
        AskDialog(stringResource(R.string.grp_removed, name), stringResource(R.string.grp_ok), act.removedSeen, null, act.removedSeen) {}
    }
}

@Composable
private fun Banner(text: String, bg: Color, fg: Color) {
    Row(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).background(bg).padding(horizontal = 14.dp, vertical = 10.dp),
        horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically,
    ) {
        LineIcon(Icons.Warning, 20.dp, fg)
        Txt(text, 14f, color = fg, weight = 600, line = 20f)
    }
}

@Composable
private fun Skeleton() {
    repeat(3) {
        Box(Modifier.fillMaxWidth().height(64.dp).clip(RoundedCornerShape(18.dp)).background(Ink.Surface))
    }
}

@Composable
private fun NoGroup(busy: Boolean, onCreate: () -> Unit, onCode: () -> Unit) {
    Card(Modifier.fillMaxWidth(), pad = PaddingValues(20.dp), gap = 12.dp) {
        IconBubble(Icons.Group, size = 56.dp, iconSize = 30.dp)
        Txt(stringResource(R.string.grp_none_title), 22f, weight = 800)
        Txt(stringResource(R.string.grp_none_body), 15f, color = Ink.Dim, line = 22f)
    }
    PrimaryButton(stringResource(R.string.grp_create), onCreate, enabled = !busy)
    TextLink(stringResource(R.string.grp_have_link), onCode)
}

@Composable
private fun InGroup(ui: GroupUi, g: GroupView, me: MyPlace, nowMs: Long, hidden: Boolean, act: GroupActions, walkie: @Composable () -> Unit) {
    val onMountain = g.members.count { m -> !m.hidden && ui.points[m.id]?.let { nowMs - it.t < ON_MOUNTAIN_MS } == true } +
        (if (!hidden && me.atSite && me.recording) 1 else 0)
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Txt(g.name, 26f, weight = 900)
        Txt(pluralStringResource(R.plurals.grp_count, g.members.size, g.members.size, onMountain), 14f, color = Ink.Dim)
    }
    val alone = g.members.size <= 1
    if (alone) {
        PrimaryButton(stringResource(R.string.grp_invite), act.invite, arrow = false, enabled = !ui.offline || g.invite != null)
        Txt(stringResource(R.string.grp_alone), 14f, color = Ink.Dim, line = 20f)
    } else {
        PillButton(stringResource(R.string.grp_invite), Ink.PrimarySoft, Ink.PrimaryText, act.invite)
    }
    Availability(hidden, me, ui.offline, act.setHidden)

    val others = g.members.filter { it.id != ui.me }
    if (others.isNotEmpty()) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Txt(stringResource(R.string.grp_friends), 17f, Modifier.weight(1f), weight = 800)
            Txt(stringResource(if (me.lat != null) R.string.grp_by_distance else R.string.grp_no_me), 12.5f, color = Ink.Dim)
        }
        var open by remember { mutableStateOf<String?>(null) }
        Card(Modifier.fillMaxWidth()) {
            val rows = sortMembers(others, ui.points, me, nowMs)
            rows.forEachIndexed { i, m ->
                if (i > 0) RowLine()
                MemberRow(m, ui.points[m.id], me, nowMs, m.id == g.admin, open == m.id, { open = if (open == m.id) null else m.id }, act)
            }
        }
    }
    walkie()
}

@Composable
private fun Availability(hidden: Boolean, me: MyPlace, offline: Boolean, onChange: (Boolean) -> Unit) {
    val shape = RoundedCornerShape(18.dp)
    Column(
        Modifier.fillMaxWidth().clip(shape).background(if (hidden) Ink.AmberSoft else Ink.GoodSoft)
            .border(if (hidden) 2.dp else 1.dp, if (hidden) Ink.Warn else Ink.Line, shape).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Txt(stringResource(if (hidden) R.string.grp_hidden_title else R.string.grp_visible_title), 16f, weight = 800)
                val sub = when {
                    hidden -> stringResource(R.string.grp_hidden_sub)
                    !me.atSite -> stringResource(R.string.grp_not_at_site)
                    !me.recording -> stringResource(R.string.grp_not_recording)
                    else -> stringResource(R.string.grp_visible_now)
                }
                Txt(sub, 13f, color = if (hidden) Ink.Warn else if (me.atSite && me.recording) Ink.GoodText else Ink.Dim, weight = 600, line = 18f)
            }
            // the switch reads "the group sees me": on is visible
            SkiSwitch(!hidden, { onChange(!it) }, stringResource(R.string.grp_visible_title))
        }
        Txt(stringResource(if (hidden) R.string.grp_hidden_body else R.string.grp_visible_body), 13f, color = Ink.Dim, line = 19f)
        if (offline) Txt(stringResource(R.string.grp_hide_later), 12.5f, color = Ink.Amber, line = 18f)
    }
}

@Composable
private fun MemberRow(
    m: Member, p: Point?, me: MyPlace, nowMs: Long, admin: Boolean, open: Boolean, toggle: () -> Unit, act: GroupActions,
) {
    val shown = !m.hidden && p != null
    Column {
    Row(
        Modifier.fillMaxWidth().heightIn(min = 68.dp).then(if (shown) Modifier.clickable(onClick = toggle) else Modifier)
            .padding(horizontal = 14.dp, vertical = 10.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically,
    ) {
        Face(faceOf(m), 44.dp, Modifier.alpha(if (m.hidden) .4f else 1f))
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                Txt(m.name.ifEmpty { "—" }, 15.5f, weight = 700, maxLines = 1)
                if (admin) Tag(stringResource(R.string.grp_tag_admin), Ink.Chip, Ink.Dim, height = 22.dp, textSize = 11.5f)
            }
            val status = when {
                m.hidden -> stringResource(R.string.grp_member_hidden)
                p == null -> stringResource(R.string.grp_off_mountain)
                else -> doingText(p.doing)
            }
            Txt(status, 13f, color = Ink.Dim, maxLines = 1)
            if (m.hidden) Txt(stringResource(R.string.grp_member_hidden_dist), 12.5f, color = Ink.Dim, maxLines = 1)
            else if (shown) {
                val parts = listOfNotNull(
                    distanceText(me, p!!),
                    ((nowMs - p.t) / 60_000).toInt().takeIf { nowMs - p.t > STALE_MS }?.let { stringResource(R.string.grp_updated, it) },
                )
                if (parts.isNotEmpty()) Txt(parts.joinToString(" · "), 12.5f, color = Ink.PrimaryText, maxLines = 1)
            }
        }
        if (m.hidden) Tag(stringResource(R.string.grp_tag_hidden), Ink.AmberSoft, Ink.Warn)
    }
    // spec 05: the two actions only for a friend whose position is shown; "נווט אל" needs my position
    if (open && shown) {
        Row(
            Modifier.fillMaxWidth().padding(start = 14.dp, end = 14.dp, bottom = 12.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            val name = m.name.ifEmpty { "—" }
            PillButton(stringResource(R.string.grp_show_on_map, name), Ink.PrimarySoft, Ink.PrimaryText, { act.showOnMap(m) },
                Modifier.weight(1f), pad = 12.dp)
            val canNav = me.lat != null && me.lon != null
            PillButton(stringResource(R.string.grp_navigate_to, name), if (canNav) Ink.PrimarySoft else Ink.Chip,
                if (canNav) Ink.PrimaryText else Ink.Dim, { if (canNav) act.navigateTo(m, p!!) }, Modifier.weight(1f), pad = 12.dp)
        }
        if (me.lat == null || me.lon == null) {
            Txt(stringResource(R.string.grp_navigate_no_me), 12.5f, Modifier.padding(start = 14.dp, end = 14.dp, bottom = 12.dp),
                color = Ink.Dim, line = 18f)
        }
    }
    }
}

@Composable
private fun doingText(d: String): String = stringResource(
    when (d) {
        "lift" -> R.string.grp_doing_lift
        "ski" -> R.string.grp_doing_ski
        "stand" -> R.string.grp_doing_stand
        "walk" -> R.string.grp_doing_walk
        "eat" -> R.string.grp_doing_eat
        else -> R.string.grp_doing_unknown
    },
)

@Composable
private fun distanceText(me: MyPlace, p: Point): String? {
    val lat = me.lat ?: return null
    val lon = me.lon ?: return null
    val d = metres(lat, lon, p.lat, p.lon)
    // "350 מ׳ ממך", "1.2 ק״מ ממך", and in imperial "800 רגל ממך" (spec 10, rule 15): the rounding is core's Units.away
    val units = rememberUnitText()
    return stringResource(R.string.grp_away, units.text(Units.away(d.toDouble(), units.sys)))
}

@Composable
private fun TextAsk(
    title: String, hint: String, max: Int, start: String, ok: (String) -> Unit, cancel: () -> Unit, valid: (String) -> Boolean,
    ltr: Boolean = false,
) {
    var v by remember { mutableStateOf(start) }
    AskDialog(title, stringResource(R.string.grp_next), { if (valid(v)) ok(v.trim()) }, stringResource(R.string.grp_cancel), cancel) {
        TextInput(v, { v = it }, hint, maxLength = max, ltr = ltr)
    }
}

/**
 * The small name dialog. The group and the add form no longer use it: they open "הדמות שלי" on the name field
 * (spec 10, rule 2). It stays for the site page's queue question, until that moves too.
 */
@Composable
fun MyNameAsk(ok: (String) -> Unit, cancel: () -> Unit) =
    TextAsk(stringResource(R.string.grp_myname_title), stringResource(R.string.grp_myname_hint), 16, "", ok, cancel,
        valid = { app.skiin.core.avatar.AvatarRules.cleanName(it) != null })   // the rule of "השם שלי": the server refuses any other name

/** "הזמנה לקבוצה": a link alone joins nobody. */
@Composable
fun JoinAsk(group: GroupView, full: Boolean, leaves: String?, join: () -> Unit, notNow: () -> Unit) {
    AskDialog(
        group.name, stringResource(if (full) R.string.grp_ok else if (leaves != null) R.string.grp_join_switch else R.string.grp_join),
        if (full) notNow else join, if (full) null else stringResource(R.string.grp_not_now), notNow,
    ) {
        Row(horizontalArrangement = Arrangement.spacedBy((-8).dp)) { for (m in group.members.take(6)) Face(faceOf(m), 36.dp) }
        DialogText(group.members.joinToString(", ") { it.name })
        if (full) DialogText(stringResource(R.string.grp_full)) else {
            DialogText(stringResource(R.string.grp_join_privacy), dim = true)
            if (leaves != null) DialogText(stringResource(R.string.grp_join_leaves, leaves))
        }
    }
}

const val ON_MOUNTAIN_MS = 5 * 60_000L      // "Y על ההר עכשיו": an update in the last 5 minutes
const val STALE_MS = 2 * 60_000L            // "עודכן לפני N דק׳" after 2 minutes

/** Order of the list (spec 05): with a position by distance, then off the mountain, then hidden; each by name. */
fun sortMembers(ms: List<Member>, pts: Map<String, Point>, me: MyPlace, nowMs: Long): List<Member> {
    fun rank(m: Member) = when {
        m.hidden -> 2
        pts[m.id] != null -> 0
        else -> 1
    }
    return ms.sortedWith(compareBy<Member>({ rank(it) }, { m ->
        val p = pts[m.id]
        if (rank(m) == 0 && me.lat != null && me.lon != null && p != null) metres(me.lat, me.lon, p.lat, p.lon) else 0.0
    }, { it.name }))
}

fun metres(lat1: Double, lon1: Double, lat2: Double, lon2: Double): Double {
    val r = 6_371_000.0
    val p1 = Math.toRadians(lat1)
    val p2 = Math.toRadians(lat2)
    val dp = p2 - p1
    val dl = Math.toRadians(lon2 - lon1)
    val a = sin(dp / 2) * sin(dp / 2) + cos(p1) * cos(p2) * sin(dl / 2) * sin(dl / 2)
    return 2 * r * atan2(sqrt(a), sqrt(1 - a))
}
