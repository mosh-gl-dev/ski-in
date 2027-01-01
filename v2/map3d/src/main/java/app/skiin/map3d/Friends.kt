package app.skiin.map3d

import android.graphics.Paint
import android.graphics.Typeface
import androidx.compose.foundation.Canvas
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.platform.LocalDensity
import app.skiin.map3d.avatar.AvatarViewRules

/**
 * A friend of the skier's group on the map ("דמויות חברי הקבוצה עם שם", spec 04): where their last point puts
 * them in site metres, their name, the colour of their jacket (ARGB), [dim] for a point too old to trust as it
 * is, [note] for a line under the name (how old the point is, "לפני 6 דק׳"), and [marked] for the friend the
 * map was opened on ("הראה במפה", spec 05). With [face] the dot is the friend's small round figure instead of a
 * plain dot (spec 05: "בדמות הקטנה העגולה נראים רק מעיל, עור, קסדה ועדשה"). The map is told nothing else about a
 * friend, and never a speed.
 */
class Friend(
    val id: String,
    val name: String,
    val e: Double,
    val n: Double,
    val colour: Int,
    val dim: Boolean = false,
    val note: String? = null,
    val marked: Boolean = false,
    val face: FriendFace? = null,
) {
    companion object {
        /**
         * The order friends are drawn in, so that what matters most lies on top: dim ones first, the marked
         * one last. Both map views draw in this order.
         */
        fun drawOrder(friends: List<Friend>): List<Friend> = friends.sortedBy { if (it.marked) 2 else if (it.dim) 0 else 1 }
    }
}

/**
 * The four colours of a friend's small round figure, ARGB: what the group screen's face shows too. They are the
 * friend's own choice (app.skiin.core.avatar.Avatar), so they are data and not map colours.
 */
class FriendFace(val jacket: Int, val helmet: Int, val skin: Int, val lens: Int)

/** The text styles of the friend markers, for one screen density. The 3D map and the view from above share them. */
class FriendPaints(dp: Float) {
    val name = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textSize = Map3dRules.FRIEND_NAME_SP * dp
        color = MapColors.TEXT
        textAlign = Paint.Align.CENTER
        typeface = Typeface.DEFAULT_BOLD
    }
    val note = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textSize = Map3dRules.FRIEND_NOTE_SP * dp
        color = MapColors.DIM
        textAlign = Paint.Align.CENTER
    }
    /** The dark plate the name stands on, as the names of the places: readable on snow and on rock alike. */
    val plate = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = MapColors.BG }

    /** Width in pixels of the text on a friend's plate: the name or the line under it, whichever is wider. */
    fun textWidth(f: Friend): Float = maxOf(name.measureText(f.name), f.note?.let { note.measureText(it) } ?: 0f)

    private var widthsFor: List<Friend>? = null
    private var widths = FloatArray(0)

    /**
     * [textWidth] of every friend of [friends], in its order; measured once per list, so the layers drawn on every
     * frame (the markers, and the names kept out of their way) do not measure text again.
     */
    fun widths(friends: List<Friend>): FloatArray {
        if (widthsFor !== friends) {
            widths = FloatArray(friends.size) { textWidth(friends[it]) }
            widthsFor = friends
        }
        return widths
    }
}

/**
 * One friend at the screen point [at]: a dot in the colour of their jacket inside a white ring and a dark edge,
 * so a white or a black jacket reads on snow too, and their name on a plate above it. No halo and no pulse: those
 * are the skier's own marker. [alpha] is what is left of it (a ridge in front); a dim friend is fainter still.
 * [textW] is [FriendPaints.textWidth] of [f], when the caller has it already. The plate is the rectangle
 * [FriendPlates] keeps free of place names.
 */
fun DrawScope.drawFriend(at: Offset, f: Friend, paints: FriendPaints, density: Float, alpha: Float = 1f, textW: Float = paints.textWidth(f)) {
    val a = alpha * if (f.dim) Map3dRules.FRIEND_DIM_ALPHA else 1f
    if (f.marked) {
        drawCircle(
            Color(MapColors.AMBER).copy(alpha = a), Map3dRules.FRIEND_MARK_DP * density, at,
            style = Stroke(Map3dRules.FRIEND_MARK_STROKE_DP * density),
        )
    }
    drawCircle(Color(MapColors.BG).copy(alpha = a), Map3dRules.FRIEND_EDGE_DP * density, at)
    drawCircle(Color(MapColors.WHITE).copy(alpha = a), Map3dRules.FRIEND_RING_DP * density, at)
    val face = f.face
    if (face == null) drawCircle(Color(f.colour).copy(alpha = a), Map3dRules.FRIEND_DOT_DP * density, at)
    else drawFace(at, face, AvatarViewRules.FRIEND_FACE_DP * density, a)

    val canvas = drawContext.canvas.nativeCanvas
    val padY = Map3dRules.LABEL_PLATE_PAD_Y_DP * density
    val nameH = paints.name.textSize
    val bottom = FriendPlate.bottom(at.y, f.marked, density)
    val top = bottom - FriendPlate.height(FriendPlate.textHeight(f.note != null, density), density)
    val half = FriendPlate.half(textW, density)
    val r = (nameH + 2 * padY) / 2
    paints.plate.alpha = (Map3dRules.LABEL_PLATE_ALPHA * a * 255).toInt()
    paints.name.alpha = (a * 255).toInt()
    paints.note.alpha = (a * 255).toInt()
    canvas.drawRoundRect(at.x - half, top, at.x + half, bottom, r, r, paints.plate)
    val nameBase = top + padY + nameH * 0.84f
    canvas.drawText(f.name, at.x, nameBase, paints.name)
    if (f.note != null) canvas.drawText(f.note, at.x, nameBase + padY + paints.note.textSize, paints.note)
}

