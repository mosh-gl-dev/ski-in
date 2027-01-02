package app.skiin.planner

import android.content.Context
import android.content.SharedPreferences
import android.util.Log
import app.skiin.Prefs
import app.skiin.core.planner.OpKind
import app.skiin.core.planner.OpStep
import app.skiin.core.planner.PassBy
import app.skiin.core.planner.PassStep
import app.skiin.core.planner.PlanOp
import app.skiin.core.planner.PlanOps
import app.skiin.core.planner.PlanPass
import app.skiin.core.planner.PlanWire
import app.skiin.net.Api
import app.skiin.work.WorkPlan
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import org.json.JSONObject
import java.io.File

/** How "שתף את התוכנית" ended. */
sealed interface ShareEnd {
    /** The address of the plan's page: the server's address and the path it gave. */
    class Link(val url: String) : ShareEnd

    /** "אין קליטה. נסה שוב כשתחזור קליטה". */
    data object Offline : ShareEnd

    /** The server refused; [he] is its Hebrew when it gave one. */
    class Failed(val he: String) : ShareEnd
}

/**
 * The saved plans and the server (v2/server/README.md: `PUT/GET/DELETE /v1/me/plans/<id>`, `GET /v1/me/plans`,
 * `POST /v1/me/plans/<id>/share`; spec 07: "בשמירה, התוכנית עצמה לגיבוי", "השמירה מסתנכרנת כשהקליטה חוזרת").
 *
 * [PlannerStore] notes here every plan it saved and every plan that left the shelf; the notes wait in
 * `plans/sync.queue` ([PlanOps]) until the server took them. A plan is sent as its file holds it at that moment, so
 * the queue keeps keys only. `plans/sync.account` names the account whose plans were brought to this phone: another
 * account on the phone (a move to it) brings its plans once ([PlanMerge]). Both files are in the folder "מחק הכול"
 * empties.
 *
 * Saving and sharing are acts of the account (spec 07: the plan is "נשלח לשרת" at a save; spec 11 lists "תוכניות טיול
 * שמורות" in what the server keeps for an account), so the send that follows the user's tap may make the account,
 * as the first contribution does. A save that could not go then (no reception) leaves `plans/sync.consent`: the
 * open app sends it later and makes the account for it, by the consent of that tap. The background job never makes
 * an account, and nothing is sent on a phone whose account moved away. The rules are in [PlanPass].
 *
 * `plans/sync.owner` names the account the queue was written under (no file: the phone had none). A queue is never
 * sent to another account: when the phone got one meanwhile (a move to it), the plans of that account come first
 * and only what the merge asks for is sent. "מחק הכול" stops everything here ([reset]) until the folder is gone.
 */
object PlanSync {
    private fun dir(ctx: Context) = File(ctx.applicationContext.filesDir, "plans").also { it.mkdirs() }
    private fun queueFile(ctx: Context) = File(dir(ctx), "sync.queue")
    private fun markFile(ctx: Context) = File(dir(ctx), "sync.account")
    private fun ownerFile(ctx: Context) = File(dir(ctx), "sync.owner")
    private fun consentFile(ctx: Context) = File(dir(ctx), "sync.consent")
    private fun stopFile(ctx: Context) = File(dir(ctx), "sync.stop")

    /** Guards the queue file and its two notes; held for a read or a write only, never over a call to the server. */
    private val queueLock = Any()

    /** One pass over the queue at a time. */
    private val runLock = Any()

    /**
     * Held while an answer of the server is written to the phone, and by [reset]: "מחק הכול" either comes first and
     * the answer is dropped, or waits the moment the writing takes and then empties the folder. Never held over a
     * call. Taken before PlannerStore's own lock and before [queueLock], never after them.
     */
    private val gate = Any()

    /** Raised by [reset]: a pass that started before it sends nothing more and writes nothing more. */
    @Volatile
    private var epoch = 0
    private val bg = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val tick = MutableStateFlow(0)

