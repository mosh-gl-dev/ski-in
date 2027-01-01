package app.skiin.site

import android.content.Context
import android.os.SystemClock
import android.util.Log
import app.skiin.Prefs
import app.skiin.core.nav.ClosingHours
import app.skiin.core.rec.Fix
import app.skiin.core.sitedoc.Heights
import app.skiin.core.sitedoc.SiteDoc
import app.skiin.map.MapStore
import app.skiin.nav.NavGuidance
import app.skiin.net.Api
import app.skiin.rec.RecState
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.time.LocalDate
import java.util.concurrent.atomic.AtomicReference
import kotlin.coroutines.coroutineContext

/** What the screens see of the site channel. */
data class SiteUi(
    /** The site whose line is open or was open last. */
    val site: String = "",
    /** The last state the server sent (kept on the phone, so it shows without signal with its age). */
    val state: SiteState? = null,
    /** When the server last said the state is current: a "state" event or a ping. 0: never. */
    val freshMs: Long = 0L,
    /** The question that was put to the skier and is still open: the map shows it as a card. */
    val card: Question? = null,
    val cardWeight: Int = 0,
    /** "תודה, זה עוזר לכל מי שעל ההר" shows until then, after an answer on the card. */
    val thanksUntil: Long = 0L,
)

/**
 * The site channel (spec 12, "ערוץ האתר"; spec 10 glossary): `GET /v1/site/<site>/stream` without any id, held open
 * while the recording runs at the site and while the site's map is on screen; one connection however many hold it,
 * closed [SiteRules.GRACE_MS] after the last one lets go (the shape of the group line, decision 84). The latest state
 * of runs, lifts and open questions is in [ui].
 *
 * The questions are decided here, on the phone (rule 18): whether one concerns this skier comes from the recording's
 * own positions of the last 30 minutes, kept in memory only ([QuestionCheck]); when and how often it is shown, from
 * [QuestionPacer]; it becomes the card on the map when the map is on screen, else a notification ([SiteNotes]).
 * The answer goes out anonymously through [SiteAnswers].
 */
object SiteChannel {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private val holders = LinkedHashMap<Any, String>()
    private var job: Job? = null
    private var lineSite: String? = null
    private var closing: Job? = null
    private val recording = Any()
    private var watchingRec = false
    private var mapsShown = 0

    private val flow = MutableStateFlow(SiteUi())
    val ui: StateFlow<SiteUi> get() = flow

    // the main thread only
    private val fixes = ArrayDeque<Pos>()
    private var evalAt = 0L
    private var evaluating = false
    private var mapCheckAt = 0L

    @Volatile private var doc: Pair<SiteDoc, Heights?>? = null
    private var pacer: QuestionPacer? = null

    private const val SP = "skiin.site"
    private const val EVAL_GAP_MS = 5_000L

    // ------------------------------------------------------------------ holding the line

    @Synchronized
    fun hold(ctx: Context, who: Any, site: String) {
        val app = ctx.applicationContext
        appCtx = app
        holders[who] = site
        closing?.cancel()
        closing = null
        if (flow.value.site != site || flow.value.state == null) restore(app, site)
        if (job == null || lineSite != site) {
            job?.cancel()
            lineSite = site
            job = scope.launch { listen(app, site) }
        }
    }

    @Synchronized
    fun drop(who: Any) {
        holders.remove(who)
        // the one(s) left want another site (the map of Ischgl closed while the recording is at another site): the
        // line follows them now, not when the recording ends
        if (holders.isNotEmpty() && lineSite !in holders.values) {
            val want = holders.values.last()
            val app = appCtx
            if (app != null) {
                job?.cancel()
                lineSite = want
                if (flow.value.site != want) restore(app, want)
                job = scope.launch { listen(app, want) }
            }
        }
        if (holders.isEmpty() && closing == null) closing = scope.launch {
            delay(SiteRules.GRACE_MS)
            synchronized(this@SiteChannel) {
                if (holders.isEmpty()) {
                    job?.cancel()
                    job = null
                    lineSite = null
                } else {
                    // the one left may want another site
                    val want = holders.values.last()
                    val app = appCtx
                    if (want != lineSite && app != null) { job?.cancel(); lineSite = want; job = scope.launch { listen(app, want) } }
                }
                closing = null
            }
        }
    }

    @Volatile private var appCtx: Context? = null

