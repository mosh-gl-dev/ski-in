package app.skiin.community

import android.content.ComponentCallbacks2
import android.content.Context
import android.content.res.Configuration
import android.graphics.BitmapFactory
import android.util.Log
import android.util.LruCache
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import app.skiin.R
import app.skiin.core.planner.SitePhoto
import app.skiin.net.Api
import app.skiin.ui.Card
import app.skiin.ui.Icons
import app.skiin.ui.Ink
import app.skiin.ui.RoundButton
import app.skiin.ui.SkiInTheme
import app.skiin.ui.Tag
import app.skiin.ui.TextLink
import app.skiin.ui.Txt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.max

/**
 * The pictures of a site's photos. An approved one is asked from our server without the account (only the picture's
 * name leaves the phone) and kept in the cache folder, so a page opened again, or without signal, still shows it. My
 * own photo still "בבדיקה" is asked with the account (nobody else gets it) and is not written to the phone.
 *
 * Decoded pictures are kept in memory only as far as the open page needs them: the small ones, up to
 * [PhotoRules.MEMORY_KB] by the size of their pixels, emptied when the page closes and whenever Android asks for
 * memory. A picture opened on the whole screen is never kept after it is closed. The recording runs in this same
 * process, and memory held here for nothing makes Android likelier to end it.
 */
internal object PhotoStore {
    private const val DIR = "site_photos"
    private const val KEEP_FILES = 80
    private const val KEEP_MS = 30L * 86_400_000
    private const val CONNECT_MS = 10_000
    private const val READ_MS = 15_000
    private val memory = object : LruCache<String, ImageBitmap>(PhotoRules.MEMORY_KB) {
        // by the pixels it holds (four bytes each), in KB: twelve large pictures must not count like twelve small ones
        override fun sizeOf(key: String, value: ImageBitmap): Int = max(1, value.width * value.height / 256)
    }
    private val watching = AtomicBoolean(false)

    /** Every decoded picture is let go: the page closed, or Android asked for memory. */
    fun trim() {
        memory.evictAll()
    }

    /** Once: Android's calls for memory (the app left the screen, the phone is short of memory) empty [memory]. */
    private fun watch(ctx: Context) {
        if (!watching.compareAndSet(false, true)) return
        ctx.applicationContext.registerComponentCallbacks(object : ComponentCallbacks2 {
            override fun onTrimMemory(level: Int) = trim()
            override fun onLowMemory() = trim()
            override fun onConfigurationChanged(newConfig: Configuration) {}
        })
    }

    /** The picture of [photo] with its long side about [edge] px, or null when it cannot be had now. Blocking. */
    fun load(ctx: Context, photo: SitePhoto, edge: Int): ImageBitmap? {
        val name = PhotoRules.fileName(photo.url) ?: return null
        val key = "$name@$edge"
        memory.get(key)?.let { return it }
        runCatching { watch(ctx) }
        val bytes = try {
            if (photo.pending) Api.download(ctx, photo.url)?.first else shared(ctx, photo.url, name)
        } catch (e: Exception) {
            null
        } ?: return null
        val picture = decode(bytes, edge) ?: return null
        if (PhotoRules.keptInMemory(edge)) memory.put(key, picture)
        return picture
    }

    /**
     * The file of an approved picture: the copy in the cache folder when it is a whole picture, else from the
     * server. A copy that is not one whole JPEG (the app was ended, or the storage filled, while it was written by
     * an older version) is deleted and the picture asked again; a new copy is written under another name and put
     * in place only when it is complete, so a cut write never stands in for the picture.
     */
    private fun shared(ctx: Context, path: String, name: String): ByteArray? {
        val dir = File(ctx.applicationContext.cacheDir, DIR)
        val f = File(dir, name)
        if (f.isFile) {
            val kept = if (f.length() in 1..PhotoRules.MAX_BYTES) runCatching { f.readBytes() }.getOrNull() else null
            if (kept != null && whole(kept)) {
                f.setLastModified(System.currentTimeMillis())
                return kept
            }
            f.delete()
        }
        val bytes = fetch(ctx, path) ?: return null
        if (!whole(bytes)) return null                         // a download cut on the way is not shown and not kept
        runCatching {
            dir.mkdirs()
            val part = File(dir, "$name.part")
            part.writeBytes(bytes)
            if (!part.renameTo(f)) part.delete()
            sweep(dir)
        }
        return bytes
    }

