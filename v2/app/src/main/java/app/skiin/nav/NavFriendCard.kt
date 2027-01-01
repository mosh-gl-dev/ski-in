package app.skiin.nav

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import app.skiin.R
import app.skiin.core.sitedoc.SiteDoc
import app.skiin.core.units.Units
import app.skiin.group.GroupUi
import app.skiin.group.Member
import app.skiin.group.faceOf
import app.skiin.map.FriendMarks
import app.skiin.map3d.Friend
import app.skiin.settings.rememberUnitText
import app.skiin.ui.Card
import app.skiin.ui.Face
import app.skiin.ui.Ink
import app.skiin.ui.PillButton
import app.skiin.ui.SkiInTheme
import app.skiin.ui.Tag
import app.skiin.ui.TextLink
import app.skiin.ui.Txt
import kotlin.math.hypot

/**
 * What the card of a friend on the guidance map shows (spec 04, "כרטיס חבר: מצב, מרחק, 'נווט אל'"; spec 05, the row
 * of a friend whose position is shown): who, what they are doing, the age of their point when it is over 2 minutes,
 * how far they are in a straight line from where I am (null without a position of mine), and whether guidance leads
 * to them. Never a speed.
 */
class FriendCardView(
    val member: Member,
    val name: String,
    /** What the group says they are doing: "lift", "ski", "stand", "walk", "eat", or anything else for "על ההר". */
    val doing: String,
    val ageMinutes: Int?,
    val distanceM: Double?,
    /** Their point is older than "סף עמעום דמות חבר": the face is dim, as the figure. */
    val dim: Boolean,
    /** Guidance leads to them: "נווט אל" makes no sense, the card says so instead. */
    val destination: Boolean,
) {
    /** "נווט אל [שם]" needs my position (spec 05: "אין מיקום שלי ... כפתור 'נווט אל' מושבת"). */
    val canNavigate: Boolean get() = distanceM != null
}

/** The friends on the map of the guidance screen. Plain logic: no Android, tested on the PC. */
object GuideFriends {
    /**
     * The figures at the destination (spec 04: "סימון 'היעד', עם דמות החבר כשחבר גלוי מחכה שם"): the friend guidance
     * leads to ([friendId]) wherever they are, since the destination follows them, and every friend [FriendTargets.waiting]
     * counts, so the figures and the row "[שם] מחכה ביעד" are the same people. Drawn as on the mountain map
     * ([FriendMarks.of]): never myself or one who hides, dim after 10 minutes, the age under the name after 2; the
     * friend guidance leads to is marked.
     */
    fun figures(
        ui: GroupUi, doc: SiteDoc, destE: Double, destN: Double, friendId: String?, nowMs: Long, noName: String, age: (Int) -> String,
    ): List<Friend> {
        val ids = FriendTargets.waitingNear(ui, doc, destE, destN, friendId, nowMs, noName).mapTo(HashSet()) { it.first.id }
        if (friendId != null) ids += friendId
        if (ids.isEmpty()) return emptyList()
        return FriendMarks.of(ui, doc, nowMs, friendId, noName, age).filter { it.id in ids }
    }

    /**
     * The card of the friend [id]; null once they hide, lose their point or leave the site (the card closes: spec 04,
     * a friend who hides is not shown "גם לא במיקום האחרון"). ([meE], [meN]) is where I am in site metres, NaN when
     * not known.
     */
    fun card(ui: GroupUi, doc: SiteDoc, id: String, meE: Float, meN: Float, friendId: String?, nowMs: Long, noName: String): FriendCardView? {
        if (ui.me == null || id == ui.me) return null
        val m = ui.group?.members?.firstOrNull { it.id == id && !it.hidden } ?: return null
        val p = ui.points[id] ?: return null
        val at = FriendMarks.at(p, doc) ?: return null
        val d = if (meE.isNaN() || meN.isNaN()) null else hypot(at.e - meE, at.n - meN)
        val age = if (FriendMarks.showsAge(p, nowMs)) FriendMarks.ageMinutes(p, nowMs) else null
        return FriendCardView(m, m.name.ifEmpty { noName }, p.doing, age, d, FriendMarks.dim(p, nowMs), id == friendId)
    }
}