    /** Gives the channel the app's context before anything held it: the closing hours need it ([closingHours]). */
    fun attach(ctx: Context) {
        if (appCtx == null) appCtx = ctx.applicationContext
    }

    /** The site's map is on screen ([on]) or went away: a question is then a card, not a notification. */
    fun mapShown(on: Boolean) {
        mapsShown = (mapsShown + if (on) 1 else -1).coerceAtLeast(0)
        if (on) scope.launch { appCtx?.let { evaluate(it) } }
    }

    /** The document the map shows, for the conditions of the questions (spares reading it again). */
    fun useDoc(d: SiteDoc, heights: Heights?) {
        doc = d to heights
    }

    /**
     * Every usable position the recording writes (group/LiveSender.onFix), with the site it is at (null outside every
     * site area). Main thread. Cheap: the work, when there is any, is done elsewhere.
     */
    fun onFix(ctx: Context, f: Fix, site: String?) {
        val app = ctx.applicationContext
        appCtx = app
        watchRecording()
        synchronized(this) {
            if (site == null) { if (recording in holders) drop(recording) }
            else if (holders[recording] != site) hold(app, recording, site)
        }
        if (site == null || !f.usable) return
        val now = System.currentTimeMillis()
        // On the phone's clock, which every window here is measured against: the fix's own time is the satellites'
        // and may be some seconds or minutes off the phone's, which would make "the latest position is fresh" fail.
        // The age since the fix (elapsed realtime) maps it onto the phone's clock exactly.
        val age = if (f.elapsedNs > 0L) ((SystemClock.elapsedRealtimeNanos() - f.elapsedNs) / 1_000_000L).coerceIn(0L, SiteRules.WINDOW_MS) else 0L
        val t = now - age
        val prev = fixes.lastOrNull()?.t
        if (prev != null && t < prev - 300_000L) fixes.clear()          // the phone's clock went back: start again
        if (prev == null || t >= prev || fixes.isEmpty()) fixes.addLast(Pos(t, f.lat, f.lon, f.alt))   // else out of order: left out
        val keep = now - SiteRules.WINDOW_MS - 60_000L
        while (fixes.isNotEmpty() && fixes.first().t < keep) fixes.removeFirst()
        // spec 12: a map update at least every 24 hours with signal
        if (now - mapCheckAt >= 60_000L) {
            mapCheckAt = now
            MapUpdates.check(app, site, opening = false)
        }
        if (now - evalAt >= EVAL_GAP_MS) scope.launch { evaluate(app) }
    }

    /** The recording ended: it lets go of the line (RecordingService ends without telling this object). */
    private fun watchRecording() {
        if (watchingRec) return
        watchingRec = true
        scope.launch {
            RecState.status.collect { s ->
                if (!s.running) {
                    synchronized(this@SiteChannel) { if (recording in holders) drop(recording) }
                    fixes.clear()
                }
            }
        }
    }

    // ------------------------------------------------------------------ the line

    private suspend fun listen(app: Context, site: String) {
        appCtx = app
        var wait = SiteRules.RETRY_FIRST_MS
        coroutineScope {
            launch {
                while (isActive) {
                    delay(SiteRules.TICK_MS)
                    evaluate(app)
                }
            }
            while (isActive) {
                try {
                    val me = coroutineContext[Job]
                    val close = AtomicReference<() -> Unit>()
                    coroutineScope {
                        val watcher = launch {
                            try { awaitCancellation() } finally { close.get()?.invoke() }
                        }
                        try {
                            withContext(Dispatchers.IO) {
                                SiteHttp.stream(
                                    app, "/v1/site/$site/stream", stop = { me?.isActive != true }, opened = { close.set(it) },
                                    onPing = { flow.update { if (it.site == site) it.copy(freshMs = System.currentTimeMillis()) else it } },
                                ) { ev, data -> if (ev == "state") onState(app, site, data) }
                            }
                        } finally {
                            watcher.cancel()
                        }
                    }
                    wait = SiteRules.RETRY_FIRST_MS
                    // the server ended the line: open it again, but never in a tight loop (a proxy that closes at once)
                    delay(SiteRules.RETRY_FIRST_MS)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    if (e !is Api.Fail || e.status != 0) Log.w("SkiIn", "site line: ${e.message}")
                    // a refusal (404 no_site, say) does not go away in 30 s: asking twice a minute all day at the site
                    // would only cost battery
                    val refused = e is Api.Fail && e.status in 400..499
                    delay(if (refused) SiteRules.REFUSED_RETRY_MS else wait)
                    wait = if (refused) SiteRules.RETRY_MAX_MS else (wait * 2).coerceAtMost(SiteRules.RETRY_MAX_MS)
                }
            }
        }
    }

