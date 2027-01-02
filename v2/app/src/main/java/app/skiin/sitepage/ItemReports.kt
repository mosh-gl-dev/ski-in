package app.skiin.sitepage

import android.content.Context
import android.util.Log
import app.skiin.net.Api
import org.json.JSONObject

/** How "דווח על פריט שגוי" ended. */
enum class ReportResult { DONE, AGAIN, OFFLINE, FAILED }

/**
 * The report of a wrong item of a site's page (spec 07, open question: "דרך לדווח על פריט שגוי או לא מעודכן").
 *
 * `POST /v1/sites/<site>/items/<item>/report` with the account and the body `{"reason": "wrong" | "old" | "closed" |
 * "offensive"}`; the answer is `{"ok": true}`, and `{"ok": true, "again": true}` when this account already reported
 * the item. Only the item and the reason leave the phone: no position and no text. The item stays on the page until
 * the admin decides.
 */
object ItemReports {
    /** The items reported from this phone since the app started: a second report of the same one is not sent. */
    private val sent = HashSet<String>()

    fun path(site: String, item: String): String = "/v1/sites/$site/items/$item/report"

    fun body(reason: ReportReason): JSONObject = JSONObject().put("reason", reason.key)

    /** Was [item] reported from this phone since the app started. */
    fun reported(item: String): Boolean = synchronized(sent) { item in sent }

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
        if (reported(item)) return ReportResult.AGAIN
        if (Api.base(ctx).isEmpty()) return ReportResult.OFFLINE
        val r = try {
            result(Api.call(ctx, "POST", path(site, item), body(reason)))
        } catch (f: Api.Fail) {
            result(f.status)
        } catch (e: Exception) {
            Log.w("SkiIn", "report: ${e.javaClass.simpleName}")
            ReportResult.FAILED
        }
        if (r == ReportResult.DONE || r == ReportResult.AGAIN) synchronized(sent) { sent.add(item) }
        return r
    }
}
