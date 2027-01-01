package app.skiin.avatar

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.compose.LifecycleResumeEffect
import app.skiin.core.avatar.Avatar
import app.skiin.map3d.avatar.AvatarView
import app.skiin.map3d.avatar.AvatarViewRules
import app.skiin.map3d.avatar.SkierFlat
import app.skiin.ui.Ink
import kotlinx.coroutines.delay
import kotlin.math.roundToInt

/** The sky and the snow behind the figure, from the theme; the GL view paints the same four colours. */
private val backdrop = Brush.verticalGradient(
    0f to Ink.SkyTop, (1f - AvatarViewRules.SNOW_LINE) to Ink.SkyLow,
    (1f - AvatarViewRules.SNOW_LINE) to Ink.SnowShade, 1f to Ink.SnowLight,
)

/**
 * The figure of [avatar] turning in 3D (spec 05, "התצוגה המקדימה היא הדמות התלת-ממדית הקיימת של האפליקציה"). While
 * the 3D view loads only the backdrop shows; if it is not drawn within [AvatarUi.READY_MAX_MS], or the phone cannot
 * draw it, the same figure is drawn flat, and a sideways drag turns that one too. A tap does nothing.
 */
@Composable
fun AvatarPreview(avatar: Avatar, description: String, modifier: Modifier = Modifier) {
    val context = LocalContext.current
    var ready by remember { mutableStateOf(false) }
    // A phone without OpenGL ES 3 gets the flat figure from the first frame and the 3D view is never made: a GL
    // view without a renderer fails once it is attached to the window.
    val can3d = remember { AvatarView.supported(context) }
    var failed by remember { mutableStateOf(!can3d) }
    var late by remember { mutableStateOf(false) }
    val view: AvatarView? = remember {
        if (!can3d) null else AvatarView(context).apply {
            backdrop(Ink.SkyTop.toArgb(), Ink.SkyLow.toArgb(), Ink.SnowShade.toArgb(), Ink.SnowLight.toArgb())
            onReady = { ready = true }
            onFailed = { failed = true }
        }
    }
    DisposableEffect(view) {
        onDispose {
            view?.onReady = null
            view?.onFailed = null
        }
    }
    LaunchedEffect(Unit) {
        delay(AvatarUi.READY_MAX_MS)
        late = true
    }
    // a choice shows on the next frame, well within the 100 ms spec 05 allows
    LaunchedEffect(avatar) { view?.show(avatar) }
    LifecycleResumeEffect(view) {
        view?.onResume()
        onPauseOrDispose { view?.onPause() }
    }
    Box(modifier.background(backdrop).semantics { contentDescription = description }) {
        if (view != null && !failed) {
            val gl: AvatarView = view
            AndroidView({ gl }, Modifier.fillMaxSize())
        }
        when {
            failed || (late && !ready) -> FlatFigure(avatar, Modifier.fillMaxSize().background(backdrop))
            !ready -> Box(Modifier.fillMaxSize().background(backdrop))   // the backdrop only, over the empty surface
        }
    }
}

/** The figure without OpenGL ([SkierFlat]) on a bitmap, turned by a sideways drag. */
@Composable
private fun FlatFigure(avatar: Avatar, modifier: Modifier) {
    val dp = LocalDensity.current.density
    var size by remember { mutableStateOf(IntSize.Zero) }
    var yaw by remember { mutableFloatStateOf(AvatarViewRules.START_YAW_DEG) }
    val step = (yaw / AvatarUi.FLAT_STEP_DEG).roundToInt()
    val picture = remember(avatar, step, size) {
        if (size.width <= 0 || size.height <= 0) null else draw(avatar, step * AvatarUi.FLAT_STEP_DEG, size)
    }
    Box(
        modifier.onSizeChanged { size = it }.pointerInput(Unit) {
            detectHorizontalDragGestures { _, dx -> yaw = (yaw + dx / dp * AvatarViewRules.DRAG_DEG_PER_DP) % 360f }
        },
    ) {
        if (picture != null) Image(picture.asImageBitmap(), null, Modifier.fillMaxSize())
    }
}

private fun draw(avatar: Avatar, yaw: Float, size: IntSize): Bitmap {
    val flat = SkierFlat(avatar, yaw, size.width, size.height)
    val bmp = Bitmap.createBitmap(size.width, size.height, Bitmap.Config.ARGB_8888)
    Canvas(bmp).drawVertices(
        Canvas.VertexMode.TRIANGLES, flat.xy.size, flat.xy, 0, null, 0, flat.colours, 0, null, 0, 0,
        Paint(Paint.ANTI_ALIAS_FLAG),
    )
    return bmp
}
