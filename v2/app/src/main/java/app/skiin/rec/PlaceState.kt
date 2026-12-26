package app.skiin.rec

import app.skiin.core.sites.RecMem
import app.skiin.core.sites.RecMode
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/**
 * Where the phone is for the app, and what the recording does about it: the one thing the home screens, the
 * status strip and the settings read. [here], [anchor] and [last] are site names ready to show.
 */
data class PlaceStatus(
    val mem: RecMem = RecMem(),
    /** The site of [RecMem.hereSite]; whether the phone is still there is [atSite]. */
    val here: String = "",
    /** "אתר העוגן". */
    val anchor: String = "",
    /** "האתר האחרון שלך". */
    val last: String = "",
    /** Development only: recording by hand, wherever the phone is. */
    val byHand: Boolean = false,
) {
    val mode: RecMode get() = mem.mode

    /** "באתר", by the one definition of the spec (10, rule 5). */
    fun atSite(nowMs: Long): Boolean = mem.siteNow(nowMs).isNotEmpty()
}

/** The holder of [PlaceStatus]. [RecPlace] is the only writer. */
object PlaceState {
    private val flow = MutableStateFlow(PlaceStatus())
    val status: StateFlow<PlaceStatus> get() = flow

    internal fun set(s: PlaceStatus) {
        flow.value = s
    }
}
