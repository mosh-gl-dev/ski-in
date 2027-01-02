package app.skiin.map.edit

import android.content.ContentResolver
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.media.ExifInterface
import android.net.Uri
import android.util.Base64
import android.util.Log
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import app.skiin.core.sitedoc.ops.edit.EditPhoto
import java.io.ByteArrayOutputStream
import kotlin.math.max
import kotlin.math.roundToInt

/** A photo ready to send, and its small picture for the card. */
class PreparedPhoto(val photo: EditPhoto, val thumb: ImageBitmap?)

/**
 * A photo from the camera or the gallery -> a JPEG of at most [EditConst.PHOTO_LONG_EDGE] px on the long edge, turned
 * upright, within the server's limit. Decoding and encoding again keeps only the pixels: the EXIF of the original
 * (its GPS position, time, camera) is not copied, so it never leaves the phone. Blocking: call it off the main thread.
 */
internal object EditPhotoPrep {
    fun fromUri(cr: ContentResolver, uri: Uri, fromGallery: Boolean): PreparedPhoto? =
        fromStreams(fromGallery) { cr.openInputStream(uri) }

    /** The same from any source that can be opened more than once ([open] = a fresh stream each time, or null). */
    fun fromStreams(fromGallery: Boolean = false, open: () -> java.io.InputStream?): PreparedPhoto? = try {
        prepare(fromGallery, open)
    } catch (e: Exception) {
        Log.w("EditMic", "photo: ${e.javaClass.simpleName}")
        null
    } catch (e: OutOfMemoryError) {
        Log.w("EditMic", "photo: out of memory")
        null
    }

    private fun prepare(fromGallery: Boolean, open: () -> java.io.InputStream?): PreparedPhoto? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        // a bounds-only decode always returns null: the sizes it fills in tell whether the file is an image
        (open() ?: return null).use { BitmapFactory.decodeStream(it, null, bounds) }
        val long = max(bounds.outWidth, bounds.outHeight)
        if (long <= 0) {
            Log.w("EditMic", "photo: not an image (${bounds.outMimeType})")
            return null
        }
        var sample = 1
        while (long / (sample * 2) >= EditConst.PHOTO_LONG_EDGE) sample *= 2
        val decoded = open()?.use {
            BitmapFactory.decodeStream(it, null, BitmapFactory.Options().apply { inSampleSize = sample })
        } ?: run {
            Log.w("EditMic", "photo: ${bounds.outMimeType} ${bounds.outWidth}x${bounds.outHeight} did not decode")
            return null
        }
        val orientation = runCatching {
            open()?.use { ExifInterface(it).getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL) }
        }.getOrNull() ?: ExifInterface.ORIENTATION_NORMAL
        var bmp = opaque(upright(scaled(decoded, EditConst.PHOTO_LONG_EDGE), orientation))
        // an Ultra HDR picture: its gain map would be written as a second image, which the server cuts off
        if (android.os.Build.VERSION.SDK_INT >= 34 && bmp.hasGainmap()) bmp.setGainmap(null)
        var quality = EditConst.PHOTO_QUALITY
        while (true) {
            val b64 = jpeg64(bmp, quality)
            if (b64.length <= EditConst.PHOTO_MAX_CHARS) {
                val thumb = scaled(bmp, EditConst.THUMB_EDGE).asImageBitmap()
                return PreparedPhoto(EditPhoto("image/jpeg", b64, fromGallery), thumb)
            }
            if (quality > EditConst.PHOTO_QUALITY_MIN) quality -= 12
            else bmp = scaled(bmp, (max(bmp.width, bmp.height) * 0.8).roundToInt())
            if (max(bmp.width, bmp.height) < EditConst.THUMB_EDGE) return null
        }
    }

    /** JPEG has no alpha: a transparent PNG / WebP goes on white, not on black. */
    private fun opaque(b: Bitmap): Bitmap {
        if (!b.hasAlpha()) return b
        val o = Bitmap.createBitmap(b.width, b.height, Bitmap.Config.ARGB_8888)
        o.eraseColor(android.graphics.Color.WHITE)
        android.graphics.Canvas(o).drawBitmap(b, 0f, 0f, null)
        return o
    }

    private fun jpeg64(b: Bitmap, quality: Int): String {
        val out = ByteArrayOutputStream()
        b.compress(Bitmap.CompressFormat.JPEG, quality, out)
        return Base64.encodeToString(out.toByteArray(), Base64.NO_WRAP)
    }

    /** [b] with its long edge at most [edge] px (the same bitmap when it is already small enough). */
    private fun scaled(b: Bitmap, edge: Int): Bitmap {
        val long = max(b.width, b.height)
        if (long <= edge) return b
        val s = edge.toFloat() / long
        return Bitmap.createScaledBitmap(b, max(1, (b.width * s).roundToInt()), max(1, (b.height * s).roundToInt()), true)
    }

    private fun upright(b: Bitmap, orientation: Int): Bitmap {
        val m = Matrix()
        when (orientation) {
            ExifInterface.ORIENTATION_ROTATE_90 -> m.postRotate(90f)
            ExifInterface.ORIENTATION_ROTATE_180 -> m.postRotate(180f)
            ExifInterface.ORIENTATION_ROTATE_270 -> m.postRotate(270f)
            ExifInterface.ORIENTATION_FLIP_HORIZONTAL -> m.postScale(-1f, 1f)
            ExifInterface.ORIENTATION_FLIP_VERTICAL -> m.postScale(1f, -1f)
            ExifInterface.ORIENTATION_TRANSPOSE -> { m.postRotate(90f); m.postScale(-1f, 1f) }
            ExifInterface.ORIENTATION_TRANSVERSE -> { m.postRotate(270f); m.postScale(-1f, 1f) }
            else -> return b
        }
        return Bitmap.createBitmap(b, 0, 0, b.width, b.height, m, true)
    }
}
