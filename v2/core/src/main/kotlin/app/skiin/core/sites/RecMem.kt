package app.skiin.core.sites

import app.skiin.core.Rules

/** The six states of the recording (spec 10, rule 6). It is always in exactly one of them. */
enum class RecMode {
    /** "ישנה": far from the ski sites. One coarse check every [Rules.CHECK_FAR_MS]. */
    Sleeping,
    /** "בודקת הגעה": inside the recording range, before arriving. A light check every [Rules.CHECK_IN_RANGE_MS]. */
    Checking,
    /** "ממתינה לפתיחה": arrived at a site, the app was not opened yet in this stay. */
    Waiting,
    /** "מקליטה". */
    Recording,
    /** "עצורה ידנית": until "המשך" or the end of the stay. */
    Stopped,
    /** "חסומה": it should record, and a permission is missing or the phone's location is off. */
    Blocked,
}

/**
 * Everything the recording remembers between two moments, and so everything that survives a closed app, a
 * killed process and a restarted phone. It holds site ids and times and never a position: nothing here can
 * tell where the phone was outside the area of a ski site.
 */
data class RecMem(
    val mode: RecMode = RecMode.Sleeping,
    /** "אתר העוגן": the id of the last site arrived at in this stay; empty outside a stay. */
    val anchor: String = "",
    /** While recording: since when every position was outside the anchor's range; 0 when the last one was inside. */
    val outsideSinceMs: Long = 0,
    /** When the user stopped the recording; 0 when it is not stopped by hand. */
    val stoppedMs: Long = 0,
    /** The reminder of that stop was shown. */
    val reminded: Boolean = false,
    /** When a check last ran, with or without a position. */
    val lastCheckMs: Long = 0,
    /** The site whose area the last good position was in, empty when it was outside every area; and when. */
    val hereSite: String = "",
    val hereMs: Long = 0,
    /** "היה באתר לאחרונה": the last site a position was measured in, and when. */
    val lastSite: String = "",
    val lastSiteMs: Long = 0,
) {
    /** "הקלטה פעילה". */
    val recording: Boolean get() = mode == RecMode.Recording

    /**
     * "באתר" (spec 10, rule 5): the id of the site the phone is at now, or empty. The last good position is
     * believed for [Rules.AT_SITE_VALID_MS], and for as long as the recording is active.
     */
    fun siteNow(nowMs: Long): String =
        if (hereSite.isNotEmpty() && (recording || nowMs - hereMs <= Rules.AT_SITE_VALID_MS)) hereSite else ""

    /** One line of text for saving. */
    fun encode(): String = listOf(
        VERSION, mode.name, anchor, outsideSinceMs, stoppedMs, if (reminded) 1 else 0, lastCheckMs, hereSite, hereMs, lastSite, lastSiteMs,
    ).joinToString("|")

    companion object {
        private const val VERSION = 1

        /** Reads what [encode] wrote. Anything else, a damaged line included, is a phone that knows nothing yet. */
        fun decode(s: String?): RecMem {
            val p = s?.split('|') ?: return RecMem()
            if (p.size != 11 || p[0] != VERSION.toString()) return RecMem()
            return try {
                RecMem(
                    RecMode.valueOf(p[1]), p[2], p[3].toLong(), p[4].toLong(), p[5] == "1", p[6].toLong(), p[7], p[8].toLong(), p[9], p[10].toLong(),
                )
            } catch (_: IllegalArgumentException) {
                RecMem()
            }
        }
    }
}
