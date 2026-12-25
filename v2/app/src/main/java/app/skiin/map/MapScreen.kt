package app.skiin.map

import android.graphics.Paint
import android.graphics.Typeface
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.skiin.R
import app.skiin.core.sitedoc.Grade
import app.skiin.core.sitedoc.Line
import app.skiin.core.sitedoc.SiteDoc
import app.skiin.rec.RecState
import app.skiin.ui.Ink
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** The one site shipped for now. The site catalogue replaces this constant. */
private const val SITE = "3e67d6a45d39"

/** The lines of a document, ready to draw. Built once per loaded document. */
private class Drawn(doc: SiteDoc) {
    val byGrade: Map<Grade, Path> = Grade.entries.associateWith { g ->
        Path().also { p -> doc.runs.filter { it.grade == g && it.open }.forEach { r -> r.lines.forEach { add(p, it) } } }
    }
    val closed = Path().also { p ->
        doc.runs.filter { !it.open }.forEach { r -> r.lines.forEach { add(p, it) } }
        doc.lifts.filter { !it.open }.forEach { l -> l.lines.forEach { add(p, it) } }
    }
    val lifts = Path().also { p -> doc.lifts.filter { it.open }.forEach { l -> l.lines.forEach { add(p, it) } } }

    private fun add(p: Path, l: Line) {
        // north is up: the screen's y grows downwards
        p.moveTo(l.xy[0].toFloat(), -l.xy[1].toFloat())
        var i = 2
        while (i < l.xy.size) {
            p.lineTo(l.xy[i].toFloat(), -l.xy[i + 1].toFloat())
            i += 2
        }
    }
}

/**
 * The mountain map drawn straight from the site's JSON document, seen from above.
 * Drag to move, pinch to zoom. The 3D view will draw the same document.
 */
