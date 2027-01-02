package app.skiin.group

import android.content.Context
import android.util.Log
import app.skiin.Prefs
import app.skiin.core.rec.Fix
import app.skiin.core.token.TokenUse
import app.skiin.net.Api
import app.skiin.site.SiteChannel
import app.skiin.sites.Sites
import org.json.JSONObject
import java.security.SecureRandom
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

/**
 * What the recording sends to the server, from each usable position it writes (spec 12, "שליחת מיקום לקבוצה" and
 * "אות נוכחות"):
 * - my position to my group: only at a site, in a group and not hidden; every 10 s moving, every 60 s standing.
 *   An old position is never sent late: a send that is still going when the next one is due is simply skipped.
 * - the anonymous presence beacon: every 5 minutes at a site, hidden or not, in a group or not, with a random id
 *   of the day and site and the anonymous daily token (net/DayTokens.kt), nothing else.
 */
object LiveSender {
    const val MOVING_EVERY_MS = 10_000L
    const val STANDING_EVERY_MS = 60_000L
    const val PRESENCE_EVERY_MS = 5 * 60_000L

    private val pool = Executors.newSingleThreadExecutor { r -> Thread(r, "skiin-live").apply { isDaemon = true } }
    private val busy = AtomicBoolean(false)
    private var sentAt = 0L
    private var presenceAt = 0L
    private val trend = Trend()

    fun onFix(ctx: Context, f: Fix) {
        if (!f.usable) return
        trend.add(f.timeMs, f.alt, f.speed)
        val app = ctx.applicationContext
        val site = Sites.catalog(ctx).siteAt(f.lat, f.lon)
        // at a site the recording keeps the group line open, for the walkie-talkie with the screen off
        GroupLine.recording(app, site != null)
        SiteChannel.onFix(app, f, site?.id)   // the site channel: states, questions, map updates
        if (site == null) return
        val now = System.currentTimeMillis()
        if (now - presenceAt >= PRESENCE_EVERY_MS && submit { presence(app, site.id) }) presenceAt = now
        val p = Prefs(app)
        if (p.groupId.isEmpty() || p.hideMe) return
        val doing = trend.doing()
        val every = if (doing == "stand") STANDING_EVERY_MS else MOVING_EVERY_MS
        if (now - sentAt < every) return
        val body = JSONObject().put("lat", f.lat).put("lon", f.lon).put("t", f.timeMs).put("doing", doing).put("site", site.id)
        f.alt?.let { body.put("alt", it) }
        if (submit { live(app, body) }) sentAt = now
    }

    private fun submit(job: () -> Unit): Boolean {
        if (!busy.compareAndSet(false, true)) return false
        pool.execute {
            try {
                job()
            } finally {
                busy.set(false)
            }
        }
        return true
    }

    private fun live(ctx: Context, body: JSONObject) {
        try {
            Api.call(ctx, "POST", "/v1/live", body)
        } catch (f: Api.Fail) {
            when (f.code) {
                "no_group" -> Prefs(ctx).groupId = ""
                "hidden" -> if (!Prefs(ctx).hideMe) runCatching {
                    Api.call(ctx, "POST", "/v1/hide", JSONObject().put("on", false))   // the phone's switch is the truth
                }
                Api.OFFLINE, "outside_site", "old_point" -> {}
                // the account moved to another phone: this phone is in no group any more, and nothing is sent again
                Api.MOVED -> Prefs(ctx).groupId = ""
                else -> Log.w("SkiIn", "live: ${f.message}")
            }
        }
    }

    private fun presence(ctx: Context, site: String) {
        try {
            // with the daily token (spec 12, "אות נוכחות": site, the day's id and the token; 300 a token)
            Api.anonymous(ctx, "POST", "/v1/presence", JSONObject().put("site", site).put("pid", presenceId(ctx, site)),
                TokenUse.PING)
        } catch (f: Api.Fail) {
            // a full quota or a missing token: this beacon is lost, the next one goes in 5 minutes
            if (f.status != 0) Log.w("SkiIn", "presence: ${f.message}")
        }
    }

    /** A random id that changes every day and at every change of site, kept apart from every other id. */
    private fun presenceId(ctx: Context, site: String): String {
        val sp = ctx.getSharedPreferences("skiin.presence", Context.MODE_PRIVATE)
        val key = SimpleDateFormat("yyyy-MM-dd", Locale.US).format(Date()) + "/" + site
        if (sp.getString("key", null) == key) sp.getString("pid", null)?.let { return it }
        val b = ByteArray(12).also { SecureRandom().nextBytes(it) }
        val pid = b.joinToString("") { "%02x".format(it) }
        sp.edit().putString("key", key).putString("pid", pid).apply()
        return pid
    }
}

/**
 * What the skier is doing, from the height over the last half minute: going up steadily is a lift, going down is
 * skiing, hardly moving is standing. Good enough for a line beside a friend's name; the day reader is the real one.
 */
class Trend(private val windowMs: Long = 30_000L) {
    private val t = ArrayDeque<Long>()
    private val z = ArrayDeque<Double>()
    private var lastSpeed: Float? = null

    fun add(timeMs: Long, alt: Double?, speed: Float?) {
        lastSpeed = speed
        if (alt == null) return
        t.addLast(timeMs)
        z.addLast(alt)
        while (t.size > 2 && timeMs - t.first() > windowMs) {
            t.removeFirst()
            z.removeFirst()
        }
    }

    fun doing(): String {
        val sp = lastSpeed
        if (sp != null && sp < 0.7f) return "stand"
        if (t.size < 3 || t.last() - t.first() < windowMs / 2) return if (sp == null) "unknown" else "ski".takeIf { sp > 4f } ?: "unknown"
        val rate = (z.last() - z.first()) / ((t.last() - t.first()) / 1000.0)
        return when {
            rate > 0.6 -> "lift"
            rate < -0.6 -> "ski"
            sp != null && sp < 1.5f -> "stand"
            else -> "unknown"
        }
    }
}
