package app.skiin.community

import android.content.Context
import android.util.Log
import app.skiin.core.planner.AddDraft
import app.skiin.core.planner.AddField
import app.skiin.core.planner.AddRules
import app.skiin.core.planner.CommunityItem
import app.skiin.core.planner.ItemKind
import app.skiin.core.planner.PlannerRules
import app.skiin.net.Api
import org.json.JSONObject
import java.io.File
import java.util.UUID

/** How a send ended. */
sealed interface SendResult {
    /** "קיבלנו. המידע בבדיקה": the server took it. */
    data object Sent : SendResult
    /** "נשמר. יישלח כשתחזור קליטה": no signal, kept in the queue. */
    data object Queued : SendResult
    /** The server needs a display name first (spec 10, rule 2): ask it and send again. */
    data object NeedName : SendResult
    /** A refusal: [code] of the server and its Hebrew, when it gave one. */
    class Failed(val code: String, val he: String) : SendResult
}

/**
 * Sends what the user adds (`POST /v1/sites/<site>/items`, with the account), and keeps what could not be sent for
 * lack of signal (spec 07: "פריט בתור השליחה נשלח מעצמו כשיש קליטה"). Each queued item is a file
 * `community/queue/<cid>.item`: a line with the time it was made, a line with the site, then the request body as it
 * will be sent. The body carries the phone's random `cid`, so an item sent twice (an answer lost on the way) is kept
 * once by the server. Only the point the user picked is sent, never the phone's position.
 */
object ItemQueue {
    private fun dir(ctx: Context) = File(ctx.applicationContext.filesDir, "community/queue").also { it.mkdirs() }
    private val lock = Any()

    /** Items dropped after 30 days unsent since the last time a screen said so ("והמשתמש מקבל הודעה"). */
    @Volatile var dropped = 0
        private set

    fun seenDropped() {
        dropped = 0
    }

    /** Queued items the server refused (and so were deleted) since the last time a screen said so. */
    @Volatile var refused = 0
        private set

    fun seenRefused() {
        refused = 0
    }

    /**
     * An item waits only for a display name (spec 10, rule 2: the name is asked at the first contribution). An item
     * queued without signal never met that question, so the screen that flushed asks it, else the item would wait
     * unseen until it is 30 days old. Cleared by a flush that went through the whole queue and met none.
     */
    @Volatile var waitsName = false
        private set

    /**
     * The request body of a draft: only the fields its kind has (the rest "מוסתרים ולא נשלחים"). The texts go as the
     * server will count them (ItemRules), so what the queue shows as waiting is what will be kept.
     */
    fun body(d: AddDraft, cid: String): JSONObject {
        val fields = AddRules.fields(d.kind)
        val o = JSONObject().put("cid", cid).put("kind", d.kind.key).put("name", ItemRules.clean(d.name)).put("detail", ItemRules.text(d.detail))
        if (AddField.PRICE in fields) AddRules.price(d.price)?.let { o.put("price", it) }
        if (AddField.RATING in fields && d.rating > 0) o.put("rating", d.rating)
        d.point?.let { o.put("lat", it.lat).put("lon", it.lon) }
        d.updates?.let { o.put("updates", it) }
        return o
    }

    /** Sends [d] now, or queues it when there is no signal. Blocking. */
    fun send(ctx: Context, d: AddDraft): SendResult {
        val cid = UUID.randomUUID().toString().replace("-", "").take(16)
        val body = body(d, cid)
        return try {
            Api.call(ctx, "POST", "/v1/sites/${d.site}/items", body)
            markSent(ctx)
            flush(ctx)
            SendResult.Sent
        } catch (f: Api.Fail) {
            when {
                f.status == 0 -> {
                    keep(ctx, cid, d.site, body)
                    app.skiin.work.WorkPlan.queue(ctx)
                    SendResult.Queued
                }
                f.code == "no_name" -> SendResult.NeedName
                else -> SendResult.Failed(f.code, f.he)
            }
        } catch (e: Exception) {
            // an answer that is not JSON and the like: "לא הצלחנו לשלוח", the form stays full
            Log.w("SkiIn", "item send: ${e.javaClass.simpleName}")
            SendResult.Failed("server", "")
        }
    }

