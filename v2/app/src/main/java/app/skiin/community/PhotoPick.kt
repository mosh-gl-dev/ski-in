package app.skiin.community

import android.content.ActivityNotFoundException
import android.content.ContentResolver
import android.net.Uri
import android.util.Base64
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.core.content.FileProvider
import app.skiin.map.edit.EditConst
import app.skiin.map.edit.EditPhotoPrep
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

/**
 * A photo of the form, ready to send: [data] is the JPEG in base64, at most 1,600 px on its long side and encoded
 * again from its pixels, so nothing of the original file (position, time, camera) is in it. [thumb] is its small
 * picture for the form.
 */
class PickedPhoto(val id: Long, val data: String, val thumb: ImageBitmap?)

/** The photos of each site's form, kept while the app runs like the rest of the draft (AddInfoRoute, AddDrafts). */
internal object PhotoDrafts {
    val bySite = HashMap<String, List<PickedPhoto>>()
    private var next = 0L

    @Synchronized
    fun id(): Long = next++
}

/** The two ways a photo comes into the form: [gallery] with the number of photos that still fit, and [camera]. */
internal class PhotoPickers(val gallery: (room: Int) -> Unit, val camera: () -> Unit)

/** The camera's file, in the folder the map editor's FileProvider already shares (res/xml/edit_photo_paths.xml). */
private const val SHOT_FILE = "community_shot.jpg"

/**
 * One file -> a photo of the form, or null when it is not a picture that can be read. The map editor's preparation
 * is used as it is (map/edit/EditPhotoPrep.kt: decoded, turned upright, made small, encoded again without EXIF);
 * the result is checked once more for a part that could carry a position before it is kept. Blocking.
 */
internal fun preparePhoto(cr: ContentResolver, uri: Uri, fromGallery: Boolean): PickedPhoto? {
    val p = EditPhotoPrep.fromUri(cr, uri, fromGallery) ?: return null
    val bytes = try {
        Base64.decode(p.photo.data, Base64.NO_WRAP)
    } catch (e: IllegalArgumentException) {
        return null
    }
    if (!PhotoRules.clean(bytes)) return null
    return PickedPhoto(PhotoDrafts.id(), p.photo.data, p.thumb)
}

/**
 * The system photo picker (no storage permission) and the phone's camera app writing into our cache through the
 * FileProvider (no CAMERA permission). [onPhotos] gets the photos that were read and how many were not; [onBusy]
 * is told while they are being made small; [onNoApp] when the phone has nothing to pick a photo with.
 */
@Composable
internal fun rememberPhotoPickers(onPhotos: (List<PickedPhoto>, Int) -> Unit, onBusy: (Boolean) -> Unit, onNoApp: () -> Unit): PhotoPickers {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val resolver = context.applicationContext.contentResolver
    val shot = remember(context) { File(File(context.cacheDir, EditConst.PHOTO_DIR), SHOT_FILE) }
    val photos by rememberUpdatedState(onPhotos)
    val busy by rememberUpdatedState(onBusy)
    val noApp by rememberUpdatedState(onNoApp)

    fun take(uris: List<Uri>, fromGallery: Boolean) {
        if (uris.isEmpty()) return
        busy(true)
        scope.launch {
            val out = try {
                withContext(Dispatchers.IO) {
                    try {
                        uris.take(PhotoRules.MAX_PHOTOS).map { preparePhoto(resolver, it, fromGallery) }
                    } finally {
                        if (!fromGallery) shot.delete()        // the shot is read once and never left in the cache
                    }
                }
            } finally {
                busy(false)
            }
            photos(out.filterNotNull(), out.count { it == null })
        }
    }

    val one = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
        if (uri != null) take(listOf(uri), fromGallery = true)
    }
    val many = rememberLauncherForActivityResult(ActivityResultContracts.PickMultipleVisualMedia(PhotoRules.MAX_PHOTOS)) { uris ->
        take(uris, fromGallery = true)
    }
    val camera = rememberLauncherForActivityResult(ActivityResultContracts.TakePicture()) { ok ->
        when {
            ok && shot.length() > 0 -> take(listOf(Uri.fromFile(shot)), fromGallery = false)
            ok -> {                                            // a camera app that ignored the file: a clear failure
                shot.delete()
                photos(emptyList(), 1)
            }
            else -> shot.delete()
        }
    }
    // a shot left by a process death (the camera open when Android ended the app) is never read
    var cleared by rememberSaveable { mutableStateOf(false) }
    LaunchedEffect(Unit) {
        if (!cleared) {
            cleared = true
            withContext(Dispatchers.IO) { shot.delete() }
        }
    }

    val pick: (Int) -> Unit = { room ->
        try {
            val request = PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)
            if (room > 1) many.launch(request) else one.launch(request)
        } catch (_: ActivityNotFoundException) {
            noApp()
        }
    }
    val shoot: () -> Unit = {
        try {
            shot.parentFile?.mkdirs()
            shot.delete()                                      // never an older shot as this one
            camera.launch(FileProvider.getUriForFile(context, context.packageName + EditConst.PHOTO_AUTHORITY_SUFFIX, shot))
        } catch (_: ActivityNotFoundException) {
            pick(1)                                            // no camera app: the picker instead
        } catch (_: IllegalArgumentException) {
            pick(1)                                            // no FileProvider for this build
        } catch (_: SecurityException) {
            pick(1)
        }
    }
    return PhotoPickers(pick, shoot)
}
