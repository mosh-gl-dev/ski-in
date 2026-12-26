package app.skiin.group

import android.os.SystemClock
import app.skiin.core.Rules

/** Who has the app's sound now (spec 10, rule 14), most important first. */
enum class Turn { Recording, Guidance, Walkie, None }

/**
 * The bookkeeping of rule 14 ("עדיפות שמע"), apart from Android so that the PC tests can hold it to the spec. Times are
 * of one steady clock (elapsed milliseconds). Nothing here plays or stops anything: the guidance voice and the
 * walkie-talkie ask it before they speak and tell it when they start and end.
 *
 * - "לחץ ודבר" held (from the floor request to the end of the recording): guidance is shown on the screen only and is
 *   not spoken, neither now nor afterwards ("הנחיות מוצגות על המסך בלבד ואינן מושמעות").
 * - A guidance prompt being spoken: a voice message, a new one or a replay from the strip, waits for its end and starts
 *   [WalkieRules.AFTER_PROMPT_GAP_MS] after it, well inside "השמעת הודעה קולית שהמתינה להנחיה" (2 s).
 * - A guidance prompt whose end never came (a speech engine that does not report it) holds the walkie-talkie no
 *   longer than [GUIDANCE_STUCK_MS].
 */
class TurnBook {
    private var guidanceSince = NONE
    private var guidanceEndedAt = NONE
    var holding = false
        private set
    var walkiePlaying = false
        private set

    /** "לחץ ודבר" is held (true) or let go. True when this started a hold. */
    fun hold(on: Boolean): Boolean {
        val started = on && !holding
        holding = on
        return started
    }

    fun walkie(playing: Boolean) {
        walkiePlaying = playing
    }

    /** A prompt began to be spoken at [now]. One that replaces a prompt still being spoken starts the count again. */
    fun guidanceStarted(now: Long) {
        guidanceSince = now
    }

    /** The prompt being spoken ended (done, stopped, cut, or guidance closed) at [now]. */
    fun guidanceEnded(now: Long) {
        if (guidanceSince == NONE) return
        guidanceSince = NONE
        guidanceEndedAt = now
    }

    /** Whether a guidance prompt is being spoken at [now]. */
    fun guidanceSpeaking(now: Long): Boolean = guidanceSince != NONE && now - guidanceSince < GUIDANCE_STUCK_MS

    /** Whether a guidance prompt that is due may be spoken: not while "לחץ ודבר" is held. */
    fun guidanceMaySpeak(): Boolean = !holding

    /**
     * How long a voice message must still wait before it may start, 0 when it may start now. While a prompt is spoken
     * this is the time to the stuck limit, and drops to the short gap as soon as the end is told.
     */
    fun walkieWait(now: Long): Long = when {
        guidanceSpeaking(now) -> guidanceSince + GUIDANCE_STUCK_MS - now
        guidanceEndedAt == NONE -> 0L
        else -> (guidanceEndedAt + WalkieRules.AFTER_PROMPT_GAP_MS - now).coerceAtLeast(0L)
    }

    /** Who has the sound at [now]. */
    fun turn(now: Long): Turn = when {
        holding -> Turn.Recording
        guidanceSpeaking(now) -> Turn.Guidance
        walkiePlaying -> Turn.Walkie
        else -> Turn.None
    }

    companion object {
        private const val NONE = Long.MIN_VALUE

        /**
         * The longest a prompt is believed to be speaking without its end being told: twice "אורך מרבי של הנחיית קול"
         * (5 s), the same limit after which the guidance voice gives the music its sound back by itself.
         */
        const val GUIDANCE_STUCK_MS = Rules.NAV_PROMPT_MAX_MS * 2
    }
}

/**
 * The one [TurnBook] of the app, shared by the guidance voice (nav.NavVoice) and the walkie-talkie ([Walkie]). Called
 * on the main thread; synchronized all the same, as the speech engine's callbacks come from its own thread before
 * they are posted. A listener of [onHold] hears the moment "לחץ ודבר" begins to be held, so that a prompt being
 * spoken stops and does not go into the recording.
 */
object VoiceTurns {
    private val book = TurnBook()
    private val holdListeners = LinkedHashSet<() -> Unit>()

    private fun now() = SystemClock.elapsedRealtime()

    val turn: Turn @Synchronized get() = book.turn(now())

    @Synchronized
    fun guidanceMaySpeak(): Boolean = book.guidanceMaySpeak()

    @Synchronized
    fun guidanceStarted() = book.guidanceStarted(now())

    @Synchronized
    fun guidanceEnded() = book.guidanceEnded(now())

    @Synchronized
    fun walkieWait(): Long = book.walkieWait(now())

    @Synchronized
    fun walkie(playing: Boolean) = book.walkie(playing)

    fun hold(on: Boolean) {
        val listeners = synchronized(this) { if (book.hold(on)) holdListeners.toList() else emptyList() }
        for (l in listeners) l()
    }

    @Synchronized
    fun onHold(listener: () -> Unit) {
        holdListeners += listener
    }

    @Synchronized
    fun offHold(listener: () -> Unit) {
        holdListeners -= listener
    }
}
