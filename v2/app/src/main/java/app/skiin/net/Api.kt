package app.skiin.net

import android.content.Context
import app.skiin.BuildConfig
import app.skiin.core.handover.LostKeyRules
import app.skiin.core.handover.LostKeyStep
import app.skiin.core.token.TokenRules
import app.skiin.core.token.TokenUse
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedReader
import java.io.IOException
import java.io.InputStreamReader
import java.net.HttpURLConnection
import java.net.URL

/**
 * The Ski-In 2 server (v2/server/README.md, "The contract"). Blocking calls: run them off the main thread.
 *
 * The account is made on the first call that needs it and is kept in the app's private storage, together with the
 * server it belongs to, so pointing the app at another server starts a new account there.
 */
object Api {
    /** A refusal of the server ([status] and its [code]), or [OFFLINE] (status 0) when it did not answer. */
    class Fail(val status: Int, val code: String, val he: String = "") : Exception("$status $code")

    const val OFFLINE = "offline"
    /** The code of the 401 a call gets on a phone whose account moved to another phone (see [parked]). */
    const val MOVED = "moved"
    private const val CONNECT_MS = 10_000
    const val READ_MS = 15_000
    /** For POST /v1/edit: Sonnet or Opus with a validator retry can take this long. */
    const val EDIT_READ_MS = 60_000

    private fun sp(ctx: Context) = ctx.applicationContext.getSharedPreferences("skiin.net", Context.MODE_PRIVATE)

    /** The server address. Debug builds talk to the PC through `adb reverse tcp:8080 tcp:8080` until it is set. */
    fun base(ctx: Context): String =
        sp(ctx).getString("base", null)?.takeIf { it.isNotBlank() } ?: if (BuildConfig.DEBUG) "http://127.0.0.1:8080" else ""

    fun setBase(ctx: Context, url: String) {
        sp(ctx).edit().putString("base", url.trim().trimEnd('/')).apply()
    }

    /** This app's account id on the current server, or null before the first call made one. */
    fun account(ctx: Context): String? = sp(ctx).takeIf { it.getString("for", null) == base(ctx) }?.getString("account", null)

    /**
     * The account of this phone moved to another phone (spec 11: the old phone "אינו מקליט לחשבון… ואינו מגבה"): the
     * phone holds no key, and no call makes a new account by itself; each throws [Fail] 401 [MOVED]. The mark is set
     * with the removal of the key (AccountData.release) and ends only by an act of the person: an account moved to
     * this phone, "התחל חשבון חדש בטלפון הזה", or "מחק הכול". A new install has no mark, so its first call makes
     * the account as before.
     */
    fun parked(ctx: Context): Boolean = !LostKeyRules.mayMake(sp(ctx).getString("parked", null), base(ctx))

    /** One account per phone: two calls that start together (the group, the presence, the walkie) must not both make
     * one, or the later answer replaces the account that the group knows. */
    @Synchronized
    private fun token(ctx: Context): String {
        val p = sp(ctx)
        val b = base(ctx)
        if (p.getString("for", null) == b) p.getString("token", null)?.let { return it }
        if (!LostKeyRules.mayMake(p.getString("parked", null), b)) throw Fail(401, MOVED)
        val r = send(ctx, "POST", "/v1/account", JSONObject().put("lang", "he").put("app", BuildConfig.VERSION_NAME), null)
        p.edit().putString("for", b).putString("account", r.getString("account")).putString("token", r.getString("token")).apply()
        return r.getString("token")
    }

    /** A call with the account. [readMs]: how long to wait for the answer (a map edit by a big model takes longer). */
    fun call(ctx: Context, method: String, path: String, body: JSONObject? = null, readMs: Int = READ_MS): JSONObject {
        val used = token(ctx)
        try {
            return send(ctx, method, path, body, used, readMs)
        } catch (f: Fail) {
            if (f.status != 401 || f.code != "no_account") throw f
            // a key that a move ended is not a forgotten account: the phone must not get a new one by itself
            lostKey(ctx, used, null)
            forget(ctx, used)
            return send(ctx, method, path, body, token(ctx), readMs)
        }
    }