    /** A "state" event (a thread of the line). */
    private fun onState(app: Context, site: String, text: String) {
        val s = try {
            SiteState.parse(text)
        } catch (e: Exception) {
            Log.w("SkiIn", "site state: ${e.message}")
            return
        }
        if (s.site != site) return
        val now = System.currentTimeMillis()
        flow.update { it.copy(site = site, state = s, freshMs = now) }
        val edit = app.getSharedPreferences(SP, Context.MODE_PRIVATE).edit()
            .putString("state.$site", text).putLong("stateAt.$site", now)
        // the closing hours are kept apart, with the site's day they came on (SiteHours); none known: none kept
        if (s.hours.isEmpty()) edit.remove("hours.$site").remove("hoursDay.$site")
        else edit.putString("hours.$site", SiteHours.encode(s.hours)).putString("hoursDay.$site", SiteClock.today(app, site).toString())
        edit.apply()
        SiteAnswers.resend(app)
        MapUpdates.announced(app, site, s.version)
        scope.launch { evaluate(app) }
    }

    /** The state kept from the last time, shown at once (with its age) until the line brings a fresh one. */
    private fun restore(app: Context, site: String) {
        appCtx = app
        val sp = app.getSharedPreferences(SP, Context.MODE_PRIVATE)
        val s = sp.getString("state.$site", null)?.let { runCatching { SiteState.parse(it) }.getOrNull() }
        flow.value = SiteUi(site, s, if (s == null) 0L else sp.getLong("stateAt.$site", 0L))
    }

    // ------------------------------------------------------------------ status for the map and route planning

    /**
     * The doc ids of the runs and lifts of [d] that are not open now: drawn closed, and never part of a route
     * (spec 04, spec 12 "רכבלים"). Any thread.
     */
    fun closedIds(d: SiteDoc): Set<String> {
        val s = flow.value.state ?: return emptySet()
        if (s.site != d.site) return emptySet()
        return SiteRefs.closedIds(d, s.status, System.currentTimeMillis())
    }

    private class HoursMemo(val site: String, val day: LocalDate, val text: String?, val hours: ClosingHours?)

    @Volatile private var hoursMemo: HoursMemo? = null

    /**
     * When the lifts of [d] stop taking people today (README "Lift closing times", decision 135): the last closing times
     * the site channel brought for its site, saved so they hold without reception, and only on the site's day they came
     * on (SiteHours). Null when none are known: then no lift is left out or warned of for its hour. The same object
     * while nothing changed, so a screen can key on it. Any thread (the planner asks on every plan).
     */
    fun closingHours(d: SiteDoc): ClosingHours? {
        val app = appCtx ?: return null
        val site = d.site.ifEmpty { return null }
        val zone = SiteClock.zone(app, site, d.originLon)
        val today = LocalDate.now(zone)
        val sp = app.getSharedPreferences(SP, Context.MODE_PRIVATE)
        val text = sp.getString("hours.$site", null)
        hoursMemo?.let { m -> if (m.site == site && m.day == today && m.text == text) return m.hours }
        val hours = if (text != null && SiteHours.current(sp.getString("hoursDay.$site", null), today)) SiteHours.of(SiteHours.decode(text), zone) else null
        hoursMemo = HoursMemo(site, today, text, hours)
        return hours
    }

    // ------------------------------------------------------------------ questions

    private fun pacer(app: Context): QuestionPacer =
        pacer ?: QuestionPacer.decode(app.getSharedPreferences(SP, Context.MODE_PRIVATE).getString("pacer", null)).also { pacer = it }

    private fun savePacer(app: Context) {
        val p = pacer ?: return
        app.getSharedPreferences(SP, Context.MODE_PRIVATE).edit().putString("pacer", p.encode()).apply()
    }

    /** Today by the clock of the site whose line is open (rule 39). */
    private fun today(app: Context): String = SiteClock.today(app, flow.value.site).toString()

