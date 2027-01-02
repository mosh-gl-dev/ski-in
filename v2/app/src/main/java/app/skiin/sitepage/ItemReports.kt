package app.skiin.sitepage

import android.content.Context
import android.util.Log
import app.skiin.net.Api
import org.json.JSONObject

/**
 * How "דווח על פריט שגוי" ended. [NO_ACCOUNT]: the phone has no account and a report does not make one, nothing was
 * sent. [BUSY]: a report of the same item is on its way, this one was dropped without a word.
 */
enum class ReportResult { DONE, AGAIN, OFFLINE, FAILED, NO_ACCOUNT, BUSY }

/**
 * Which items were reported from this phone since the app started, and which reports are on their way: a second
 * report of the same item is not sent, also while the first one still waits for its answer. Plain sets, apart from
 * the phone, for the tests.
 */
class ReportGuard {
    private val sent = HashSet<String>()
    private val sending = HashSet<String>()

    @Synchronized
    fun reported(item: String): Boolean = item in sent

    /**
     * Before the call: null when the report of [item] may go now (it is marked as on its way until [end]); else what
     * to answer without sending: [ReportResult.AGAIN] for an item already reported, [ReportResult.BUSY] for one
     * whose report is on its way.
     */
    @Synchronized
    fun begin(item: String): ReportResult? = when {
        item in sent -> ReportResult.AGAIN
        !sending.add(item) -> ReportResult.BUSY
        else -> null
    }

    /** After the call that [begin] let through: an answered report is remembered, a failed one may be tried again. */
    @Synchronized
    fun end(item: String, result: ReportResult) {
        sending.remove(item)
        if (result == ReportResult.DONE || result == ReportResult.AGAIN) sent.add(item)
    }
}

/**
 * The report of a wrong item of a site's page (spec 07, open question: "דרך לדווח על פריט שגוי או לא מעודכן").
 *
 * `POST /v1/sites/<site>/items/<item>/report` with the account and the body `{"reason": "wrong" | "old" | "closed" |
 * "offensive"}`; the answer is `{"ok": true}`, and `{"ok": true, "again": true}` when this account already reported
 * the item. Only the item and the reason leave the phone: no position and no text. The item stays on the page until
 * the admin decides.
 *
 * The switch [SitePageRules.REPORTS_OPEN] closes it whole. A report goes only from a phone that already has an account and never makes one (the site's page is
 * looked at without an account, as in CommunityRepo and MyItemsRepo); without one the person is told why.
 */
object ItemReports {
    /** The items reported from this phone since the app started, and the reports on their way. */
    private val guard = ReportGuard()

    fun path(site: String, item: String): String = "/v1/sites/$site/items/$item/report"

    fun body(reason: ReportReason): JSONObject = JSONObject().put("reason", reason.key)

    /** Was [item] reported from this phone since the app started. */
    fun reported(item: String): Boolean = guard.reported(item)

    /** What the server's answer to a report means. */
    fun result(answer: JSONObject): ReportResult = if (answer.optBoolean("again", false)) ReportResult.AGAIN else ReportResult.DONE

    /** What a failed call means: [status] 0 is no signal, 409 an item already reported by this account. */
    fun result(status: Int): ReportResult = when (status) {
        0 -> ReportResult.OFFLINE
        409 -> ReportResult.AGAIN
        else -> ReportResult.FAILED
    }

    /** Sends the report. Blocking: call off the main thread. */
    fun send(ctx: Context, site: String, item: String, reason: ReportReason): ReportResult {
        if (!SitePageRules.REPORTS_OPEN) return ReportResult.FAILED
        if (Api.base(ctx).isEmpty()) return ReportResult.OFFLINE
        // Api.call would make an account on a phone that has none: a report never does
        if (Api.account(ctx) == null) return ReportResult.NO_ACCOUNT
        guard.begin(item)?.let { return it }
        val r = try {
            result(Api.call(ctx, "POST", path(site, item), body(reason)))
        } catch (f: Api.Fail) {
            result(f.status)
        } catch (e: Exception) {
            Log.w("SkiIn", "report: ${e.javaClass.simpleName}")
            ReportResult.FAILED
        }
        guard.end(item, r)
        return r
    }
}
