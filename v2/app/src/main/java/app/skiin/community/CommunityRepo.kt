package app.skiin.community

import android.content.Context
import android.util.Log
import app.skiin.core.planner.CommunityItem
import app.skiin.core.planner.CommunityJson
import app.skiin.core.planner.CommunityPage
import app.skiin.core.planner.PlannerRules
import app.skiin.core.planner.SitePhoto
import app.skiin.net.Api
import java.io.File

/** Why the server's answer is not the one shown: no signal, or the server failed ("לא הצלחנו לטעון"). */
enum class LoadProblem { OFFLINE, ERROR }

/**
 * What skiers added to a site, for its page and the planner. [page] is null while it loads and when there is neither
 * an answer nor a copy. [copyAgeMs] is set when [page] is the copy kept on the phone (with [problem] saying why).
 */
class CommunityState(val page: CommunityPage?, val loading: Boolean, val problem: LoadProblem?, val copyAgeMs: Long?) {
    companion object {
        val LOADING = CommunityState(null, loading = true, problem = null, copyAgeMs = null)
    }
}

/**
 * The site's approved items from our server (`GET /v1/sites/<site>/items`, anonymous: only the site id leaves the
 * phone), and my own items still "בבדיקה" (`GET /v1/me/items`, with the account, asked only when the phone already
 * has one and has sent an item: looking at a page never makes an account). Items waiting in the send queue are mine and pending
 * too.
 *
 * The last answer of each site is kept as the server's body in `community/<site>.items` under a first line with the
 * time it came (spec 07: "העותק האחרון של תוכן הקהילה לכל אתר שנפתח"), and is dropped 30 days after the page was last
 * opened. The body is the HTTP answer as it came; no other JSON is written.
 */
object CommunityRepo {
    private fun dir(ctx: Context) = File(ctx.applicationContext.filesDir, "community").also { it.mkdirs() }
    private fun file(ctx: Context, site: String) = File(dir(ctx), "$site.items")

    /** The copy kept and its time, or null. Blocking. */
    fun kept(ctx: Context, site: String): Pair<CommunityPage, Long>? = runCatching {
        val f = file(ctx, site).takeIf { it.isFile } ?: return null
        val text = f.readText()
        val at = text.substringBefore('\n').toLong()
        CommunityJson.page(text.substringAfter('\n')) to at
    }.getOrNull()

    /**
     * Asks the server, falling back on the copy. My pending items (server and queue) are laid on top of their parts.
     * Blocking: call off the main thread.
     */
    fun load(ctx: Context, site: String, nowMs: Long = System.currentTimeMillis()): CommunityState {
        sweep(ctx, nowMs)
        val copy = kept(ctx, site)
        file(ctx, site).takeIf { it.isFile }?.setLastModified(nowMs)      // "נשמר 30 יום מהפתיחה האחרונה"
        if (Api.base(ctx).isEmpty()) return copy?.let { state(ctx, site, it.first, LoadProblem.OFFLINE, nowMs - it.second, emptyList()) }
            ?: CommunityState(null, false, LoadProblem.OFFLINE, null)
        val fresh = try {
            val body = Api.anonymous(ctx, "GET", "/v1/sites/$site/items").toString()
            runCatching { file(ctx, site).writeText("$nowMs\n$body") }
            CommunityJson.page(body)
        } catch (f: Api.Fail) {
            val problem = if (f.status == 0) LoadProblem.OFFLINE else LoadProblem.ERROR
            return copy?.let { state(ctx, site, it.first, problem, nowMs - it.second, emptyList()) }
                ?: CommunityState(null, false, problem, null)
        } catch (e: Exception) {
            Log.w("SkiIn", "community: ${e.javaClass.simpleName}")
            return copy?.let { state(ctx, site, it.first, LoadProblem.ERROR, nowMs - it.second, emptyList()) }
                ?: CommunityState(null, false, LoadProblem.ERROR, null)
        }
        val mine = minePending(ctx, site)
        return state(ctx, site, fresh, null, null, mine.first, mine.second)
    }

    private fun state(
        ctx: Context, site: String, page: CommunityPage, problem: LoadProblem?, age: Long?, server: List<CommunityItem>,
        photos: List<SitePhoto> = emptyList(),
    ) = CommunityState(page.withMine(server + ItemQueue.pending(ctx, site), photos), false, problem, age)

    /**
     * My items of [site] still in review on the server; none when the phone has no account or never sent an item, or
     * no answer. All my items are asked and filtered here, so the account call does not name the page opened.
     */
    private fun minePending(ctx: Context, site: String): Pair<List<CommunityItem>, List<SitePhoto>> {
        if (Api.account(ctx) == null || !ItemQueue.everSent(ctx)) return emptyList<CommunityItem>() to emptyList<SitePhoto>()
        return try {
            val text = Api.call(ctx, "GET", "/v1/me/items").toString()
            CommunityJson.minePending(text, site) to CommunityJson.minePendingPhotos(text, site)
        } catch (e: Exception) {
            emptyList<CommunityItem>() to emptyList<SitePhoto>()
        }
    }

    /** Copies of pages not opened for 30 days go. */
    private fun sweep(ctx: Context, nowMs: Long) {
        dir(ctx).listFiles { f -> f.name.endsWith(".items") }.orEmpty()
            .filter { nowMs - it.lastModified() > PlannerRules.COMMUNITY_KEEP_MS }
            .forEach { it.delete() }
    }
}