    /**
     * The server does not know the key [used]. It is asked whether a move to another phone ended it
     * (`GET /v1/move/state`, app.skiin.handover): if so the phone has left the account by now and the call fails
     * with 401 [MOVED]. Without an answer nobody can tell, and the call fails ([orElse], or as without signal)
     * rather than make an account beside the one that may have moved. Returns only when the key did not move;
     * with [orElse] it never returns.
     */
    private fun lostKey(ctx: Context, used: String, orElse: Fail?) {
        when (LostKeyRules.step(app.skiin.handover.MovedAway.ended(ctx, base(ctx), used))) {
            LostKeyStep.MOVED -> throw Fail(401, MOVED)
            LostKeyStep.NO_ANSWER -> throw orElse ?: Fail(0, OFFLINE)
            LostKeyStep.NEW_ACCOUNT -> if (orElse != null) throw orElse
        }
    }

    /** [block] with the key [used]; a 401 no_account of it is looked into ([lostKey]) before it goes on to the caller. */
    private inline fun <T> keyed(ctx: Context, used: String, block: () -> T): T {
        try {
            return block()
        } catch (f: Fail) {
            if (f.status == 401 && f.code == "no_account") lostKey(ctx, used, f)
            throw f
        }
    }

    /** The server forgot the account: drop it, unless another call already put a new one in its place. */
    @Synchronized
    private fun forget(ctx: Context, used: String) {
        val p = sp(ctx)
        if (p.getString("token", null) == used) p.edit().remove("for").remove("token").remove("account").apply()
    }

    /**
     * A call without the account and without any id (spec 12: presence, segments, answers). With [use] it carries
     * the anonymous daily token when the phone has one ([DayTokens]); what the server says of the token (a full
     * quota, a token it does not take) is remembered there before the failure goes on to the caller.
     */
    fun anonymous(ctx: Context, method: String, path: String, body: JSONObject? = null, use: TokenUse? = null): JSONObject {
        val day = use?.let { DayTokens.header(ctx, it) }
        try {
            return send(ctx, method, path, body, null, extra = day?.let { mapOf(TokenRules.HEADER to it) } ?: emptyMap())
        } catch (f: Fail) {
            if (day != null && use != null) DayTokens.answered(ctx, day, use, f)
            throw f
        }
    }

    /** Raw bytes up (the walkie-talkie). */
    fun upload(ctx: Context, path: String, bytes: ByteArray, mime: String, headers: Map<String, String>): JSONObject {
        val used = token(ctx)
        val c = open(ctx, "POST", path, used)
        c.setRequestProperty("Content-Type", mime)
        for ((k, v) in headers) c.setRequestProperty(k, v)
        c.doOutput = true
        return keyed(ctx, used) { finish(c) { c.outputStream.use { it.write(bytes) } } }
    }

    /** Raw bytes down, with the answer's headers; null on 204. */
    fun download(ctx: Context, path: String): Pair<ByteArray, Map<String, String>>? {
        val used = token(ctx)
        return keyed(ctx, used) { download(ctx, path, used) }
    }

    private fun download(ctx: Context, path: String, used: String): Pair<ByteArray, Map<String, String>>? {
        val c = open(ctx, "GET", path, used)
        try {
            val code = c.responseCode
            if (code == 204) return null
            if (code !in 200..299) throw fail(c, code)
            val h = c.headerFields.filterKeys { it != null }.mapValues { it.value.firstOrNull() ?: "" }
            return c.inputStream.use { it.readBytes() } to h
        } catch (e: IOException) {
            throw Fail(0, OFFLINE)
        } finally {
            c.disconnect()
        }
    }

