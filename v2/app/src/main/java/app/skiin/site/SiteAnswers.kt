package app.skiin.site

import android.content.Context
import android.util.Log
import app.skiin.core.token.TokenUse
import app.skiin.net.Api
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.TimeUnit

/**
 * Answers to the server's questions on their way out (spec 11, "שאלה מהשרת"; rule 9): `POST /v1/answers` without
 * the account and without any id of the phone, only {question, answer, weight} and the anonymous daily token. Without signal an answer waits, tried
 * again after 30 s, then twice as long each time up to 15 minutes, and is dropped without a word once its question
 * closed (rule 9's exception). Kept in the app's private settings, so a restart of the app does not lose it.
 */
object SiteAnswers {
    private const val SP = "skiin.site.answers"
    private val pool = Executors.newSingleThreadScheduledExecutor { r -> Thread(r, "skiin-answers").apply { isDaemon = true } }
    private var retry: ScheduledFuture<*>? = null
    private var wait = SiteRules.ANSWER_RETRY_FIRST_MS

    /** The server's refusals of the daily token that a new token cures (v2/server/README.md). */
    private val TOKEN_WAIT = setOf("no_token", "bad_token", "token_expired")

    /** What goes to the server: nothing else (rule 18: no position, run, account or device id); the daily token
     * goes in a header (net/DayTokens.kt). */
    fun body(question: String, answer: String, weight: Int): JSONObject =
        JSONObject().put("question", question).put("answer", answer).put("weight", weight)

    fun add(ctx: Context, question: String, answer: String, weight: Int, closes: Long) {
        val app = ctx.applicationContext
        pool.execute {
            val list = load(app).filter { it.optString("question") != question }.toMutableList()
            list.add(body(question, answer, weight).put("closes", closes))
            save(app, list)
            wait = SiteRules.ANSWER_RETRY_FIRST_MS
            send(app)
        }
    }

    /** Tries what waits now (the line came back). */
    fun resend(ctx: Context) {
        val app = ctx.applicationContext
        pool.execute { send(app) }
    }

    private fun load(ctx: Context): List<JSONObject> {
        val text = ctx.getSharedPreferences(SP, Context.MODE_PRIVATE).getString("q", null) ?: return emptyList()
        return try {
            val a = JSONArray(text)
            (0 until a.length()).map { a.getJSONObject(it) }
        } catch (_: Exception) {
            emptyList()
        }
    }

    private fun save(ctx: Context, list: List<JSONObject>) {
        ctx.getSharedPreferences(SP, Context.MODE_PRIVATE).edit().putString("q", JSONArray(list).toString()).apply()
    }

    private fun send(ctx: Context) {
        val now = System.currentTimeMillis()
        val left = ArrayList<JSONObject>()
        var offline = false
        for (a in load(ctx)) {
            if (a.optLong("closes") <= now) continue                  // closed meanwhile: dropped, no message
            if (offline) { left.add(a); continue }
            try {
                Api.anonymous(ctx, "POST", "/v1/answers", body(a.getString("question"), a.getString("answer"), a.getInt("weight")),
                    TokenUse.ANSWER)
            } catch (f: Api.Fail) {
                when {
                    f.status == 0 || f.status >= 500 -> { offline = true; left.add(a) }
                    // no daily token yet, or one the server did not take: a new one is on its way, the answer waits
                    f.status == 403 && f.code in TOKEN_WAIT -> { offline = true; left.add(a) }
                    // 409 closed, 400 bad_answer: the server will never take it
                    else -> Log.w("SkiIn", "answer: ${f.status} ${f.code}")
                }
            } catch (_: Exception) {
                offline = true
                left.add(a)
            }
        }
        save(ctx, left)
        retry?.cancel(false)
        retry = null
        if (left.isEmpty()) {
            wait = SiteRules.ANSWER_RETRY_FIRST_MS
            return
        }
        retry = pool.schedule({ send(ctx) }, wait, TimeUnit.MILLISECONDS)
        wait = (wait * 2).coerceAtMost(SiteRules.ANSWER_RETRY_MAX_MS)
    }
}
