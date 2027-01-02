package app.skiin.community

import android.content.Context
import android.util.Log
import app.skiin.net.Api
import java.io.File

/**
 * What "התרומות שלי" shows. [items] is null only while the first answer comes and no copy is kept. [copyAgeMs] is set
 * when the server's part of [items] is the copy kept on the phone, with [problem] saying why.
 */
class MyItemsState(val items: List<MyItem>?, val loading: Boolean, val problem: LoadProblem?, val copyAgeMs: Long?) {
    companion object {
        val LOADING = MyItemsState(null, loading = true, problem = null, copyAgeMs = null)
    }
}

/** How taking an item back ended. */
enum class WithdrawResult { DONE, OFFLINE, FAILED }

/**
 * My own items for "התרומות שלי" (spec 08): the server's list (`GET /v1/me/items`, with the account: "נשלח לשרת:
 * מזהה החשבון בלבד") and what still waits in the phone's send queue.
 *
 * The server is asked only when the phone already has an account: opening the screen never makes one, since a phone
 * without an account has nothing on the server to list. The last answer is kept as the server's body in
 * `community/mine.list` under a first line with the time it came ("בטלפון: העותק האחרון של הרשימה"); the folder goes
 * with the account (account/AccountWipe.kt). The name does not end in ".items", so the sweep of the site pages'
 * copies (CommunityRepo) leaves it alone.
 */
object MyItemsRepo {
    private fun file(ctx: Context) = File(File(ctx.applicationContext.filesDir, "community"), "mine.list")

    /** The copy kept and its time, or null. Blocking. */
    fun kept(ctx: Context): Pair<List<MyItem>, Long>? = runCatching {
        // the copy names its account: after a move to another phone or a new account the old list is nobody's
        val account = Api.account(ctx) ?: return null
        val f = file(ctx).takeIf { it.isFile } ?: return null
        val (at, body) = MyProposalsCopy.read(f.readText(), account) ?: return null
        MyItemsJson.items(body) to at
    }.getOrNull()

    /** What can be shown at once, before the server answers: the copy kept with the queue, or nothing yet. Blocking. */
    fun start(ctx: Context): MyItemsState {
        if (Api.account(ctx) == null) return MyItemsState.LOADING
        val copy = kept(ctx) ?: return MyItemsState.LOADING
        return MyItemsState(MyItemsRules.list(copy.first, ItemQueue.waiting(ctx)), loading = true, problem = null, copyAgeMs = null)
    }

    /** Asks the server, falling back on the copy. Blocking: call off the main thread. */
    fun load(ctx: Context, nowMs: Long = System.currentTimeMillis()): MyItemsState {
        val queued = ItemQueue.waiting(ctx)
        // no account: nothing of mine is on the server, and asking would make an account
        if (Api.account(ctx) == null) return MyItemsState(queued, false, null, null)
        val copy = kept(ctx)
        fun fallback(problem: LoadProblem): MyItemsState =
            if (copy != null) MyItemsState(MyItemsRules.list(copy.first, queued), false, problem, nowMs - copy.second)
            else MyItemsState(queued, false, problem, null)
        if (Api.base(ctx).isEmpty()) return fallback(LoadProblem.OFFLINE)
        val account = Api.account(ctx)
        return try {
            val body = Api.call(ctx, "GET", "/v1/me/items").toString()
            val items = MyItemsJson.items(body)
            // not when the account changed or went while the call was on its way ("מחק הכול", a move)
            if (account != null && Api.account(ctx) == account) runCatching {
                file(ctx).apply { parentFile?.mkdirs() }.writeText(MyProposalsCopy.write(nowMs, account, body))
            }
            MyItemsState(MyItemsRules.list(items, queued), false, null, null)
        } catch (f: Api.Fail) {
            fallback(if (f.status == 0) LoadProblem.OFFLINE else LoadProblem.ERROR)
        } catch (e: Exception) {
            Log.w("SkiIn", "my items: ${e.javaClass.simpleName}")
            fallback(LoadProblem.ERROR)
        }
    }

    /**
     * Takes [item] back: an item of the queue is deleted from the phone and never sent; an item in review is deleted
     * on the server (`DELETE /v1/me/items/<id>`: its content goes at once). Blocking.
     */
    fun withdraw(ctx: Context, item: MyItem): WithdrawResult {
        if (!MyItemsRules.canWithdraw(item)) return WithdrawResult.FAILED
        if (item.state == MyItemState.QUEUED) {
            return if (ItemQueue.remove(ctx, item.id.removePrefix(MyItemsRules.QUEUE_ID))) WithdrawResult.DONE else WithdrawResult.FAILED
        }
        if (Api.account(ctx) == null) return WithdrawResult.FAILED
        return try {
            Api.call(ctx, "DELETE", "/v1/me/items/${item.id}")
            WithdrawResult.DONE
        } catch (f: Api.Fail) {
            if (f.status == 0) WithdrawResult.OFFLINE else WithdrawResult.FAILED
        } catch (e: Exception) {
            Log.w("SkiIn", "withdraw: ${e.javaClass.simpleName}")
            WithdrawResult.FAILED
        }
    }
}
