package app.skiin.nav

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import app.skiin.R
import app.skiin.core.nav.GuideSnap
import app.skiin.core.nav.Leg
import app.skiin.core.nav.Polyline
import app.skiin.core.sitedoc.Grade
import app.skiin.core.sitedoc.SiteDoc
import app.skiin.map3d.Friend
import app.skiin.map3d.FriendPaints
import app.skiin.map3d.drawFriend
import app.skiin.ui.Icons
import app.skiin.ui.Ink
import app.skiin.ui.LineIcon
import app.skiin.ui.Txt
import kotlin.math.atan2
import kotlin.math.hypot

/** Where a map of site metres stands in a box of dp: north up, the whole of a rectangle in view. */
private class Frame(minE: Float, minN: Float, maxE: Float, maxN: Float, w: Float, h: Float, top: Float, side: Float, bottom: Float) {
    private val spanE = (maxE - minE).coerceAtLeast(MIN_SPAN_M)
    private val spanN = (maxN - minN).coerceAtLeast(MIN_SPAN_M)
    val scale = minOf((w - 2 * side) / spanE, (h - top - bottom) / spanN)
    private val midE = (minE + maxE) / 2
    private val midN = (minN + maxN) / 2
    private val cx = w / 2
    private val cy = top + (h - top - bottom) / 2
    fun x(e: Float) = cx + (e - midE) * scale
    fun y(n: Float) = cy - (n - midN) * scale

    private companion object {
        /** A route shorter than this is not blown up to fill the map, metres. */
        const val MIN_SPAN_M = 400f
    }
}

private fun Polyline.point(t: Float): FloatArray = FloatArray(2).also { at(length * t, it) }

/**
 * "מפת כל המסלול": every leg of the route on the mountain at once, seen from above with north up and framed
 * so that all the legs, the skier and the destination are in view. A run is a line in the colour of its grade
 * with a light edge and two dark arrowheads pointing downhill, a lift a straight amber line with a dark edge
 * and two arrowheads pointing up it. In the middle of each leg stands its sign with its number, the same
 * number as in the strip. Legs that are done are grey and carry no arrows. The other runs and lifts of the
 * site are pale behind. The map is not dragged and not turned. [top] is the room the bar over it takes.
 * [friends] stand at the destination as on the mountain map ([GuideFriends.figures]); a tap on one gives their id to
 * [onFriend], which opens their card.
 */
