package app.skiin.core.planner

/** Every number of "תכנון טיול" and "הוספת מידע" (spec 07), once, by name, with its spec line or "not in the spec". */
object PlannerRules {
    /** "טווח מרבי 21 יום (הצעה)" (spec 07, line 219): "מתאריך" and "עד תאריך" both counted. */
    const val MAX_RANGE_DAYS = 21

    /** "'מבוגרים': 1 עד 12, ברירת מחדל 2 (הצעה). 'ילדים': 0 עד 12, ברירת מחדל 0" (spec 07, line 222). */
    const val ADULTS_MIN = 1
    const val ADULTS_MAX = 12
    const val ADULTS_DEFAULT = 2
    const val CHILDREN_MIN = 0
    const val CHILDREN_MAX = 12
    const val CHILDREN_DEFAULT = 0

    /** "ילד הוא עד גיל 14 (הצעה)" (spec 07, line 222): only said on the screen, no rule depends on it. */
    const val CHILD_MAX_AGE = 14

    /** "שינוי בשלבים 1 עד 3 בונה את התוכנית מחדש אחרי 500 אלפיות שנייה בלי שינוי נוסף (הצעה)" (spec 07, line 232). */
    const val REBUILD_QUIET_MS = 500L

    /** "עד 10 תוכניות שמורות, והישנה ביותר נמחקת אחרי אישור (הצעה)" (spec 07, line 233). */
    const val SAVED_MAX = 10

    /**
     * Not in the spec: a run belongs to a lift's area when one end of it is this close to an end of the lift. The
     * planner's areas ("האזורים נבחרים ממפת האתר לפי הרמה", spec 07, line 224) are the lifts and their runs.
     */
    const val AREA_RUN_M = 300.0

    /** Not in the spec: a restaurant is "באזור" of a day when it is this close to the middle of one of its areas. */
    const val AREA_FOOD_M = 1_500.0

    /** Not in the spec: at most this many areas are planned on, the most fitting for the level first. */
    const val AREAS_MAX = 12

    // ---- "הוספת מידע" (spec 07, "כללים ובדיקות קלט"; spec 10, the constants table)

    /** "'שם המסעדה': חובה, 2 עד 60 תווים, לא רק ספרות או סימנים (הצעה)" (spec 07, line 321). */
    const val NAME_MIN = 2
    const val NAME_MAX = 60

    /** "'כותרת קצרה': ... 3 עד 80 תווים" (spec 07, line 322; spec 10, line 260). */
    const val TITLE_MIN = 3
    const val TITLE_MAX = 80

    /** "'פירוט': ... 10 עד 500 תווים" (spec 07, line 323; spec 10, line 261). */
    const val DETAIL_MIN = 10
    const val DETAIL_MAX = 500

    /** "'מה כדאי להזמין': רשות, עד 500 תווים (הצעה)" (spec 07, line 324). */
    const val ORDER_MAX = 500

    /** "מספר שלם בין 1 ל-999" (spec 07, line 325). */
    const val PRICE_MIN = 1
    const val PRICE_MAX = 999

    /** "מסמן דירוג 1 עד 5" (spec 07, line 291). */
    const val RATING_MAX = 5

    /** "מרחק לבדיקת כפילות תוכן: 150 מ׳" (spec 10, line 259; spec 07, line 314). */
    const val DUP_M = 150.0

    /** "העותק השמור ... נשמר 30 יום מהפתיחה האחרונה (הצעה)" (spec 07, line 139), ms. */
    const val COMMUNITY_KEEP_MS = 30 * 86_400_000L

    /** "פריט שלא נשלח במשך 30 ימים נמחק מהתור, והמשתמש מקבל הודעה" (spec 07, line 345), ms. */
    const val QUEUE_MAX_AGE_MS = 30 * 86_400_000L

    /** Not in the spec: the send queue tries again after this long when the server could not be reached, ms. */
    const val QUEUE_RETRY_MS = 60_000L
}
