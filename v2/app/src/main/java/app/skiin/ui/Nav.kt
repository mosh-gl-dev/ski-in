package app.skiin.ui

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.ViewModel
import app.skiin.map.MapModel
import app.skiin.nav.NavModel
import app.skiin.nav.Quick
import app.skiin.sitelist.SiteListFrom

/** Every place the shell can show. A screen never names another screen; it reports a tap and the shell decides. */
sealed interface Dest {
    data object Welcome : Dest
    data object Privacy : Dest
    data object Permissions : Dest
    /** The five tabs; which one is [ShellState.tab]. */
    data object Tabs : Dest
    data object Settings : Dest
    /** "התראות", a sub-screen of the settings (spec 11). */
    data object Notifications : Dest
    /** The privacy screen opened again from the settings. */
    data object PrivacyAgain : Dest
    /** The permission cards opened from a warning or from the settings, until the checklist screen exists. */
    data object PermissionsAgain : Dest
    data object DevRecord : Dest
    data object DevMap : Dest
    /** "מפת ההר" of the site [site] in "צפייה" mode (spec 10, rule 12): opened from the site's page and the globe. */
    data class SiteMap(val site: String) : Dest
    /** "מפת ההר" of [site] in "בחירת נקודה" mode, for "איפה על ההר" of "הוספת מידע" (spec 07). */
    data class MapPick(val site: String, val purpose: app.skiin.community.PickFor = app.skiin.community.PickFor.INFO) : Dest
    /** The recorded days of this app, read by the day reader. */
    data object DevDay : Dest
    /** "תכנון מסלול". */
    data object NavPlan : Dest
    /** The list a start ([start] true) or a destination is picked from; with [quick], the list of that quick destination. */
    data class NavPick(val start: Boolean, val quick: Quick? = null) : Dest
    /** "הנחיה בזמן גלישה": the running guidance. */
    data object NavGo : Dest
    /** "הדמיית ניווט", under More > "פיתוח". */
    data object NavSim : Dest
    /** "עמוד חופשה": the holiday whose first ski day is [id] ("2026-12-15"). */
    data class Trip(val id: String) : Dest
    /** "ציר זמן של יום": the day [date] ("2026-12-16"). */
    data class DayLine(val date: String) : Dest
    /** The import of a recording file of the first app, under More > "פיתוח". */
    data object DevImport : Dest
    /** "הקבוצה שלי". */
    data object Group : Dest
    /** "הגלובוס" (spec 11): every ski site of the world. */
    data object Globe : Dest
    /** "רשימת אתרים" (spec 07); [from] decides what a tap on a site does. */
    data class SiteList(val from: SiteListFrom) : Dest
    /** "מידע על אתר" (spec 07) of the catalogue site [id]; [part] ("rent") is the part it opens scrolled to. */
    data class SitePage(val id: String, val part: String? = null) : Dest
    /** "תכנון טיול" (spec 07); [site] set when it came from a site's page ("תכנן טיול לכאן"). */
    data class Planner(val site: String? = null) : Dest
    /** "הוספת מידע" (spec 07) for [site], with the kind [kind] ("food", "rent", "tip", "parking", "fix") marked. */
    data class AddInfo(val site: String, val kind: String? = null) : Dest
    /** "התרומות שלי" (spec 08): everything I sent, its state and the points. */
    data object MyItems : Dest
    /** The partner screen opened over another screen ("הצטרף לתוכנית השותפים" of "הוספת מידע"), with a back button. */
    data object Partner : Dest
    /** "מפות ואחסון" (spec 11): the map packs per country. */
    data object Packs : Dest
    /** "איפה אתה גולש בעיקר" (spec 11): the fourth step of the first run ([firstRun]), or opened from "מפות ואחסון". */
    data class MainCountries(val firstRun: Boolean) : Dest
    /**
     * "הדמות שלי" (spec 05). [nameFirst]: the name field takes the keyboard at once, and nothing more (the row
     * "השם שלי" of "החשבון שלי": a figure may still be saved without a name). [nameNeeded]: opened to give a name
     * before an action (spec 10, rule 2: a group, a first contribution): "שמור" is refused without a name, and after
     * it the screen under this one goes on with what it was doing.
     */
    data class Avatar(val nameFirst: Boolean = false, val nameNeeded: Boolean = false) : Dest
    /** "יחידות" (spec 11). */
    data object Units : Dest
    /** "אודות ומקורות מידע" and its "רישיונות קוד פתוח" (spec 11). */
    data object About : Dest
    data object Licences : Dest
    /** "תנאי שימוש ופרטיות", the document (spec 11). */
    data object Terms : Dest
    /** "החשבון שלי" (spec 11) and the confirmation of "מחיקת החשבון והנתונים". */
    data object Account : Dest
    data object AccountDelete : Dest
    /** "העברה מטלפון ישן" opened directly: the QR link of the old phone (skiin://move). */
    data class MoveIn(val code: String? = null) : Dest
    /** "ייצוא, ייבוא, גיבוי ושחזור" (spec 11); [start] is the flow to begin at once (a settings row), or none. */
    data class Transfer(val start: app.skiin.transfer.Flow? = null) : Dest
    /** A screen of the spec that is not built yet; [title] is its name (a string resource). */
    data class Soon(val title: Int) : Dest
}