    /** Changes when plans of the server were put on the shelf: the open screen reads the shelf again. */
    val changed: StateFlow<Int> = tick

    /** Kept in a field: the system holds such listeners weakly. */
    private var listener: SharedPreferences.OnSharedPreferenceChangeListener? = null

    /** One pass: the account it works for (null until its first call made one) and the [epoch] it started in. */
    private class Pass(var account: String?, val epoch: Int)

    // ------------------------------------------------------------------ the queue

    private fun read(ctx: Context): List<PlanOp> =
        runCatching { queueFile(ctx).takeIf { it.isFile }?.readText()?.let(PlanOps::parse) }.getOrNull().orEmpty()

    private fun write(ctx: Context, queue: List<PlanOp>) {
        runCatching {
            if (queue.isEmpty()) {
                queueFile(ctx).delete()
                // nothing waits: nothing is left that the tap on "שמור תוכנית" consented to
                consentFile(ctx).delete()
            } else queueFile(ctx).writeText(PlanOps.text(queue))
        }
    }

    private fun text(f: File): String? = runCatching { f.takeIf { it.isFile }?.readText()?.trim()?.takeIf { it.isNotEmpty() } }.getOrNull()

    /** The queue is of [account] from now on; null: it was written on a phone without an account. */
    private fun own(ctx: Context, account: String?) {
        runCatching { if (account == null) ownerFile(ctx).delete() else ownerFile(ctx).writeText(account) }
    }

    /**
     * The plans of the keys [put] were saved and those of [delete] left the shelf: the server is told later. A queue
     * that starts here belongs to the account the phone has now. [fresh]: what waited was written for another
     * account and is dropped; only these are left (see [PlannerStore.merge]).
     */
    fun note(ctx: Context, put: List<String>, delete: List<String>, fresh: Boolean = false) = synchronized(queueLock) {
        val before = read(ctx)
        var queue = if (fresh) emptyList() else before
        if (queue.isEmpty()) own(ctx, Api.account(ctx))
        for (id in delete) queue = PlanOps.add(queue, OpKind.DELETE, id)
        for (id in put) queue = PlanOps.add(queue, OpKind.PUT, id)
        if (queue != before) write(ctx, queue)
    }

    /** Keys of plans whose deletion still waits. */
    fun deleting(ctx: Context): Set<String> = synchronized(queueLock) { PlanOps.deleting(read(ctx)) }

    /** Is anything waiting for the server. */
    fun any(ctx: Context): Boolean = synchronized(queueLock) { read(ctx).isNotEmpty() }

    private fun waits(ctx: Context, id: String): Boolean = synchronized(queueLock) { read(ctx).any { it.id == id } }

    private fun done(ctx: Context, op: PlanOp) = synchronized(queueLock) { write(ctx, PlanOps.done(read(ctx), op)) }

    // ------------------------------------------------------------------ when it runs

    /** May the phone bring the plans of its account: the first run is over and the account did not move away. */
    private fun may(ctx: Context): Boolean = Prefs(ctx).onboardDone && Api.account(ctx) != null && !Api.parked(ctx)

    /**
     * Once, at the start of the process: what waits goes now, and again whenever the account of the phone changes
     * (made, moved to this phone, moved away), whose plans then come to the shelf.
     */
    fun start(ctx: Context) {
        val app = ctx.applicationContext
        if (listener == null) {
            val l = SharedPreferences.OnSharedPreferenceChangeListener { _, key -> if (key == null || key == "account") resend(app) }
            listener = l
            app.getSharedPreferences("skiin.net", Context.MODE_PRIVATE).registerOnSharedPreferenceChangeListener(l)
        }
        resend(app)
    }

    /**
     * What waits goes now; returns at once. Also for the opening of the planner. Without an account nothing is sent
     * and none is made, but for a plan the user saved while there was no reception ([PlanPass]).
     */
    fun resend(ctx: Context) {
        val app = ctx.applicationContext
        bg.launch {
            val had = Api.account(app) != null
            pass(app, PassBy.SCREEN, epoch)
            // the account was made for a waiting save and not all of it went: the job takes it from here
            if (!had && Api.account(app) != null && any(app)) runCatching { WorkPlan.queue(app) }
        }
    }

