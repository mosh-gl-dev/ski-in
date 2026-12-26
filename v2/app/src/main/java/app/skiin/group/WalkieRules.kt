package app.skiin.group

/**
 * The timing of the walkie-talkie (spec 05, "ווקי-טוקי"; the values are spec 10's table of constants), kept apart
 * from Android so that the PC tests can hold it to the spec.
 */
object WalkieRules {
    /** "החזקה שמתחילה הקלטה בווקי-טוקי": a shorter touch is taken as a slip and asks nothing of the server. */
    const val HOLD_MS = 300L

    /** "המתנה לתשובת השרת לבקשת רשות דיבור": longer than this reads as "אין קליטה". */
    const val FLOOR_WAIT_MS = 2_000L

    /** "אורך מינימלי של הודעה קולית": a shorter one is dropped and not sent. */
    const val MIN_MS = 500L

    /** "רטט אזהרה לפני סוף הודעה קולית", at the 25th second of the recording. */
    const val WARN_MS = 25_000L

    /** "אורך מרבי של הודעה קולית": the recording stops and the message goes by itself. */
    const val MAX_MS = 30_000L

    /** "החלקה לביטול הקלטה בווקי-טוקי", in dp downwards from where the finger came down. */
    const val CANCEL_DP = 80f

    /** "תוקף רשות דיבור": the server lets a floor go after this even when no message came. */
    const val FLOOR_MS = 35_000L

    /**
     * "ניסיונות שליחה חוזרים של הודעה קולית": 3 retries within 30 s. When each retry starts, counted from the first
     * attempt; a retry whose moment passed during a slow attempt starts at once.
     */
    val RETRY_AT_MS = longArrayOf(5_000L, 15_000L, 30_000L)

    /** "גיל מרבי להשמעה עצמית של הודעה קולית": an older message waits in the strip, marked "לא נשמעה". */
    const val AUTOPLAY_MAX_AGE_MS = 2 * 60_000L

    /** "שמירת הודעה קולית במכשיר ובשרת": only the group's last message, for 24 hours. */
    const val KEEP_MS = 24 * 3_600_000L

    /**
     * "השמעת הודעה קולית שהמתינה להנחיה": a voice message that arrived while a guidance prompt was spoken starts at
     * most this long after the prompt's end (rule 14: "ממתינה ומושמעת מיד בסיומה").
     */
    const val AFTER_PROMPT_MAX_MS = 2_000L

    /**
     * The pause actually kept between a prompt's end and the message that waited for it, inside [AFTER_PROMPT_MAX_MS]:
     * the speech engine and Android's sound settle, and the two voices do not run into each other.
     */
    const val AFTER_PROMPT_GAP_MS = 400L

    /** How often a waiting message looks whether the prompt ended; with the gap it stays inside [AFTER_PROMPT_MAX_MS]. */
    const val AFTER_PROMPT_POLL_MS = 250L

    /** What letting go of the button does with what was recorded. */
    enum class Release { Send, TooShort, Cancelled }

    /** Whether the finger stayed long enough for the phone to ask for the floor. */
    fun startsRecording(heldMs: Long): Boolean = heldMs >= HOLD_MS

    /** Whether the finger slid far enough down to throw the message away. */
    fun cancels(slideDownDp: Float): Boolean = slideDownDp >= CANCEL_DP

    fun onRelease(recordedMs: Long, slideDownDp: Float): Release = when {
        cancels(slideDownDp) -> Release.Cancelled
        recordedMs < MIN_MS -> Release.TooShort
        else -> Release.Send
    }

    /** What the running recording needs now. */
    enum class Tick { None, Warn, Stop }

    fun tick(recordedMs: Long, warned: Boolean): Tick = when {
        recordedMs >= MAX_MS -> Tick.Stop
        !warned && recordedMs >= WARN_MS -> Tick.Warn
        else -> Tick.None
    }

    /** When the next attempt starts after [failed] failed ones, from the first attempt; null when it is given up. */
    fun retryAt(failed: Int): Long? = if (failed < 1) 0L else RETRY_AT_MS.getOrNull(failed - 1)