    /**
     * Sends the [photos] of [d] (kind "תמונה"; each a JPEG in base64, already small and without its notes), one item
     * a photo: the server keeps one picture per item. All carry the same `batch`, so "התרומות שלי" can show them as
     * one row (spec 08). A photo that cannot be sent for lack of signal waits in the queue with the ones after it, as
     * a body like every other item ("פריטים שממתינים בתור השליחה, כולל התמונות המוקטנות"). Blocking.
     */
    fun sendPhotos(ctx: Context, d: AddDraft, photos: List<String>): SendResult {
        val batch = newCid()
        var sent = 0
        var queued = 0
        var failed: SendResult.Failed? = null
        for (photo in photos) {
            val cid = newCid()
            val body = body(d, cid).put("photo", photo).put("batch", batch)
            if (queued > 0) {                                  // behind one that waits: in the order they were picked
                keep(ctx, cid, d.site, body)
                queued++
                continue
            }
            try {
                Api.call(ctx, "POST", "/v1/sites/${d.site}/items", body)
                markSent(ctx)
                sent++
            } catch (f: Api.Fail) {
                when (PhotoRules.afterFail(f.status, f.code, sent)) {
                    PhotoStep.QUEUE -> {
                        keep(ctx, cid, d.site, body)
                        queued++
                    }
                    PhotoStep.NEED_NAME -> return SendResult.NeedName
                    PhotoStep.FAIL -> return SendResult.Failed(f.code, f.he)
                    PhotoStep.SKIP -> failed = SendResult.Failed(f.code, f.he)
                }
            } catch (e: Exception) {
                Log.w("SkiIn", "photo send: ${e.javaClass.simpleName}")
                failed = SendResult.Failed("server", "")
            }
        }
        if (queued > 0) app.skiin.work.WorkPlan.queue(ctx)
        return when {
            queued > 0 -> SendResult.Queued
            sent > 0 -> {
                flush(ctx)
                SendResult.Sent
            }
            else -> failed ?: SendResult.Failed("server", "")
        }
    }

    private fun newCid(): String = UUID.randomUUID().toString().replace("-", "").take(16)

    private fun keep(ctx: Context, cid: String, site: String, body: JSONObject) = synchronized(lock) {
        File(dir(ctx), "$cid.item").writeText("${System.currentTimeMillis()}\n$site\n$body")
    }

    /**
     * Sends what waits, oldest first, until the server cannot be reached or fails. A refusal (a point outside the
     * site, a bad field) drops the item: it would be refused again; [refused] counts it so a screen can say so. A
     * full day (429), a missing display name ([waitsName]) and a server failure (5xx) keep it for a later try.
     * Items 30 days old go unsent. Blocking.
     */
    fun flush(ctx: Context, nowMs: Long = System.currentTimeMillis()) = synchronized(lock) {
        var name = false
        val files = dir(ctx).listFiles { f -> f.name.endsWith(".item") }.orEmpty().sortedBy { it.lastModified() }
        for (f in files) {
            val (at, site, body) = read(f) ?: run { f.delete(); null } ?: continue
            if (nowMs - at > PlannerRules.QUEUE_MAX_AGE_MS) {
                f.delete()
                dropped++
                continue
            }
            try {
                if (!f.isFile) continue   // wiped by "מחק הכול" in the middle of this flush: not sent with a new account
                Api.call(ctx, "POST", "/v1/sites/$site/items", body)
                markSent(ctx)
                f.delete()
            } catch (e: Api.Fail) {
                when (ItemRules.afterFail(e.status, e.code)) {
                    QueueStep.STOP -> return@synchronized
                    QueueStep.KEEP -> {}                           // kept: tomorrow lets it through
                    QueueStep.KEEP_FOR_NAME -> {
                        name = true
                        waitsName = true
                    }
                    QueueStep.REFUSED -> {
                        Log.w("SkiIn", "queued item refused: ${e.code}")
                        f.delete()
                        refused++
                    }
                }
            } catch (e: Exception) {
                return@synchronized
            }
        }
        // only a pass over the whole queue knows that nothing waits for a name any more
        waitsName = name
    }

