package app.skiin.core.sitedoc.ops.edit

/**
 * Every Hebrew text of the AI map edit that the user can see, in one object. strings.xml belongs to the screen
 * session; it can move these there later (the core module has no Android resources).
 */
object EditTexts {

    // ---------------------------------------------------------------- transport

    const val NO_SERVER = "אין חיבור לשרת העריכה. צריך שהשרת במחשב יפעל ושהטלפון יהיה מחובר אליו (adb reverse tcp:8787)."
    const val NO_PERMISSION = "לאפליקציה אין הרשאת אינטרנט, ולכן אי אפשר לשלוח את הבקשה."
    const val CLEARTEXT_BLOCKED = "הגרסה הזו של האפליקציה חוסמת חיבור לא מוצפן לשרת העריכה."
    const val TIMEOUT = "שרת העריכה לא ענה בזמן. אפשר לנסות שוב."
    const val BAD_RESPONSE = "התשובה של שרת העריכה לא מובנת."
    const val REV_MISMATCH = "המפה בטלפון והמפה בשרת אינן באותה גרסה."
    fun httpError(code: Int) = "שרת העריכה החזיר שגיאה ($code)."

    // ---------------------------------------------------------------- outcomes

    const val EMPTY_SAY = "לא נשמע משפט."
    const val TOO_SHORT = "הבקשה קצרה מדי. נסה במשפט."
    const val TOO_LONG = "הבקשה ארוכה מדי. אפשר עד 300 תווים: נסה בקצרה, בקשה אחת בכל פעם."
    const val TOO_BIG = "הבקשה עם התמונה גדולה מדי לשליחה. אפשר לשלוח במילים בלבד."
    const val NOOP = "לא היה מה לשנות."
    const val REFUSED = "הבקשה נדחתה ולא שונה דבר."
    const val INVALID = "השינוי שהוצע לא עבר את הבדיקה בטלפון ולא הוחל."
    const val ASK_DEFAULT = "למה התכוונת?"
    const val NO_PENDING = "אין הצעה שמחכה לאישור."
    /** As the server's 410 "expired". */
    const val EXPIRED = "עברו יותר מ-10 דקות. אמור את הבקשה שוב."
    /** A submit the server refused without its own words. */
    const val NOT_SENT = "השינוי נשמר אצלך, אבל לא נשלח לשרת."
    const val ACCEPTED = "השינוי נשמר במפה שלך."
    /** Spec 10 rules 18/21: a state report from far away stays on the phone. */
    const val REPORT_FAR = "הדיווח נשמר רק אצלך: הוא נספר רק ממי שהיה ליד המקום בחצי השעה האחרונה."
    /** v2/server /v1/edit/submit status "counted": a state report, counted as an answer. */
    const val REPORT_COUNTED = "הדיווח נספר. תודה"
    /** status "noted": the server kept the report but it changed nothing (already known, decided, or not near). */
    const val REPORT_NOTED = "הדיווח התקבל. אין צורך בשינוי במפה כרגע."
    /** status "review": a proposal waits for the decision. */
    const val PROPOSAL_SENT = "ההצעה נשלחה לבדיקה."
    const val REJECTED = "השינוי בוטל ולא נשמר."
    const val NOTHING_TO_UNDO = "אין מה לבטל."
    const val UNDONE = "בוטל השינוי האחרון."
    const val SAVE_FAILED = "שמירת השינוי נכשלה."
    const val NO_VISIBLE_CHANGE = "אין שינוי שנראה במפה."
    fun brokenLines(n: Int) = if (n == 1) "שורה אחת בקובץ השינויים פגומה ודולגה." else "$n שורות בקובץ השינויים פגומות ודולגו."
    fun rejected(n: Int) = if (n == 1) "שינוי אחד שלך כבר לא מתאים לגרסה הזו של המפה ולא מוצג." else "$n שינויים שלך כבר לא מתאימים לגרסה הזו של המפה ולא מוצגים."
    const val CANCELLED = "הבקשה בוטלה."
    fun orphans(n: Int) = if (n == 1) "שינוי אחד כבר לא מתאים למפה ולא הוחל." else "$n שינויים כבר לא מתאימים למפה ולא הוחלו."