    /**
     * The user tapped "שמור תוכנית": the plan goes now, and waits in the queue when there is no reception. Returns
     * at once; it goes on when the screen is left.
     */
    fun saved(ctx: Context) {
        val app = ctx.applicationContext
        // a "מחק הכול" that comes after this tap takes the plan with it: then nothing is sent
        val at = epoch
        bg.launch {
            tapped(app, at)
            pass(app, PassBy.TAP, at)
            // with the app closed the queue job sends it (work/QueueWorker); without an account the open app does
            if (any(app)) runCatching { WorkPlan.queue(app) }
        }
    }

    /**
     * For a background job: sends what waits and brings the account's plans when they were not brought yet. Never
     * makes an account. Blocking. True when nothing waits any more.
     */
    fun quiet(ctx: Context): Boolean {
        val app = ctx.applicationContext
        pass(app, PassBy.JOB, epoch)
        return !any(app)
    }

    /**
     * "מחק הכול", called before the account is detached: a pass that runs sends nothing more and its answers are
     * dropped, and no pass starts until the plans folder is gone (the stop is a file of that folder) or the person
     * saves a plan again. Else a save on its way would make a new account and give it the erased person's plan.
     */
    fun reset(ctx: Context) {
        val app = ctx.applicationContext
        synchronized(gate) {
            epoch++
            runCatching { stopFile(app).writeText("") }
        }
    }

    /** A tap of the person in the epoch [at]: a stop left by a "מחק הכול" that never finished ends, and the consent is kept. */
    private fun tapped(app: Context, at: Int) {
        synchronized(gate) {
            if (epoch != at) return
            runCatching { stopFile(app).delete() }
            synchronized(queueLock) {
                val consents = Api.account(app) == null && read(app).isNotEmpty()
                if (consents) runCatching { consentFile(app).writeText("") }
            }
        }
    }

    /** May the pass [p] go on: nothing was deleted since it started and the phone still has the account it works for. */
    private fun goes(ctx: Context, p: Pass): Boolean = PlanPass.goesOn(p.account, Api.account(ctx), stopped = epoch != p.epoch)

    private fun left() = Api.Fail(401, "no_account")

    /** What [by] may do now, for the account the phone has ([PlanPass.step]). */
    private fun step(app: Context, by: PassBy, account: String?): PassStep {
        val (waiting, owner, consent) = synchronized(queueLock) {
            Triple(read(app).isNotEmpty(), text(ownerFile(app)), consentFile(app).isFile)
        }
        return PlanPass.step(
            by = by, account = account, owner = owner, waiting = waiting, consent = consent,
            onboardDone = Prefs(app).onboardDone, parked = Api.parked(app), stopped = stopFile(app).isFile,
        )
    }

    private fun pass(app: Context, by: PassBy, at: Int) {
        try {
            synchronized(runLock) { locked(app, by, at) }
        } catch (t: Throwable) {
            Log.w("SkiIn", "plan sync: ${t.javaClass.simpleName}")
        }
    }

    /** One pass, under [runLock]. */
    private fun locked(app: Context, by: PassBy, at: Int) {
        if (epoch != at) return
        val account = Api.account(app)
        // the account left the phone (a move away): when it comes back, its plans are brought again
        if (!PlanPass.markHolds(text(markFile(app)), account)) runCatching { markFile(app).delete() }
        val p = Pass(account, at)
        when (step(app, by, account)) {
            PassStep.NOTHING -> return
            // nothing of the old queue goes before the merge; while the pull fails it waits as it is
            PassStep.ADOPT -> {
                if (pull(app, p, adopt = true) == null) flush(app, p)
            }
            PassStep.SEND -> {
                flush(app, p)
                bring(app, p, account)
            }
        }
    }

