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
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.core.content.FileProvider
import app.skiin.map.edit.EditConst
import app.skiin.map.edit.EditPhotoPrep
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * A photo of the form, ready to send: [data] is the JPEG in base64, at most 1,600 px on its long side and encoded
 * again from its pixels, so nothing of the original file (position, time, camera) is in it. [thumb] is its small
 * picture for the form. [cid] is the id the server will know it by, given here once: however often the form is
 * sent, the same photo goes with the same id and is kept once.
 */
class PickedPhoto(val id: Long, val cid: String, val data: String, val thumb: ImageBitmap?)

/** The two ways a photo comes into the form: [gallery] with the number of photos that still fit, and [camera]. */
internal class PhotoPickers(val gallery: (room: Int) -> Unit, val camera: () -> Unit)

/**
 * One file -> a photo of the form and its JPEG bytes, or null when it is not a picture that can be read. The map
 * editor's preparation is used as it is (map/edit/EditPhotoPrep.kt: decoded, turned upright, made small, encoded
 * again without EXIF). What it gives is cut back to the picture alone ([PhotoRules.pixelsOnly]: a phone that keeps
 * Ultra HDR photos encodes a note and a second picture into the file again), and is checked once more for a part
 * that could carry a position before it is kept. Blocking.
 */
internal fun preparePhoto(cr: ContentResolver, uri: Uri, fromGallery: Boolean): Pair<PickedPhoto, ByteArray>? {
    val p = EditPhotoPrep.fromUri(cr, uri, fromGallery) ?: return null
    val bytes = try {
        Base64.decode(p.photo.data, Base64.NO_WRAP)
    } catch (e: IllegalArgumentException) {
        return null
    }
    val picture = PhotoRules.pixelsOnly(bytes) ?: return null
    if (!PhotoRules.clean(picture)) return null
    val data = if (picture.size == bytes.size) p.photo.data else Base64.encodeToString(picture, Base64.NO_WRAP)
    return PickedPhoto(PhotoDrafts.id(), PhotoDrafts.newCid(), data, p.thumb) to picture
}

/**
 * The system photo picker (no storage permission) and the phone's camera app writing into our cache through the
 * FileProvider (no CAMERA permission), for the form of [site]. What was picked is handed to [PhotoDrafts], which
 * makes it small apart from this screen and puts the photos into the form's draft: turning the phone while they
 * are being prepared loses nothing. [onLeave] is called just before the picker or the camera covers the app (the
 * form writes its text down); [onNoApp] when the phone has nothing to pick a photo with.
 */
@Composable
internal fun rememberPhotoPickers(site: String, onLeave: () -> Unit, onNoApp: () -> Unit): PhotoPickers {
    val context = LocalContext.current
    val appContext = context.applicationContext
    val leave by rememberUpdatedState(onLeave)
    val noApp by rememberUpdatedState(onNoApp)

    val one = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
        if (uri != null) PhotoDrafts.prepare(appContext, site, listOf(uri), fromGallery = true)
    }
    val many = rememberLauncherForActivityResult(ActivityResultContracts.PickMultipleVisualMedia(PhotoRules.MAX_PHOTOS)) { uris ->
        PhotoDrafts.prepare(appContext, site, uris, fromGallery = true)
    }
    val camera = rememberLauncherForActivityResult(ActivityResultContracts.TakePicture()) { ok ->
        PhotoDrafts.shot(appContext, site, ok)
    }
    // a shot left by a process death (the camera open when Android ended the app) is taken into its form or deleted
    LaunchedEffect(Unit) {
        withContext(Dispatchers.IO) { PhotoDrafts.recoverShot(appContext) }
    }

    val pick: (Int) -> Unit = { room ->
        try {
            leave()
            val request = PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)
            if (room > 1) many.launch(request) else one.launch(request)
        } catch (_: ActivityNotFoundException) {
            noApp()
        }
    }
    val shoot: () -> Unit = {
        try {
            leave()
            val shot = PhotoDrafts.shotStart(appContext, site)
            camera.launch(FileProvider.getUriForFile(context, context.packageName + EditConst.PHOTO_AUTHORITY_SUFFIX, shot))
        } catch (_: ActivityNotFoundException) {
            PhotoDrafts.shotDone(appContext)
            pick(1)                                            // no camera app: the picker instead
        } catch (_: IllegalArgumentException) {
            PhotoDrafts.shotDone(appContext)
            pick(1)                                            // no FileProvider for this build
        } catch (_: SecurityException) {
            PhotoDrafts.shotDone(appContext)
            pick(1)
        }
    }
    return PhotoPickers(pick, shoot)
}
