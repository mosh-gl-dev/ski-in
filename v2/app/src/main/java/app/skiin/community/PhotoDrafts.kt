package app.skiin.community

import android.content.Context
import android.graphics.BitmapFactory
import android.net.Uri
import android.util.Base64
import android.util.Log
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import app.skiin.core.planner.AddDraft
import app.skiin.map.edit.EditConst
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.max

/** What the form is told once about the photos it asked for: [full] some did not fit, [unread] were no pictures. */
internal class PhotoNotice(val full: Boolean, val unread: Int, val read: Int)

/** How a send of the form ended, for the form to go on from ([draft] and [pushed] as the send was started). */
internal class SendOutcome(val result: SendResult, val draft: AddDraft, val pushed: Boolean)

/**
 * The photos of each site's form and what is being done with them, kept apart from any screen: the form only
 * shows this. A screen is thrown away when the phone is turned or another screen covers it, and work that belonged
 * to the screen stopped half way then (photos picked and never shown, a send that ended with the form still full).
 * So the making-small of picked photos and the send itself run in [scope], which lives as long as the app does, and
 * leave their result here: [bySite] the photos, [preparing] how many picks are still being made small, [notice]
 * what to tell about the last pick, [sending] a send on its way, [outcome] how the last send ended.
 *
 * Each photo has its `cid` from the moment it is picked, and each form one batch id until it is sent or closed, so
 * a second "שלח" of the same photos is answered by the server with the items it already has.
 *
 * The photos and the text of a form are also written under `community/drafts/<site>/` ("טיוטת הטופס נשמרת עד שליחה
 * או יציאה מאושרת"): Android may end the app while the camera is open, and the form then comes back as it was the
 * next time it is opened. They go when the form is sent or closed, after 7 days, and with "מחק הכול" (the whole
 * `community` folder). Everything here is used on the main thread; the files are written one after the other.
 */
internal object PhotoDrafts {
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    val bySite = mutableStateMapOf<String, List<PickedPhoto>>()
    val preparing = mutableStateMapOf<String, Int>()
    val notice = mutableStateMapOf<String, PhotoNotice>()
    val sending = mutableStateMapOf<String, Boolean>()
    val outcome = mutableStateMapOf<String, SendOutcome>()

    private val batches = HashMap<String, String>()
    /** How often each form was emptied, and all of them: work that started before does not put its result back. */
    private val cleared = HashMap<String, Int>()
    private var wipes = 0
    private var next = 0L
    private val files = Mutex()
    /** The sites whose kept photos were already looked for in this run of the app. */
    private val restored = HashSet<String>()

    /** When the camera was opened for a shot of ours, 0 when it is not open: the shot is then not touched. */
    @Volatile private var shotSince = 0L
    private val recovering = AtomicBoolean(false)

    private const val SHOT_FILE = "community_shot.jpg"
    private const val SHOT_MARK = "community_shot.site"
    /** A camera left open longer than this is taken as gone. */
    private const val SHOT_OPEN_MS = 30L * 60_000

    @Synchronized
    fun id(): Long = next++

    fun newCid(): String = UUID.randomUUID().toString().replace("-", "").take(16)

    fun photos(site: String): List<PickedPhoto> = bySite[site] ?: emptyList()

    /** The id the photos of [site]'s form are sent together under, the same until the form is sent or closed. */
    fun batch(site: String): String = batches.getOrPut(site) { newCid() }

    private fun stamp(site: String): Pair<Int, Int> = wipes to (cleared[site] ?: 0)

    /** "לחיצה על תמונה מסירה אותה". */
    fun remove(ctx: Context, site: String, photo: PickedPhoto) {
        val left = photos(site).filter { it.id != photo.id }
        if (left.isEmpty()) bySite.remove(site) else bySite[site] = left
        val appCtx = ctx.applicationContext
        scope.launch { files.withLock { withContext(Dispatchers.IO) { DraftFiles.dropPhoto(appCtx, site, photo.cid) } } }
    }

