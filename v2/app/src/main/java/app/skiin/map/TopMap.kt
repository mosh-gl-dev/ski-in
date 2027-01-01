package app.skiin.map

import android.graphics.Paint
import android.graphics.Typeface
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.IntSize
import app.skiin.core.Rules
import app.skiin.core.sitedoc.Grade
import app.skiin.core.sitedoc.SiteDoc
import app.skiin.map3d.Friend
import app.skiin.map3d.LocalPendingOverlay
import app.skiin.map3d.PendingPaints
import app.skiin.map3d.drawPendingRing
import app.skiin.map3d.drawPendingTag
import app.skiin.map3d.pendingStroke
import app.skiin.map3d.FriendFace
import app.skiin.map3d.FriendPaints
import app.skiin.map3d.FriendPlate
import app.skiin.map3d.FriendPlates
import app.skiin.map3d.Map3dRules
import app.skiin.map3d.MapRoute
import app.skiin.map3d.MePosition
import app.skiin.map3d.drawFriend
import app.skiin.map3d.drawMeFace
import app.skiin.ui.Ink

/** The lines of a document, ready to draw. Built once per loaded document. */
private class Drawn(doc: SiteDoc) {
    val byGrade: Map<Grade, Path> = Grade.entries.associateWith { g ->
        Path().also { p -> doc.runs.filter { it.grade == g && it.open }.forEach { r -> r.lines.forEach { add(p, it.xy) } } }
    }
    val closed = Path().also { p ->
        doc.runs.filter { !it.open }.forEach { r -> r.lines.forEach { add(p, it.xy) } }
        doc.lifts.filter { !it.open }.forEach { l -> l.lines.forEach { add(p, it.xy) } }
    }
    val lifts = Path().also { p -> doc.lifts.filter { it.open }.forEach { l -> l.lines.forEach { add(p, it.xy) } } }
}

/** Adds a line of site metres to a path. North is up: the screen's y grows downwards. */
private fun add(p: Path, xy: IntArray) {
    if (xy.size < 4) return
    p.moveTo(xy[0].toFloat(), -xy[1].toFloat())
    var i = 2
    while (i + 1 < xy.size) {
        p.lineTo(xy[i].toFloat(), -xy[i + 1].toFloat())
        i += 2
    }
}

/** Where the view from above looks: kept by the map screen, so a switch to 3D and back returns to the same place. */
class TopMapState {
    var size by mutableStateOf(IntSize.Zero)
    /** Pixels per metre; 0 = not placed yet. */
    var scale by mutableFloatStateOf(0f)
    /** Map metres (east, -north) at the centre of the screen. */
    var centre by mutableStateOf(Offset.Zero)

    /** Shows the rectangle minE, minN, maxE, maxN whole. Does nothing before the size of the screen is known. */
    fun show(minE: Double, minN: Double, maxE: Double, maxN: Double) {
        if (size.width == 0 || size.height == 0) return
        val w = (maxE - minE).coerceAtLeast(Rules.MAP_TOP_MIN_SPAN_M).toFloat()
        val h = (maxN - minN).coerceAtLeast(Rules.MAP_TOP_MIN_SPAN_M).toFloat()
        scale = minOf(size.width / w, size.height / h) * Rules.MAP_TOP_FILL
        centre = Offset(((minE + maxE) / 2).toFloat(), -((minN + maxN) / 2).toFloat())
    }

    fun fit(doc: SiteDoc) {
        val b = doc.bounds
        show(b[0].toDouble(), b[1].toDouble(), b[2].toDouble(), b[3].toDouble())
    }

}

/**
 * The mountain map drawn straight from the site's JSON document, seen from above: runs by grade, lifts, names
 * when there is room, the navigation [route], the [friends] of the group (drawn as on the 3D map; no name is written
 * under a friend's marker) and the skier, whose marker carries the small round figure [meFace] when one is given
 * (spec 05: the figure stands for the user on the map).
 * Drag to move, pinch to zoom.
 */
