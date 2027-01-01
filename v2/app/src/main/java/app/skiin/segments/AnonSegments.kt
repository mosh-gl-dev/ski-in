package app.skiin.segments

import android.content.Context
import android.util.Log
import app.skiin.Prefs
import app.skiin.core.Rules
import app.skiin.core.day.DayStory
import app.skiin.core.day.RecReader
import app.skiin.core.rec.Fix
import app.skiin.core.segments.DayQuota
import app.skiin.core.segments.Segmenter
import app.skiin.core.segments.SiteDay
import app.skiin.core.sitedoc.Heights
import app.skiin.core.sitedoc.SiteDoc
import app.skiin.core.token.TokenUse
import app.skiin.core.trips.DayBuilder
import app.skiin.core.trips.SiteMap
import app.skiin.core.trips.SiteRef
import app.skiin.data.RecFiles
import app.skiin.group.Trend
import app.skiin.history.HistorySites
import app.skiin.map.MapStore
import app.skiin.net.Api
import app.skiin.net.DayTokens
import app.skiin.packs.PackStore
import app.skiin.rec.RecordingService
import app.skiin.site.SiteClock
import app.skiin.sites.Sites
import org.json.JSONObject
import java.io.File
import java.time.LocalDate
import java.time.ZoneId
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/**
 * The anonymous segments of the recording (spec 12 "איך מיקומים נשמרים בלי קשר לאדם", spec 10 rule 19): cuts
 * them out of the day as each descent and lift ride ends, queues them on disk and sends them to
 * `POST /v1/segments` without the account and without any id of the phone, on any network.
 *
 * The recording calls [onFix] with every position it writes (on the main thread: it only looks at the clock and
 * at what the skier is doing) and [onStop] when it ends. The day is read on a thread of its own, from the
 * recording files, by the same day reader as "היום על ההר", and only when something may have ended: a minute
 * after what the skier does changed (skiing, riding, standing), and every 10 minutes at the most otherwise.
 * Nothing is cut, queued or sent while "עזור לשפר את המפה" is off, and turning it off empties the queue.
 *
 * Each segment carries the anonymous daily token (net/DayTokens.kt; spec 12: 200 segments a token). A segment the
 * server refuses as "quota_full" stays in the queue, and nothing is sent while the token is full: the queue goes
 * with the next token (spec 12: "נשלח עם האסימון של היום הבא").
 */
object AnonSegments {
    /**
     * The site the recording was last at whose map is on the phone, from the catalogue (spec 10, rule 5): the day is
     * read at that site. Empty before the first one.
     */
    @Volatile
    private var site = ""

    private val pool = Executors.newSingleThreadScheduledExecutor { r -> Thread(r, "skiin-segments").apply { isDaemon = true } }
    private val busy = AtomicBoolean(false)
    private var retry: ScheduledFuture<*>? = null

    // the main thread only
    private val trend = Trend()
    private var doing = ""
    private var changedAt = 0L
    private var changed = false
    private var readAt = 0L
    private var wasOn = true
    private var offSavedAt = 0L

    /**
     * The time of the last position written while "עזור לשפר את המפה" was off (the fix's own clock, as the day's
     * points). Nothing that started by then is ever cut: turning the switch on again does not send what was skied
     * while it was off. Kept in [OFF_FILE] too, so that a restart of the app does not forget it.
     */
    @Volatile
    private var offAt = 0L

    private const val OFF_FILE = "off.txt"

    /**
     * Today's track at the site, as the last cut read it (empty before the first cut of the day). Kept for the map's
     * voice editing, which shows the AI where this phone skied without reading the day again on the UI thread.
     * Read whether "עזור לשפר את המפה" is on or off: the switch decides only what is sent.
     */
    fun todayTrack(): List<app.skiin.core.day.TrackPart> {
        val t = lastTrack ?: return emptyList()
        return if (t.date == LocalDate.now(t.zone)) t.track else emptyList()
    }

    /** The track of the last read, with the site's day and clock it was read by. */
    private class Track(val site: String, val zone: ZoneId, val date: LocalDate, val track: List<app.skiin.core.day.TrackPart>)

    @Volatile
    private var lastTrack: Track? = null