    /** Looks at the open questions: drops the card of one that closed, and puts the next one in front when it may. */
    private suspend fun evaluate(app: Context) {
        if (evaluating) return
        evaluating = true
        try {
            evalAt = System.currentTimeMillis()
            val now = evalAt
            val ui = flow.value
            val s = ui.state
            val p = pacer(app)
            p.prune(now)
            val switchOn = Prefs(app).siteQuestions
            // the card's question closed (by time, or decided: it left the open list), or the switch went off
            // ("מכבה את השאלות לגמרי", rule 18)
            ui.card?.let { c ->
                if (!switchOn || c.closes <= now || s == null || s.questions.none { it.id == c.id }) {
                    flow.update { it.copy(card = null, cardWeight = 0) }
                    SiteNotes.hide(app, c.id)
                }
            }
            if (s == null || flow.value.card != null || s.questions.isEmpty()) return
            val list = fixes.toList()
            val mapOn = mapsShown > 0
            var d: Pair<SiteDoc, Heights?>? = null
            var still: Boolean? = null
            for (q in s.questions) {
                // everything but standing first: the motion and the doc are looked at only for a question that may go
                val hold = p.blocked(q, now, today(app), switchOn, NavGuidance.active, true)
                if (hold == Hold.QUOTA || hold == Hold.GAP || hold == Hold.SWITCH_OFF || hold == Hold.GUIDANCE) break
                if (hold != null) continue
                // a notification cannot be shown now (quiet hours, no permission): nothing is weighed for nothing
                if (!mapOn && (SiteNotes.quietNow(now) || !SiteNotes.allowed(app))) break
                val doc = d ?: docFor(app, s.site)?.also { d = it } ?: return
                val st = still ?: (Motion.standing(list, now) || Motion.onLift(list, now, doc.first)).also { still = it }
                if (!st) break                                   // in a descent: it waits (Hold.MOVING)
                val w = withContext(Dispatchers.Default) { QuestionCheck.weight(q, doc.first, doc.second, list, now) }
                if (w <= 0) continue
                // put in front: the card when the map is on screen, else the notification (spec 11)
                if (!mapOn && !SiteNotes.show(app, q, w)) break
                p.shown(q, now, today(app))
                savePacer(app)
                flow.update { it.copy(card = q, cardWeight = w) }
                break
            }
        } finally {
            evaluating = false
        }
    }

    private suspend fun docFor(app: Context, site: String): Pair<SiteDoc, Heights?>? {
        doc?.takeIf { it.first.site == site }?.let { return it }
        return withContext(Dispatchers.IO) {
            try {
                val store = MapStore(app)
                (store.load(site, null).doc to store.heights(site)).also { doc = it }
            } catch (e: Exception) {
                null
            }
        }
    }

    /** An answer, from the card or from a button of the notification (then the question may be unknown here). */
    fun answered(ctx: Context, question: String, answer: String, weight: Int, closes: Long, fromCard: Boolean) {
        val app = ctx.applicationContext
        scope.launch {
            val p = pacer(app)
            if (p.isAnswered(question)) {
                // a second answer to the same question (a notification button after the card, say): one per question.
                // "Shown" is not "answered": a notification tapped after the card went (or after Android started the
                // app again only for the tap) still sends its one answer.
                if (!fromCard) SiteNotes.hide(app, question)
                return@launch
            }
            val c = flow.value.card?.takeIf { it.id == question }
            val w = if (c != null) flow.value.cardWeight else weight
            val cl = c?.closes ?: closes
            p.answered(question, cl)
            savePacer(app)
            SiteNotes.hide(app, question)
            flow.update {
                if (it.card?.id == question) it.copy(card = null, cardWeight = 0, thanksUntil = if (fromCard) System.currentTimeMillis() + SiteRules.THANKS_MS else 0L)
                else it
            }
            SiteAnswers.add(app, question, answer, w.coerceIn(1, 2), cl)
        }
    }

    /** "X" on the card: closed without an answer, and it does not come back (spec 11). */
    fun dismissed(ctx: Context, question: String) {
        val app = ctx.applicationContext
        val c = flow.value.card?.takeIf { it.id == question } ?: return
        pacer(app).finished(question, c.closes)
        savePacer(app)
        SiteNotes.hide(app, question)
        flow.update { it.copy(card = null, cardWeight = 0) }
    }
}