    /**
     * The group's event line: [onEvent] gets each event until the server ends the line, the group is gone or the
     * connection drops (then it throws [Fail] with [OFFLINE]). [stop] is asked between events.
     */
    fun stream(
        ctx: Context, path: String, stop: () -> Boolean, opened: (close: () -> Unit) -> Unit = {}, onEvent: (String, JSONObject) -> Unit,
    ) {
        val used = token(ctx)
        keyed(ctx, used) { stream(ctx, path, used, stop, opened, onEvent) }
    }

    private fun stream(
        ctx: Context, path: String, used: String, stop: () -> Boolean, opened: (close: () -> Unit) -> Unit, onEvent: (String, JSONObject) -> Unit,
    ) {
        val c = open(ctx, "GET", path, used, readMs = 50_000)   // the server pings every 20 s
        opened { c.disconnect() }                                      // a blocked read ends at once, not at the next ping
        try {
            val code = c.responseCode
            if (code != 200) throw fail(c, code)
            BufferedReader(InputStreamReader(c.inputStream, Charsets.UTF_8)).use { r ->
                var ev = ""
                while (!stop()) {
                    val line = r.readLine() ?: return
                    when {
                        line.startsWith("event: ") -> ev = line.substring(7)
                        line.startsWith("data: ") -> {
                            onEvent(ev, JSONObject(line.substring(6)))
                            if (ev == "bye") return
                        }
                    }
                }
            }
        } catch (e: IOException) {
            throw Fail(0, OFFLINE)
        } finally {
            c.disconnect()
        }
    }

    private fun send(
        ctx: Context, method: String, path: String, body: JSONObject?, token: String?, readMs: Int = READ_MS,
        extra: Map<String, String> = emptyMap(),
    ): JSONObject {
        val c = open(ctx, method, path, token, readMs)
        for ((k, v) in extra) c.setRequestProperty(k, v)
        val bytes = body?.toString()?.toByteArray(Charsets.UTF_8)
        if (bytes != null) {
            c.setRequestProperty("Content-Type", "application/json; charset=utf-8")
            c.doOutput = true
        }
        return finish(c) { if (bytes != null) c.outputStream.use { it.write(bytes) } }
    }

    private fun open(ctx: Context, method: String, path: String, token: String?, readMs: Int = READ_MS): HttpURLConnection {
        val b = base(ctx)
        if (b.isEmpty()) throw Fail(0, OFFLINE)
        val c = try {
            URL(b + path).openConnection() as HttpURLConnection
        } catch (e: IOException) {
            throw Fail(0, OFFLINE)
        }
        c.requestMethod = method
        // Android's default names the phone model and build: no call says more than the app's name
        c.setRequestProperty("User-Agent", "SkiIn")
        c.connectTimeout = CONNECT_MS
        c.readTimeout = readMs
        c.useCaches = false
        if (token != null) c.setRequestProperty("Authorization", "Bearer $token")
        return c
    }

    private inline fun finish(c: HttpURLConnection, write: () -> Unit): JSONObject {
        try {
            write()
            val code = c.responseCode
            if (code !in 200..299) throw fail(c, code)
            val text = c.inputStream.use { it.readBytes().toString(Charsets.UTF_8) }
            return if (text.isBlank()) JSONObject() else JSONObject(text)
        } catch (e: IOException) {
            throw Fail(0, OFFLINE)
        } finally {
            c.disconnect()
        }
    }

    private fun fail(c: HttpURLConnection, code: Int): Fail {
        val j = try {
            JSONObject(c.errorStream?.use { it.readBytes().toString(Charsets.UTF_8) } ?: "{}")
        } catch (e: Exception) {
            JSONObject()
        }
        return Fail(code, j.optString("error", "http_$code"), j.optString("he", ""))
    }
}

/** The ints of a JSON array, or null. */
fun JSONArray?.ints(): List<Int>? = this?.let { a -> (0 until a.length()).map { a.optInt(it) } }