    /** Is [bytes] one whole JPEG, from its start mark to its end mark (a cut file has no end mark). */
    private fun whole(bytes: ByteArray): Boolean = PhotoRules.pixelsOnly(bytes) != null

    /** Without the account and without any id: the picture of an approved item is public. */
    private fun fetch(ctx: Context, path: String): ByteArray? {
        val base = Api.base(ctx)
        if (base.isEmpty()) return null
        val c = try {
            URL(base + path).openConnection() as HttpURLConnection
        } catch (e: IOException) {
            return null
        }
        return try {
            c.setRequestProperty("User-Agent", "SkiIn")
            c.connectTimeout = CONNECT_MS
            c.readTimeout = READ_MS
            c.useCaches = false
            c.instanceFollowRedirects = false
            if (c.responseCode != 200) return null
            val out = java.io.ByteArrayOutputStream()
            c.inputStream.use { s ->
                val buf = ByteArray(16_384)
                while (true) {
                    val n = s.read(buf)
                    if (n < 0) break
                    out.write(buf, 0, n)
                    if (out.size() > PhotoRules.MAX_BYTES) return null   // more than the server ever keeps
                }
            }
            out.toByteArray()
        } catch (e: IOException) {
            null
        } finally {
            c.disconnect()
        }
    }

    /** Pictures not looked at for 30 days go, and the oldest beyond 80. */
    private fun sweep(dir: File) {
        val now = System.currentTimeMillis()
        val files = dir.listFiles().orEmpty().sortedByDescending { it.lastModified() }
        files.forEachIndexed { k, f -> if (k >= KEEP_FILES || now - f.lastModified() > KEEP_MS) f.delete() }
    }

    private fun decode(bytes: ByteArray, edge: Int): ImageBitmap? = try {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        val long = max(bounds.outWidth, bounds.outHeight)
        if (long <= 0) null else {
            var sample = 1
            while (long / (sample * 2) >= edge) sample *= 2
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, BitmapFactory.Options().apply { inSampleSize = sample })?.asImageBitmap()
        }
    } catch (e: OutOfMemoryError) {
        Log.w("SkiIn", "site photo: out of memory")
        null
    }
}

/** A picture on its way: not asked yet or loading ([done] false), here, or not to be had ([done] with no [picture]). */
private class PhotoLoad(val done: Boolean, val picture: ImageBitmap?)

@Composable
private fun photoOf(photo: SitePhoto, edge: Int): PhotoLoad {
    val context = LocalContext.current.applicationContext
    val load by produceState(PhotoLoad(false, null), photo.url, photo.pending, edge) {
        value = PhotoLoad(true, withContext(Dispatchers.IO) { PhotoStore.load(context, photo, edge) })
    }
    return load
}

private const val THUMB_EDGE = PhotoRules.THUMB_EDGE
private const val FULL_EDGE = PhotoRules.FULL_EDGE

/**
 * The part "תמונות מגולשים" of a site page: the approved photos in a row, my own still "בבדיקה" first with the tag
 * (as every part shows my pending items), a tap opens the photo on the whole screen with its title, its words and
 * the credit. Empty: the text and "היה הראשון להוסיף", like the other parts. [toName] is the site with its "ל"
 * ("לאישגל"); [onAdd] opens "הוספת מידע" with "תמונה" marked.
 */
