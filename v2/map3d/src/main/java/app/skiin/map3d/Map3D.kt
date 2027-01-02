package app.skiin.map3d

import app.skiin.core.sitedoc.Heights
import android.graphics.Paint
import android.graphics.Typeface
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import kotlinx.coroutines.delay
import app.skiin.core.sitedoc.SiteDoc

/** See [Map3DController.look]. */
data class Look(val e: Double, val n: Double, val distanceM: Double, val headingDeg: Double)

/**
 * Lets a screen move the camera of a [Map3D] it shows: a "whole site" button, a "where am I" button, a friend the
 * map was opened on ([centreOn]).
 */
class Map3DController {
    /** What was asked before the view existed; done when it arrives. Only the last request is kept. */
    private var pending: ((Map3DView) -> Unit)? = null

    internal var view: Map3DView? = null
        set(v) {
            field = v
            if (v != null) pending?.let { it(v) }
            if (v != null) pending = null
            // a layer that drew before the view was there must draw again now that it is
            changed()
        }

    /**
     * Counts the changes of the picture (camera or scene) of the map this controller moves. It is snapshot state,
     * so a layer laid over the map ([MeFace3D]) that reads it while drawing is drawn again exactly when the
     * picture changed, instead of looking at the camera on every frame.
     */
    internal var changes by mutableIntStateOf(0)
        private set

    /** The picture changed. Main thread, as [Map3DView.onChanged]. */
    internal fun changed() {
        changes++
        moves++
    }

    /** [changes] as a plain number: asking for [centreGround] must not make the asker follow the camera. */
    private var moves = 0
    private var centreAt = -1
    private var centre: Pair<Double, Double>? = null
    private val centreXyz = DoubleArray(3)

    private fun on(f: (Map3DView) -> Unit) {
        val v = view
        if (v != null) f(v) else pending = f
    }

    /** The whole site, north up. */
    fun fit() = on { it.fit() }

    /** Look at a point of the site (site metres), from [distanceM] metres or from where the camera is now. */
    fun centreOn(e: Double, n: Double, distanceM: Double? = null) = on { it.centreOn(e, n, distanceM) }

    /**
     * Where the camera looks now: the point in the middle of the screen in site metres (east, north), how far the
     * camera is from it in metres, and its compass heading in degrees. Null before the view exists. Read on the
     * main thread, where the gestures move the camera.
     */
    fun look(): Look? = view?.camera?.let { Look(it.targetX, it.targetY, it.distance, Math.toDegrees(it.yaw)) }

    /**
     * The ground point under the middle of the view, in site metres (east, north): where a cross drawn in the middle
     * of the map stands. Not [look]: in a tilted view the point the camera turns about is not the ground under the
     * middle of the screen ([MapCamera.centreGround]). Null before the view and its ground exist. The sight line is
     * followed only when the picture changed since the last call; otherwise the last answer is given again. Main
     * thread.
     */
    fun centreGround(): Pair<Double, Double>? {
        val cam = view?.camera ?: return null
        if (!cam.hasGround) return null
        if (centreAt != moves) {
            centre = if (cam.centreGround(centreXyz)) Pair(centreXyz[0], centreXyz[1]) else null
            centreAt = moves
        }
        return centre
    }

    /** Look at the whole of [route], from far enough to see it and never nearer than [minDistanceM]. */
    fun show(route: MapRoute, minDistanceM: Double) {
        val b = route.bounds
        val wide = maxOf(b[2] - b[0], b[3] - b[1])
        centreOn((b[0] + b[2]) / 2, (b[1] + b[3]) / 2, maxOf(wide * Map3dRules.ROUTE_VIEW_FACTOR, minDistanceM))
    }
}

/**
 * The mountain in 3D, drawn straight from the site document: snow terrain from [heights], the runs and lifts of
 * [doc], the names of its places, the navigation [route] when there is one, the [friends] of the group, the
 * dashed marks of the user's own [pending] proposals and the skier at [me]. Drag moves, pinch zooms, two fingers
 * turn, and two fingers sliding up or down together tilt.
 *
 * A new [doc] object (the quick edit loop reloads the JSON) rebuilds only the lines and labels: the GL surface
 * and the terrain stay as they are, and the camera does not move.
 */
