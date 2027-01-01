package app.skiin.group

/**
 * An action that needs "השם שלי" first (spec 10, rule 2: before creating a group, before joining one and before the
 * first contribution). [key] is what the screen keeps of it while "הדמות שלי" covers it: a short text, so it
 * survives in the screen's saved state and says which action to go back to.
 */
enum class NameFor(val key: String) {
    /** "צור קבוצה". */
    CreateGroup("create"),
    /** "יש לי קישור הזמנה". */
    JoinGroup("join"),
    /** "שלח" of the add form, stopped on the phone before anything was sent: the form is sent from its start. */
    Send("send"),
    /** A send the server refused for the missing name: that same draft is sent again, with its choices. */
    Resend("resend");

    companion object {
        fun of(key: String?): NameFor? = entries.firstOrNull { it.key == key }
    }
}

/** What to do when the server refuses a contribution for the missing display name (`no_name`). */
enum class NoNameStep {
    /** No name on this phone either: open "הדמות שלי" on the name field. */
    ASK,
    /** The phone has a name the server has not taken yet: hand it over and send once more, without asking again. */
    PUSH,
    /** The name was handed over and the server still refuses: say the send failed, do not go round again. */
    FAIL,
}

/** What a screen does for the items that wait in the queue for a display name ([NameFirst.forQueue]). */
enum class QueueNameStep {
    /** Nothing waits for a name, or this opening of the screen already did its part. */
    NONE,
    /** The phone has a name the server has not taken yet: hand it over and send the queue again. */
    PUSH,
    /** No name on this phone: open "הדמות שלי" on the name field, where "שמור" needs a name. */
    ASK,
}

/**
 * The rule of the name-required flows (spec 05, "כניסה ויציאה"; spec 10, rule 2): whoever tries without a name is
 * taken to the field "השם שלי" of "הדמות שלי", and after "שמור" goes on with the action that was cut. Plain Kotlin,
 * tested on the PC.
 */
object NameFirst {
    /** Whether the action must wait for a name: [name] is the display name this phone knows, empty when none. */
    fun needed(name: String): Boolean = name.isEmpty()

    /**
     * Back from "הדמות שלי": the action to go on with. [asked] is the [NameFor.key] kept when the screen was left
     * (null when it was not left for a name), [nameNow] the name after it. None when the user came back without a
     * name ("חזרה", "אל תשמור"): the action stays cut and nothing is asked a second time by itself.
     */
    fun resume(asked: String?, nameNow: String): NameFor? = if (needed(nameNow)) null else NameFor.of(asked)

    /**
     * The server said `no_name` to a contribution. [nameOnPhone] is the name this phone knows; [pushed] whether
     * this very send already handed the name to the server.
     */
    fun onNoName(nameOnPhone: String, pushed: Boolean): NoNameStep = when {
        pushed -> NoNameStep.FAIL
        needed(nameOnPhone) -> NoNameStep.ASK
        else -> NoNameStep.PUSH
    }

    /**
     * An item queued without signal never met the name question (spec 10, rule 2), so the screen that sent the queue
     * answers for it. [waits]: the queue holds an item the server refused for the missing name. [nameOnPhone] is the
     * name this phone knows. [pushed] and [asked]: this opening of the screen already handed the name over, or
     * already opened "הדמות שלי" for it. Each is done once: a user who came back without a name is not taken there
     * again a moment later, and a server that still refuses does not make the screen go round.
     */
    fun forQueue(waits: Boolean, nameOnPhone: String, pushed: Boolean, asked: Boolean): QueueNameStep = when {
        !waits -> QueueNameStep.NONE
        !needed(nameOnPhone) -> if (pushed) QueueNameStep.NONE else QueueNameStep.PUSH
        else -> if (asked) QueueNameStep.NONE else QueueNameStep.ASK
    }
}