/**
 * The small round figure of [face] in a circle of radius [r] round [at]: the jacket all round, the face, the helmet
 * over it and the goggles across, as the group screen's face (ui/Art.kt, `Face`) on its 38-unit canvas, where the
 * jacket's circle has radius 17. Five shapes and no allocation, so a dozen friends cost nothing per frame.
 */
private fun DrawScope.drawFace(at: Offset, face: FriendFace, r: Float, alpha: Float) {
    val u = r / 17f
    drawCircle(Color(face.jacket).copy(alpha = alpha), r, at)
    drawCircle(Color(face.skin).copy(alpha = alpha), 10f * u, Offset(at.x, at.y - u))
    // the helmet: the upper half of a disc of radius 10.5 round (19, 17), the face's centre being (19, 19)
    drawArc(
        Color(face.helmet).copy(alpha = alpha), 180f, 180f, true,
        Offset(at.x - 10.5f * u, at.y - 2f * u - 10.5f * u), Size(21f * u, 21f * u),
    )
    drawRoundRect(
        Color(MapColors.BG).copy(alpha = alpha), Offset(at.x - 9f * u, at.y - 3.5f * u), Size(18f * u, 6f * u),
        CornerRadius(3f * u),
    )
    drawRoundRect(
        Color(face.lens).copy(alpha = alpha), Offset(at.x - 7f * u, at.y - 2f * u), Size(14f * u, 3f * u),
        CornerRadius(1.5f * u),
    )
}

/**
 * The skier's own small round figure at the screen point [at], over the skier's marker (spec 05: the figure stands
 * for the user on the map; "בדמות הקטנה העגולה נראים רק מעיל, עור, קסדה ועדשה"). It takes the place of the plain dot
 * inside the marker's white ring, and a thin ring in the marker's own light blue goes round it: with the halo and
 * the pulse, which stay, that is what tells "me" from a friend, whose figure has a dark edge and a name.
 */
fun DrawScope.drawMeFace(at: Offset, face: FriendFace, density: Float, alpha: Float = 1f) {
    drawFace(at, face, AvatarViewRules.ME_FACE_DP * density, alpha)
    drawCircle(
        Color(MapColors.PRIMARY).copy(alpha = alpha), AvatarViewRules.ME_FACE_EDGE_DP * density, at,
        style = Stroke(AvatarViewRules.ME_FACE_EDGE_STROKE_DP * density),
    )
}

/** Where the skier's figure is drawn over the 3D picture: screen pixels, and how much of it is left (0 = not drawn). */
private class MeSpot(val x: Float, val y: Float, val alpha: Float)

/**
 * The skier's own figure over a [Map3D] that [controller] moves: a layer the size of the map, laid over it by the
 * screen, that draws [face] where the map draws the skier's marker (the same point, [Map3dRules.ME_HEIGHT_M] over
 * the ground, and as faint behind a ridge). It takes no touches. Nothing is drawn for a guessed position, whose
 * hollow marker must stay what it is.
 *
 * The camera tells only the map itself when it moves, so this layer looks at it once a frame and draws again only
 * when the point moved on the screen: one projection a frame, as the pulse of the marker costs already.
 */
@Composable
fun MeFace3D(controller: Map3DController, me: MePosition?, face: FriendFace, modifier: Modifier = Modifier) {
    if (me == null || me.approximate) return
    val density = LocalDensity.current.density
    var spot by remember { mutableStateOf(MeSpot(0f, 0f, 0f)) }
    // keyed by the place and not by the object: the screen makes a new MePosition every time it is composed
    val e = me.e
    val n = me.n
    LaunchedEffect(controller, e, n) {
        val p = DoubleArray(3)
        while (true) {
            withFrameNanos { }
            val cam = controller.view?.camera
            var x = 0f
            var y = 0f
            var alpha = 0f
            if (cam != null && cam.hasGround) {
                val z = cam.groundHeight(e, n) + Map3dRules.ME_HEIGHT_M
                if (cam.project(e, n, z, p)) {
                    x = p[0].toFloat()
                    y = p[1].toFloat()
                    alpha = if (cam.sees(e, n, z)) 1f else Map3dRules.ME_HIDDEN_ALPHA
                }
            }
            val now = spot
            if (now.x != x || now.y != y || now.alpha != alpha) spot = MeSpot(x, y, alpha)
        }
    }
    Canvas(modifier) {
        val s = spot
        if (s.alpha > 0f) drawMeFace(Offset(s.x, s.y), face, density, s.alpha)
    }
}

/** Every friend over the 3D picture, standing on the ground at their point; faint where a ridge hides them. */
internal fun DrawScope.drawFriends(cam: MapCamera, ordered: List<Friend>, paints: FriendPaints, density: Float) {
    val p = DoubleArray(3)
    val widths = paints.widths(ordered)
    for (k in ordered.indices) {
        val f = ordered[k]
        val z = cam.groundHeight(f.e, f.n) + Map3dRules.FRIEND_HEIGHT_M
        if (!cam.project(f.e, f.n, z, p)) continue
        val alpha = if (cam.sees(f.e, f.n, z)) 1f else Map3dRules.FRIEND_HIDDEN_ALPHA
        drawFriend(Offset(p[0].toFloat(), p[1].toFloat()), f, paints, density, alpha, widths[k])
    }
}