@Composable
fun RouteMap(
    snap: GuideSnap, doc: SiteDoc?, top: Dp, modifier: Modifier = Modifier, friends: List<Friend> = emptyList(), onFriend: (String) -> Unit = {},
) {
    val route = snap.route
    val said = stringResource(R.string.nav_map_said, route.legs.size)
    val label = stringResource(if (snap.searching) R.string.nav_searching else R.string.nav_you_are_here)
    BoxWithConstraints(modifier.clipToBounds().semantics { contentDescription = said }) {
        val w = maxWidth.value
        val h = maxHeight.value
        // ---- the frame: everything that must be seen
        val frame = remember(route, snap.hasPosition, w, h, top) {
            var a = route.to.e; var b = route.to.n; var c = a; var d = b
            fun eat(e: Float, n: Float) {
                if (e < a) a = e; if (e > c) c = e; if (n < b) b = n; if (n > d) d = n
            }
            fun eat(xy: IntArray) {
                var i = 0
                while (i + 1 < xy.size) {
                    eat(xy[i].toFloat(), xy[i + 1].toFloat()); i += 2
                }
            }
            for (l in route.legs) {
                eat(l.points); eat(l.approach)
            }
            eat(route.finish)
            if (snap.hasPosition) eat(snap.meE, snap.meN)
            Frame(a, b, c, d, w, h, top.value + 30f, 44f, 54f)
        }
        // ---- where each sign stands: the middle of its leg, moved along it when another sign is in the way
        // and beside it when the whole leg is covered (short legs that meet in one place)
        val signs = remember(route, frame) {
            val end = Offset(frame.x(route.to.e), frame.y(route.to.n))
            // the destination's label is in the way as well
            val placed = arrayListOf(end + Offset(-CHIP_WIDTH / 4, 25f), end + Offset(CHIP_WIDTH / 4, 25f))
            route.legs.map { leg ->
                val spots = SIGN_SPOTS.map { t -> leg.path.point(t).let { Offset(frame.x(it[0]), frame.y(it[1])) } }
                val beside = SIGN_ASIDE.map { spots[0] + it }.filter { it.x in 24f..(w - 24f) && it.y in (top.value + 24f)..(h - 24f) }
                val free = (spots + beside).firstOrNull { s -> placed.none { (it - s).getDistance() < SIGN_ROOM } } ?: spots[0]
                placed.add(free)
                free
            }
        }
        Canvas(Modifier.fillMaxSize()) {
            val k = size.width / w // the frame counts in dp; this many pixels are one of them
            fun pt(e: Float, n: Float) = Offset(frame.x(e) * k, frame.y(n) * k)
            fun path(xy: IntArray) = Path().also { p ->
                var i = 0
                while (i + 1 < xy.size) {
                    val o = pt(xy[i].toFloat(), xy[i + 1].toFloat())
                    if (i == 0) p.moveTo(o.x, o.y) else p.lineTo(o.x, o.y)
                    i += 2
                }
            }
            fun round(dp: Float) = Stroke(dp * k, cap = StrokeCap.Round, join = StrokeJoin.Round)

            // the night sky behind the bar, running into snow
            val skyEnd = ((top.value + 40f) / h).coerceIn(.05f, .6f)
            drawRect(Brush.verticalGradient(0f to Ink.SkyTop, skyEnd * .55f to Ink.SkyLow, skyEnd to Ink.SnowLight, 1f to Ink.SnowShade))

            // ---- the rest of the site, pale
            if (doc != null) {
                for (r in doc.runs) if (r.open) for (l in r.lines) {
                    drawPath(path(l.xy), NavDraw.colour(r.grade).copy(alpha = if (r.grade == Grade.BLACK) .16f else .22f), style = round(2.5f))
                }
                for (f in doc.lifts) if (f.open) for (l in f.lines) drawPath(path(l.xy), Ink.Lift.copy(alpha = .3f), style = round(1.5f))
            }

            // ---- the ways walked between legs
            val dash = PathEffect.dashPathEffect(floatArrayOf(5f * k, 5f * k))
            for (leg in route.legs) if (leg.approach.size >= 4) drawPath(path(leg.approach), Ink.Rest, style = Stroke(2.5f * k, pathEffect = dash))
            if (route.finish.size >= 4) drawPath(path(route.finish), Ink.Rest, style = Stroke(2.5f * k, pathEffect = dash))

            // ---- the legs, the ones behind first
            for ((i, leg) in route.legs.withIndex()) {
                if (leg.points.size < 4) continue
                val p = path(leg.points)
                when {
                    i < snap.current || snap.arrived -> drawPath(p, Ink.Dim, style = round(5f))
                    leg.isLift -> {
                        drawPath(p, Ink.OnWarn, style = round(8f))
                        drawPath(p, Ink.Lift, style = round(5f))
                    }
                    else -> {
                        drawPath(p, if (leg.grade == Grade.BLACK) Ink.PisteBlack else Ink.SnowLight, style = round(9f))
                        drawPath(p, NavDraw.colour(leg.grade), style = round(5.5f))
                    }
                }
            }
            for ((i, leg) in route.legs.withIndex()) {
                if (i < snap.current || snap.arrived || leg.path.length <= 0f) continue
                for (t in ARROWS) {
                    val a = leg.path.point(t - .02f)
                    val b = leg.path.point(t + .02f)
                    arrowHead(pt(a[0], a[1]), pt(b[0], b[1]), 9f * k, if (leg.isLift) Ink.Lift else Ink.Bg, if (leg.isLift) Ink.OnWarn else null, k)
                }
            }
            // ---- a sign that stands beside its leg is tied to the middle of it
            for ((i, leg) in route.legs.withIndex()) {
                val mid = leg.path.point(SIGN_SPOTS[0])
                val on = Offset(frame.x(mid[0]), frame.y(mid[1]))
                if (SIGN_ASIDE.any { (on + it - signs[i]).getDistance() < .5f }) drawLine(Ink.Bg, on * k, signs[i] * k, 2f * k, StrokeCap.Round)
            }
            // ---- where one leg ends and the next begins: a square at a lift station, a circle where two runs part
            for (i in 0 until route.legs.size - 1) {
                val leg = route.legs[i]
                val o = pt(leg.points[leg.points.size - 2].toFloat(), leg.points[leg.points.size - 1].toFloat())
                if (leg.isLift || route.legs[i + 1].isLift) {
                    val r = 6.5f * k
                    drawRoundRect(Ink.OnWarn, o - Offset(r, r), androidx.compose.ui.geometry.Size(2 * r, 2 * r), androidx.compose.ui.geometry.CornerRadius(2.5f * k))
                    drawRoundRect(Ink.Lift, o - Offset(r - 2 * k, r - 2 * k), androidx.compose.ui.geometry.Size(2 * r - 4 * k, 2 * r - 4 * k), androidx.compose.ui.geometry.CornerRadius(1.5f * k))
                } else {
                    drawCircle(Ink.Bg, 7f * k, o)
                    drawCircle(Ink.SnowLight, 5f * k, o)
                }
            }
        }

        // ---- signs, numbers, the destination and the skier stand over the lines; their places are plain dp, not mirrored
        CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
            Box(Modifier.fillMaxSize()) {
                for ((i, leg) in route.legs.withIndex()) {
                    val at = signs[i]
                    val done = i < snap.current || snap.arrived
                    LegSign(leg, 38.dp, Modifier.offset(at.x.dp - 19.dp, at.y.dp - 19.dp).then(if (leg.isLift && !done) Modifier.border(2.dp, Ink.OnWarn, RoundedCornerShape(10.dp)) else Modifier), done = done, edge = 2.5.dp)
                    OrderBadge(i + 1, Ink.SnowLight, Modifier.offset(at.x.dp + 9.dp, at.y.dp - 29.dp))
                }
                val end = Offset(frame.x(route.to.e), frame.y(route.to.n))
                Box(Modifier.offset(end.x.dp - 9.dp, end.y.dp - 9.dp).size(18.dp).clip(CircleShape).background(Ink.SnowLight).padding(3.dp).clip(CircleShape).background(Ink.Amber))
                Chip(stringResource(R.string.nav_destination), Ink.Amber, Ink.OnWarn, null, end, w, pin = true)
                if (friends.isNotEmpty()) Friends(friends, frame, onFriend)
                if (snap.hasPosition && !snap.arrived) {
                    val me = Offset(frame.x(snap.meE), frame.y(snap.meN))
                    Box(Modifier.offset(me.x.dp - 22.dp, me.y.dp - 22.dp).size(44.dp).clip(CircleShape).background(Ink.Primary.copy(alpha = .35f)), contentAlignment = Alignment.Center) {
                        // a hollow marker while the place is not measured: no usable position, or one worked out from the height
                        if (snap.searching || snap.estimated) Box(Modifier.size(24.dp).clip(CircleShape).background(Ink.SnowLight).border(3.dp, Ink.Primary, CircleShape))
                        else Box(Modifier.size(24.dp).clip(CircleShape).background(Ink.Primary).border(3.dp, Ink.SnowLight, CircleShape))
                    }
                    Chip(label, Ink.NavBar, Ink.Text, Ink.LineHi, me + Offset(0f, 14f), w, pin = false)
                }
            }
        }
    }
}