    /** The items of [site] that wait in the queue, as my pending items. */
    fun pending(ctx: Context, site: String): List<CommunityItem> = synchronized(lock) {
        dir(ctx).listFiles { f -> f.name.endsWith(".item") }.orEmpty().mapNotNull { f ->
            val (_, s, b) = read(f) ?: return@mapNotNull null
            if (s != site) return@mapNotNull null
            val kind = ItemKind.of(b.optString("kind")) ?: return@mapNotNull null
            CommunityItem(
                id = "q:" + f.name.removeSuffix(".item"), kind = kind, name = b.optString("name"), detail = b.optString("detail"),
                price = if (b.has("price")) b.optInt("price") else null, rating = if (b.has("rating")) b.optInt("rating") else null,
                lat = if (b.has("lat")) b.optDouble("lat") else null, lon = if (b.has("lon")) b.optDouble("lon") else null,
                by = "", female = false, pending = true,
            )
        }
    }

    /**
     * Everything that waits in the queue, of every site, as rows of "התרומות שלי" with the tag "ממתין לשליחה" (spec
     * 08), the newest first. The day is the phone's day the item was made on: the server has not given it one yet.
     */
    fun waiting(ctx: Context): List<MyItem> = synchronized(lock) {
        dir(ctx).listFiles { f -> f.name.endsWith(".item") }.orEmpty().mapNotNull { f ->
            val (at, site, b) = read(f) ?: return@mapNotNull null
            val kind = ItemKind.of(b.optString("kind")) ?: return@mapNotNull null
            val day = java.time.Instant.ofEpochMilli(at).atZone(java.time.ZoneId.systemDefault()).toLocalDate().toString()
            at to MyItem(
                id = MyItemsRules.QUEUE_ID + f.name.removeSuffix(".item"), site = site, kind = kind, name = b.optString("name"),
                date = day, state = MyItemState.QUEUED, points = 0, expect = 0, reason = "",
            )
        }.sortedByDescending { it.first }.map { it.second }
    }

    /**
     * Takes the queued item [cid] back before it was ever sent: its file is deleted, so nothing of it leaves the
     * phone. False when it is not there any more (it was sent in the meantime).
     */
    fun remove(ctx: Context, cid: String): Boolean = synchronized(lock) {
        // a cid is letters and digits (send): anything else is not a name of a file of this folder
        if (cid.isEmpty() || !cid.all { it.isLetterOrDigit() }) return@synchronized false
        val f = File(dir(ctx), "$cid.item")
        f.isFile && f.delete()
    }

    /**
     * Did this phone ever have an item taken by the server. Only then do the site pages ask for my items in review
     * (with the account): a phone that never added anything never tells the server, by account, which pages it opens.
     */
    fun everSent(ctx: Context): Boolean = File(dir(ctx).parentFile, "sent").isFile

    private fun markSent(ctx: Context) {
        runCatching { File(dir(ctx).parentFile, "sent").takeIf { !it.isFile }?.writeText("1") }
    }

    /** Is anything waiting. */
    fun any(ctx: Context): Boolean = dir(ctx).listFiles { f -> f.name.endsWith(".item") }.orEmpty().isNotEmpty()

    private fun read(f: File): Triple<Long, String, JSONObject>? = runCatching {
        val lines = f.readText().split('\n', limit = 3)
        Triple(lines[0].toLong(), lines[1], JSONObject(lines[2]))
    }.getOrNull()
}