    /** A position the recording wrote. Cheap: the work, when there is any, goes to the thread of the segments. */
    fun onFix(ctx: Context, f: Fix) {
        if (!f.usable) return
        val now = System.currentTimeMillis()
        trend.add(f.timeMs, f.alt, f.speed)
        val d = trend.doing()
        if (d != doing) {
            doing = d; changedAt = now; changed = true
        }
        val app = ctx.applicationContext
        // (looked at on every position, not only when a read is due: a descent skied while the switch was off must
        // be known as such even when it is turned on again a minute later)
        val on = Prefs(app).improveMap
        if (!on) {
            offAt = maxOf(offAt, f.timeMs)
            if (wasOn || now - offSavedAt >= Rules.SEG_READ_GAP_MS) {
                offSavedAt = now
                val mark = offAt
                pool.execute { saveOff(app, mark) }
            }
            wasOn = false
        } else if (!wasOn) {
            wasOn = true
            val mark = offAt
            pool.execute { saveOff(app, mark) }
        }
        val due = (changed && now - changedAt >= Rules.SEG_SETTLE_MS && now - readAt >= Rules.SEG_READ_GAP_MS) ||
            now - readAt >= Rules.SEG_READ_EVERY_MS
        if (!due) return
        // (only at a site whose map the phone has: elsewhere there is nothing to match a descent to)
        val at = Sites.catalog(app).siteAt(f.lat, f.lon)?.id
        // the history reads a day with the maps of the sites the recording was at (HistorySites)
        if (at != null) HistorySites.saw(app, at)
        if (at == null || !PackStore.onDevice(app, at)) {
            readAt = now
            return
        }
        site = at
        if (!busy.compareAndSet(false, true)) return
        readAt = now
        changed = false
        pool.execute {
            try {
                // with the switch off the day is still read on the phone, for the weight of a report made by voice
                // (rule 18: "rode or skied it"): nothing is cut, queued or sent
                if (on) work(app, finishedOnly = true) else readTrack(app)
            } finally {
                busy.set(false)
            }
        }
    }

    /** The recording ended: its last descent or ride ended with it. */
    fun onStop(ctx: Context) {
        val app = ctx.applicationContext
        // (after the recording's last lines reached the file)
        pool.schedule({ work(app, finishedOnly = false) }, Rules.FLUSH_MS + 1_000L, TimeUnit.MILLISECONDS)
    }

    /** Tries the queue now (for the start of the app, or when the network came back); cuts nothing. */
    fun resend(ctx: Context) {
        val app = ctx.applicationContext
        pool.execute { if (Prefs(app).improveMap) send(app) else queue(app).clear() }
    }

    private fun dir(ctx: Context) = File(ctx.filesDir, "segments")

    private fun queue(ctx: Context) = SegmentQueue(File(dir(ctx), "queue"))

    /** The switch is off: what waits goes, and the time is kept (the thread of the segments only). */
    private fun saveOff(ctx: Context, mark: Long) {
        queue(ctx).clear()
        val f = File(dir(ctx), OFF_FILE)
        val was = runCatching { f.readText(Charsets.UTF_8).trim().toLong() }.getOrDefault(0L)
        if (mark > was) writeAtomic(f, mark.toString())
    }

    private fun offMark(ctx: Context): Long =
        maxOf(offAt, runCatching { File(dir(ctx), OFF_FILE).readText(Charsets.UTF_8).trim().toLong() }.getOrDefault(0L))

    /** A file is either its old text or its new one, never half of it (a quota cut short would send a run twice). */
    private fun writeAtomic(f: File, text: String) {
        f.parentFile?.mkdirs()
        val tmp = File(f.parentFile, f.name + ".tmp")
        tmp.writeText(text, Charsets.UTF_8)
        if (!tmp.renameTo(f)) {
            f.delete()
            tmp.renameTo(f)
        }
    }

    private fun work(ctx: Context, finishedOnly: Boolean) {
        val q = queue(ctx)
        if (!Prefs(ctx).improveMap) {
            q.clear()
            return
        }
        try {
            cut(ctx, q, finishedOnly)
        } catch (t: Throwable) {
            // not logged with its text: a message of the reader may quote a line of a recording
            Log.e("SkiIn", "segments: the day could not be cut (" + t.javaClass.simpleName + ")")
        }
        send(ctx)
    }

    private class Today(val doc: SiteDoc, val seg: Segmenter, val story: DayStory, val date: LocalDate)