@Composable
fun Map3D(
    doc: SiteDoc,
    heights: Heights,
    me: MePosition?,
    modifier: Modifier = Modifier,
    controller: Map3DController? = null,
    route: MapRoute? = null,
    friends: List<Friend> = emptyList(),
    /** My own proposals that wait for a decision; by default what the screen above provides ([LocalPendingOverlay]). */
    pending: PendingOverlay? = LocalPendingOverlay.current,
    /** How far outside the lines of the site the camera may look, metres: the point picker's "שולי שטח האתר". */
    reachM: Int = 0,
) {
    var view by remember { mutableStateOf<Map3DView?>(null) }
    var tick by remember { mutableIntStateOf(0) }
    val density = LocalDensity.current.density
    val paints = remember(density) { LabelPaints(density) }
    val layout = remember { LabelLayout() }
    val friendPaints = remember(density) { FriendPaints(density) }
    val pendingPaints = remember(density) { PendingPaints(density) }
    val ordered = remember(friends) { Friend.drawOrder(friends) }
    val plates = remember { FriendPlates() }
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    // the view is made once and its callback with it; the controller of a later composition must still be told
    val told by rememberUpdatedState(controller)

    DisposableEffect(lifecycle, view) {
        val v = view
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) v?.onResume()
            if (event == Lifecycle.Event.ON_PAUSE) v?.onPause()
        }
        lifecycle.addObserver(observer)
        onDispose { lifecycle.removeObserver(observer) }
    }
    val look = Map3dDebug.look
    LaunchedEffect(look, view) { if (look != null) view?.look(look) }
    val measuring = Map3dDebug.fps
    var measured by remember { mutableStateOf("") }
    LaunchedEffect(measuring, view) {
        val v = view ?: return@LaunchedEffect
        v.measuring = measuring
        while (measuring) {
            measured = "%.0f fps   %.1f ms   %d k tri   %d riders".format(v.fps, v.frameMs, v.lastTriangles / 1000, v.lastRiders)
            delay(Map3dRules.FPS_SHOWN_EVERY_MS)
        }
    }
    DisposableEffect(controller, view) {
        controller?.view = view
        onDispose { controller?.view = null }
    }

    Box(modifier) {
        AndroidView(
            factory = { context ->
                Map3DView(context).also { v ->
                    v.onChanged = {
                        tick++
                        told?.changed()
                    }
                    view = v
                }
            },
            update = {
                it.reachM = reachM
                it.setScene(doc, heights)
            },
            modifier = Modifier.fillMaxSize(),
        )
        // names and the skier: 2D over the picture, at the points the camera projects them to. These layers take
        // no touches, they all reach the map under them. The names have a layer of their own, so the pulse of
        // the skier does not lay them out again on every frame. The friends' markers win over the names: their room
        // is kept before the names are laid out, and a friend who moves lays the names out again.
        Canvas(Modifier.fillMaxSize().graphicsLayer()) {
            tick // read, so every camera move redraws the layer
            val v = view ?: return@Canvas
            if (!v.camera.hasGround) return@Canvas
            if (Map3dDebug.off and 32 == 0) {
                if (ordered.isEmpty()) plates.clear() else plates.place(v.camera, ordered, friendPaints.widths(ordered), density)
                drawLabels(v, paints, layout, density, plates)
            }
        }
        if (pending != null && pending.shapes.isNotEmpty()) {
            // under the route and the friends: a mark on the map, not something to follow
            Canvas(Modifier.fillMaxSize()) {
                tick
                val v = view ?: return@Canvas
                if (!v.camera.hasGround) return@Canvas
                drawPending(v, pending, pendingPaints, density)
            }
        }
        if (route != null) {
            Canvas(Modifier.fillMaxSize()) {
                tick
                val v = view ?: return@Canvas
                if (!v.camera.hasGround) return@Canvas
                drawRoute(v, route, density)
            }
        }
        if (ordered.isNotEmpty()) {
            // a handful of markers: projected again on every frame, as the skier is
            Canvas(Modifier.fillMaxSize()) {
                tick
                val v = view ?: return@Canvas
                if (!v.camera.hasGround) return@Canvas
                drawFriends(v.camera, ordered, friendPaints, density)
            }
        }
        if (measuring) {
            Canvas(Modifier.fillMaxSize()) {
                drawContext.canvas.nativeCanvas.drawText(measured, 12f * density, size.height * Map3dRules.FPS_SHOWN_AT, paints.bench)
            }
        }
        if (me != null) {
            // spec 04: the marker pulses while the position is a real one; hollow and still when it is a guess
            val pulse: State<Float>? = if (me.pulse && !me.approximate) {
                rememberInfiniteTransition(label = "me").animateFloat(
                    0f, 1f, infiniteRepeatable(tween(Map3dRules.ME_PULSE_MS, easing = LinearEasing), RepeatMode.Restart), label = "pulse",
                )
            } else null
            Canvas(Modifier.fillMaxSize()) {
                tick
                val v = view ?: return@Canvas
                if (!v.camera.hasGround) return@Canvas
                drawMe(v, me, density, pulse?.value)
            }
        }
    }
}

