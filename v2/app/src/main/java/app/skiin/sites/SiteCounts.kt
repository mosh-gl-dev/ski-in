package app.skiin.sites

import android.content.Context
import android.util.Log
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import app.skiin.core.sites.SiteListRules
import app.skiin.net.Api
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.util.concurrent.ConcurrentHashMap

/**
 * "גולשי סקי-אין באתר עכשיו" (spec 07, spec 10): the counters of the server, `GET /v1/counts?country=AT` for the
 * list and `GET /v1/counts?site=<id>` for one site's page. Asked without an account and without any id (spec 12):
 * only the country code or the site id leaves the phone, never the search text. Kept in memory only, for
 * [SiteListRules.COUNT_FRESH_MS]: never written to the phone, gone with the process.
 */
object SiteCounts {
    /** The answer of one ask. [counts] is null when it failed; [offline] says the server could not be reached. */
    class Now(val counts: Map<String, Int>?, val atMs: Long, val offline: Boolean) {
        /** The count to show for site [id] at [nowMs], or 0 for none (no answer, too old, 0). */
        fun of(id: String, nowMs: Long): Int = shown(counts?.get(id), atMs, nowMs)

        companion object {
            /** Nothing asked yet: no badge and no "אין קליטה" line ("הרשימה מוצגת מיד בלי תגים"). */
            val WAITING = Now(null, 0L, offline = false)
        }
    }

    private val memory = ConcurrentHashMap<String, Now>()

    /**
     * "מונה 0 או מונה שגילו מעל 5 דקות: התג לא מוצג. לא מוצג '0 גולשים'": the number to show, 0 for no badge.
     * A clock that went back counts as fresh rather than hiding a count it just got.
     */
    fun shown(count: Int?, atMs: Long, nowMs: Long): Int =
        if (count == null || count < 1 || atMs <= 0L || nowMs - atMs > SiteListRules.COUNT_FRESH_MS) 0 else count

    /** The counts of every site of country [cc] ("AT"). */
    fun country(context: Context, cc: String): Now = ask(context, countryKey(cc), "/v1/counts?country=$cc")

    /** The count of the one site [id]. */
    fun site(context: Context, id: String): Now = ask(context, siteKey(id), "/v1/counts?site=$id")

    /** The last answer still fresh, for a screen that opens again within the minutes the spec keeps it. */
    fun remembered(key: String, nowMs: Long): Now? = memory[key]?.takeIf { nowMs - it.atMs <= SiteListRules.COUNT_FRESH_MS }

    private fun ask(context: Context, key: String, path: String): Now {
        val now = System.currentTimeMillis()
        // no server set (a build that has none yet): no counters, and no "אין קליטה" line that would not be true
        if (Api.base(context).isEmpty()) return Now.WAITING
        return try {
            val j = Api.anonymous(context, "GET", path).optJSONObject("counts") ?: JSONObject()
            val out = HashMap<String, Int>()
            for (k in j.keys()) out[k] = j.optInt(k)
            Now(out, now, offline = false).also { memory[key] = it }
        } catch (f: Api.Fail) {
            // a failed ask keeps the last good answer while it is fresh: its badges stay until they are 5 minutes old
            val last = remembered(key, now)
            Now(last?.counts, last?.atMs ?: 0L, offline = f.status == 0)
        } catch (e: Exception) {
            Log.w("SkiIn", "counts: ${e.javaClass.simpleName}")
            Now(null, 0L, offline = false)
        }
    }

    /** The key under which [country] and [site] keep their answers. */
    fun countryKey(cc: String) = "c:$cc"
    fun siteKey(id: String) = "s:$id"
}

/**
 * The counts of [key] while the screen is on top and the app is in front, asked again every
 * [SiteListRules.COUNT_REFRESH_MS] ("מתרעננים כל 60 שניות כשהמסך פתוח"). A fresh answer in memory shows at once.
 */
@Composable
fun rememberCounts(key: String, ask: (Context) -> SiteCounts.Now): SiteCounts.Now {
    val context = LocalContext.current
    val owner = LocalLifecycleOwner.current
    var now by remember(key) { mutableStateOf(SiteCounts.remembered(key, System.currentTimeMillis()) ?: SiteCounts.Now.WAITING) }
    LaunchedEffect(key, owner) {
        owner.lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            while (true) {
                now = withContext(Dispatchers.IO) { ask(context.applicationContext) }
                delay(SiteListRules.COUNT_REFRESH_MS)
            }
        }
    }
    return now
}
