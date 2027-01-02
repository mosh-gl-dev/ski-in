package app.skiin.transfer

import app.skiin.net.Api

/** What "שחזור מגיבוי" does first. */
enum class RestoreStart {
    /** The account on the phone cannot hold the days the person looks for: the identification of the earlier account opens. */
    IDENTIFY,
    /** The backup of the account is compared with the phone. */
    LOOK,
}

/** What the restore that follows a move between phones does with the days the phone lacks. */
enum class AutoRestore {
    /** No restore waits for this account. */
    NOTHING,
    /** Nothing is missing: the restore is over. */
    OVER,
    /** On Wi-Fi: the days come down now. */
    DOWNLOAD,
    /** Right after the move, on mobile data: "להוריד בסלולר?" with the size. */
    ASK,
    /** Not on Wi-Fi and nobody is there to ask: the restore waits for the next opening of the app on Wi-Fi. */
    WAIT,
}

/**
 * The plain rules of the ways into "שחזור מגיבוי" (spec 10, rule 4; spec 11, "ייצוא, ייבוא, גיבוי ושחזור" and
 * "החשבון שלי"), so a test can show them.
 */
object RestoreRules {
    /**
     * Before anything is asked of the server. A phone without an account (a new install that made none yet, or a
     * phone whose account moved away, [parked]) has no backup to look at: the identification opens, and no account
     * is made for the question.
     */
    fun before(parked: Boolean, hasAccount: Boolean): RestoreStart =
        if (parked || !hasAccount) RestoreStart.IDENTIFY else RestoreStart.LOOK

    /**
     * After the server listed the backup of the account. "כשהחשבון שבטלפון חדש ואין לו גיבוי: פותחת את זיהוי החשבון
     * הקודם": [backupDays] is 0 and the account was not brought to this phone by an identification ([identified]).
     * An identified account with nothing to bring says "אין בגיבוי ימים שחסרים בטלפון" instead of asking again.
     */
    fun afterList(identified: Boolean, backupDays: Int): RestoreStart =
        if (!identified && backupDays <= 0) RestoreStart.IDENTIFY else RestoreStart.LOOK

    /** The failure of a call on a phone whose account moved to another phone: nothing to try again. */
    fun movedAway(status: Int, code: String): Boolean = status == 401 && code == Api.MOVED

    /** Whether the account now on the phone ([account]) is the one a move brought ([movedIn]). */
    fun identified(movedIn: String, account: String?): Boolean = movedIn.isNotEmpty() && movedIn == account

    /**
     * The restore after a move (spec 11: "ימי הגלישה יורדים ברקע עם מד התקדמות, ב-Wi-Fi כברירת מחדל"). [due]: a
     * move to this phone asked for it and it did not end yet. [missing]: the days of the backup the phone lacks.
     * [asks]: the person is at the screen of the move right now, so on mobile data the question can be put.
     */
    fun auto(due: Boolean, missing: Int, wifi: Boolean, asks: Boolean): AutoRestore = when {
        !due -> AutoRestore.NOTHING
        missing <= 0 -> AutoRestore.OVER
        wifi -> AutoRestore.DOWNLOAD
        asks -> AutoRestore.ASK
        else -> AutoRestore.WAIT
    }
}
