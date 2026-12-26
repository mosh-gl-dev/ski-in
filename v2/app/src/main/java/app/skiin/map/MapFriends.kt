package app.skiin.map

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import app.skiin.Prefs
import app.skiin.core.sitedoc.SiteDoc
import app.skiin.group.GroupRepo
import app.skiin.group.GroupUi
import app.skiin.group.Point
import app.skiin.group.STALE_MS
import app.skiin.group.faceOf
import app.skiin.map3d.Friend

/** The numbers of friends on the map and as a destination. */
object FriendRules {
    /** "סף עמעום דמות חבר" (spec 10): a friend whose last point is older than this is drawn dim on the map. */
    const val DIM_MS = 10 * 60_000L
    /** "שולי שטח האתר" (spec 10): a point this far outside the lines of the site still counts as at the site, metres. */
    const val SITE_MARGIN_M = 2_000
    /** Not in the spec: the 3D map opened on a friend looks at them from this far, metres. */
    const val VIEW_M = 900.0
    /** Not in the spec: the view from above opened on a friend shows this much ground round them, metres each way. */
    const val TOP_MARGIN_M = 300.0
    /** Not in the spec: how often an open screen reads the clock again to age the friends' points (whole minutes). */
    const val CLOCK_MS = 15_000L
}

/** Where a friend stands on a site map: site metres east and north. */
data class FriendAt(val e: Double, val n: Double)

/** The friends of the group as the map draws them. Plain logic: no Android, tested on the PC. */
object FriendMarks {
    /** [p] in the metres of [doc]; null when it is not at this site (spec 04: a figure for "מיקום ידוע באתר" only). */
    fun at(p: Point, doc: SiteDoc): FriendAt? {
        val e = doc.east(p.lon)
        val n = doc.north(p.lat)
        val b = doc.bounds
        val m = FriendRules.SITE_MARGIN_M
        return if (e < b[0] - m || e > b[2] + m || n < b[1] - m || n > b[3] + m) null else FriendAt(e, n)
    }

    /** Whole minutes since [p] was taken. */
    fun ageMinutes(p: Point, nowMs: Long): Int = ((nowMs - p.t).coerceAtLeast(0) / 60_000).toInt()

    /** Spec 04, 05 and 10: an age is told beside a friend only when it is over "סף הצגת גיל עדכון" (2 minutes). */
    fun showsAge(p: Point, nowMs: Long): Boolean = nowMs - p.t > STALE_MS

    /** The figure goes faint after "סף עמעום דמות חבר" (10 minutes, spec 10). */
    fun dim(p: Point, nowMs: Long): Boolean = nowMs - p.t > FriendRules.DIM_MS

    /**
     * Every friend with a known point at the site of [doc]: never myself, never one who hides (spec 04: "גם לא
     * במיקום האחרון"). [marked] is the id of the friend the map was opened on; [noName] stands for a friend with
     * no name yet, and [age] words the age of a point in whole minutes ("לפני 6 דק׳").
     */
    fun of(ui: GroupUi, doc: SiteDoc, nowMs: Long, marked: String?, noName: String, age: (Int) -> String): List<Friend> {
        val members = ui.group?.members ?: return emptyList()
        // without knowing who I am, my own point would stand on the map as a friend's
        if (ui.me == null) return emptyList()
        return members.mapNotNull { m ->
            if (m.id == ui.me || m.hidden) return@mapNotNull null
            val p = ui.points[m.id] ?: return@mapNotNull null
            val at = at(p, doc) ?: return@mapNotNull null
            Friend(
                m.id, m.name.ifEmpty { noName }, at.e, at.n, faceOf(m).jacket.toArgb(),
                dim = dim(p, nowMs), note = if (showsAge(p, nowMs)) age(ageMinutes(p, nowMs)) else null, marked = m.id == marked,
            )
        }
    }
}

/**
 * Keeps the group's event line open while the calling screen is shown, so the friends on it move ("קצב רענון
 * מיקומי הקבוצה במסך פתוח", spec 10: the map and guidance among them). Only for someone in a group: anyone else
 * would be given an account just by opening the map. Only while the app is on the screen (started): a map left
 * open under another app keeps no line open (spec 05: no fetching for a screen that is not shown).
 */
@Composable
fun KeepGroupLive() {
    val context = LocalContext.current
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    LaunchedEffect(lifecycle) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            // read on every return to the screen: a group joined meanwhile counts
            if (Prefs(context).groupId.isNotEmpty()) GroupRepo.listen(context)
        }
    }
}
