package app.skiin.nav

import app.skiin.R
import app.skiin.core.nav.GuideSnap
import app.skiin.core.nav.Leg
import app.skiin.core.nav.NavEnd
import app.skiin.core.nav.PromptKind
import app.skiin.core.nav.VoicePrompt
import app.skiin.core.sitedoc.Grade

/** The string resource of the word for a grade: "כחול", "אדום", "שחור". */
fun gradeWordRes(grade: Grade?): Int = when (grade) {
    Grade.GREEN -> R.string.grade_green
    Grade.BLUE -> R.string.grade_blue
    Grade.RED -> R.string.grade_red
    Grade.BLACK -> R.string.grade_black
    Grade.LINK -> R.string.grade_link
    Grade.OTHER, null -> R.string.grade_other
}

/**
 * The words of guidance that are not on a screen: what the voice says and what the lock-screen line shows, by
 * the table of the spec (04, "הנחיות הקול"). A run's number and a lift's code are said as they are written on
 * the sign; there is no left or right, no distance and no speed. [text] looks a string resource up, so the
 * wording lives in strings.xml and a test can read it without a phone.
 */
class NavWords(private val text: (Int, Array<out Any>) -> String) {
    private fun s(id: Int, vararg args: Any): String = text(id, args)

    /** "מסלול 4, כחול" or "רכבל B2". */
    fun leg(leg: Leg): String = when {
        leg.isLift -> s(R.string.nav_say_lift, leg.sign).trim()
        leg.sign.isEmpty() -> s(R.string.nav_say_run_unnamed, s(gradeWordRes(leg.grade)))
        else -> s(R.string.nav_say_run, leg.sign, s(gradeWordRes(leg.grade)))
    }

    fun place(end: NavEnd?): String = end?.nameHe ?: end?.name ?: ""

    /** The leg after the current one as it is named after "ואז": a leg, or "היעד". */
    private fun then(leg: Leg?): String = if (leg == null) s(R.string.nav_say_destination) else leg(leg)

    /** What the voice says for [p]. */
    fun prompt(p: VoicePrompt, clock: (Long) -> String = ::clock): String = when (p.kind) {
        PromptKind.START -> opening(R.string.nav_say_start, R.string.nav_say_start_last, p)
        PromptKind.OFF_ROUTE_NEW -> opening(R.string.nav_say_off, R.string.nav_say_off_last, p)
        PromptKind.CLOSED_NEW -> s(
            if (p.closedLift) R.string.nav_say_closed else R.string.nav_say_closed_run,
            p.closedSign, p.first?.let { leg(it) } ?: s(R.string.nav_say_destination), then(p.second),
        ).replace("  ", " ") // a run without a sign: "מסלול סגור"
        PromptKind.RUN_END_LIFT ->
            if (p.queueMinutes > 0) s(R.string.nav_say_run_end_lift_queue, p.second!!.sign, p.queueMinutes)
            else s(R.string.nav_say_run_end_lift, p.second!!.sign)
        PromptKind.RUN_END_RUN -> s(R.string.nav_say_fork, leg(p.second!!))
        PromptKind.LIFT_END_RUN -> s(R.string.nav_say_lift_end, leg(p.second!!))
        PromptKind.LIFT_END_LIFT -> s(R.string.nav_say_lift_end, leg(p.second!!))
        PromptKind.LAST_LEG_END ->
            s(if (p.first?.isLift == true) R.string.nav_say_last_lift else R.string.nav_say_last_run, place(p.destination))
        PromptKind.LIFT_BUSY -> s(R.string.nav_say_busy, p.first!!.sign, p.queueMinutes)
        PromptKind.LIFT_CLOSING -> s(R.string.nav_say_closing, p.first!!.sign, clock(p.clockMs))
        PromptKind.ARRIVED -> s(R.string.nav_say_arrived, place(p.destination))
    }

    private fun opening(both: Int, last: Int, p: VoicePrompt): String {
        val first = p.first ?: return s(last, s(R.string.nav_say_destination), place(p.destination))
        return if (p.second == null) s(last, leg(first), place(p.destination)) else s(both, leg(first), leg(p.second!!))
    }

    /** The line of the permanent notification: "עכשיו: רכבל B2 · ואז: מסלול 11, אדום · הגעה ב-11:54". */
    fun status(snap: GuideSnap, arrival: String): String {
        val legs = snap.route.legs
        if (snap.arrived) return s(R.string.nav_say_arrived, place(snap.route.to))
        val cur = legs.getOrNull(snap.current) ?: return s(R.string.nav_notif_to, place(snap.route.to))
        return s(R.string.nav_notif_line, leg(cur), then(legs.getOrNull(snap.current + 1)), arrival)
    }
}
