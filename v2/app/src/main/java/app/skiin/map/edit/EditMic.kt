/**
 * The AI map edit on the map screen: a floating microphone button.
 *
 * For the screen owner — one line inside MapScreen's full-screen Box, after the map and the overlays (last, so it is
 * on top and its back handler wins):
 *
 *     EditMic(MapModel.SITE, focus = { <the map's centre mark in site metres> }, me = { me?.let { Pt(it.e, it.n) } },
 *             onDoc = { mapStore.applyFolded(it) })
 *
 *   e.g. in the view from above focus = { Pt(top.centre.x.toDouble(), -top.centre.y.toDouble()) } (TopMapState.centre
 *   is east, -north); in 3D the point the camera looks at. `applyFolded` does not exist yet: it is MapStore's to add
 *   (SiteDocParser.parse(json) into model.loaded, keeping the last good doc on error). onDoc is called on the main
 *   thread: parse the JSON off it (Dispatchers.Default / IO), the doc is a few hundred kB.
 *
 * - `Pt` is app.skiin.core.sitedoc.ops.Pt (Double e / n, site metres; sent rounded half-up to whole metres). No
 *   lat/lon ever leaves the phone, only these metres and object ids. A NaN or infinite point counts as unknown.
 * - `focus` = the point the user means by "this / here" (the centre of the view or a long-pressed point); `me` =
 *   this phone's position already converted to site metres. Both are read when a request is sent; null = unknown.
 * - `onDoc` gets the folded doc JSON (base + the personal layer, core Render.renderText) right after an accept or an
 *   undo, once at start when the personal layer has edits (so they survive a restart, and again a few seconds later
 *   in case MapStore's own first load lands after it), and again when the base doc file or the personal file
 *   changes by content. Parse it with SiteDocParser and keep the last good doc on error.
 *   The clean fix for the start race and for the plan / day screens (they show MapModel without EditMic): fold in
 *   MapStore.load with [EditFold.apply] (one line, see there); then onDoc only matters after accept / undo.
 * - It fills the space it is given (pass no size modifier) and only takes touches where it draws (its cards and the
 *   "חושב…" pill swallow every touch, so nothing reaches the map under them): the button sits at the bottom end
 *   corner above the bottom row of pills, the cards at the bottom, inside the safe drawing area (system bars,
 *   cutout, keyboard).
 * - System back closes its card / text box / "חושב…" first (BackHandler, enabled only while one is open).
 * - Its state lives in an activity-scoped ViewModel ([EditMicStore]): rotation keeps a proposal or a request.
 *
 * Needs (other session): the INTERNET permission and debug cleartext for 127.0.0.1 (without them the cards say so
 * in Hebrew); the assets edit/rules.json (else the button is shown disabled with the reason), edit/ops_schema.json,
 * edit/batch_schema.json, edit/models.json; `adb reverse tcp:8787 tcp:8787` with the PC harness running
 * (`python -I -X utf8 tools/ai/edit_harness.py serve --port 8787 [--dry]`). In --dry the harness only knows the
 * sentences of data-sources/ai/dry_responses.jsonl; a tapped answer to its question is a new sentence it does not
 * know, so it answers with its "no recorded answer" question (the real model takes the pick from the turns).
 */
package app.skiin.map.edit

import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.Intent
import android.os.SystemClock
import android.speech.RecognizerIntent
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.core.content.FileProvider
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import app.skiin.core.sitedoc.ops.Pt
import app.skiin.core.sitedoc.ops.edit.EditClient
import java.io.File
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * The floating microphone of the AI map edit for [site]. Tap: speak (Hebrew, the phone's speech recognizer, no
 * RECORD_AUDIO permission); long press or the keyboard chip: type. The request goes to the edit service with only
 * site metres and ids; the answer is validated on the phone (core DocOps) and shown as a card to accept or cancel.
 * Accepted edits go to the personal layer, filesDir/edits/<site>.ops.jsonl, and the folded doc to [onDoc].
 */