@Composable
fun SitePhotosPart(photos: List<SitePhoto>, toName: String, modifier: Modifier = Modifier, onAdd: () -> Unit) {
    var open by rememberSaveable { mutableStateOf<String?>(null) }
    // the page left the screen (closed, or covered by another): its decoded pictures are not held for it
    DisposableEffect(Unit) { onDispose { PhotoStore.trim() } }
    Card(modifier.fillMaxWidth(), pad = PaddingValues(start = 16.dp, end = 16.dp, top = 12.dp, bottom = 12.dp), gap = 8.dp) {
        Row(Modifier.heightIn(min = 36.dp), verticalAlignment = Alignment.CenterVertically) {
            Txt(stringResource(R.string.w8_photos_title), 17f, Modifier.weight(1f).semantics { heading() }, weight = 800)
            if (photos.isNotEmpty()) {
                Box(Modifier.heightIn(min = 44.dp).clickable(role = Role.Button, onClick = onAdd).padding(horizontal = 8.dp), contentAlignment = Alignment.Center) {
                    Txt(stringResource(R.string.w8_photos_add), 14.5f, color = Ink.Primary, weight = 700)
                }
            }
        }
        if (photos.isEmpty()) {
            Txt(stringResource(R.string.w8_photos_empty, toName), 13.5f, color = Ink.Dim, line = 20f)
            TextLink(stringResource(R.string.w8_photos_first), onClick = onAdd)
            return@Card
        }
        LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            itemsIndexed(photos, key = { _, p -> p.id }) { k, p -> PhotoThumb(p, k + 1, onOpen = { open = p.id }) }
        }
    }
    photos.firstOrNull { it.id == open }?.let { p -> PhotoDialog(p, onClose = { open = null }) }
}

@Composable
private fun PhotoThumb(photo: SitePhoto, place: Int, onOpen: () -> Unit) {
    val load = photoOf(photo, THUMB_EDGE)
    val label = photo.title.ifBlank { stringResource(R.string.w8_photos_cd, place) }
    // the width follows the picture's shape, within what a row of thumbs can take
    val ratio = if (photo.width > 0 && photo.height > 0) (photo.width.toFloat() / photo.height).coerceIn(0.7f, 1.6f) else 1.33f
    Box(
        Modifier.height(132.dp).width((132 * ratio).dp).clip(RoundedCornerShape(12.dp)).background(Ink.SurfaceHi)
            .clickable(role = Role.Button, onClick = onOpen).semantics { contentDescription = label },
        contentAlignment = Alignment.Center,
    ) {
        val picture = load.picture
        if (picture != null) Image(picture, null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
        else if (load.done) Txt(stringResource(R.string.w8_photos_failed), 12f, Modifier.padding(8.dp), color = Ink.Dim)
        if (photo.pending) Tag(stringResource(R.string.w8_photos_pending), Ink.AmberSoft, Ink.Amber, Modifier.align(Alignment.TopStart).padding(6.dp))
    }
}

@Composable
private fun PhotoDialog(photo: SitePhoto, onClose: () -> Unit) {
    Dialog(onDismissRequest = onClose, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        SkiInTheme {
            Column(Modifier.fillMaxSize().background(Color.Black)) {
                Box(Modifier.fillMaxWidth().weight(1f), contentAlignment = Alignment.Center) {
                    val load = photoOf(photo, FULL_EDGE)
                    val picture = load.picture
                    if (picture != null) Image(picture, photo.title.ifBlank { null }, Modifier.fillMaxSize(), contentScale = ContentScale.Fit)
                    else if (load.done) Txt(stringResource(R.string.w8_photos_failed), 14f, color = Ink.Dim)
                    RoundButton(Icons.Close, stringResource(R.string.w8_photos_close), onClick = onClose, modifier = Modifier.align(Alignment.TopEnd).padding(12.dp))
                }
                Column(Modifier.fillMaxWidth().background(Ink.Bg).padding(16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    if (photo.title.isNotBlank()) Txt(photo.title, 16f, weight = 700)
                    if (photo.detail.isNotBlank()) Txt(photo.detail, 14f, line = 21f)
                    if (photo.pending) Tag(stringResource(R.string.w8_photos_pending), Ink.AmberSoft, Ink.Amber)
                    else Txt(stringResource(if (photo.female) R.string.w8_photos_by_f else R.string.w8_photos_by_m, photo.by), 12.5f, color = Ink.Dim)
                }
            }
        }
    }
}
