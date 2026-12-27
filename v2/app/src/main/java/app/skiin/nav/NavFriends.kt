package app.skiin.nav

import app.skiin.core.Rules
import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import app.skiin.R
import app.skiin.core.nav.Level
import app.skiin.core.nav.NavEnd
import app.skiin.core.sitedoc.SiteDoc
import app.skiin.group.GroupUi
import app.skiin.group.Member
import app.skiin.group.Point
import app.skiin.group.metres
import app.skiin.map.FriendMarks
import app.skiin.map.FriendRules
import kotlin.math.hypot
import app.skiin.ui.Ink
import app.skiin.ui.InfoRow
import app.skiin.ui.LinkRow
import app.skiin.ui.Page
import app.skiin.ui.RowGroup
import app.skiin.ui.RowLine
import app.skiin.ui.TopBar
import app.skiin.ui.Txt

/**
 * A friend of the group as a destination: who, and the last point the group had for them (spec 04, 05). Kept in
 * degrees, so it can be chosen before the map of the site is loaded; [FriendTargets.target] puts it on the map.
 */
data class FriendDest(val id: String, val name: String, val lat: Double, val lon: Double) {
    companion object {
        fun of(m: Member, p: Point, noName: String) = FriendDest(m.id, m.name.ifEmpty { noName }, p.lat, p.lon)
    }
}

/** What a line of the friend list allows: going there, nothing (and why). */
enum class FriendState { PICK, NO_WAY, OFF_MOUNTAIN, HIDDEN }

/**
 * One line of the list behind the quick destination "חבר": the friend, the minutes of the easiest way to them when
 * one was looked for, and the age of their point in whole minutes when it is over 2 minutes (spec 04). Never a speed.
 */
class FriendLine(val id: String, val name: String, val state: FriendState, val dest: FriendDest?, val minutes: Int?, val ageMinutes: Int?)

/**
 * "[שם] מחכה ביעד" of the guidance screen (spec 04): the friend nearest the destination who waits there, [more]
 * others who wait there too, and the friend's id.
 */
data class Waiting(val id: String, val name: String, val more: Int)

/** Friends as destinations. Plain logic: no Android, tested on the PC. */
object FriendTargets {
    /** The id of a friend's target, after this. A friend is never one of the site's own targets. */
    const val ID_PREFIX = "friend:"
    /** Spec 04 and 10: when a friend who is the destination moves more than this, metres, the destination follows them. */
    const val MOVED_M = Rules.NAV_FRIEND_MOVED_M.toDouble()
    /** Spec 10, "מרחק מחכה ביעד": a friend this close to the destination, metres, is at it. */
    const val WAITING_M = Rules.NAV_FRIEND_WAITING_M
    /**
     * Not in the spec: what a friend's point says they are doing that counts as waiting (standing, at a restaurant).
     * A friend skiing past the destination or riding a lift over it does not wait there.
     */
    private val STILL = setOf("stand", "eat")
    /** What says the friend guidance leads to is on the move, so not waiting: skiing, riding a lift. */
    private val MOVING = setOf("ski", "lift")

    /**
     * Who waits at the destination of guidance (spec 04: "מוצג רק לחבר גלוי שנמצא עד 100 מ׳ מהיעד או שהוא היעד"):
     * friends who share their point, not older than "סף עמעום דמות חבר" (a point of 20 minutes ago says nothing
     * of now), at the site of [doc], within [WAITING_M] of ([destE], [destN]), site metres, and standing still.
     * [friendId] is the friend guidance leads to, when it does: they are the destination wherever they stand and
     * however old their point is (spec 04: without reception they stay at their last point), and wait unless their
     * point says they ski or ride a lift (a phone standing still often reports "unknown").
     * Null when nobody waits; a friend who hides is never named.
     */
    fun waiting(ui: GroupUi, doc: SiteDoc, destE: Double, destN: Double, friendId: String?, nowMs: Long, noName: String): Waiting? {
        val near = waitingNear(ui, doc, destE, destN, friendId, nowMs, noName)
        val first = near.firstOrNull() ?: return null
        return Waiting(first.first.id, first.second, near.size - 1)
    }

    /**
     * Everyone [waiting] counts, nearest the destination first, each with the name shown: the row "[שם] מחכה ביעד" and
     * the figures at the destination of the guidance map ([GuideFriends.figures]) are the same people.
     */
    fun waitingNear(ui: GroupUi, doc: SiteDoc, destE: Double, destN: Double, friendId: String?, nowMs: Long, noName: String): List<Pair<Member, String>> {
        val members = ui.group?.members ?: return emptyList()
        if (ui.me == null) return emptyList()
        return members.mapNotNull { m ->
            if (m.id == ui.me || m.hidden) return@mapNotNull null
            val p = ui.points[m.id] ?: return@mapNotNull null
            val still = if (m.id == friendId) p.doing !in MOVING else nowMs - p.t <= FriendRules.DIM_MS && p.doing in STILL
            if (!still) return@mapNotNull null
            val at = FriendMarks.at(p, doc) ?: return@mapNotNull null
            val d = if (m.id == friendId) 0.0 else hypot(at.e - destE, at.n - destN)
            if (d > WAITING_M) null else Triple(m, d, m.name.ifEmpty { noName })
        }.sortedWith(compareBy({ it.second }, { it.third })).map { it.first to it.third }
    }

