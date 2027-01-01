package app.skiin.core.avatar

/** The numbers and fixed colours of "הדמות שלי" (spec 05), each with where it comes from. */
object AvatarRules {
    /** "אורך שם תצוגה": 2 to 16 characters (spec 10, line 225; spec 05, rule of "השם שלי"). */
    const val NAME_MIN = 2
    const val NAME_MAX = 16

    /** The server takes up to this many avatar codes, so rows added later do not break it. Not in the spec. */
    const val CODES_MAX = 16

    /** "הופעת דמות חדשה אצל חברים" (spec 10, line 252): what the sync must beat. */
    const val FRIENDS_SEE_S = 60

    /**
     * A save that did not reach the server is tried again after 30 seconds, then after twice as long each time, up
     * to 15 minutes (spec 10, rule 9).
     */
    const val RETRY_FIRST_MS = 30_000L
    const val RETRY_MAX_MS = 15 * 60_000L

    /** How much of the glass tint a clear lens lays over the skin behind it. Not in the spec. */
    const val CLEAR_LENS_GLASS = 0.35f

    /** The goggle frame is the lens colour times this, plus [FRAME_LIFT] (design canvas, Avatar.dc.html). */
    const val FRAME_SHADE = 0.26f
    const val FRAME_LIFT = 14f

    // Fixed colours of the figure (design canvas). "צבע השיער קבוע" (spec 05); the poles and boots are not choices.
    const val HAIR = 0xFF6B4428.toInt()
    const val BOOT = 0xFF33466B.toInt()
    /** Bindings and pole grips. */
    const val DARK_GEAR = 0xFF1B2233.toInt()
    const val POLE = 0xFFC3D2EC.toInt()
    const val CHEEK = 0xFFFF948F.toInt()
    const val CHEEK_ALPHA = 0.6f
    const val MOUTH = 0xFF7A4A3A.toInt()
    const val MOUTH_ON_BROWN = 0xFF3A2014.toInt()
    const val MOUTH_ON_DARK = 0xFF2A150C.toInt()

    /**
     * The apostrophe and the Hebrew geresh, as in ג'ו and צ׳רלי. Spec 05 lists letters, digits, space and hyphen only;
     * without these a common Hebrew name cannot be typed at all (decided 2027-01-01). The server's clean_name has the same three.
     */
    const val NAME_MARKS = "'\u2019\u05F3"

    /**
     * "השם שלי" cleaned for saving, or null when it breaks the rule: 2 to 16 letters, digits, spaces and hyphens, the
     * spaces at the ends cut (spec 05; spec 10, rule 2). No new lines, as no other character is let through.
     */
    fun cleanName(s: String): String? {
        val t = s.trim()
        if (t.length !in NAME_MIN..NAME_MAX) return null
        return if (t.all { it.isLetterOrDigit() || it == ' ' || it == '-' || it in NAME_MARKS }) t else null
    }
}
