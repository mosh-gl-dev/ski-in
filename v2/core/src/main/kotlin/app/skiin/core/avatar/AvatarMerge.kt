package app.skiin.core.avatar

/**
 * How the phone's saved figure and the server's meet (spec 05, "נתונים ושרת"). Plain rules, so the app's sync only
 * moves bytes.
 */
object AvatarMerge {
    /**
     * Whether the server's figure replaces the phone's: "הגרסה עם שעת השמירה המאוחרת יותר מנצחת" (spec 05). A phone
     * that never saved one ([localMs] 0) takes any figure the server has (a new phone, a reinstall); a server figure
     * without a time (saved before times were kept) never beats one the phone saved. Equal times keep the phone's:
     * it is the same save coming back.
     */
    fun serverWins(localMs: Long, serverHas: Boolean, serverMs: Long?): Boolean = when {
        !serverHas -> false
        localMs <= 0L -> true
        serverMs == null -> false
        else -> serverMs > localMs
    }

    /**
     * The wait before try number [attempt] (1 = the first retry) of a save the server did not get: 30 seconds, then
     * twice as long each time, up to 15 minutes (spec 10, rule 9; [AvatarRules.RETRY_FIRST_MS]).
     */
    fun retryMs(attempt: Int): Long {
        var ms = AvatarRules.RETRY_FIRST_MS
        repeat((attempt - 1).coerceIn(0, 30)) { ms = (ms * 2).coerceAtMost(AvatarRules.RETRY_MAX_MS) }
        return ms
    }
}
