package app.skiin.map3d

import android.graphics.Paint
import android.graphics.Typeface
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.nativeCanvas

/**
 * One object of a map change the user proposed and that waits for a decision: its [lines] in site metres
 * (e0, n0, e1, n1, ...) are drawn dashed; an object that is a point ([point], with [pointE] / [pointN]) gets a
 * dashed ring instead; the tag stands at [tagE] / [tagN].
 */
class PendingShape(
    val lines: List<IntArray>, val tagE: Double, val tagN: Double,
    val point: Boolean = false, val pointE: Double = 0.0, val pointN: Double = 0.0,
)

/**
 * The user's own proposals that wait for a decision, as both map views mark them (spec 11, "דבר אל המפה": dashed,
 * with the tag "ממתין לאישור", on the proposer's map only). [tag] is that text, ready to show.
 */
class PendingOverlay(val shapes: List<PendingShape>, val tag: String) {
    /** Every line with a point at least every [Map3dRules.ROUTE_STEP_M] metres, so it follows the ground in 3D. */
    internal val dense: List<List<DoubleArray>> by lazy { shapes.map { s -> s.lines.map { MapRoute.densify(it, Map3dRules.ROUTE_STEP_M) } } }
}

/**
 * The marks of the waiting proposals for the map under it. A composition local, so the screen that knows the
 * proposals hands them to whichever map view is open without the map screen in between having to pass them on;
 * [Map3D] reads it as the default of its `pending` parameter. Null: nothing waits.
 */
val LocalPendingOverlay = compositionLocalOf<PendingOverlay?> { null }

/** The text style and the plate of the tag "ממתין לאישור". */
class PendingPaints(density: Float) {
    val text = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textSize = Map3dRules.PENDING_TAG_SP * density
        color = MapColors.AMBER
        textAlign = Paint.Align.CENTER
        typeface = Typeface.DEFAULT_BOLD
    }
    val plate = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = MapColors.BG
        alpha = (Map3dRules.LABEL_PLATE_ALPHA * 255).toInt()
    }
    private var measured: String? = null
    private var width = 0f

    /** The width of [tag], measured once per text. */
    fun widthOf(tag: String): Float {
        if (measured != tag) {
            width = text.measureText(tag)
            measured = tag
        }
        return width
    }
}

/** The dashed stroke of a waiting proposal: [widthPx] wide, dash and gap of [Map3dRules.PENDING_DASH_DP]. */
fun pendingStroke(widthPx: Float, dashPx: Float): Stroke =
    Stroke(widthPx, cap = StrokeCap.Butt, join = StrokeJoin.Round, pathEffect = PathEffect.dashPathEffect(floatArrayOf(dashPx, dashPx)))

/**
 * The tag on its dark plate, centred over the screen point ([x], [y]) and lifted clear of the line it names. Both
 * map views draw it with this, so the tag looks the same on each.
 */
fun DrawScope.drawPendingTag(x: Float, y: Float, tag: String, paints: PendingPaints, density: Float, alpha: Float = 1f) {
    val canvas = drawContext.canvas.nativeCanvas
    val padX = Map3dRules.LABEL_PLATE_PAD_X_DP * density
    val padY = Map3dRules.LABEL_PLATE_PAD_Y_DP * density
    val high = paints.text.textSize + 2 * padY
    val bottom = y - Map3dRules.PENDING_TAG_RISE_DP * density
    val half = paints.widthOf(tag) / 2 + padX
    val textAlpha = paints.text.alpha
    val plateAlpha = paints.plate.alpha
    paints.text.alpha = (textAlpha * alpha).toInt()
    paints.plate.alpha = (plateAlpha * alpha).toInt()
    canvas.drawRoundRect(x - half, bottom - high, x + half, bottom, high / 2, high / 2, paints.plate)
    canvas.drawText(tag, x, bottom - padY - paints.text.textSize * 0.16f, paints.text)
    paints.text.alpha = textAlpha
    paints.plate.alpha = plateAlpha
}

/** The dashed ring round a point object of a waiting proposal, at the screen point [at]. */
fun DrawScope.drawPendingRing(at: Offset, density: Float, alpha: Float = 1f) {
    val dash = Map3dRules.PENDING_RING_DASH_DP * density
    val r = Map3dRules.PENDING_RING_DP * density
    drawCircle(Color(MapColors.WHITE).copy(alpha = alpha), r, at, style = pendingStroke(Map3dRules.PENDING_EDGE_DP * density, dash))
    drawCircle(Color(MapColors.AMBER).copy(alpha = alpha), r, at, style = pendingStroke(Map3dRules.PENDING_CORE_DP * density, dash))
}

/**
 * The waiting proposals over the 3D picture: every line draped on the ground and dashed (amber on a light edge, the
 * parts a ridge hides faint), a dashed ring round a point, and the tag over each.
 */
internal fun DrawScope.drawPending(v: Map3DView, pending: PendingOverlay, paints: PendingPaints, density: Float) {
    val cam = v.camera
    val p = DoubleArray(3)
    val amber = Color(MapColors.AMBER)
    val edge = Color(MapColors.WHITE)
    val dash = Map3dRules.PENDING_DASH_DP * density
    for ((k, shape) in pending.shapes.withIndex()) {
        for (pts in pending.dense[k]) {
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
            drawPath(hidden, amber.copy(alpha = Map3dRules.ROUTE_HIDDEN_ALPHA), style = pendingStroke(Map3dRules.PENDING_CORE_DP * density, dash))
            drawPath(seen, edge, style = pendingStroke(Map3dRules.PENDING_EDGE_DP * density, dash))
            drawPath(seen, amber, style = pendingStroke(Map3dRules.PENDING_CORE_DP * density, dash))
        }
        if (shape.point) {
            val z = cam.groundHeight(shape.pointE, shape.pointN) + Map3dRules.ROUTE_HEIGHT_M
            if (cam.project(shape.pointE, shape.pointN, z, p)) {
                val alpha = if (cam.sees(shape.pointE, shape.pointN, z)) 1f else Map3dRules.ROUTE_HIDDEN_ALPHA
                drawPendingRing(Offset(p[0].toFloat(), p[1].toFloat()), density, alpha)
            }
        }
        val z = cam.groundHeight(shape.tagE, shape.tagN) + Map3dRules.ROUTE_HEIGHT_M
        if (cam.project(shape.tagE, shape.tagN, z, p)) {
            val alpha = if (cam.sees(shape.tagE, shape.tagN, z)) 1f else Map3dRules.ROUTE_HIDDEN_ALPHA
            drawPendingTag(p[0].toFloat(), p[1].toFloat(), pending.tag, paints, density, alpha)
        }
    }
}
