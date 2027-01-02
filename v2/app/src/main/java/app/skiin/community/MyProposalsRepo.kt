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
 * body in `community/mine.proposals` under a first line with the time it came and the account it belongs to
 * ([MyProposalsCopy]); the folder goes with the account (account/AccountWipe.kt), and the name does not end in
 * ".items", so the sweep of the site pages' copies leaves it.
 *
 * The copy is of one account: another account on this phone (after "העבר לטלפון הזה", or a new one after the old one
 * moved away or was deleted) never sees it, and an answer that comes back after the phone's account changed or went
 * is dropped, not written.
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

    /** The file of the copy. Reading never makes the folder (it goes with the account); only [keep] does. */
    private fun file(ctx: Context) = File(File(ctx.applicationContext.filesDir, "community"), "mine.proposals")

    /** The copy kept for [account] and its time; null when there is none or it is another account's. Blocking. */
    fun kept(ctx: Context, account: String): Pair<List<MyProposal>, Long>? = runCatching {
        val f = file(ctx).takeIf { it.isFile } ?: return null
        val copy = MyProposalsCopy.read(f.readText(), account) ?: return null
        MyProposalsJson.proposals(copy.second) to copy.first
    }.getOrNull()

    /** [kept], and a copy that is not [account]'s (another account's, or unreadable) leaves the phone. Under [lock]. */
    private fun copyOf(ctx: Context, account: String): Pair<List<MyProposal>, Long>? {
        val copy = kept(ctx, account)
        if (copy == null) runCatching { file(ctx).takeIf { it.isFile }?.delete() }
        return copy
    }

    /**
     * Keeps [body] as [account]'s copy, only while [account] is still the phone's account: an answer that was on its
     * way while the account was deleted or replaced is not written. Says whether it was kept. Under [lock].
     */
    private fun keep(ctx: Context, account: String, nowMs: Long, body: String): Boolean {
        if (!MyProposalsRules.mine(account, Api.account(ctx))) return false
        val f = file(ctx)
        runCatching {
            f.parentFile?.mkdirs()
            f.writeText(MyProposalsCopy.write(nowMs, account, body))
        }
        // the account went between the check and the write: the copy goes after it
        if (!MyProposalsRules.mine(account, Api.account(ctx))) {
            runCatching { f.delete() }
            return false
        }
        return true
    }

    /** What can be shown at once, before the server answers: the copy kept, or nothing yet. Blocking. */
    fun start(ctx: Context): MyProposalsState {
        val account = Api.account(ctx) ?: return MyProposalsState.NONE
        return MyProposalsState(kept(ctx, account)?.first ?: return MyProposalsState.NONE, null, null)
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
        val copy = copyOf(ctx, account)
        val waiting = waiting(ctx)
        if (copy != null && okMs >= triedMs && !MyProposalsRules.due(okMs, nowMs, okSeen, waiting)) {
            return MyProposalsState(copy.first, null, null)
        }
        fun fallback(problem: LoadProblem): MyProposalsState =
            if (copy != null) MyProposalsState(copy.first, problem, nowMs - copy.second) else MyProposalsState.NONE
        if (Api.base(ctx).isEmpty()) return fallback(LoadProblem.OFFLINE)
        try {
            // no list: the account changed while the server was asked, and the answer is not this account's
            MyProposalsState(fetch(ctx, account, nowMs, waiting) ?: return MyProposalsState.NONE, null, null)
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
                fetch(ctx, account, nowMs, waiting)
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

    /**
     * One question to the server for [account]: the answer is kept, and the marks of its decided proposals go.
     * Null when [account] is not the phone's account any more when the answer comes ("מחק הכול" or a move meanwhile):
     * the answer is dropped, nothing is written and no mark is touched. Throws as [Api.call].
     */
    private fun fetch(ctx: Context, account: String, nowMs: Long, waiting: Set<String>): List<MyProposal>? {
        triedMs = nowMs
        triedSeen = triedSeen + waiting
        val body = Api.call(ctx, "GET", PATH).toString()
        if (!keep(ctx, account, nowMs, body)) {
            // the next question of whoever owns the phone now starts from nothing
            owner = null
            return null
        }
        val list = MyProposalsJson.proposals(body)
        okMs = nowMs
        okSeen = waiting + list.map { it.id }
        triedSeen = okSeen
        MyProposalsRules.settle(list, drop = { site, proposal -> EditPending.decided(ctx, site, proposal) })
        return list
    }
}
