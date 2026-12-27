package app.skiin.nav

import app.skiin.core.Rules
import app.skiin.core.nav.GuideFix
import app.skiin.core.nav.GuideSnap
import app.skiin.core.nav.NavGuide
import app.skiin.core.nav.NavRoute
import app.skiin.core.nav.Replan
import app.skiin.core.nav.SiteNet
import app.skiin.core.nav.VoicePrompt

/** The three states of the voice control of the guidance screen: "באוזנייה", "ברמקול", "קול כבוי". */
enum class VoiceMode {
    EARPHONE, SPEAKER, OFF;

    companion object {
        /**
         * What the control shows: off when the user switched the prompts off, when the phone has no voice in the
         * app's language, or when the phone is silent; otherwise where a prompt would be heard right now.
         */
        fun of(enabled: Boolean, hasVoice: Boolean, phoneSilent: Boolean, earphone: Boolean): VoiceMode = when {
            !enabled || !hasVoice || phoneSilent -> OFF
            earphone -> EARPHONE
            else -> SPEAKER
        }
    }
}

/** Why the prompts are silent although the user did not switch them off. */
enum class VoiceBlock {
    /** "אין במכשיר קול בעברית. אפשר להוריד אותו בהגדרות המכשיר". */
    NO_VOICE,
    /** "הטלפון במצב שקט. הנחיות הקול יחזרו כשתבטל אותו". */
    SILENT_PHONE,
}

/** What speaks the prompts. The phone's is [NavVoice]; a test listens with its own. */
interface Speaker {
    val mode: VoiceMode
    val block: VoiceBlock?
    fun say(prompt: VoicePrompt)
}

/** Everything the guidance screen shows at one moment. */
class GuideUi(
    val snap: GuideSnap,
    /** The clock of the feed: the real one, or the simulation's. */
    val nowMs: Long,
    val voice: VoiceMode,
    val block: VoiceBlock?,
    /** The note that the phone has no Hebrew voice is up: shown once by itself, and again when the control is tapped. */
    val voiceNote: VoiceBlock?,
    /** The positions are made up (More > "פיתוח" > "הדמיית ניווט"). */
    val simulated: Boolean,
)

/**
 * One guidance from "התחל ניווט" to the end: joins a [NavGuide] to the clock it lives in and to the voice.
 * It is handed positions and ticks and keeps [ui] current. No Android in it and no threads, so a test can feed
 * it positions; the service calls it from the main thread only.
 *
 * Every whole new route is planned through [plan], which the service runs on a worker thread and hands back on the
 * main thread (a test runs it at once), so no planning stalls the thread of guidance (decision 112): the new route of
 * leaving the route, of a new try while "אין דרך מכאן ליעד ברמה שבחרת" is up and of a friend who moved, which the
 * guide asks for when it is made with `planLater` ([NavGuide.nextAsk]), and the one of a run or lift ahead that
 * closes, looked for at every tick and whenever the site's state changes ([closuresChanged]). One planning at a time;
 * a new route the skier's position asked for goes before a closure, and an answer that went stale meanwhile is
 * dropped by the guide.
 */
class GuideSession(
    val guide: NavGuide,
    private val clock: () -> Long,
    private val speaker: Speaker,
    val simulated: Boolean = false,
    /** Told when a new route replaced the old one. */
    private val onRoute: (NavRoute) -> Unit = {},
    private val publish: (GuideUi) -> Unit = {},
    /**
     * Runs the planning `work` (any thread) and then hands its result to `done` on the thread of this session; null
     * when the planning failed, which only lets the next look ask again.
     */
    private val plan: (work: () -> Replan, done: (Replan?) -> Unit) -> Unit = { work, done -> done(work()) },
) {
    lateinit var ui: GuideUi
        private set
    private var note: VoiceBlock? = null
    private var noteShown = false
    private var movedMs = clock()
    private var movedE = Float.NaN
    private var movedN = Float.NaN
    private var route = guide.route
    /** A new route is being planned. */
    private var planning = false

    /** Guidance is over: arrived and shown for its time, or nobody moved for [Rules.NAV_IDLE_END_MS]. */
    val ended: Boolean get() = guide.ended(clock()) || clock() - movedMs >= Rules.NAV_IDLE_END_MS

    fun start() {
        speak(guide.start(clock()))
        refresh()
    }

    fun onFix(fix: GuideFix) {
        if (fix.usable && !(SiteNet.dist(fix.e, fix.n, movedE, movedN) < Rules.RUN_SNAP_M)) {
            movedMs = fix.tMs; movedE = fix.e; movedN = fix.n
        }
        speak(guide.onFix(fix))
        refresh()
        planNext()
    }

    /**
     * The friend guidance leads to is at ([e], [n]) now, site metres: the destination follows them when they moved
     * far enough (spec 04, "היעד הוא חבר שזז"). Not called while they share no position: the way goes on to the last
     * point seen. When they came to where I stand, I arrived, and that is said.
     */
    fun onFriend(e: Float, n: Float) {
        speak(guide.onFriend(clock(), e, n))
        refresh()
        planNext()
    }

    /** The clock moved. False when guidance is over and should be closed. */
    fun tick(): Boolean {
        planNext()
        refresh()
        return !ended
    }

    /** The site channel brought a new state: a closure ahead is looked for now, not at the next tick. */
    fun closuresChanged() {
        planNext()
    }

    /** True while a new route is being planned (for the tests). */
    val replanning: Boolean get() = planning

    /**
     * Starts the next planning when none is running: first the new route the guide asked for, else (with [closures])
     * one for a closure ahead. When a planning comes back, an ask that came meanwhile starts at once; closures wait for
     * the next tick, so a closure whose planning fails or is dropped is not planned again and again without a pause.
     */
    private fun planNext(closures: Boolean = true) {
        if (planning) return
        val ask = guide.nextAsk()
        if (ask != null) {
            planning = true
            plan({ guide.planRoute(ask) }) { found ->
                planning = false
                // a failed planning (null) is told too: the guide asks again once the skier has moved on
                speak(guide.replanned(clock(), ask, found))
                refresh()
                planNext(closures = false)
            }
            return
        }
        if (!closures) return
        val closure = guide.closureAhead(clock()) ?: return
        planning = true
        plan({ guide.planClosure(closure) }) { found ->
            planning = false
            if (found != null) {
                speak(guide.closed(clock(), closure, found))
                refresh()
            }
            planNext(closures = false)
        }
    }

    /** "המשך ברמה גבוהה יותר". */
    fun acceptHarder() {
        speak(guide.acceptHarder(clock()))
        refresh()
    }

    /** The voice setting, the earphone or the phone's sound mode changed, or the control was tapped while blocked. */
    fun voiceChanged(showWhy: Boolean = false) {
        if (showWhy) note = speaker.block
        refresh()
    }

    fun dismissNote() {
        note = null
        refresh()
    }

    private fun speak(prompts: List<VoicePrompt>) {
        for (p in prompts) speaker.say(p)
    }

    private fun refresh() {
        if (guide.route !== route) {
            route = guide.route
            onRoute(route)
        }
        // a phone without a Hebrew voice says so once by itself, as soon as the engine has answered
        if (!noteShown && speaker.block == VoiceBlock.NO_VOICE) {
            noteShown = true
            note = VoiceBlock.NO_VOICE
        }
        if (note != null && speaker.block != note) note = null
        val now = clock()
        ui = GuideUi(guide.snap(now), now, speaker.mode, speaker.block, note, simulated)
        publish(ui)
    }
}