    /**
     * After the queue was sent by [p], which started with the account [first]: an account the pass made owns what
     * is left of the queue, and the plans of an account that were not brought yet come to the shelf.
     */
    private fun bring(app: Context, p: Pass, first: String?) {
        val account = p.account ?: return
        if (!goes(app, p)) return
        if (first == null) synchronized(queueLock) { own(app, account) }
        if (may(app) && !PlanPass.markHolds(text(markFile(app)), account)) {
            if (pull(app, p, adopt = false) == null) flush(app, p)
        }
    }

    // ------------------------------------------------------------------ sending

    /**
     * Sends the queue, the deletions first, until it is empty or a call fails in a way that a later try may mend;
     * that failure is returned, null when the queue went through. Only the first call of a pass without an account
     * makes one; from then on, and in a pass that started with an account, every call is for that account only:
     * the pass ends when the phone has another or none ([goes]).
     */
    private fun flush(ctx: Context, p: Pass): Api.Fail? {
        var pulled = false
        repeat(MAX_PASS) {
            val op = synchronized(queueLock) { PlanOps.order(read(ctx)).firstOrNull() } ?: return null
            if (!goes(ctx, p)) return left()
            try {
                when (op.kind) {
                    OpKind.DELETE -> Api.call(ctx, "DELETE", "/v1/me/plans/${op.id}")
                    // a plan that left the phone meanwhile has a deletion of its own in the queue, or was wiped
                    OpKind.PUT -> PlannerStore.byKey(ctx, op.id)?.let { plan ->
                        val body = runCatching { JSONObject(plan.body) }.getOrNull() ?: JSONObject(PlanWire.bare(plan))
                        Api.call(ctx, "PUT", "/v1/me/plans/${op.id}", body)
                    }
                }
                if (!landed(ctx, p, op)) return left()
                done(ctx, op)
            } catch (f: Api.Fail) {
                when (PlanOps.after(f.status, f.code)) {
                    OpStep.STOP -> return f
                    OpStep.DROP -> {
                        Log.w("SkiIn", "plan refused: ${f.code}")
                        if (!landed(ctx, p, null)) return left()
                        done(ctx, op)
                    }
                    // the server holds plans this phone does not know: they come to the shelf, the 10 saved last
                    // stay, and the rest is deleted there before this plan is tried once more
                    OpStep.FULL -> {
                        if (pulled || !landed(ctx, p, null)) return f
                        pulled = true
                        pull(ctx, p, adopt = false)?.let { return it }
                    }
                }
            } catch (e: Exception) {
                Log.w("SkiIn", "plan send: ${e.javaClass.simpleName}")
                return Api.Fail(500, "server")
            }
        }
        return Api.Fail(500, "server")
    }

    /**
     * A call of [p] was answered: is the answer still the pass's own. The account the first call of a pass without
     * one made becomes the pass's account. When "מחק הכול" came while the plan of [sent] was on its way and the call
     * made a new account for it (the server did not know the old key any more), the plan is taken back from there.
     */
    private fun landed(ctx: Context, p: Pass, sent: PlanOp?): Boolean {
        val now = Api.account(ctx)
        if (epoch == p.epoch) {
            if (p.account == null) p.account = now
            return p.account == now
        }
        if (sent?.kind == OpKind.PUT && now != null && now != p.account) {
            runCatching { Api.call(ctx, "DELETE", "/v1/me/plans/${sent.id}") }
        }
        return false
    }