/**
 * Where the user is: a back stack of [Dest] and the chosen tab. Plain state, no navigation library.
 * It lives as long as the activity does through rotation, and dies with the process, so a cold start
 * always goes through the splash screen's routing.
 */
class ShellState : ViewModel() {
    private val stack = mutableStateListOf<Dest>()
    var tab by mutableStateOf(Tab.Home)
    /** False until the splash screen has loaded and routed. */
    var booted by mutableStateOf(false)
    /** The open map and the way planned on it: shared by the map, the plan screen and the day screen. */
    val map = MapModel()
    val nav = NavModel()

    val top: Dest? get() = stack.lastOrNull()
    val depth: Int get() = stack.size

    /** Opens [dest] over the current screen. A second quick tap on the same button does nothing. */
    fun go(dest: Dest) {
        if (stack.lastOrNull() != dest) stack.add(dest)
    }

    /** Closes the current screen. False when there is nothing under it. */
    fun back(): Boolean {
        if (stack.size <= 1) return false
        stack.removeAt(stack.lastIndex)
        return true
    }

    /**
     * Closes screens down to the nearest [dest] under the current one, which is then shown. False, and nothing
     * closed, when [dest] is not in the stack below the top.
     */
    fun backTo(dest: Dest): Boolean {
        val at = stack.subList(0, (stack.size - 1).coerceAtLeast(0)).lastIndexOf(dest)
        if (at < 0) return false
        while (stack.size > at + 1) stack.removeAt(stack.lastIndex)
        return true
    }

    /**
     * As [backTo], to the nearest screen under the current one that [match] takes (the partner screen: back to the
     * "הוספת מידע" it was opened from, rather than a second one over it).
     */
    fun backWhere(match: (Dest) -> Boolean): Boolean {
        val at = stack.subList(0, (stack.size - 1).coerceAtLeast(0)).indexOfLast(match)
        if (at < 0) return false
        while (stack.size > at + 1) stack.removeAt(stack.lastIndex)
        return true
    }

    /** Forgets the history and starts from [dests]; the last one is shown. */
    fun start(vararg dests: Dest) {
        stack.clear()
        stack.addAll(dests)
    }
}

/**
 * The names under which the screens of the stack keep what they remember (the scroll position) while another
 * screen covers them, so that back returns to the same place (spec 02 and 03).
 */
object EntryKeys {
    /** The name of the screen [dest] standing [depth] deep in the stack. */
    fun of(depth: Int, dest: Dest?): String = "$depth/$dest"

    /** Of the names [seen] so far, those whose screen is gone now that [current] is on top: all at its depth or deeper. */
    fun dead(seen: Collection<String>, current: String): List<String> {
        val depth = current.substringBefore('/').toIntOrNull() ?: return emptyList()
        return seen.filter { it != current && (it.substringBefore('/').toIntOrNull() ?: Int.MAX_VALUE) >= depth }
    }
}
