package app.skiin.core.nav

/** When a voice prompt is spoken; each has one wording in the app's strings (spec 04, the prompt table). */
enum class PromptKind {
    /** "מתחילים. [first]. ואז [second]" */
    START,
    /** "בסוף המסלול, רכבל [second]" and, when [VoicePrompt.queueMinutes] > 0, "תור של כ-N דקות" */
    RUN_END_LIFT,
    /** "בהתפצלות, מסלול [second], [grade]" */
    RUN_END_RUN,
    /** "בסוף הרכבל, מסלול [second], [grade]" */
    LIFT_END_RUN,
    /** Not in the spec's table: a lift straight after a lift. "בסוף הרכבל, רכבל [second]" */
    LIFT_END_LIFT,
    /** "בסוף המסלול, היעד: [destination]" (after a lift: at the end of the lift) */
    LAST_LEG_END,
    /** "יצאת מהמסלול. מסלול חדש: [first]. ואז [second]" */
    OFF_ROUTE_NEW,
    /** "רכבל [first] עמוס. תור של כ-N דקות" */
    LIFT_BUSY,
    /** "רכבל [first] נסגר ב-[clockMs]" */
    LIFT_CLOSING,
    /** "רכבל [closedSign] סגור. מסלול חדש: [first]. ואז [second]"; for a run "מסלול [closedSign] סגור. ..." */
    CLOSED_NEW,
    /** "הגעת. [destination]" */
    ARRIVED,
}

/**
 * What to say, as data: the app turns it into words in its own language. [first] and [second] are the legs the
 * wording names (their sign and grade are read as written); a null [second] in START, OFF_ROUTE_NEW and
 * CLOSED_NEW means "then the destination". There is no left or right, no distance and no speed in any of them.
 */
class VoicePrompt(
    val kind: PromptKind,
    val first: Leg? = null,
    val second: Leg? = null,
    val destination: NavEnd? = null,
    val queueMinutes: Int = 0,
    val clockMs: Long = 0,
    val closedSign: String = "",
    /** 1 or 2 for the two prompts before the end of a ski leg, else 0. */
    val stage: Int = 0,
    /** CLOSED_NEW: what closed is a lift ("רכבל [closedSign] סגור"); false for a run ("מסלול [closedSign] סגור"). */
    val closedLift: Boolean = true,
) {
    companion object {
        fun start(route: NavRoute): VoicePrompt = opening(PromptKind.START, route)
        fun offRouteNew(route: NavRoute): VoicePrompt = opening(PromptKind.OFF_ROUTE_NEW, route)
        fun closedNew(route: NavRoute, closedSign: String, closedLift: Boolean = true): VoicePrompt =
            VoicePrompt(PromptKind.CLOSED_NEW, route.legs.getOrNull(0), route.legs.getOrNull(1), route.to, closedSign = closedSign, closedLift = closedLift)

        /** A warning that appeared on a leg not yet done; closing comes before busy. Null when the leg has none. */
        fun warning(leg: Leg): VoicePrompt? = when {
            leg.closingAtMs != null -> VoicePrompt(PromptKind.LIFT_CLOSING, leg, clockMs = leg.closingAtMs)
            leg.busy -> VoicePrompt(PromptKind.LIFT_BUSY, leg, queueMinutes = leg.waitMinutes)
            else -> null
        }

        /** The prompt before the end of leg [i] of a route. */
        fun legEnd(route: NavRoute, i: Int, stage: Int): VoicePrompt {
            val cur = route.legs[i]
            val next = route.legs.getOrNull(i + 1) ?: return VoicePrompt(PromptKind.LAST_LEG_END, cur, null, route.to, stage = stage)
            val kind = when {
                !cur.isLift && next.isLift -> PromptKind.RUN_END_LIFT
                !cur.isLift -> PromptKind.RUN_END_RUN
                next.isLift -> PromptKind.LIFT_END_LIFT
                else -> PromptKind.LIFT_END_RUN
            }
            return VoicePrompt(kind, cur, next, queueMinutes = if (next.busy) next.waitMinutes else 0, stage = stage)
        }

        private fun opening(kind: PromptKind, route: NavRoute) =
            VoicePrompt(kind, route.legs.getOrNull(0), route.legs.getOrNull(1), route.to)
    }
}