    /**
     * `GET /v1/me/plans`: the plans of the account come to the shelf, without replacing a plan this phone saved
     * later ([PlanMerge]). Only with the account [p] works for. [adopt]: the queue was written for another account;
     * it is replaced by what the merge asks for. Null when it went through, else the failure.
     */
    private fun pull(ctx: Context, p: Pass, adopt: Boolean): Api.Fail? {
        val account = p.account ?: return left()
        if (!goes(ctx, p)) return left()
        val answer = try {
            Api.call(ctx, "GET", "/v1/me/plans")
        } catch (f: Api.Fail) {
            return f
        }
        val list = answer.optJSONArray("plans")
        val server = (0 until (list?.length() ?: 0)).mapNotNull { i ->
            val o = list?.optJSONObject(i) ?: return@mapNotNull null
            val plan = o.optJSONObject("plan") ?: return@mapNotNull null
            PlanWire.read(o.optString("id"), plan.toString(), o.optLong("t"))
        }
        val moved = synchronized(gate) {
            // "מחק הכול" or a move while the answer was on its way: these are not the plans of the phone's account
            if (!goes(ctx, p)) return left()
            val shelfChanged = PlannerStore.merge(ctx, server, adopt)
            runCatching { markFile(ctx).writeText(account) }
            shelfChanged
        }
        if (moved) tick.value++
        return null
    }

    // ------------------------------------------------------------------ sharing

    /**
     * "שתף את התוכנית" for the saved plan of the key [id]: the plan goes to the server as it was saved, then the
     * server gives the link of its page (the same link each time while it lives). Blocking.
     */
    fun share(ctx: Context, id: String): ShareEnd {
        val app = ctx.applicationContext
        if (!PlanWire.validId(id)) return ShareEnd.Failed("")
        val at = epoch
        return try {
            synchronized(runLock) {
                // "מחק הכול" came while this waited for its turn: the plan is gone
                if (epoch != at) return@synchronized ShareEnd.Failed("")
                tapped(app, at)
                val first = Api.account(app)
                val p = Pass(first, at)
                val todo = step(app, PassBy.TAP, first)
                val fail = when (todo) {
                    // a queue written for another account: the plans of this one first, as in any pass
                    PassStep.ADOPT -> pull(app, p, adopt = true) ?: flush(app, p)
                    PassStep.SEND -> flush(app, p)
                    // nothing waits (the link is asked below), or the account moved away
                    PassStep.NOTHING -> if (Api.parked(app)) Api.Fail(401, Api.MOVED) else null
                }
                val made = p.account
                if (first == null && made != null && goes(app, p)) synchronized(queueLock) { own(app, made) }
                // the plans of the account could not be read: the old queue waits, and nothing is added to it
                if (waits(app, id) || (fail != null && todo == PassStep.ADOPT)) return@synchronized end(fail)
                try {
                    link(app, id, p)
                } catch (f: Api.Fail) {
                    if (f.status != 404 || f.code != "no_plan") return@synchronized end(f)
                    // the server does not have the plan (it was sent to an account that is gone): sent again, once
                    if (!landed(app, p, null)) return@synchronized end(left())
                    note(app, put = listOf(id), delete = emptyList())
                    val again = flush(app, p)
                    if (waits(app, id)) end(again) else link(app, id, p)
                }
            }
        } catch (f: Api.Fail) {
            end(f)
        } catch (e: Exception) {
            Log.w("SkiIn", "plan share: ${e.javaClass.simpleName}")
            ShareEnd.Failed("")
        }.also {
            // the plan stays saved on the phone; what did not reach the server goes when reception returns
            if (any(app)) runCatching { WorkPlan.queue(app) }
        }
    }

    private fun link(ctx: Context, id: String, p: Pass): ShareEnd {
        if (!goes(ctx, p)) throw left()
        val path = Api.call(ctx, "POST", "/v1/me/plans/$id/share").optString("path")
        // a link of another account than the pass's own is not this plan's link
        if (!landed(ctx, p, null)) throw left()
        if (!path.startsWith("/p/")) return ShareEnd.Failed("")
        return ShareEnd.Link(Api.base(ctx) + path)
    }

    private fun end(f: Api.Fail?): ShareEnd = if (f != null && f.status == 0) ShareEnd.Offline else ShareEnd.Failed(f?.he ?: "")

    /** Not in the spec: the most calls of one pass, so a queue that cannot be written can never loop. */
    private const val MAX_PASS = 64
}