    /** The form of [site] was sent or closed: its photos, its batch and its files go. */
    fun clear(ctx: Context, site: String) {
        bySite.remove(site)
        batches.remove(site)
        notice.remove(site)
        cleared[site] = (cleared[site] ?: 0) + 1
        val appCtx = ctx.applicationContext
        scope.launch { files.withLock { withContext(Dispatchers.IO) { DraftFiles.drop(appCtx, site) } } }
    }

    /** "מחק הכול": nothing of the erased person's forms stays in memory (the files go with the `community` folder). */
    fun forgetAll() {
        bySite.clear()
        batches.clear()
        notice.clear()
        outcome.clear()
        wipes++
    }

    /** The text of [d]'s form is written down (or its file deleted, when the form is empty). */
    fun saveText(ctx: Context, d: AddDraft) {
        val appCtx = ctx.applicationContext
        val at = stamp(d.site)
        scope.launch {
            files.withLock {
                if (at == stamp(d.site)) withContext(Dispatchers.IO) { DraftFiles.saveText(appCtx, d) }
            }
        }
    }

    /** The text of [site]'s form as it was last written down, or null. A small file, read at once. */
    fun loadText(ctx: Context, site: String): AddDraft? = DraftFiles.loadText(ctx.applicationContext, site)

    /**
     * The photos of [site]'s form come back from their files: once in each run of the app, so after Android ended
     * the app the form that is opened again holds what it held. Photos the app already holds are not read twice.
     */
    fun restore(ctx: Context, site: String) {
        if (!restored.add(site)) return
        val appCtx = ctx.applicationContext
        val at = stamp(site)
        busy(site, +1)
        scope.launch {
            val kept: List<PickedPhoto> = try {
                files.withLock { withContext(Dispatchers.IO) { DraftFiles.photos(appCtx, site) } }
            } catch (e: Exception) {
                emptyList<PickedPhoto>()
            } finally {
                busy(site, -1)
            }
            if (at != stamp(site)) return@launch
            val have = photos(site)
            val back = kept.filter { k -> have.none { it.cid == k.cid } }
            if (back.isNotEmpty()) bySite[site] = (back + have).take(PhotoRules.MAX_PHOTOS)
        }
    }

    private fun dropFiles(appCtx: Context, site: String, cids: List<String>) {
        scope.launch { files.withLock { withContext(Dispatchers.IO) { cids.forEach { DraftFiles.dropPhoto(appCtx, site, it) } } } }
    }

    private fun busy(site: String, by: Int) {
        val n = (preparing[site] ?: 0) + by
        if (n <= 0) preparing.remove(site) else preparing[site] = n
    }

    /**
     * The picked files [uris] become photos of [site]'s form: made small and encoded again off the main thread,
     * written to the form's folder, then added to [bySite] as far as they fit, with a [notice] about the rest.
     */
    fun prepare(ctx: Context, site: String, uris: List<Uri>, fromGallery: Boolean) {
        val appCtx = ctx.applicationContext
        if (uris.isEmpty()) {
            if (!fromGallery) shotDone(appCtx)
            return
        }
        val at = stamp(site)
        val picked = uris.take(PhotoRules.MAX_PHOTOS)
        busy(site, +1)
        scope.launch {
            val out: List<PickedPhoto?> = try {
                withContext(Dispatchers.IO) {
                    try {
                        picked.map { uri ->
                            val made = preparePhoto(appCtx.contentResolver, uri, fromGallery)
                            if (made != null) DraftFiles.keepPhoto(appCtx, site, made.first.cid, made.second)
                            made?.first
                        }
                    } finally {
                        if (!fromGallery) shotDone(appCtx)     // the shot is read once and never left in the cache
                    }
                }
            } catch (e: Exception) {
                Log.w("SkiIn", "photo pick: ${e.javaClass.simpleName}")
                picked.map { null }
            } finally {
                busy(site, -1)
            }
            val read = out.filterNotNull()
            val have = photos(site)
            val same = at == stamp(site)
            // one the form already holds (read back from its file a moment ago) is not added twice
            val fresh = read.filter { p -> have.none { it.cid == p.cid } }
            val fit: List<PickedPhoto> = if (same) PhotoRules.fit(have.size, fresh) else emptyList<PickedPhoto>()
            // what did not fit goes; and when the form was sent, closed or wiped meanwhile, all of them do
            val gone = if (same) fresh.filter { it !in fit } else read
            if (gone.isNotEmpty()) dropFiles(appCtx, site, gone.map { it.cid })
            if (!same) return@launch
            if (fit.isNotEmpty()) bySite[site] = have + fit
            notice[site] = PhotoNotice(full = fit.size < fresh.size, unread = out.size - read.size, read = read.size)
        }
    }

