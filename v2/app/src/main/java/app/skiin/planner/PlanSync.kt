package app.skiin.planner

import android.content.Context
import android.content.SharedPreferences
import android.util.Log
import app.skiin.Prefs
import app.skiin.core.planner.OpKind
import app.skiin.core.planner.OpStep
import app.skiin.core.planner.PlanOp
import app.skiin.core.planner.PlanOps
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
 * as the first contribution does. Everything else here (the start of the app, the opening of the screen, the
 * background job) sends only with an account that exists, and never on a phone whose account moved away.
 */
object PlanSync {
    private fun dir(ctx: Context) = File(ctx.applicationContext.filesDir, "plans").also { it.mkdirs() }
    private fun queueFile(ctx: Context) = File(dir(ctx), "sync.queue")
    private fun markFile(ctx: Context) = File(dir(ctx), "sync.account")

    /** Guards the queue file; held for a read or a write only, never over a call to the server. */
    private val queueLock = Any()

    /** One pass over the queue at a time. */
    private val runLock = Any()
    private val bg = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val tick = MutableStateFlow(0)

    /** Changes when plans of the server were put on the shelf: the open screen reads the shelf again. */
    val changed: StateFlow<Int> = tick

    /** Kept in a field: the system holds such listeners weakly. */
    private var listener: SharedPreferences.OnSharedPreferenceChangeListener? = null

    // ------------------------------------------------------------------ the queue

    private fun read(ctx: Context): List<PlanOp> =
        runCatching { queueFile(ctx).takeIf { it.isFile }?.readText()?.let(PlanOps::parse) }.getOrNull().orEmpty()

    private fun write(ctx: Context, queue: List<PlanOp>) {
        runCatching { if (queue.isEmpty()) queueFile(ctx).delete() else queueFile(ctx).writeText(PlanOps.text(queue)) }
    }