    /**
     * Reads the site's day so far (the thread of the segments only), and keeps its track for [todayTrack]. Null when
     * today has nothing at the site. Read on the phone only: nothing of it leaves the phone unless [cut] queues it.
     */
    private fun readToday(ctx: Context): Today? {
        val id = site.ifEmpty { return null }
        if (!PackStore.onDevice(ctx, id)) return null
        val maps = MapStore(ctx)
        // the map the server knows: the published one, else the pack or the shipped one, without this phone's own edits
        val doc = maps.builtIn(id)
        val outline = Sites.catalog(ctx).site(doc.site.ifEmpty { id }) ?: return null
        val heights = maps.heights(id) ?: Heights.flat()
        // the site's own clock (decision 71), as the server cuts the site's day
        val zone = SiteClock.zone(ctx, outline.id, outline.lon)
        val date = LocalDate.now(zone)
        val files = RecFiles(RecordingService.recDir(ctx))
        val rec = RecReader.read(SiteDay.lines(date, zone, ZoneId.systemDefault(), files::lines))
        val here = SiteMap(SiteRef(doc.site, doc.titleHe, doc.titleEn, "", doc.originLat, doc.originLon, zone.id, doc.radiusKm), doc, heights)
        if (DayBuilder.siteOf(rec, listOf(here)) == null) return null
        // spec 12: only from inside the site's own outline, without the 2 km around it (not the village, not the hotel)
        val seg = Segmenter(doc, heights, { lat, lon -> outline.borderDistM(lat, lon) == 0.0 }, zone)
        val story = seg.read(rec, date)
        lastTrack = Track(id, zone, date, story.track)
        return Today(doc, seg, story, date)
    }

    private fun readTrack(ctx: Context) {
        try {
            readToday(ctx)
        } catch (t: Throwable) {
            Log.e("SkiIn", "segments: the day could not be read (" + t.javaClass.simpleName + ")")
        }
    }

    /** Reads the site's day so far and queues the segments the day's quota still allows. */
    private fun cut(ctx: Context, q: SegmentQueue, finishedOnly: Boolean) {
        val t = readToday(ctx) ?: return
        val doc = t.doc
        val date = t.date
        val quotaFile = File(dir(ctx), "day.txt")
        val quota = (runCatching { DayQuota.decode(quotaFile.readText(Charsets.UTF_8)) }.getOrNull() ?: DayQuota(doc.site, date)).forDay(doc.site, date)
        val doneBefore = quota.doneMs
        val out = t.seg.next(t.story, date, quota, finishedOnly, MapStore(ctx).version(doc.site.ifEmpty { site }, doc), offMark(ctx))
        if (out.isEmpty() && quota.doneMs == doneBefore) return
        // the quota first: when the app dies in between, a segment is lost rather than sent twice under two ids
        writeAtomic(quotaFile, quota.encode())
        val now = System.currentTimeMillis()
        for (o in out) q.add(o.id, o.body, now)
    }

    /** Sends what is due, and comes back when the next try is. */
    private fun send(ctx: Context) {
        val q = queue(ctx)
        q.send(System.currentTimeMillis()) { item ->
            if (!Prefs(ctx).improveMap) SendResult.OFFLINE else post(ctx, item)
        }
        retry?.cancel(false)
        retry = null
        val next = q.nextDueMs() ?: return
        val wait = maxOf(1_000L, next - System.currentTimeMillis())
        retry = pool.schedule({ if (Prefs(ctx).improveMap) send(ctx) else q.clear() }, wait, TimeUnit.MILLISECONDS)
    }

    private fun post(ctx: Context, item: SegmentQueue.Item): SendResult {
        // a body that is no JSON cannot become one later
        val body = try { JSONObject(item.body) } catch (_: Exception) { return SendResult.REFUSED }
        // the token is full: sent without it the segment would slip past the quota while the server does not
        // require one yet, so it waits for the next token instead
        if (DayTokens.blocked(ctx, TokenUse.SEGMENT)) return SendResult.QUOTA
        return try {
            val r = Api.anonymous(ctx, "POST", "/v1/segments", body, TokenUse.SEGMENT)
            // {ok} or {ok, dup}: either way it is there. Anything else that came back with 200 (a hotel's login
            // page, a proxy) is not the server: the segment waits for it.
            if (r.optBoolean("ok", false)) SendResult.SENT else SendResult.OFFLINE
        } catch (f: Api.Fail) {
            when {
                // the server's own refusals of this segment (bad_segment, outside_site), and a body too big
                f.status == 400 || f.status == 413 || f.status == 422 -> {
                    Log.w("SkiIn", "segments: refused ${f.status} ${f.code}")
                    SendResult.REFUSED
                }
                f.status == 429 && f.code == "quota_full" -> SendResult.QUOTA
                // 403 no_token / bad_token / token_expired: a token is on its way, the segment waits like offline
                // no answer, the server failing, a server without this call yet: the segment waits (14 days at most)
                else -> SendResult.OFFLINE
            }
        } catch (_: Exception) {
            // an answer of 200 that is no JSON: not the server either
            SendResult.OFFLINE
        }
    }
}