/**
 * The friends over the destination, drawn by the same [drawFriend] as both views of the mountain map (decision 80): a
 * dot in the colour of their jacket in a white ring, the name on a plate above it, dim after 10 minutes, the age under
 * the name after 2, the friend guidance leads to ringed. Each has a touch area of [FRIEND_TOUCH] dp round its dot.
 */
@Composable
private fun Friends(friends: List<Friend>, frame: Frame, onFriend: (String) -> Unit) {
    val density = LocalDensity.current.density
    val paints = remember(density) { FriendPaints(density) }
    val ordered = remember(friends) { Friend.drawOrder(friends) }
    Canvas(Modifier.fillMaxSize()) {
        val k = density
        for (f in ordered) drawFriend(Offset(frame.x(f.e.toFloat()) * k, frame.y(f.n.toFloat()) * k), f, paints, density)
    }
    // the one drawn on top is the one a tap finds first
    for (f in ordered.asReversed()) {
        val x = frame.x(f.e.toFloat())
        val y = frame.y(f.n.toFloat())
        val said = stringResource(R.string.nav_friend_figure, f.name)
        Box(
            Modifier.offset((x - FRIEND_TOUCH / 2).dp, (y - FRIEND_TOUCH / 2).dp).size(FRIEND_TOUCH.dp).clip(CircleShape)
                .clickable(role = Role.Button) { onFriend(f.id) }.semantics { contentDescription = said },
        )
    }
}

