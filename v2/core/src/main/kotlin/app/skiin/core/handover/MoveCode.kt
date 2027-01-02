package app.skiin.core.handover

/**
 * The transfer code of "העברה לטלפון חדש" and "העברה מטלפון ישן" (spec 11, "החשבון שלי"; spec 10: "אורך קוד העברה" 8,
 * "תוקף קוד העברה" 10 minutes, one use), as the phone reads, shows and checks it. The server side is
 * v2/server/skiin/handover.py; the rules here match its `clean_code` and its `URI`.
 */
object MoveCode {
    /** Spec 10, "אורך קוד העברה". */
    const val DIGITS = 8
    /** Spec 10, "תוקף קוד העברה". */
    const val VALID_MS = 10 * 60_000L
    /** What the QR on the old phone holds, before the digits. */
    const val URI_START = "skiin://move?code="

    /** Between the digits these are fine (the screen shows the code as 4 + 4): space, hyphen, and marks of direction. */
    private const val FILL = " -\u00a0\u200f\u200e"

    /** The 8 digits of what was typed or pasted, or null when it is not a whole code. Only 0 to 9 count as digits. */
    fun clean(text: String?): String? {
        val s = (text ?: "").filter { it !in FILL }
        return if (s.length == DIGITS && s.all { it in '0'..'9' }) s else null
    }

    /** The code inside the address of the QR ("skiin://move?code=12345678"), or null for any other text. */
    fun fromUri(text: String?): String? {
        val t = (text ?: "").trim()
        if (!t.startsWith(URI_START, ignoreCase = true)) return null
        return clean(t.substring(URI_START.length).substringBefore('&').substringBefore('#'))
    }

    fun uri(code: String): String = URI_START + code

    /**
     * What the field of the new phone keeps of [text] after each key: the digits only, 8 at most. A pasted address
     * of the QR gives its code.
     */
    fun typed(text: String): String = fromUri(text) ?: text.filter { it in '0'..'9' }.take(DIGITS)

    /** "1234 5678": the code in two fours, as it is shown and read aloud. A half-typed code is grouped the same way. */
    fun grouped(code: String): String = if (code.length <= DIGITS / 2) code else code.substring(0, DIGITS / 2) + " " + code.substring(DIGITS / 2)

    /** The time that is left of a code, "9:59" (spec 11: "שעון יורד מ-10:00"); "0:00" once it ran out. */
    fun clock(leftMs: Long): String {
        val s = ((leftMs.coerceAtLeast(0) + 999) / 1000).toInt()
        return "${s / 60}:${(s % 60).toString().padStart(2, '0')}"
    }

    /** The whole minutes that are left, rounded up: 10 at the start, 1 in the last minute, 0 once it ran out. */
    fun minutesLeft(leftMs: Long): Int = ((leftMs.coerceAtLeast(0) + 59_999) / 60_000).toInt()
}

/** Why a step of the move did not work, as the screens tell it. */
enum class MoveProblem {
    /** Not 8 digits. */
    BAD_CODE,
    /** "הקוד לא נמצא. בדוק את הספרות ונסה שוב". */
    NOT_FOUND,
    /** "הקוד פג. צור קוד חדש": ran out, used once already, or replaced by a newer one. */
    EXPIRED,
    /** 5 wrong codes from this network in 10 minutes. */
    BLOCKED,
    /** The old phone asked for 10 codes in 10 minutes. */
    TOO_MANY,
    /** "אין קליטה. נסה שוב כשתחזור קליטה". */
    OFFLINE,
    /** Anything else (a server that is down). */
    OTHER;

    companion object {
        /** From the server's refusal: its HTTP [status] (0 when it did not answer) and its `error` [code]. */
        fun of(status: Int, code: String): MoveProblem = when {
            status == 0 -> OFFLINE
            status == 400 && code == "bad_code" -> BAD_CODE
            status == 404 && code == "not_found" -> NOT_FOUND
            status == 410 -> EXPIRED
            status == 429 && code == "too_many" -> TOO_MANY
            status == 429 -> BLOCKED
            else -> OTHER
        }
    }
}

/**
 * What the old phone does with the answer to "was my key ended by a move" (`GET /v1/move/state`), for the key it
 * showed a code with.
 */
enum class MovedStep { MOVED, KEEP_ASKING, FORGET }

object MovedRules {
    /**
     * [answer]: true or false from the server, null when it did not answer. [nowMs] against [expiresMs], the end of
     * the last code shown: while a code may still be taken the phone keeps asking; after a "no" that came once the
     * code was over, nobody can take the account with it any more.
     */
    fun step(answer: Boolean?, nowMs: Long, expiresMs: Long): MovedStep = when {
        answer == true -> MovedStep.MOVED
        answer == false && nowMs > expiresMs -> MovedStep.FORGET
        else -> MovedStep.KEEP_ASKING
    }
}