@Composable
fun MapScreen() {
    val context = LocalContext.current
    val store = remember { MapStore(context) }
    var loaded by remember { mutableStateOf<LoadedMap?>(null) }
    var size by remember { mutableStateOf(IntSize.Zero) }
    var scale by remember { mutableFloatStateOf(0f) } // pixels per metre; 0 = not fitted yet
    var centre by remember { mutableStateOf(Offset.Zero) } // map metres (east, -north) at the screen centre
    val rec by RecState.status.collectAsStateWithLifecycle()

    LaunchedEffect(Unit) {
        var seen = Long.MIN_VALUE
        while (true) {
            val stamp = store.stamp(SITE)
            if (stamp != seen) {
                seen = stamp
                val last = loaded?.doc
                loaded = withContext(Dispatchers.IO) { store.load(SITE, last) }
            }
            delay(700)
        }
    }

    val map = loaded
    if (map == null) {
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            Text(stringResource(R.string.map_loading), color = Ink.Dim)
        }
        return
    }
    val doc = map.doc
    val drawn = remember(doc) { Drawn(doc) }

    fun fit() {
        if (size.width == 0) return
        val b = doc.bounds
        val w = (b[2] - b[0]).coerceAtLeast(200).toFloat()
        val h = (b[3] - b[1]).coerceAtLeast(200).toFloat()
        scale = minOf(size.width / w, size.height / h) * 0.92f
        centre = Offset((b[0] + b[2]) / 2f, -(b[1] + b[3]) / 2f)
    }
    LaunchedEffect(size, doc.site) { if (scale == 0f) fit() }

    val density = LocalDensity.current.density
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

    Box(Modifier.fillMaxSize().background(Ink.Snow)) {
        Canvas(
            Modifier.fillMaxSize()
                .onSizeChanged { size = it }
                .pointerInput(Unit) {
                    detectTransformGestures { focus, pan, zoom, _ ->
                        if (scale <= 0f) return@detectTransformGestures
                        val old = scale
                        val next = (old * zoom).coerceIn(0.01f, 8f)
                        // the map point under the fingers stays under the fingers
                        val mid = Offset(this.size.width / 2f, this.size.height / 2f)
                        val held = centre + (focus - mid) / old
                        centre = held - (focus + pan - mid) / next
                        scale = next
                    }
                },
        ) {
            if (scale <= 0f) return@Canvas
            val s = scale
            val mid = Offset(this.size.width / 2f, this.size.height / 2f)
            fun px(dp: Float) = dp * density / s // a screen width expressed in map metres
            withTransform({
                translate(mid.x - centre.x * s, mid.y - centre.y * s)
                scale(s, s, Offset.Zero)
            }) {
                val round = { w: Float -> Stroke(width = px(w), cap = StrokeCap.Round, join = StrokeJoin.Round) }
                drawPath(drawn.byGrade.getValue(Grade.OTHER), Ink.Dim.copy(alpha = 0.6f), style = round(1.5f))
                drawPath(drawn.byGrade.getValue(Grade.LINK), Ink.Dim, style = round(1.5f))
                drawPath(drawn.byGrade.getValue(Grade.BLUE), Ink.PisteBlue, style = round(3.2f))
                drawPath(drawn.byGrade.getValue(Grade.RED), Ink.PisteRed, style = round(3.2f))
                drawPath(drawn.byGrade.getValue(Grade.BLACK), Ink.PisteBlack, style = round(3.2f))
                drawPath(
                    drawn.closed, Ink.Dim.copy(alpha = 0.5f),
                    style = Stroke(width = px(2f), pathEffect = PathEffect.dashPathEffect(floatArrayOf(px(6f), px(5f)))),
                )
                drawPath(drawn.lifts, Ink.Bg, style = round(4f))
                drawPath(drawn.lifts, Ink.Lift, style = round(2f))
            }
            fun screen(e: Float, n: Float) = Offset(mid.x + (e - centre.x) * s, mid.y + (-n - centre.y) * s)
            val canvas = drawContext.canvas.nativeCanvas
            // names appear when there is room for them
            if (s > 0.035f) for (l in doc.lifts) {
                val ref = l.ref ?: continue
                val line = l.lines.first()
                val p = screen(line.xy[0].toFloat(), line.xy[1].toFloat())
                if (p.x < 0 || p.y < 0 || p.x > this.size.width || p.y > this.size.height) continue
                drawCircle(Ink.Lift, 4f * density, p)
                canvas.drawText(ref, p.x + 6f * density, p.y - 5f * density, liftLabel)
            }
            for (pl in doc.places) {
                val major = pl.kind == "village" || pl.kind == "peak"
                if (s < (if (major) 0.03f else 0.12f)) continue
                val p = screen(pl.e.toFloat(), pl.n.toFloat())
                if (p.x < 0 || p.y < 0 || p.x > this.size.width || p.y > this.size.height) continue
                drawCircle(if (pl.kind == "food") Ink.Amber else Ink.Text, 3f * density, p)
                canvas.drawText(pl.he ?: pl.name, p.x + 6f * density, p.y + 4f * density, label)
            }
            rec.lastFix?.let { f ->
                val p = screen(doc.east(f.lon).toFloat(), doc.north(f.lat).toFloat())
                drawCircle(Ink.Primary.copy(alpha = 0.25f), 16f * density, p)
                drawCircle(Color.White, 8f * density, p)
                drawCircle(Ink.Primary, 6f * density, p)
            }
        }

        Column(
            Modifier.align(Alignment.TopCenter).fillMaxWidth().padding(12.dp)
                .clip(RoundedCornerShape(14.dp)).background(Ink.Surface.copy(alpha = 0.92f)).padding(12.dp),
        ) {
            Text(doc.titleHe, color = Ink.Text, fontSize = 18.sp, fontWeight = FontWeight.Bold)
            Text(
                stringResource(R.string.map_counts, doc.runs.size, doc.lifts.size, doc.places.size, doc.rev),
                color = Ink.Dim, fontSize = 13.sp,
            )
            Text(
                if (map.editedAtMs == 0L) stringResource(R.string.map_source_built_in)
                else stringResource(
                    R.string.map_source_edited, SimpleDateFormat("HH:mm:ss", Locale.US).format(Date(map.editedAtMs)),
                ),
                color = if (map.editedAtMs == 0L) Ink.Dim else Ink.Good, fontSize = 13.sp,
            )
            if (map.error != null) {
                Text(stringResource(R.string.map_error), color = Ink.Bad, fontSize = 13.sp, fontWeight = FontWeight.Bold)
                Text(map.error, color = Ink.Bad, fontSize = 13.sp)
            }
        }
        TextButton(
            onClick = { fit() },
            modifier = Modifier.align(Alignment.BottomStart).padding(12.dp)
                .clip(RoundedCornerShape(14.dp)).background(Ink.Surface.copy(alpha = 0.92f)),
        ) { Text(stringResource(R.string.map_fit), color = Ink.Primary, fontSize = 15.sp) }
    }
}
