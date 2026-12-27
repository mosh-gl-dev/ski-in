package app.skiin.net

import android.content.Context
import android.util.Log
import app.skiin.core.token.Blinding
import app.skiin.core.token.DayToken
import app.skiin.core.token.TokenRules
import app.skiin.core.token.TokenUse
import org.json.JSONObject
import java.math.BigInteger
import java.security.SecureRandom
import java.time.LocalDate
import java.time.ZoneOffset
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

/**
 * The anonymous daily token (spec 12, "כללים כלליים"; the math in core/token/BlindRsa.kt, the server's side in
 * v2/server/skiin/token.py): asked for about once a day with the account, signed blind, and then sent with the
 * anonymous calls (presence, segments, answers) in the header [TokenRules.HEADER].
 *
 * [header] never waits for the network: when a new token is due it is asked for on a thread of its own, and the
 * call goes with the token in hand, or without one. A new token is first used a few minutes after it came, at
 * random, so that the server cannot pair the token call with the first anonymous call by their times. The tokens
 * are kept in the app's private storage, the current one and the next.
 *
 * TODO(Play console): the Play Integrity verdict is sent empty; the server accepts that while SKIIN_INTEGRITY is
 * off. Its request hash is to be sha256 of the blinded value.
 */
object DayTokens {
    private const val SP = "skiin.daytoken"
    private val pool = Executors.newSingleThreadExecutor { r -> Thread(r, "skiin-token").apply { isDaemon = true } }
    private val fetching = AtomicBoolean(false)
    private val rnd = SecureRandom()

    @Volatile
    private var nextTryMs = 0L

    private fun sp(ctx: Context) = ctx.applicationContext.getSharedPreferences(SP, Context.MODE_PRIVATE)

    private fun today(nowMs: Long): LocalDate = java.time.Instant.ofEpochMilli(nowMs).atZone(ZoneOffset.UTC).toLocalDate()

    /** The tokens held, for the server the app talks to now (another server knows neither its key nor them). */
    @Synchronized
    private fun load(ctx: Context): List<DayToken> {
        val p = sp(ctx)
        if (p.getString("for", null) != Api.base(ctx)) return emptyList()
        return listOfNotNull(DayToken.decode(p.getString("a", null)), DayToken.decode(p.getString("b", null)))
    }

    @Synchronized
    private fun save(ctx: Context, list: List<DayToken>) {
        val keep = list.sortedBy { it.fetchedMs }.takeLast(2)
        sp(ctx).edit().putString("for", Api.base(ctx))
            .putString("a", keep.getOrNull(0)?.encode()).putString("b", keep.getOrNull(1)?.encode()).apply()
    }

    /** Read, change and write in one step: the token thread and the callers' threads change the list at once. */
    @Synchronized
    private fun update(ctx: Context, change: (List<DayToken>) -> List<DayToken>) = save(ctx, change(load(ctx)))

    /** The value of the header for a call of [use], or null when no token may go now (a new one may be on its way). */
    fun header(ctx: Context, use: TokenUse): String? {
        val now = System.currentTimeMillis()
        val list = load(ctx)
        val newest = list.maxByOrNull { it.fetchedMs }
        if (newest == null || newest.refreshDue(now)) fetchSoon(ctx)
        return list.filter { it.usable(now, today(now), use) }.maxByOrNull { it.fetchedMs }?.header()
    }

    /**
     * True when the server said this phone's token is full for [use] and no other token may carry it yet: what
     * would go now waits (spec 12: a segment refused for the quota stays queued and goes with the next day's token).
     */
    fun blocked(ctx: Context, use: TokenUse): Boolean {
        val now = System.currentTimeMillis()
        val list = load(ctx).filter { now - it.fetchedMs < TokenRules.USE_MS }
        return list.any { it.isFull(use) } && list.none { it.usable(now, today(now), use) }
    }

    /** What the server answered to a call that carried [header]: a full quota or a refused token is remembered. */
    fun answered(ctx: Context, header: String, use: TokenUse, f: Api.Fail) {
        when {
            f.status == 429 && f.code == "quota_full" ->
                update(ctx) { list -> list.map { if (it.header() == header) it.full(use) else it } }
            // a token the server does not take (a new key, a lost day): dropped, and a new one asked for
            f.status == 403 && (f.code == "bad_token" || f.code == "token_expired") -> {
                update(ctx) { list -> list.filter { it.header() != header } }
                fetchSoon(ctx)
            }
        }
    }

    private fun fetchSoon(ctx: Context) {
        if (System.currentTimeMillis() < nextTryMs || !fetching.compareAndSet(false, true)) return
        val app = ctx.applicationContext
        pool.execute {
            try {
                fetch(app)
            } catch (f: Api.Fail) {
                if (f.status != 0) Log.w("SkiIn", "token: ${f.status} ${f.code}")
                nextTryMs = System.currentTimeMillis() + TokenRules.RETRY_MS
            } catch (e: Exception) {
                Log.w("SkiIn", "token: " + e.javaClass.simpleName)
                nextTryMs = System.currentTimeMillis() + TokenRules.RETRY_MS
            } finally {
                fetching.set(false)
            }
        }
    }

    /** The two calls (the thread of the token only). The key comes without the account, the signature with it. */
    private fun fetch(ctx: Context) {
        val key = Api.anonymous(ctx, "GET", "/v1/token/key")
        val n = BigInteger(key.getString("n"), 16)
        // a modulus that is too small or even is no key of this server (and an n of 1 or 2 has no blinding factor)
        if (n.bitLength() < TokenRules.MIN_KEY_BITS || !n.testBit(0)) throw IllegalStateException("key")
        val day = key.getString("day")
        // a day other than the phone's own (UTC, a day of clock slack either way) is refused: a server that gave
        // phones days of their own could tell their tokens apart by the exponent
        val mine = today(System.currentTimeMillis())
        val theirs = runCatching { LocalDate.parse(day) }.getOrNull()
        if (theirs == null || theirs.toString() != day || theirs < mine.minusDays(1) || theirs > mine.plusDays(1)) {
            throw IllegalStateException("day")
        }
        val bl = Blinding.start(day, n, rnd)
        // the exponent is the day's, derived here: a server that answers another one is not followed
        if (key.has("e") && BigInteger(key.getString("e"), 16) != bl.e) throw IllegalStateException("exponent")
        val body = JSONObject().put("kid", key.getString("kid")).put("day", day)
            .put("blinded", bl.blinded.toString(16)).put("integrity", "")
        val r = Api.call(ctx, "POST", "/v1/token", body)
        val sig = bl.finish(BigInteger(r.getString("sig"), 16)) ?: throw IllegalStateException("signature")
        val now = System.currentTimeMillis()
        val wait = TokenRules.FIRST_USE_MIN_MS +
            (rnd.nextDouble() * (TokenRules.FIRST_USE_MAX_MS - TokenRules.FIRST_USE_MIN_MS)).toLong()
        val tok = DayToken(day, bl.token.joinToString("") { "%02x".format(it) }, sig.toString(16), now, now + wait)
        update(ctx) { list -> list.filter { now - it.fetchedMs < TokenRules.USE_MS } + tok }
    }
}
