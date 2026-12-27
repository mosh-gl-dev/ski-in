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
    /** "מידע על אתר" (spec 07) of the catalogue site [id]. */
    data class SitePage(val id: String) : Dest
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