    /** The plans of the keys [put] were saved and those of [delete] left the shelf: the server is told later. */
    fun note(ctx: Context, put: List<String>, delete: List<String>) = synchronized(queueLock) {
        val before = read(ctx)
        var queue = before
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

    /** May a call go without an act of the person: the first run is over, the account exists and did not move away. */
    private fun may(ctx: Context): Boolean = Prefs(ctx).onboardDone && Api.account(ctx) != null && !Api.parked(ctx)

    /**
     * Once, at the start of the process: what waits goes now, and again whenever the phone gets an account (made,
     * or moved to this phone), whose plans then come to the shelf.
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

    /** What waits goes now, when the phone has an account; returns at once. Also for the opening of the planner. */
    fun resend(ctx: Context) {
        val app = ctx.applicationContext
        bg.launch { quiet(app) }
    }

    /**
     * The user tapped "שמור תוכנית": the plan goes now, and waits in the queue when there is no reception. Returns
     * at once; it goes on when the screen is left.
     */
    fun saved(ctx: Context) {
        val app = ctx.applicationContext
        bg.launch {
            run(app, mayMake = true)
            // with the app closed the queue job sends it (work/QueueWorker, once it looks at this queue too)
            if (any(app)) runCatching { WorkPlan.queue(app) }
        }
    }

    /**
     * For a background job: sends what waits and brings the account's plans when they were not brought yet. Never
     * makes an account. Blocking. True when nothing waits any more.
     */
    fun quiet(ctx: Context): Boolean {
        val app = ctx.applicationContext
        if (may(app)) run(app, mayMake = false)
        return !any(app)
    }

    private fun run(app: Context, mayMake: Boolean) {
        try {
            synchronized(runLock) {
                flush(app, mayMake)
                val account = Api.account(app)
                if (account != null && may(app) && runCatching { markFile(app).readText() }.getOrNull() != account) {
                    if (pull(app) == null) flush(app, mayMake = false)
                }
            }
        } catch (t: Throwable) {
            Log.w("SkiIn", "plan sync: ${t.javaClass.simpleName}")
        }
    }

    // ------------------------------------------------------------------ sending

    /**
     * Sends the queue, the deletions first, until it is empty or a call fails in a way that a later try may mend;
     * that failure is returned, null when the queue went through. Without [mayMake] nothing is sent when the phone
     * has no account.
     */
    private fun flush(ctx: Context, mayMake: Boolean): Api.Fail? {
        var pulled = false
        repeat(MAX_PASS) {
            val op = synchronized(queueLock) { PlanOps.order(read(ctx)).firstOrNull() } ?: return null
            if (!mayMake && !may(ctx)) return Api.Fail(401, "no_account")
            try {
                when (op.kind) {
                    OpKind.DELETE -> Api.call(ctx, "DELETE", "/v1/me/plans/${op.id}")
                    // a plan that left the phone meanwhile has a deletion of its own in the queue, or was wiped
                    OpKind.PUT -> PlannerStore.byKey(ctx, op.id)?.let { p ->
                        val body = runCatching { JSONObject(p.body) }.getOrNull() ?: JSONObject(PlanWire.bare(p))
                        Api.call(ctx, "PUT", "/v1/me/plans/${op.id}", body)
                    }
                }
                done(ctx, op)
            } catch (f: Api.Fail) {
                when (PlanOps.after(f.status, f.code)) {
                    OpStep.STOP -> return f
                    OpStep.DROP -> {
                        Log.w("SkiIn", "plan refused: ${f.code}")
                        done(ctx, op)
                    }
                    // the server holds plans this phone does not know: they come to the shelf, the 10 saved last
                    // stay, and the rest is deleted there before this plan is tried once more
                    OpStep.FULL -> {
                        if (pulled) return f
                        pulled = true
                        pull(ctx)?.let { return it }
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
     * `GET /v1/me/plans`: the plans of the account come to the shelf, without replacing a plan this phone saved
     * later ([PlanMerge]). Only with an account that exists. Null when it went through, else the failure.
     */
    private fun pull(ctx: Context): Api.Fail? {
        val account = Api.account(ctx) ?: return Api.Fail(401, "no_account")
        val answer = try {
            Api.call(ctx, "GET", "/v1/me/plans")
        } catch (f: Api.Fail) {
            return f
        }
        // "מחק הכול" or a move while the answer was on its way: these are not the plans of the phone's account
        if (Api.account(ctx) != account) return Api.Fail(401, "no_account")
        val list = answer.optJSONArray("plans")
        val server = (0 until (list?.length() ?: 0)).mapNotNull { i ->
            val o = list?.optJSONObject(i) ?: return@mapNotNull null
            val plan = o.optJSONObject("plan") ?: return@mapNotNull null
            PlanWire.read(o.optString("id"), plan.toString(), o.optLong("t"))
        }
        if (PlannerStore.merge(ctx, server)) tick.value++
        runCatching { markFile(ctx).writeText(account) }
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
        return try {
            synchronized(runLock) {
                val fail = flush(app, mayMake = true)
                if (waits(app, id)) return@synchronized end(fail)
                try {
                    link(app, id)
                } catch (f: Api.Fail) {
                    if (f.status != 404 || f.code != "no_plan") return@synchronized end(f)
                    // the server does not have the plan (it was sent to an account that is gone): sent again, once
                    note(app, put = listOf(id), delete = emptyList())
                    val again = flush(app, mayMake = true)
                    if (waits(app, id)) end(again) else link(app, id)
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

    private fun link(ctx: Context, id: String): ShareEnd {
        val path = Api.call(ctx, "POST", "/v1/me/plans/$id/share").optString("path")
        if (!path.startsWith("/p/")) return ShareEnd.Failed("")
        return ShareEnd.Link(Api.base(ctx) + path)
    }

    private fun end(f: Api.Fail?): ShareEnd = if (f != null && f.status == 0) ShareEnd.Offline else ShareEnd.Failed(f?.he ?: "")

    /** Not in the spec: the most calls of one pass, so a queue that cannot be written can never loop. */
    private const val MAX_PASS = 64
}