    // ---- the camera's file

    private fun shotFile(ctx: Context) = File(File(ctx.cacheDir, EditConst.PHOTO_DIR), SHOT_FILE)
    private fun shotMark(ctx: Context) = File(File(ctx.cacheDir, EditConst.PHOTO_DIR), SHOT_MARK)

    /**
     * Before the camera opens for [site]'s form: the empty place of the shot, in the folder the map editor's
     * FileProvider already shares (res/xml/edit_photo_paths.xml), and a note beside it saying whose form it is for.
     */
    fun shotStart(ctx: Context, site: String): File {
        val shot = shotFile(ctx)
        shot.parentFile?.mkdirs()
        shot.delete()                                          // never an older shot as this one
        runCatching { shotMark(ctx).writeText(site) }
        shotSince = System.currentTimeMillis()
        return shot
    }

    /** The shot was read, or there is none: nothing of it stays in the cache. */
    fun shotDone(ctx: Context) {
        shotFile(ctx).delete()
        shotMark(ctx).delete()
        shotSince = 0L
    }

    /** The camera came back to the form of [site]: [ok] when it says it wrote the shot. */
    fun shot(ctx: Context, site: String, ok: Boolean) {
        val appCtx = ctx.applicationContext
        when {
            ok && shotFile(appCtx).length() > 0 -> prepare(appCtx, site, listOf(Uri.fromFile(shotFile(appCtx))), fromGallery = false)
            ok -> {                                            // a camera app that ignored the file: a clear failure
                shotDone(appCtx)
                notice[site] = PhotoNotice(full = false, unread = 1, read = 0)
            }
            else -> shotDone(appCtx)
        }
    }

    /**
     * A shot the camera wrote for a form that was not there to take it: Android ended the app while the camera was
     * open, and the app came back at its first screen. The camera's own file still has everything the camera wrote
     * into it (the position too), so it is not left lying: it becomes a photo of the form it was taken for, made
     * small and without its notes like every other, and the file is deleted; a shot nobody can place is deleted as
     * it is. Nothing is done while the camera is open for a form of this run of the app. From any thread.
     */
    fun recoverShot(ctx: Context) {
        val appCtx = ctx.applicationContext
        val now = System.currentTimeMillis()
        if (now - shotSince < SHOT_OPEN_MS) return
        val shot = shotFile(appCtx)
        val mark = shotMark(appCtx)
        if (!shot.exists() && !mark.exists()) return
        // the camera of an earlier run may still be open and about to write: its note is left for a while
        if (shot.length() == 0L && now - mark.lastModified() < SHOT_OPEN_MS) return
        if (!recovering.compareAndSet(false, true)) return
        scope.launch {
            try {
                val site = withContext(Dispatchers.IO) {
                    runCatching { mark.readText().trim() }.getOrNull()?.takeIf { DraftFiles.isSite(it) && shot.length() > 0 }
                }
                if (site == null) withContext(Dispatchers.IO) { shotDone(appCtx) }
                else {
                    shotSince = System.currentTimeMillis()     // held until it was read (shotDone)
                    prepare(appCtx, site, listOf(Uri.fromFile(shot)), fromGallery = false)
                }
            } finally {
                recovering.set(false)
            }
        }
    }
}

/**
 * At the start of the app, and whenever the send queue is gone through: a camera shot left in the cache by an app
 * that was ended with the camera open is taken into its form or deleted ([PhotoDrafts.recoverShot]).
 */
fun recoverPhotoShot(ctx: Context) = PhotoDrafts.recoverShot(ctx)