/**
 * The card a tap on a friend's figure on the guidance map opens: face, name, what they are doing, how far and how old
 * the point is, and what can be done from here: "הראה במפה" (the mountain map on them; guidance goes on) and, for a
 * friend guidance does not lead to already, "נווט אל" (the plan screen with them as the destination; the running
 * guidance goes on until "התחל ניווט" there, as with "מסלול אחר"). Talking to them is "לחץ ודבר" of "הקבוצה שלי",
 * which speaks to the whole group (spec 05: no private talk), so the card has no button of its own for it.
 */
@Composable
fun GuideFriendCard(card: FriendCardView, onClose: () -> Unit, onShowOnMap: () -> Unit, onNavigate: () -> Unit) {
    Dialog(onDismissRequest = onClose) {
        SkiInTheme {
            Card(Modifier.fillMaxWidth(), radius = 26.dp, bg = Ink.SurfaceHi, line = Ink.LineHi, pad = PaddingValues(20.dp), gap = 14.dp) {
                Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
                    Face(faceOf(card.member), 52.dp, Modifier.alpha(if (card.dim) .5f else 1f))
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        // a right-to-left mark first: a name in Latin letters would turn the line left to right
                        Txt("‏" + card.name, 20f, Modifier.semantics { heading() }, weight = 800, line = 26f, maxLines = 1)
                        Txt(doingText(card.doing), 14.5f, color = Ink.Dim, line = 20f, maxLines = 1)
                    }
                }
                val parts = listOfNotNull(
                    card.distanceM?.let { distanceText(it) },
                    card.ageMinutes?.let { stringResource(R.string.grp_updated, it) },
                )
                if (parts.isNotEmpty()) Txt(parts.joinToString(" · "), 14f, color = Ink.PrimaryText, weight = 600, line = 20f)
                if (card.destination) Tag(stringResource(R.string.nav_friend_card_dest), Ink.AmberSoft, Ink.Warn)
                PillButton(
                    stringResource(R.string.grp_show_on_map, card.name), Ink.PrimarySoft, Ink.PrimaryText, onShowOnMap,
                    Modifier.fillMaxWidth(), height = 48.dp, pad = 12.dp,
                )
                if (!card.destination) {
                    val can = card.canNavigate
                    PillButton(
                        stringResource(R.string.grp_navigate_to, card.name), if (can) Ink.PrimarySoft else Ink.Chip, if (can) Ink.PrimaryText else Ink.Dim,
                        { if (can) onNavigate() }, Modifier.fillMaxWidth(), height = 48.dp, pad = 12.dp,
                    )
                    if (!can) Txt(stringResource(R.string.grp_navigate_no_me), 12.5f, color = Ink.Dim, line = 18f)
                }
                TextLink(stringResource(R.string.close), onClose, color = Ink.Dim)
            }
        }
    }
}

/**
 * What a friend is doing, in words. A copy of the private `doingText` of group/GroupScreen.kt, kept the same until the
 * two share one function.
 */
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

/**
 * A straight-line distance as spec 05 words it: up to 1,000 m in metres rounded to 10 ("350 מ׳ ממך"), above it in km
 * with one decimal ("1.2 ק״מ ממך"). The rule of the private `distanceText` of group/GroupScreen.kt, on site metres.
 */
@Composable
private fun distanceText(m: Double): String {
    // in imperial "800 רגל ממך" (spec 10, rule 15); the rounding of both systems is core's Units.away
    val units = rememberUnitText()
    return stringResource(R.string.grp_away, units.text(Units.away(m, units.sys)))
}