@Composable
fun EditMic(
    site: String,
    focus: () -> Pt?,
    me: () -> Pt?,
    onDoc: (foldedDocJson: String) -> Unit,
    modifier: Modifier = Modifier,
    view: () -> EditView? = { null },
    /** Today's clean track on this site (DayReader's DayStory.track); it raises a report's weight, and never leaves the phone. */
    track: () -> List<app.skiin.core.day.TrackPart> = { emptyList() },
    /** "ההצעות שלי" (spec 11): opens "התרומות שלי"; by default what the route above provides ([LocalEditMyItems]). */
    onMyItems: (() -> Unit)? = LocalEditMyItems.current,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val model = remember(site, context) {
        EditMicStore.of(context)?.model(site, context)
            ?: EditMicModel(site, AndroidEditFiles(context), EditTransports.client(context), scope)
    }
    SideEffect {
        model.focus = focus
        model.me = me
        model.track = track
        model.view = view
        model.onDoc = onDoc
    }
    // the file watch runs only while the screen is STARTED (no polling in the background), and checks at once on return
    val lifecycle = LocalLifecycleOwner.current
    LaunchedEffect(model, lifecycle) { lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) { model.run() } }
    BackHandler(enabled = model.backCloses) { model.dismiss() }
    EditDebugHook(model)                                       // debug builds only: drive it from the PC over adb

    var launchedAt by rememberSaveable { mutableLongStateOf(0L) }
    val speech = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { r ->
        when (r.resultCode) {
            Activity.RESULT_OK -> {
                val words = r.data?.getStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS)?.firstOrNull()
                if (words.isNullOrBlank()) model.notHeard() else model.say(words)
            }
            // the user backed out (nothing happens), unless it closed before it could have listened
            Activity.RESULT_CANCELED ->
                if (launchedAt != 0L && SystemClock.elapsedRealtime() - launchedAt < EditConst.SPEECH_DEAD_MS) model.speechDead()
            RecognizerIntent.RESULT_NETWORK_ERROR, RecognizerIntent.RESULT_SERVER_ERROR -> model.speechNoNetwork()
            else -> model.notHeard()                           // no match, audio or client error
        }
        launchedAt = 0L
    }
    val listen = {
        if (!model.voice) model.openText()
        else try {
            launchedAt = SystemClock.elapsedRealtime()
            speech.launch(speechIntent())
        } catch (_: ActivityNotFoundException) {
            model.noRecognizer()
        } catch (_: SecurityException) {
            model.noRecognizer()
        }
    }

    // a photo: the phone's camera app writes into our cache through FileProvider (no CAMERA permission), or the
    // system photo picker (no storage permission); either way the file is read, re-encoded and the shot deleted
    val shot = remember(context) { File(File(context.cacheDir, EditConst.PHOTO_DIR), EditConst.PHOTO_FILE) }
    val resolver = context.applicationContext.contentResolver
    val gallery = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
        if (uri != null) model.photo { EditPhotoPrep.fromUri(resolver, uri, fromGallery = true) }
    }
    val pickPhoto = {
        try {
            gallery.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
        } catch (_: ActivityNotFoundException) {
            model.noPhotoApp()
        }
    }
    val camera = rememberLauncherForActivityResult(ActivityResultContracts.TakePicture()) { ok ->
        when {
            // read once and delete at once (a camera app that ignored the output file leaves it empty: a clear failure)
            ok && shot.length() > 0 -> model.photo {
                try { EditPhotoPrep.fromUri(resolver, android.net.Uri.fromFile(shot), fromGallery = false) } finally { shot.delete() }
            }
            ok -> {
                shot.delete()
                model.photo { null }
            }
            else -> shot.delete()
        }
    }
    // a shot left by a process death (camera open when Android killed the app) is never read: cleared on a fresh start
    var cleared by rememberSaveable { mutableStateOf(false) }
    LaunchedEffect(Unit) {
        if (!cleared) {
            cleared = true
            kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { shot.parentFile?.listFiles()?.forEach { it.delete() } }
        }
    }
    val takePhoto = {
        try {
            shot.parentFile?.mkdirs()
            shot.delete()                                      // never an older shot as this one
            camera.launch(FileProvider.getUriForFile(context, context.packageName + EditConst.PHOTO_AUTHORITY_SUFFIX, shot))
        } catch (_: ActivityNotFoundException) {
            pickPhoto()                                        // no camera app: the gallery instead
        } catch (_: IllegalArgumentException) {
            pickPhoto()                                        // no FileProvider for this build
        } catch (_: SecurityException) {
            pickPhoto()
        }
    }

    // how much of this box the system bars, the cutout or the keyboard cover at the bottom (insets are not consumed
    // above us, and the box may or may not reach the bottom of the window); the sides are padded by the same insets
    val density = LocalDensity.current
    val view = LocalView.current
    val coverPx = WindowInsets.safeDrawing.getBottom(density)
    var belowPx by remember { mutableIntStateOf(0) }
    val inset = with(density) { max(0, coverPx - belowPx).toDp() }

    EditMicContent(
        ui = model.ui, undoOpen = model.undoOpen, voice = model.voice,
        act = MicActions(
            onMic = listen, onKeyboard = model::openText, onSend = { model.say(it) }, onPick = model::pick,
            onAccept = model::accept, onReject = model::reject, onUndo = model::undo, onCancel = model::cancel,
            onDismiss = model::dismiss, onRetry = model::retry, onOff = model::explainOff,
            onCamera = takePhoto, onGallery = pickPhoto, onSendPhoto = model::sendPhoto,
            onMyItems = onMyItems,
        ),
        photoThumb = model.photoThumb,
        modifier = modifier
            .onGloballyPositioned { c -> belowPx = max(0, view.rootView.height - c.boundsInWindow().bottom.roundToInt()) }
            .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal)),
        bottomInset = inset,
    )
}

private fun speechIntent() = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
    putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
    putExtra(RecognizerIntent.EXTRA_LANGUAGE, EditConst.SPEECH_LANG)
    putExtra(RecognizerIntent.EXTRA_LANGUAGE_PREFERENCE, EditConst.SPEECH_LANG)
    putExtra(RecognizerIntent.EXTRA_PROMPT, EditTexts.SPEECH_PROMPT)
    putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 1)
}