    // ---------------------------------------------------------------- the summary of a proposal

    /** Grammatical gender of the noun a kind is spoken of with (the verb agrees with it). */
    fun feminine(kind: String?): Boolean = kind == "note"          // רכבל, מסלול, מקום: masculine; הערה: feminine

    val KIND_NOUN = mapOf(
        "lift" to "רכבל", "run" to "מסלול", "seg" to "קטע מסלול", "place" to "מקום", "prop" to "אובייקט",
        "crowd" to "קהל", "note" to "הערה",
    )
    val PLACE_KIND = mapOf("food" to "מסעדה", "peak" to "פסגה", "village" to "כפר", "landmark" to "ציון דרך")
    val GRADE = mapOf("green" to "ירוק", "blue" to "כחול", "red" to "אדום", "black" to "שחור", "other" to "אחר", "link" to "קישור")
    val LIFT_KIND = mapOf(
        "chair" to "רכבל כיסאות", "bubble" to "רכבל כיסאות עם כיפה", "gondola" to "רכבל קבינות", "big" to "רכבל קבינות גדול",
        "tram" to "רכבל מטוטלת", "double" to "רכבל כפול", "drag" to "מעלית גרירה", "carpet" to "מסוע", "zip" to "אומגה",
    )
    /** rules.json palette names. */
    val COLOUR = mapOf(
        "red" to "אדום", "yellow" to "צהוב", "orange" to "כתום", "green" to "ירוק", "blue" to "כחול", "navy" to "כחול כהה",
        "teal" to "טורקיז", "purple" to "סגול", "pink" to "ורוד", "brown" to "חום", "black" to "שחור", "white" to "לבן",
        "grey" to "אפור", "gray" to "אפור", "silver" to "כסוף", "gold" to "זהב",
    )
    val COMPASS = listOf("צפונה", "צפון-מזרחה", "מזרחה", "דרום-מזרחה", "דרומה", "דרום-מערבה", "מערבה", "צפון-מערבה")

    private fun v(f: Boolean, m: String, w: String) = if (f) w else m

    fun closes(label: String, f: Boolean) = "$label ${v(f, "ייסגר", "תיסגר")}"
    fun opens(label: String, f: Boolean) = "$label ${v(f, "ייפתח", "תיפתח")}"
    fun removed(label: String, f: Boolean) = "$label ${v(f, "יוסר", "תוסר")}"
    fun deleted(label: String, f: Boolean) = "$label ${v(f, "יימחק", "תימחק")} מהמפה"
    fun restored(label: String, f: Boolean) = "$label ${v(f, "יחזור", "תחזור")} למפה"
    fun renamed(label: String, f: Boolean, name: String) = "$label ${v(f, "ייקרא", "תיקרא")} \"$name\""
    fun moved(label: String, f: Boolean, m: Long, dir: String) = "$label ${v(f, "יזוז", "תזוז")} $m מ' $dir"
    fun reshaped(label: String) = "הקו של $label ישתנה"
    fun added(what: String, near: String?) = "חדש במפה: $what" + (near?.let { " ליד $it" } ?: "")
    fun goneNew(label: String) = "יוסר מהמפה: $label"
    fun colour(label: String, c: String) = "$label: צבע $c"
    fun seats(label: String, n: Any?) = "$label: $n מקומות"
    fun grade(label: String, g: String) = "$label: דרגה ${GRADE[g] ?: g}"
    fun liftKind(label: String, k: String) = "$label: ${LIFT_KIND[k] ?: k}"
    fun heName(label: String, he: String) = "$label: שם בעברית \"$he\""
    fun ref(label: String, r: String) = "$label: מספר $r"
    fun text(label: String, t: String) = "$label: \"$t\""
    fun prop(label: String, k: String, v: Any?) = "$label: $k = $v"
    const val TERRAIN = "שינוי בקרקע"
}