/**
 * The files of the forms' drafts: `community/drafts/<site>/form.txt` (DraftWire) and `<cid>.jpg`, one per photo,
 * the JPEG as it will be sent. Blocking; called one at a time (PhotoDrafts).
 */
private object DraftFiles {
    private val SITE = Regex("[0-9a-f]{12}")
    private val CID = Regex("[0-9a-f]{16}")
    private const val FORM = "form.txt"
    /** A draft nobody came back to: "נשמרת עד שליחה או יציאה מאושרת", and not for ever on the phone. */
    private const val KEEP_MS = 7L * 86_400_000

    fun isSite(s: String): Boolean = SITE.matches(s)

    private fun dir(ctx: Context, site: String): File? = if (isSite(site)) File(File(ctx.filesDir, "community/drafts"), site) else null

    private fun photo(ctx: Context, site: String, cid: String): File? = if (CID.matches(cid)) dir(ctx, site)?.let { File(it, "$cid.jpg") } else null

    private fun write(f: File, bytes: ByteArray) {
        f.parentFile?.mkdirs()
        val part = File(f.path + ".part")
        part.writeBytes(bytes)
        if (!part.renameTo(f)) part.delete()
    }

    fun keepPhoto(ctx: Context, site: String, cid: String, jpeg: ByteArray) {
        runCatching { photo(ctx, site, cid)?.let { write(it, jpeg) } }
    }

    fun dropPhoto(ctx: Context, site: String, cid: String) {
        runCatching { photo(ctx, site, cid)?.delete() }
    }

    fun drop(ctx: Context, site: String) {
        runCatching { dir(ctx, site)?.deleteRecursively() }
    }

    fun saveText(ctx: Context, d: AddDraft) {
        runCatching {
            val f = File(dir(ctx, d.site) ?: return, FORM)
            if (d == AddDraft(d.site)) f.delete() else write(f, DraftWire.encode(d).toByteArray(Charsets.UTF_8))
        }
    }

    fun loadText(ctx: Context, site: String): AddDraft? = runCatching {
        val f = File(dir(ctx, site) ?: return null, FORM)
        if (!f.isFile) return null
        if (System.currentTimeMillis() - f.lastModified() > KEEP_MS) {
            f.delete()
            return null
        }
        DraftWire.decode(f.readText(Charsets.UTF_8))?.takeIf { it.site == site }
    }.getOrNull()

    /** The photos kept for [site]'s form, in the order they were picked; a file that is no photo of ours goes. */
    fun photos(ctx: Context, site: String): List<PickedPhoto> {
        val now = System.currentTimeMillis()
        val all = dir(ctx, site)?.listFiles().orEmpty().filter { it.name != FORM }.sortedWith(compareBy<File>({ it.lastModified() }, { it.name }))
        val out = ArrayList<PickedPhoto>()
        for (f in all) {
            val cid = f.name.removeSuffix(".jpg")
            val bytes = if (!f.name.endsWith(".jpg") || !CID.matches(cid) || now - f.lastModified() > KEEP_MS || out.size >= PhotoRules.MAX_PHOTOS) null
            else runCatching { f.takeIf { it.length() in 1..PhotoRules.MAX_BYTES }?.readBytes() }.getOrNull()?.takeIf { PhotoRules.clean(it) }
            if (bytes == null) {
                f.delete()
                continue
            }
            out.add(PickedPhoto(PhotoDrafts.id(), cid, Base64.encodeToString(bytes, Base64.NO_WRAP), thumb(bytes)))
        }
        return out
    }

    /** The small picture of a kept photo for the form, or null when there is no memory for it now. */
    private fun thumb(jpeg: ByteArray): ImageBitmap? = try {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(jpeg, 0, jpeg.size, bounds)
        val long = max(bounds.outWidth, bounds.outHeight)
        if (long <= 0) null else {
            var sample = 1
            while (long / (sample * 2) >= EditConst.THUMB_EDGE) sample *= 2
            BitmapFactory.decodeByteArray(jpeg, 0, jpeg.size, BitmapFactory.Options().apply { inSampleSize = sample })?.asImageBitmap()
        }
    } catch (e: OutOfMemoryError) {
        null
    }
}