/** The text styles of the label layer. */
private class LabelPaints(private val dp: Float) {
    private fun text(kind: LabelKind, colour: Int, bold: Boolean) = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textSize = LabelLayout.textSp(kind) * dp
        color = colour
        textAlign = Paint.Align.CENTER
        typeface = if (bold) Typeface.DEFAULT_BOLD else Typeface.DEFAULT
    }

    val major = text(LabelKind.VILLAGE, MapColors.TEXT, true)
    val minor = text(LabelKind.PLACE, MapColors.TEXT, false)
    val food = text(LabelKind.FOOD, MapColors.AMBER, false)
    val lift = text(LabelKind.LIFT, MapColors.LIFT, true)
    val badge = text(LabelKind.RUN, MapColors.WHITE, true)
    /** The dark plate a name stands on, as the name plates of the design: readable on snow and on rock alike. */
    val plate = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = MapColors.BG
        alpha = (Map3dRules.LABEL_PLATE_ALPHA * 255).toInt()
    }
    val bench = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textSize = 13f * dp
        color = MapColors.BG
        typeface = Typeface.MONOSPACE
        setShadowLayer(3f * dp, 0f, 0f, MapColors.WHITE)
    }
    /** Text width per label of the current list, measured once. */
    var widthsFor: List<MapLabel>? = null
    var widths = FloatArray(0)

    fun paintOf(l: MapLabel): Paint = when (l.kind) {
        LabelKind.VILLAGE, LabelKind.PEAK -> major
        LabelKind.LIFT -> lift
        LabelKind.RUN -> badge
        LabelKind.FOOD -> food
        else -> minor
    }
}

/**
 * The names over the picture. The list is sorted most important first, and a name is drawn only where no name
 * before it stands and no marker of [friends] is, so nothing is ever written over something else; what shows at
 * all depends on the kind of the name and on how big the ground under it is on the screen.
 */
private fun DrawScope.drawLabels(v: Map3DView, paints: LabelPaints, layout: LabelLayout, density: Float, friends: FriendPlates) {
    val cam = v.camera
    val labels = v.labels
    if (paints.widthsFor !== labels) {
        paints.widths = FloatArray(labels.size) { paints.paintOf(labels[it]).measureText(labels[it].text) }
        paints.widthsFor = labels
    }
    val canvas = drawContext.canvas.nativeCanvas
    val padY = Map3dRules.LABEL_PLATE_PAD_Y_DP * density
    val dot = Map3dRules.LABEL_DOT_DP * density
    val n = layout.lay(cam, labels, paints.widths, density, friends)
    for (i in 0 until n) {
        val k = layout.shown[i]
        val l = labels[k]
        val x = layout.at[i * 2]
        val y = layout.at[i * 2 + 1]
        val paint = paints.paintOf(l)
        val w = paints.widths[k]
        if (l.kind == LabelKind.RUN) {
            // a run number in a disc of its grade, as on the design
            val r = LabelLayout.discRadius(w, density)
            drawCircle(Color(MapColors.WHITE), r + 1.5f * density, Offset(x, y))
            drawCircle(Color(l.colour), r, Offset(x, y))
            canvas.drawText(l.text, x, y + paint.textSize * 0.36f, paint)
        } else {
            // a name on a dark plate, over a dot that marks the place
            val high = LabelLayout.plateHeight(l.kind, density)
            val bottom = y - dot - Map3dRules.LABEL_STEM_DP * density
            val half = w / 2 + Map3dRules.LABEL_PLATE_PAD_X_DP * density
            drawCircle(Color(MapColors.BG), dot + 1.2f * density, Offset(x, y))
            drawCircle(Color(l.colour), dot, Offset(x, y))
            canvas.drawRoundRect(x - half, bottom - high, x + half, bottom, high / 2, high / 2, paints.plate)
            canvas.drawText(l.text, x, bottom - padY - paint.textSize * 0.16f, paint)
        }
    }
}

