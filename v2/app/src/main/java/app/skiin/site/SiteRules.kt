package app.skiin.site

/**
 * The numbers of the site channel on the phone: run and lift states, questions to the skier, map updates. Each one
 * names the spec line it comes from; the few that no spec gives are marked "(not in the spec)" and are listed in the
 * architecture doc as decisions.
 */
object SiteRules {
    // ---- questions (spec 10, rule 18 and the constants table, "שאלות מהשרת")

    /** "חלון השאלה מהשרת": 30 minutes back from now. The server sends its own window_min, which wins when present. */
    const val WINDOW_MS = 30 * 60_000L
    /** "מרחק 'עבר קרוב' לשאלה מהשרת": 300 m (the server sends near_m). */
    const val NEAR_M = 300.0
    /** "מרחק למשקל 2 בתשובה": 50 m from the run's entry point or the lift's bottom station (the server sends entry_m). */
    const val ENTRY_M = 50.0
    /** "מכסת שאלות מהשרת": 2 a day, by "היום" of the glossary (rule 39: the site's clock). */
    const val PER_DAY = 2
    /** "מרווח מינימלי בין שתי שאלות מהשרת": 20 minutes. */
    const val GAP_MS = 20 * 60_000L
    /** "עמידה לפני הצגת שאלה מהשרת": 60 seconds in one place, or sitting on a lift. */
    const val STAND_MS = 60_000L
    /** "משך שורת התודה אחרי תשובה": 3 seconds. */
    const val THANKS_MS = 3_000L

    /**
     * "Standing in one place" (not in the spec): every usable position of the last [STAND_MS] within this many metres
     * of the latest one. A usable position is at most 25 m off (spec 10), so two of them can be 50 m apart at rest.
     */
    const val STAND_RADIUS_M = 40.0
    /** The latest position must be this fresh for the phone to know it stands (not in the spec). */
    const val FRESH_FIX_MS = 30_000L
    /**
     * "Sitting on a lift" (not in the spec): the positions of the last [LIFT_LOOK_MS] all within [LIFT_ON_M] of one
     * lift's line and [LIFT_RISE_M] higher at the end than at the start.
     */
    const val LIFT_LOOK_MS = 30_000L
    const val LIFT_ON_M = 30.0
    const val LIFT_RISE_M = 5.0
    /**
     * "Skied the run itself" / "rode the lift" (rule 18, "גלש במסלול", "נסע ברכבל"): positions within [ON_LINE_M]
     * of the line that cover at least [ON_SHARE] of its length. The share is the one that makes a segment count as
     * skiing a run (spec 12, "מקטע על מסלול נשלח רק אם אורכו לפחות 50% מאורך המסלול"); the distance is the day
     * reader's run snap (core Rules.RUN_SNAP_M).
     */
    const val ON_LINE_M = 45.0
    const val ON_SHARE = 0.5

    /** The quiet hours of rule 8: from 22:00 to 07:00 on the phone's clock no notification with a switch is shown. */
    const val QUIET_FROM_H = 22
    const val QUIET_TO_H = 7

    // The site's clock for "היום" (rule 39) is SiteClock: the catalogue's country and longitude (decision 71).

    /**
     * Saved lift closing times count on the site's day they came on and this many days after it. Spec 04: "אין קליטה:
     * ... שעות הסגירה ... לפי המידע האחרון שנשמר" and "שעות פעילות קבועות נשמרות עם המפה": the first morning without
     * reception still has the times the last day with reception brought (the server sends one time per lift for every
     * day, so yesterday's are today's). The spec gives no end; a week (not in the spec) covers a holiday in a valley
     * without reception and drops the times of last season, which may have changed since.
     */
    const val HOURS_KEEP_DAYS = 7L

    // ---- the site channel (spec 12, "ערוץ האתר"; the same shape as the group line, decision 84)

    /** A screen that lets go and the next that holds keep the one line through the gap. */
    const val GRACE_MS = 3_000L
    /** Reconnecting a dropped line: from 2 s, doubled, up to 30 s (as the group line). */
    const val RETRY_FIRST_MS = 2_000L
    const val RETRY_MAX_MS = 30_000L
    /** The server refused the line (4xx: an unknown site): asked again after this long (not in the spec). */
    const val REFUSED_RETRY_MS = 10 * 60_000L
    /** How often the open questions are looked at again while the line is held (expiry, standing still). */
    const val TICK_MS = 15_000L
    /**
     * Spec 12, "כשהשרת לא זמין": the state of runs and lifts older than 15 minutes shows "מצב המסלולים עודכן לפני
     * [N] דק׳" on the map.
     */
    const val STALE_MS = 15 * 60_000L

    // ---- answers (rule 9: the send queue)

    /** First retry after 30 s, each next one after twice as long, up to 15 minutes. */
    const val ANSWER_RETRY_FIRST_MS = 30_000L
    const val ANSWER_RETRY_MAX_MS = 15 * 60_000L

    // ---- map updates (spec 10 constants, "בדיקת עדכון מפה לאתר"; spec 12, "מתי שינוי מתפרסם")

    /** At every opening of the site's map, and at least every 24 hours with signal. */
    const val MAP_CHECK_EVERY_MS = 24 * 3_600_000L
    /** Two openings of the map within this time ask once (not in the spec: moving between screens reopens it). */
    const val MAP_CHECK_MIN_GAP_MS = 60_000L
    /** The daily check from the recording, when it failed for lack of signal, is tried again this often (not in the spec). */
    const val MAP_CHECK_RETRY_MS = 15 * 60_000L
    /** How long "המפה עודכנה: [N] שינויים" stays on the map (not in the spec). */
    const val MAP_NOTE_MS = 6_000L
}