    /** The length the server is told (X-Duration-Ms): the recorder may run a few milliseconds past the 30 s stop. */
    fun lengthHeader(recordedMs: Long): Long = recordedMs.coerceIn(MIN_MS, MAX_MS)

    /** Whether a message that just arrived plays by itself (the phone's own conditions come on top). */
    fun autoplay(ageMs: Long): Boolean = ageMs <= AUTOPLAY_MAX_AGE_MS

    /** What happens on this phone with a new message of someone else, once it is down (spec 05 and rule 14). */
    enum class Arrival {
        /** Played by itself now (or as soon as a guidance prompt ends). */
        Play,
        /** Silent, vibrate or "נא לא להפריע": no sound, one vibration, kept for the strip. */
        Buzz,
        /** Kept for the strip only, marked "לא נשמעה", with no sound and no vibration of the app's own. */
        Keep,
        /**
         * Another message that came by itself is being heard: this one plays by itself when that one ends (rule 14:
         * "שתי הודעות קוליות שמגיעות יחד מושמעות זו אחרי זו לפי סדר ההגעה").
         */
        Next,
    }

    /**
     * [ageMs]: since it was sent. [cameWhileClosed]: sent before this run of the app began. [talking]: "לחץ ודבר" is
     * held. [hearingIncoming]: another message that came by itself is playing. In a call nothing is played and there
     * is no vibration either (rule 14: "בזמן שיחת טלפון האפליקציה אינה משמיעה דבר").
     */
    fun arrival(
        ageMs: Long, cameWhileClosed: Boolean, walkieOn: Boolean, talking: Boolean, hearingIncoming: Boolean,
        silent: Boolean, inCall: Boolean,
    ): Arrival = when {
        !autoplay(ageMs) || cameWhileClosed || !walkieOn || talking -> Arrival.Keep
        silent -> Arrival.Buzz
        inCall -> Arrival.Keep
        hearingIncoming -> Arrival.Next
        else -> Arrival.Play
    }

    /**
     * Rule 8, "הודעה קולית מהקבוצה": sent when a message of someone else comes and the app is not on the screen, at
     * any hour (the quiet hours do not hold it back), and only with the walkie-talkie switched on.
     */
    fun notifies(mine: Boolean, walkieOn: Boolean, appOnScreen: Boolean): Boolean = !mine && walkieOn && !appOnScreen

    /**
     * Whether the notification makes a sound or vibrates of its own: not when the message is heard by itself (its own
     * sound is the news, also when it waits for the message being heard), not after the app's one vibration on a
     * silent phone (rule 14: "רטט אחד"), and not during a call (rule 14: "בזמן שיחת טלפון האפליקציה אינה משמיעה דבר").
     */
    fun notificationAlerts(arrival: Arrival, inCall: Boolean): Boolean = arrival == Arrival.Keep && !inCall

    /**
     * Whether [name] begins with a Hebrew letter, so that the "מ" of "הודעה קולית מ[שם]" is joined to it directly;
     * before a name in other letters Hebrew writes a maqaf ("מ-Dana").
     */
    fun hebrewStart(name: String): Boolean = name.trimStart().firstOrNull { it.isLetterOrDigit() }?.let { it in 'א'..'ת' } ?: false

    /** Whether a floor seen [sinceMs] ago is still held, as far as the phone can tell. */
    fun floorHeld(sinceMs: Long): Boolean = sinceMs in 0 until FLOOR_MS

    /** The running clock and a message's length: "0:07". */
    fun clock(ms: Long): String {
        val s = (ms.coerceAtLeast(0) + 500) / 1000
        return "%d:%02d".format(java.util.Locale.US, s / 60, s % 60)
    }

    /** How long ago a message came, in the steps the strip shows. */
    sealed interface Ago {
        data object Now : Ago
        data class Minutes(val n: Int) : Ago
        data class Hours(val n: Int) : Ago
    }

    fun ago(ageMs: Long): Ago = when {
        ageMs < 60_000L -> Ago.Now
        ageMs < 3_600_000L -> Ago.Minutes((ageMs / 60_000L).toInt())
        else -> Ago.Hours((ageMs / 3_600_000L).toInt())
    }
}