/** A small label under a point of the map, kept inside the map's width. */
@Composable
private fun Chip(text: String, bg: Color, fg: Color, line: Color?, under: Offset, mapWidth: Float, pin: Boolean) {
    val width = CHIP_WIDTH
    val x = (under.x - width / 2).coerceIn(4f, mapWidth - width - 4f)
    Box(Modifier.offset(x.dp, (under.y + 12f).dp).size(width.dp, 26.dp), contentAlignment = Alignment.Center) {
        CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Rtl) {
            Row(
                Modifier.height(26.dp).clip(RoundedCornerShape(13.dp)).background(bg)
                    .then(if (line != null) Modifier.border(1.dp, line, RoundedCornerShape(13.dp)) else Modifier).padding(horizontal = 10.dp),
                horizontalArrangement = Arrangement.spacedBy(4.dp), verticalAlignment = Alignment.CenterVertically,
            ) {
                if (pin) LineIcon(Icons.Pin, 14.dp, fg)
                Txt(text, 13.5f, color = fg, weight = 800, maxLines = 1)
            }
        }
    }
}

/** A filled triangle at [b], pointing the way from [a] to [b]. */
private fun DrawScope.arrowHead(a: Offset, b: Offset, size: Float, fill: Color, edge: Color?, k: Float) {
    val d = b - a
    val len = hypot(d.x, d.y)
    if (len <= 0f) return
    val ang = atan2(d.y, d.x)
    val mid = (a + b) / 2f
    fun at(along: Float, across: Float): Offset {
        val c = kotlin.math.cos(ang); val s = kotlin.math.sin(ang)
        return Offset(mid.x + along * c - across * s, mid.y + along * s + across * c)
    }
    val tri = Path().apply {
        val tip = at(size, 0f); val l = at(-size * .7f, size * .8f); val r = at(-size * .7f, -size * .8f)
        moveTo(tip.x, tip.y); lineTo(l.x, l.y); lineTo(r.x, r.y); close()
    }
    drawPath(tri, fill)
    if (edge != null) drawPath(tri, edge, style = Stroke(1.5f * k, join = StrokeJoin.Round))
}

/** Where along a leg its two arrowheads stand, and where its sign may stand, as shares of its length. */
private val ARROWS = floatArrayOf(.27f, .73f)
private val SIGN_SPOTS = listOf(.5f, .38f, .62f, .3f, .7f, .2f, .8f)

/** Where a sign may stand beside the middle of its leg when there is no room on the leg, dp: the nearest first. */
private val SIGN_ASIDE = listOf(46f, 70f, 94f).flatMap { d ->
    listOf(Offset(0f, -d), Offset(0f, d), Offset(d, 0f), Offset(-d, 0f), Offset(d * .7f, -d * .7f), Offset(-d * .7f, -d * .7f), Offset(d * .7f, d * .7f), Offset(-d * .7f, d * .7f))
}

/** Two signs nearer than this, dp, would cover each other. */
private const val SIGN_ROOM = 44f
private const val CHIP_WIDTH = 104f
/** Not in the spec: the touch area round a friend's dot on the route map, dp (the 48 of Android's touch targets). */
private const val FRIEND_TOUCH = 48f
