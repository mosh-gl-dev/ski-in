package app.skiin.community

import android.content.Context
import android.util.Log
import app.skiin.map.edit.EditPending
import app.skiin.net.Api
import java.io.File

/**
 * My map proposals as "התרומות שלי" shows them. [copyAgeMs] is set when [list] is the copy kept on the phone because
 * the server did not answer, with [problem] saying why; both are null for a fresh list and when there is nothing.
 */
class MyProposalsState(val list: List<MyProposal>, val problem: LoadProblem?, val copyAgeMs: Long?) {
    companion object {
        val NONE = MyProposalsState(emptyList(), null, null)
    }
}

/**
 * My own map proposals and what became of them (`GET /v1/me/proposals`, with the account alone, as `GET
 * /v1/me/items`). Two things read it: "התרומות שלי" lists them, and the dashed "ממתין לאישור" marks of my map leave
 * when their proposal is decided (spec 11: "והסימון המקווקו נעלם").
 *
 * The server is asked when a site map or "התרומות שלי" opens, at most once in 10 minutes in one run of the app
 * ([MyProposalsRules.due]), and only when the phone already has an account. The last answer is kept as the server's
 * body in `community/mine.proposals` under a first line with the time it came; the folder goes with the account
 * (account/AccountWipe.kt), and the name does not end in ".items", so the sweep of the site pages' copies leaves it.
 */
object MyProposalsRepo {
    private const val PATH = "/v1/me/proposals"
    private val lock = Any()

    // the memory of this run of the app, of one account: when the server was asked, when it answered, what was known
    private var owner: String? = null
    private var triedMs = 0L
    private var okMs = 0L
    private var triedSeen: Set<String> = emptySet()
    private var okSeen: Set<String> = emptySet()

    private fun file(ctx: Context) = File(File(ctx.applicationContext.filesDir, "community").also { it.mkdirs() }, "mine.proposals")

    /** The copy kept and its time, or null. Blocking. */
    fun kept(ctx: Context): Pair<List<MyProposal>, Long>? = runCatching {
        val f = file(ctx).takeIf { it.isFile } ?: return null
        val text = f.readText()
        val at = text.substringBefore('\n').toLong()
        MyProposalsJson.proposals(text.substringAfter('\n')) to at
    }.getOrNull()

    /** What can be shown at once, before the server answers: the copy kept, or nothing yet. Blocking. */
    fun start(ctx: Context): MyProposalsState {
        if (Api.account(ctx) == null) return MyProposalsState.NONE
        return MyProposalsState(kept(ctx)?.first ?: return MyProposalsState.NONE, null, null)
    }

    /**
     * For "התרומות שלי": the server's list, or the copy kept with its age when the server does not answer. Without a
     * copy a failure shows nothing and says nothing (the items of the screen have their own message). Within 10
     * minutes of an answer the copy is the list. Blocking: call off the main thread.
     */
    fun load(ctx: Context, nowMs: Long = System.currentTimeMillis()): MyProposalsState = synchronized(lock) {
        // no account: nothing of mine is on the server, and asking would make an account
        val account = Api.account(ctx) ?: return MyProposalsState.NONE
        own(account)
        val copy = kept(ctx)
        val waiting = waiting(ctx)
        if (copy != null && okMs >= triedMs && !MyProposalsRules.due(okMs, nowMs, okSeen, waiting)) {
            return MyProposalsState(copy.first, null, null)
        }
        fun fallback(problem: LoadProblem): MyProposalsState =
            if (copy != null) MyProposalsState(copy.first, problem, nowMs - copy.second) else MyProposalsState.NONE
        if (Api.base(ctx).isEmpty()) return fallback(LoadProblem.OFFLINE)
        try {
            MyProposalsState(fetch(ctx, nowMs, waiting), null, null)
        } catch (f: Api.Fail) {
            fallback(if (f.status == 0) LoadProblem.OFFLINE else LoadProblem.ERROR)
        } catch (e: Exception) {
            Log.w("SkiIn", "my proposals: ${e.javaClass.simpleName}")
            fallback(LoadProblem.ERROR)
        }
    }

    /**
     * For an opening site map: asks the server when it is time, so the marks of decided proposals leave the map.
     * Says nothing on any failure (no reception, no account, an older server). Blocking: call off the main thread.
     */
    fun refresh(ctx: Context, nowMs: Long = System.currentTimeMillis()) {
        try {
            synchronized(lock) {
                val account = Api.account(ctx) ?: return
                own(account)
                if (Api.base(ctx).isEmpty()) return
                val waiting = waiting(ctx)
                if (!MyProposalsRules.due(triedMs, nowMs, triedSeen, waiting)) return
                fetch(ctx, nowMs, waiting)
            }
        } catch (_: Exception) {
            // quiet: the marks stay until the next time
        }
    }

    /** The memory of the run belongs to one account: another one starts from nothing. */
    private fun own(account: String) {
        if (owner == account) return
        owner = account
        triedMs = 0L
        okMs = 0L
        triedSeen = emptySet()
        okSeen = emptySet()
    }

    private fun waiting(ctx: Context): Set<String> = runCatching { EditPending.waiting(ctx) }.getOrDefault(emptySet())

    /** One question to the server: the answer is kept, and the marks of its decided proposals go. Throws as [Api.call]. */
    private fun fetch(ctx: Context, nowMs: Long, waiting: Set<String>): List<MyProposal> {
        triedMs = nowMs
        triedSeen = triedSeen + waiting
        val body = Api.call(ctx, "GET", PATH).toString()
        val list = MyProposalsJson.proposals(body)
        runCatching { file(ctx).writeText("$nowMs\n$body") }
        okMs = nowMs
        okSeen = waiting + list.map { it.id }
        triedSeen = okSeen
        MyProposalsRules.settle(list, drop = { site, proposal -> EditPending.decided(ctx, site, proposal) })
        return list
    }
}
