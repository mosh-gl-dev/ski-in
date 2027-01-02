package app.skiin.onboard

/** Where the first run goes from a step, when the link "יש לי כבר חשבון" may have been tapped. */
enum class FirstRunNext {
    /** "העברה מטלפון ישן". */
    MOVE_IN,
    /** The step that follows anyway: "הרשאות". */
    PERMISSIONS,
}

/**
 * The link "יש לי כבר חשבון" of "מה האפליקציה עושה" (spec 11, "החשבון שלי": "שפותח ישר את 'העברה מטלפון ישן'").
 * The move talks to the server, and nothing is sent before the person confirmed the privacy screen (spec 02), so
 * the link leads through "מתי מקליטים ומתי לא" first: its "הבנתי, ממשיכים" then opens the move instead of the
 * permissions. After the move, or back from it and on with "ממשיכים", the first run goes on as always: the
 * permissions, "איפה אתה גולש בעיקר", home.
 *
 * [asked] lives as long as the process: a first run cut in the middle starts again at the step it reached, without
 * the link, and the move is then in "הגדרות" > "החשבון שלי".
 */
object HaveAccount {
    /** The link was tapped and the move was not opened and finished, or given up, since. */
    @Volatile
    var asked = false

    /** The link was tapped: the privacy screen opens next, whether or not it was confirmed before. */
    fun linkTapped() {
        asked = true
    }

    /** "ממשיכים" of "מה האפליקציה עושה": the ordinary first run, whatever was tapped before. */
    fun nextTapped() {
        asked = false
    }

    /** The move ended with the account on this phone: the first run goes on. */
    fun moved() {
        asked = false
    }

    /**
     * "העברה מטלפון ישן" was closed without "החשבון עבר לטלפון הזה" on it: the move was given up (the old phone is
     * not at hand), or the start of the app finished it meanwhile. "הבנתי, ממשיכים" then goes on to the permissions
     * instead of opening the move again and again; the link of "מה האפליקציה עושה" opens it once more.
     */
    fun closed() {
        asked = false
    }

    /** What "הבנתי, ממשיכים" of the privacy screen opens, once the consent is saved. */
    fun afterConsent(asked: Boolean, consentSaved: Boolean): FirstRunNext =
        if (asked && consentSaved) FirstRunNext.MOVE_IN else FirstRunNext.PERMISSIONS
}