    /**
     * [f] as a destination on [site]: their last point, which the planner snaps to the nearest run or station like
     * any point of the map, and which cannot be navigated to when there is none within the snap distance.
     */
    fun target(f: FriendDest, site: NavSite): NavTarget {
        val end = NavEnd(f.name, f.name, site.doc.east(f.lon).toFloat(), site.doc.north(f.lat).toFloat())
        return NavTarget(ID_PREFIX + f.id, TargetKind.OTHER, f.name, null, end, site.planner.nodeOf(end) >= 0)
    }

    /** True when [now] stands so far from [was] that the destination must follow (spec 04, "חבר שזז"). */
    fun moved(was: FriendDest, now: FriendDest): Boolean = metres(was.lat, was.lon, now.lat, now.lon) > MOVED_M

    /**
     * The friend [id] as a destination at their point now; null when they hide or have no point (spec 04: a friend
     * who hides is never a destination, and is not followed, "גם לא במיקום האחרון").
     */
    fun current(id: String, ui: GroupUi, noName: String): FriendDest? {
        val m = ui.group?.members?.firstOrNull { it.id == id && it.id != ui.me && !it.hidden } ?: return null
        val p = ui.points[id] ?: return null
        return FriendDest.of(m, p, noName)
    }

    /**
     * True while the friend [id] that guidance leads to shares no position with the group: hidden, or the server
     * took the point away (spec 05: "[שם] הפסיק לשתף מיקום"). Not before the group is known.
     */
    fun stoppedSharing(id: String, ui: GroupUi): Boolean {
        val g = ui.group ?: return false
        return ui.points[id] == null || g.members.none { it.id == id && !it.hidden }
    }

    /**
     * The friends of the group for the list of "חבר": first those with a point at the site, nearest in minutes from
     * [from] first (without a start, by name); then those with no way to them; then those not on the mountain; last
     * those who hide, who cannot be picked (spec 04). A few milliseconds a friend: call it off the main thread.
     */
    fun lines(site: NavSite, ui: GroupUi, from: NavEnd?, level: Level, nowMs: Long, noName: String): List<FriendLine> {
        val members = ui.group?.members ?: return emptyList()
        // without knowing who I am, I would be one of my own friends
        if (ui.me == null) return emptyList()
        return members.filter { it.id != ui.me }.map { m ->
            val name = m.name.ifEmpty { noName }
            val p = ui.points[m.id]
            when {
                m.hidden -> FriendLine(m.id, name, FriendState.HIDDEN, null, null, null)
                p == null || FriendMarks.at(p, site.doc) == null -> FriendLine(m.id, name, FriendState.OFF_MOUNTAIN, null, null, null)
                else -> {
                    val dest = FriendDest.of(m, p, noName)
                    val t = target(dest, site)
                    // the first option is always the easiest way, the one the plan screen opens
                    val minutes = if (t.onMap && from != null) site.planner.plan(from, t.end, level, nowMs).options.firstOrNull()?.route?.totalMinutes else null
                    val ok = t.onMap && (from == null || minutes != null)
                    val age = if (FriendMarks.showsAge(p, nowMs)) FriendMarks.ageMinutes(p, nowMs) else null
                    FriendLine(m.id, name, if (ok) FriendState.PICK else FriendState.NO_WAY, dest, minutes, age)
                }
            }
        }.sortedWith(compareBy({ it.state }, { it.minutes ?: Int.MAX_VALUE }, { it.name }))
    }
}

/**
 * The list behind the quick destination "חבר" (spec 04): the friends of the group, the nearest in minutes first.
 * A friend who hides is shown as "מוסתר" and cannot be picked. [lines] is null while the ways are being planned.
 */
@Composable
fun NavFriendScreen(title: String, group: String, lines: List<FriendLine>?, onBack: () -> Unit, onPick: (FriendDest) -> Unit) {
    Page(gap = 16.dp) {
        TopBar(title, onBack)
        when {
            lines == null -> Txt(stringResource(R.string.nav_planning), 14.5f, color = Ink.Dim)
            lines.isEmpty() -> Txt(stringResource(R.string.nav_friend_none), 14.5f, color = Ink.Dim, line = 21f)
            else -> RowGroup(group) {
                for ((i, l) in lines.withIndex()) {
                    if (i > 0) RowLine()
                    val age = l.ageMinutes?.let { stringResource(R.string.nav_friend_age, it) }
                    when (l.state) {
                        FriendState.PICK -> LinkRow(
                            l.name, { l.dest?.let(onPick) }, value = l.minutes?.let { stringResource(R.string.nav_minutes, it) }, sub = age, chevron = false,
                        )
                        FriendState.NO_WAY -> InfoRow(
                            l.name, sub = listOfNotNull(stringResource(R.string.nav_quick_no_way), age).joinToString(" · "), enabled = false,
                        )
                        FriendState.OFF_MOUNTAIN -> InfoRow(l.name, sub = stringResource(R.string.grp_off_mountain), enabled = false)
                        FriendState.HIDDEN -> InfoRow(l.name, sub = stringResource(R.string.nav_friend_hidden), enabled = false)
                    }
                }
            }
        }
    }
}
