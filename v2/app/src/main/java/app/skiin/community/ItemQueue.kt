package app.skiin.community

import android.content.Context
import android.util.Base64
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
import java.util.concurrent.atomic.AtomicBoolean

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
 * One photo of a send: [cid] is the phone's id of it, given when the photo was picked and the same in every try, so
 * the server keeps it once however often it is sent; [data] is the JPEG in base64.
 */
class PhotoToSend(val cid: String, val data: String)

/**
 * Sends what the user adds (`POST /v1/sites/<site>/items`, with the account), and keeps what could not be sent for
 * lack of signal (spec 07: "פריט בתור השליחה נשלח מעצמו כשיש קליטה"). Each queued item is a file
 * `community/queue/<cid>.item`: a line with the time it was made, a line with the site, then the request body as it
 * will be sent. The body carries the phone's random `cid`, so an item sent twice (an answer lost on the way) is kept
 * once by the server. Only the point the user picked is sent, never the phone's position.
 *
 * The picture of a queued photo is not in that body: it waits beside it as `<cid>.jpg` and is put into the body
 * only when the item is sent. So listing the queue (every site page and "התרומות שלי" do) reads a few hundred bytes
 * per item and never the pictures. At most [PhotoRules.MAX_QUEUED] photos wait at once.
 *
 * [lock] is held for the short file steps only, never while the server is asked: a slow upload does not hold up a
 * page that lists the queue. One flush runs at a time ([flushing]); a second one asked for meanwhile leaves the
 * work to the first.
 */