@Composable
fun TopMap(
    doc: SiteDoc, state: TopMapState, me: MePosition?, route: MapRoute?, modifier: Modifier = Modifier, friends: List<Friend> = emptyList(),
    meFace: FriendFace? = null,
) {
    val drawn = remember(doc) { Drawn(doc) }
    val routePaths = remember(route) { route?.lines?.map { l -> Path().also { add(it, l.xy) } } }
    val density = LocalDensity.current.density
    val friendPaints = remember(density) { FriendPaints(density) }
    // my own proposals that still wait for approval: the same dashed marks the 3D view draws
    val pending = LocalPendingOverlay.current
    val pendingPaths = remember(pending) { pending?.shapes?.flatMap { s -> s.lines.map { l -> Path().also { add(it, l) } } } }
    val pendingPaints = remember(density) { PendingPaints(density) }
    val ordered = remember(friends) { Friend.drawOrder(friends) }
    val label = remember(density) {
        Paint(Paint.ANTI_ALIAS_FLAG).apply {
            textSize = 12f * density
            color = Ink.Text.toArgb()
            typeface = Typeface.DEFAULT
            setShadowLayer(3f * density, 0f, 0f, Ink.Bg.toArgb())
        }
    }
    val liftLabel = remember(density) {
        Paint(Paint.ANTI_ALIAS_FLAG).apply {
            textSize = 11f * density
            color = Ink.Lift.toArgb()
            typeface = Typeface.DEFAULT_BOLD
            setShadowLayer(3f * density, 0f, 0f, Ink.Bg.toArgb())
        }
    }
    // the width of every name, measured once per document: a name is kept out of a friend's way on every frame
    val liftWidths = remember(doc, liftLabel) { FloatArray(doc.lifts.size) { liftLabel.measureText(doc.lifts[it].ref ?: "") } }
    val placeWidths = remember(doc, label) { FloatArray(doc.places.size) { label.measureText(doc.places[it].he ?: doc.places[it].name) } }
    val plates = remember { FriendPlates() }
    Canvas(
        modifier
            .onSizeChanged { state.size = it }
            .pointerInput(Unit) {
                detectTransformGestures { focus, pan, zoom, _ ->
                    if (state.scale <= 0f) return@detectTransformGestures
                    val old = state.scale
                    val next = (old * zoom).coerceIn(Rules.MAP_TOP_MIN_SCALE, Rules.MAP_TOP_MAX_SCALE)
                    // the map point under the fingers stays under the fingers
                    val mid = Offset(this.size.width / 2f, this.size.height / 2f)
                    val held = state.centre + (focus - mid) / old
                    state.centre = held - (focus + pan - mid) / next
                    state.scale = next
                }
            },
    ) {
        val s = state.scale
        if (s <= 0f) return@Canvas
        val centre = state.centre
        val mid = Offset(this.size.width / 2f, this.size.height / 2f)
        fun px(dp: Float) = dp * density / s // a screen width expressed in map metres
        withTransform({
            translate(mid.x - centre.x * s, mid.y - centre.y * s)
            scale(s, s, Offset.Zero)
        }) {
            val round = { w: Float -> Stroke(width = px(w), cap = StrokeCap.Round, join = StrokeJoin.Round) }
            drawPath(drawn.byGrade.getValue(Grade.OTHER), Ink.Dim.copy(alpha = 0.6f), style = round(1.5f))
            drawPath(drawn.byGrade.getValue(Grade.LINK), Ink.Dim, style = round(1.5f))
            drawPath(drawn.byGrade.getValue(Grade.GREEN), Ink.Good, style = round(3.2f))
            drawPath(drawn.byGrade.getValue(Grade.BLUE), Ink.PisteBlue, style = round(3.2f))
            drawPath(drawn.byGrade.getValue(Grade.RED), Ink.PisteRed, style = round(3.2f))
            drawPath(drawn.byGrade.getValue(Grade.BLACK), Ink.PisteBlack, style = round(3.2f))
            drawPath(
                drawn.closed, Ink.Dim.copy(alpha = 0.5f),
                style = Stroke(width = px(2f), pathEffect = PathEffect.dashPathEffect(floatArrayOf(px(6f), px(5f)))),
            )
            drawPath(drawn.lifts, Ink.Bg, style = round(4f))
            drawPath(drawn.lifts, Ink.Lift, style = round(2f))
            pendingPaths?.forEach { path ->
                drawPath(path, Ink.SnowLight, style = pendingStroke(px(Map3dRules.PENDING_EDGE_DP), px(Map3dRules.PENDING_DASH_DP)))
                drawPath(path, Ink.Amber, style = pendingStroke(px(Map3dRules.PENDING_CORE_DP), px(Map3dRules.PENDING_DASH_DP)))
            }
            if (route != null && routePaths != null) {
                // the route over everything: a light edge round the colour of each stretch, a walked stretch dashed
                for ((k, path) in routePaths.withIndex()) {
                    val line = route.lines[k]
                    if (line.dashed) {
                        drawPath(path, Color(line.colour), style = Stroke(px(3f), pathEffect = PathEffect.dashPathEffect(floatArrayOf(px(5f), px(5f)))))
                    } else {
                        drawPath(path, Ink.SnowLight, style = round(8f))
                        drawPath(path, Color(line.colour), style = round(4.5f))
                    }
                }
            }
        }
        fun screen(e: Float, n: Float) = Offset(mid.x + (e - centre.x) * s, mid.y + (-n - centre.y) * s)
        val canvas = drawContext.canvas.nativeCanvas
        // the friends win over the names, as on the 3D map: a name that would come near a friend's marker is left out
        plates.clear()
        val friendWidths = friendPaints.widths(ordered)
        for (k in ordered.indices) {
            val f = ordered[k]
            val p = screen(f.e.toFloat(), f.n.toFloat())
            plates.add(p.x, p.y, friendWidths[k], FriendPlate.textHeight(f.note != null, density), f.marked, density)
        }
        val gap = Map3dRules.LABEL_GAP_DP * density
        // names appear when there is room for them
        if (s > Rules.MAP_TOP_LIFT_NAMES_FROM) for ((k, l) in doc.lifts.withIndex()) {
            val ref = l.ref ?: continue
            val line = l.lines.firstOrNull() ?: continue
            val p = screen(line.xy[0].toFloat(), line.xy[1].toFloat())
            if (p.x < 0 || p.y < 0 || p.x > this.size.width || p.y > this.size.height) continue
            val base = p.y - 5f * density
            if (plates.hits(p.x - 4f * density, base - liftLabel.textSize, p.x + 6f * density + liftWidths[k], p.y + 4f * density, gap)) continue
            drawCircle(Ink.Lift, 4f * density, p)
            canvas.drawText(ref, p.x + 6f * density, base, liftLabel)
        }
        for ((k, pl) in doc.places.withIndex()) {
            val major = pl.kind == "village" || pl.kind == "peak"
            if (s < (if (major) Rules.MAP_TOP_MAJOR_NAMES_FROM else Rules.MAP_TOP_MINOR_NAMES_FROM)) continue
            val p = screen(pl.e.toFloat(), pl.n.toFloat())
            if (p.x < 0 || p.y < 0 || p.x > this.size.width || p.y > this.size.height) continue
            val base = p.y + 4f * density
            if (plates.hits(p.x - 3f * density, base - label.textSize, p.x + 6f * density + placeWidths[k], base + label.descent(), gap)) continue
            drawCircle(if (pl.kind == "food") Ink.Amber else Ink.Text, 3f * density, p)
            canvas.drawText(pl.he ?: pl.name, p.x + 6f * density, base, label)
        }
        pending?.let { po ->
            for (sh in po.shapes) {
                if (sh.point) drawPendingRing(screen(sh.pointE.toFloat(), sh.pointN.toFloat()), density)
                val t = screen(sh.tagE.toFloat(), sh.tagN.toFloat())
                drawPendingTag(t.x, t.y, po.tag, pendingPaints, density)
            }
        }
        if (route != null) {
            val p = screen(route.endE.toFloat(), route.endN.toFloat())
            drawCircle(Ink.SnowLight, 9f * density, p)
            drawCircle(Ink.Amber, 6.5f * density, p)
            drawCircle(Ink.SnowLight, 3f * density, p)
        }
        for (k in ordered.indices) {
            val f = ordered[k]
            drawFriend(screen(f.e.toFloat(), f.n.toFloat()), f, friendPaints, density, textW = friendWidths[k])
        }
        if (me != null) {
            val p = screen(me.e.toFloat(), me.n.toFloat())
            drawCircle(Ink.Primary.copy(alpha = 0.25f), 16f * density, p)
            drawCircle(Ink.SnowLight, 8f * density, p)
            // my own figure inside the white ring, as on the 3D map; the plain dot for a guessed position or no figure
            if (meFace != null && !me.approximate) drawMeFace(p, meFace, density)
            else drawCircle(Ink.Primary, 6f * density, p)
        }
    }
}
