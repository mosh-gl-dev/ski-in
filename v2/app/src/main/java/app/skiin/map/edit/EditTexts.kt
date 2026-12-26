package app.skiin.map.edit

import app.skiin.core.sitedoc.ops.edit.Unreach

/**
 * Every Hebrew text of the edit microphone that the user can see. strings.xml belongs to the screen session; it can
 * move these there later. The outcome texts made in core (summaries, "השינוי נשמר במפה שלך", transport details) are
 * in core's EditTexts.
 */
object EditTexts {
    // the button and its helpers
    const val MIC_DESC = "עריכת המפה בקול"
    const val KEYBOARD_DESC = "להקליד במקום לדבר"
    const val CAMERA_DESC = "לצלם שלט או לוח רכבלים"
    const val GALLERY_DESC = "לבחור תמונה מהגלריה"
    const val RETAKE_DESC = "לצלם שוב"
    const val PHOTO_TITLE = "מה בתמונה צריך לשנות במפה?"
    const val PHOTO_HINT = "אפשר להוסיף מילים (לא חובה)"
    const val PHOTO_PRIVACY = "התמונה נשלחת רק לפענוח ולא נשמרת. המיקום שבתמונה נמחק לפני השליחה."
    const val PHOTO_READING = "מכין את התמונה…"
    const val PHOTO_BAD = "לא הצלחתי לקרוא את התמונה. אפשר לצלם שוב או לבחור אחרת."
    const val PHOTO_SAY_SHOWN = "תמונה"
    const val NO_PHOTO_APP = "אין בטלפון מצלמה או גלריה שאפשר לפתוח מכאן."
    const val SPEECH_PROMPT = "מה לשנות במפה?"
    const val TYPE_HINT = "למשל: הרכבל הזה סגור"
    const val NO_RECOGNIZER = "אין בטלפון זיהוי דיבור. אפשר להקליד."
    const val NOT_HEARD = "לא נשמע משפט. אפשר לנסות שוב או להקליד."
    /** The recognizer closed at once without showing anything (its own mic permission denied, not set up...). */
    const val SPEECH_DEAD = "זיהוי הדיבור בטלפון נסגר מיד בלי להקשיב. אפשר לבדוק את ההגדרות שלו, או להקליד."
    /** RecognizerIntent RESULT_NETWORK_ERROR / RESULT_SERVER_ERROR. */
    const val SPEECH_NO_NETWORK = "זיהוי הדיבור צריך חיבור לרשת ולא הצליח. אפשר לנסות שוב או להקליד."

    // what the button is doing (TalkBack)
    const val STATE_LOADING = "בטעינה"
    const val STATE_OFF = "לא זמין"
    const val PANE_EDIT = "עריכת המפה"

    // buttons
    const val THINKING = "חושב…"
    const val CANCEL = "ביטול"
    const val ACCEPT = "אישור"
    const val CLOSE = "סגור"
    const val SEND = "שלח"
    const val RETRY = "נסה שוב"
    const val UNDO_LAST = "בטל שינוי אחרון"

    // the cards
    const val CHANGES = "מה ישתנה:"
    const val ASK_PICK = "אפשר לבחור, לענות בקול או להקליד:"
    const val LOADING = "מכין את העריכה…"

    // why the microphone is off
    const val OFF_SHORT = "עריכה קולית לא זמינה"
    const val NO_RULES = "בגרסה הזו של האפליקציה חסרים קובצי חוקי העריכה (\u2066assets/edit/rules.json\u2069), ולכן אי אפשר לערוך את המפה."
    const val BAD_RULES = "קובצי חוקי העריכה בגרסה הזו פגומים, ולכן אי אפשר לערוך את המפה."
    const val NO_MAP = "המפה של האתר הזה לא נמצאה, ולכן אי אפשר לערוך אותה."

    // what went wrong
    const val UNREACH_TITLE = "אין חיבור לשרת העריכה"
    /** One line under the title. Latin commands sit in a left-to-right isolate (U+2066 .. U+2069). */
    fun unreachHint(why: Unreach): String = when (why) {
        Unreach.NO_SERVER -> "צריך שהשרת במחשב יפעל, ושיורץ \u2066adb reverse tcp:8787 tcp:8787\u2069"
        Unreach.NO_PERMISSION -> "לגרסה הזו של האפליקציה אין הרשאת אינטרנט."
        Unreach.CLEARTEXT_BLOCKED -> "הגרסה הזו חוסמת חיבור לא מוצפן לשרת שבמחשב (\u2066127.0.0.1\u2069)."
        Unreach.TIMEOUT -> "השרת לא ענה בזמן. אפשר לנסות שוב."
    }
    const val REV_HINT = "צריך שהמפה בטלפון ובמחשב תהיה מאותה גרסה."
    const val BASE_CHANGED = "המפה עודכנה בזמן ההמתנה, ולכן ההצעה בוטלה. אפשר לבקש שוב."
    const val DOC_BROKEN = "המפה אחרי השינוי לא נקראת, ולכן היא לא הוצגה."
    const val FAILED = "משהו השתבש בעריכה, ולא שונה דבר."
    fun codes(list: List<String>) = "קודי בדיקה: " + list.distinct().joinToString(", ")

    /** What a tapped answer to the model's question sends: the same words and the object picked (with its id selected). */
    /** How a request is quoted on its card: the words, or "תמונה" / "תמונה: <words>" when it carried a photo. */
    fun quote(words: String, photo: Boolean) = when {
        !photo -> words
        words.isBlank() || words == app.skiin.core.sitedoc.ops.edit.EditConst.PHOTO_SAY -> PHOTO_SAY_SHOWN
        else -> "$PHOTO_SAY_SHOWN: $words"
    }

    fun pickSay(asked: String?, label: String) = if (asked.isNullOrBlank()) label else "$asked — $label"
}