object ItemQueue {
    private fun dir(ctx: Context) = File(ctx.applicationContext.filesDir, "community/queue").also { it.mkdirs() }
    private val lock = Any()
    private val flushing = AtomicBoolean(false)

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
     * a photo: the server keeps one picture per item. All carry the same [batch], so "התרומות שלי" can show them as
     * one row (spec 08). A photo that cannot be sent for lack of signal waits in the queue with the ones after it
     * ("פריטים שממתינים בתור השליחה, כולל התמונות המוקטנות"), unless the queue has no room for them: then none of
     * them is queued and the send fails with [PhotoRules.QUEUE_FULL], the form staying full.
     *
     * Each photo goes with its own lasting id and the batch is the form's, so a send repeated after a failure, or
     * after an answer that never came back, adds nothing twice: the server answers with the item it already has.
     * Blocking.
     */
    fun sendPhotos(ctx: Context, d: AddDraft, photos: List<PhotoToSend>, batch: String): SendResult {
        var sent = 0
        var queued = 0
        var failed: SendResult.Failed? = null
        for ((k, photo) in photos.withIndex()) {
            val meta = body(d, photo.cid).put("batch", batch)
            if (queued > 0) {                                  // behind one that waits: in the order they were picked
                keepPhoto(ctx, photo, d.site, meta)
                queued++
                continue
            }
            try {
                Api.call(ctx, "POST", "/v1/sites/${d.site}/items", body(d, photo.cid).put("batch", batch).put("photo", photo.data))
                markSent(ctx)
                sent++
            } catch (f: Api.Fail) {
                when (PhotoRules.afterFail(f.status, f.code, sent)) {
                    PhotoStep.QUEUE -> {
                        // this one and the ones after it wait together, or none does
                        if (!PhotoRules.queueFits(queuedPhotos(ctx), photos.size - k)) return SendResult.Failed(PhotoRules.QUEUE_FULL, "")
                        keepPhoto(ctx, photo, d.site, meta)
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

    private fun keep(ctx: Context, cid: String, site: String, body: JSONObject) = synchronized(lock) {
        File(dir(ctx), "$cid.item").writeText("${System.currentTimeMillis()}\n$site\n$body")
    }

    /** The picture first, then the item that names it: a listed item always has its picture. */
    private fun keepPhoto(ctx: Context, photo: PhotoToSend, site: String, meta: JSONObject) = synchronized(lock) {
        File(dir(ctx), "${photo.cid}.jpg").writeBytes(Base64.decode(photo.data, Base64.NO_WRAP))
        File(dir(ctx), "${photo.cid}.item").writeText("${System.currentTimeMillis()}\n$site\n$meta")
    }

    /** How many photos wait in the queue. */
    private fun queuedPhotos(ctx: Context): Int = synchronized(lock) {
        dir(ctx).listFiles { f -> f.name.endsWith(".jpg") }.orEmpty().size
    }

    /** The picture that waits beside the queued item [item]. */
    private fun picture(item: File): File = File(item.parentFile, item.name.removeSuffix(".item") + ".jpg")

    private fun drop(item: File) {
        item.delete()
        picture(item).delete()
    }

    /**
     * Sends what waits, oldest first, until the server cannot be reached or fails. A refusal (a point outside the
     * site, a bad field) drops the item: it would be refused again; [refused] counts it so a screen can say so. A
     * full day (429), a missing display name ([waitsName]) and a server failure (5xx) keep it for a later try.
     * Items 30 days old go unsent. Blocking. When a flush is already running this one returns at once.
     */
    fun flush(ctx: Context, nowMs: Long = System.currentTimeMillis()) {
        // a camera shot left in the cache by an app that was ended with the camera open is taken in or deleted
        runCatching { recoverPhotoShot(ctx) }
        if (!flushing.compareAndSet(false, true)) return
        try {
            flushAll(ctx, nowMs)
        } finally {
            flushing.set(false)
        }
    }

    private fun flushAll(ctx: Context, nowMs: Long) {
        var name = false
        val files = synchronized(lock) {
            val all = dir(ctx).listFiles().orEmpty()
            val items = all.filter { it.name.endsWith(".item") }
            val names = items.map { it.name.removeSuffix(".item") }.toSet()
            // a picture whose item is gone (taken back, or the write was cut between the two files)
            for (f in all) if (f.name.endsWith(".jpg") && f.name.removeSuffix(".jpg") !in names) f.delete()
            items.map { it to it.lastModified() }.sortedBy { it.second }.map { it.first }
        }
        for (f in files) {
            // read just before it is sent, and only then with its picture
            val item = synchronized(lock) {
                if (!f.isFile) return@synchronized null        // taken back or wiped since the list was made
                val read = whole(f)
                if (read == null) {
                    drop(f)
                    refused++
                } else if (nowMs - read.at > PlannerRules.QUEUE_MAX_AGE_MS) {
                    drop(f)
                    dropped++
                    return@synchronized null
                }
                read
            } ?: continue
            try {
                if (!f.isFile) continue   // wiped by "מחק הכול" in the middle of this flush: not sent with a new account
                Api.call(ctx, "POST", "/v1/sites/${item.site}/items", item.body)
                markSent(ctx)
                synchronized(lock) { drop(f) }
            } catch (e: Api.Fail) {
                when (ItemRules.afterFail(e.status, e.code)) {
                    QueueStep.STOP -> return
                    QueueStep.KEEP -> {}                           // kept: tomorrow lets it through
                    QueueStep.KEEP_FOR_NAME -> {
                        name = true
                        waitsName = true
                    }
                    QueueStep.REFUSED -> {
                        Log.w("SkiIn", "queued item refused: ${e.code}")
                        synchronized(lock) { drop(f) }
                        refused++
                    }
                }
            } catch (e: Exception) {
                return
            }
        }
        // only a pass over the whole queue knows that nothing waits for a name any more
        waitsName = name
    }

    /** The items of [site] that wait in the queue, as my pending items. */
    fun pending(ctx: Context, site: String): List<CommunityItem> = synchronized(lock) {
        dir(ctx).listFiles { f -> f.name.endsWith(".item") }.orEmpty().mapNotNull { f ->
            val q = read(f) ?: return@mapNotNull null
            if (q.site != site) return@mapNotNull null
            val b = q.body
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
            val q = read(f) ?: return@mapNotNull null
            val at = q.at
            val site = q.site
            val b = q.body
            val kind = ItemKind.of(b.optString("kind")) ?: return@mapNotNull null
            val day = java.time.Instant.ofEpochMilli(at).atZone(java.time.ZoneId.systemDefault()).toLocalDate().toString()
            at to MyItem(
                id = MyItemsRules.QUEUE_ID + f.name.removeSuffix(".item"), site = site, kind = kind, name = b.optString("name"),
                date = day, state = MyItemState.QUEUED, points = 0, expect = 0, reason = "",
            )
        }.sortedByDescending { it.first }.map { it.second }
    }

    /**
     * Takes the queued item [cid] back before it was ever sent: its file is deleted, and its picture with it, so
     * nothing of it leaves the phone. False when it is not there any more (it was sent in the meantime).
     */
    fun remove(ctx: Context, cid: String): Boolean = synchronized(lock) {
        // a cid is letters and digits (send): anything else is not a name of a file of this folder
        if (cid.isEmpty() || !cid.all { it.isLetterOrDigit() }) return@synchronized false
        val f = File(dir(ctx), "$cid.item")
        val was = f.isFile && f.delete()
        picture(f).delete()
        was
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

    /** A queued item as its file holds it: when it was made, its site, and its body without the picture. */
    private class Queued(val at: Long, val site: String, val body: JSONObject)

    private fun read(f: File): Queued? = runCatching {
        val lines = f.readText().split('\n', limit = 3)
        Queued(lines[0].toLong(), lines[1], JSONObject(lines[2]))
    }.getOrNull()

    /**
     * The queued item of [f] as it is sent: a photo gets its picture from the file beside it. Null when the item
     * cannot be read, or is a photo whose picture is gone or is no picture of ours.
     */
    private fun whole(f: File): Queued? {
        val q = read(f) ?: return null
        if (q.body.optString("kind") != ItemKind.PHOTO.key || q.body.has("photo")) return q
        val bytes = runCatching {
            picture(f).takeIf { it.isFile && it.length() in 1..PhotoRules.MAX_BYTES }?.readBytes()
        }.getOrNull() ?: return null
        q.body.put("photo", Base64.encodeToString(bytes, Base64.NO_WRAP))
        return q
    }
}