/**
 * The navigation route over the picture: every stretch draped on the ground, a light edge round its colour, the
 * parts a ridge hides drawn faint, and a ring at the destination.
 */
private fun DrawScope.drawRoute(v: Map3DView, route: MapRoute, density: Float) {
    val cam = v.camera
    val p = DoubleArray(3)
    val edge = Color(MapColors.WHITE)
    val dash = PathEffect.dashPathEffect(floatArrayOf(Map3dRules.ROUTE_DASH_DP * density, Map3dRules.ROUTE_DASH_DP * density))
    for ((k, pts) in route.dense.withIndex()) {
        val line = route.lines[k]
        val seen = Path()
        val hidden = Path()
        var last: Offset? = null
        var i = 0
        while (i + 1 < pts.size) {
            val x = pts[i]
            val y = pts[i + 1]
            val z = cam.groundHeight(x, y) + Map3dRules.ROUTE_HEIGHT_M
            i += 2
            if (!cam.project(x, y, z, p)) {
                last = null
                continue
            }
            val at = Offset(p[0].toFloat(), p[1].toFloat())
            val from = last
            if (from != null) {
                val path = if (cam.sees(x, y, z)) seen else hidden
                path.moveTo(from.x, from.y)
                path.lineTo(at.x, at.y)
            }
            last = at
        }
        val colour = Color(line.colour)
        val effect = if (line.dashed) dash else null
        fun stroke(dp: Float) = Stroke(dp * density, cap = if (line.dashed) StrokeCap.Butt else StrokeCap.Round, join = StrokeJoin.Round, pathEffect = effect)
        drawPath(hidden, colour.copy(alpha = Map3dRules.ROUTE_HIDDEN_ALPHA), style = stroke(Map3dRules.ROUTE_CORE_DP))
        if (!line.dashed) drawPath(seen, edge, style = stroke(Map3dRules.ROUTE_EDGE_DP))
        drawPath(seen, colour, style = stroke(Map3dRules.ROUTE_CORE_DP))
    }
    val z = cam.groundHeight(route.endE, route.endN) + Map3dRules.ROUTE_HEIGHT_M
    if (cam.project(route.endE, route.endN, z, p)) {
        val at = Offset(p[0].toFloat(), p[1].toFloat())
        val alpha = if (cam.sees(route.endE, route.endN, z)) 1f else Map3dRules.ROUTE_HIDDEN_ALPHA
        drawCircle(edge.copy(alpha = alpha), Map3dRules.ROUTE_END_DP * density, at)
        drawCircle(Color(MapColors.AMBER).copy(alpha = alpha), (Map3dRules.ROUTE_END_DP - 2.5f) * density, at)
        drawCircle(edge.copy(alpha = alpha), (Map3dRules.ROUTE_END_DP - 6f) * density, at)
    }
}

/**
 * The skier: a ringed dot with a halo, and a ring that grows out of it and fades ([pulse] 0..1, null for none);
 * hollow when the position is a guess, faint when a ridge hides it.
 */
private fun DrawScope.drawMe(v: Map3DView, me: MePosition, density: Float, pulse: Float?) {
    val p = DoubleArray(3)
    // the same answer the figure over the marker gets (MeFace3D)
    val alpha = meSpot(v.camera, me.e, me.n, p)
    if (alpha == 0f) return
    val at = Offset(p[0].toFloat(), p[1].toFloat())
    val primary = Color(MapColors.PRIMARY)
    val white = Color(MapColors.WHITE)
    drawCircle(primary.copy(alpha = 0.25f * alpha), Map3dRules.ME_HALO_DP * density, at)
    if (pulse != null) {
        val r = (Map3dRules.ME_RING_DP + (Map3dRules.ME_PULSE_DP - Map3dRules.ME_RING_DP) * pulse) * density
        drawCircle(primary.copy(alpha = 0.6f * (1f - pulse) * alpha), r, at, style = Stroke(2f * density))
    }
    if (me.approximate) {
        drawCircle(white.copy(alpha = alpha), Map3dRules.ME_HOLLOW_DP * density, at, style = Stroke(Map3dRules.ME_HOLLOW_STROKE_DP * density))
    } else {
        drawCircle(white.copy(alpha = alpha), Map3dRules.ME_RING_DP * density, at)
        drawCircle(primary.copy(alpha = alpha), Map3dRules.ME_DOT_DP * density, at)
    }
}
