package app.skiin.map3d

import android.graphics.Paint
import android.graphics.Typeface
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.nativeCanvas

/**
 * A friend of the skier's group on the map ("דמויות חברי הקבוצה עם שם", spec 04): where their last point puts
 * them in site metres, their name, the colour of their jacket (ARGB), [dim] for a point too old to trust as it
 * is, [note] for a line under the name (how old the point is, "לפני 6 דק׳"), and [marked] for the friend the
 * map was opened on ("הראה במפה", spec 05). The map is told nothing else about a friend, and never a speed.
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
) {
    companion object {
        /**
         * The order friends are drawn in, so that what matters most lies on top: dim ones first, the marked
         * one last. Both map views draw in this order.
         */
        fun drawOrder(friends: List<Friend>): List<Friend> = friends.sortedBy { if (it.marked) 2 else if (it.dim) 0 else 1 }
    }
}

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
}

/**
 * One friend at the screen point [at]: a dot in the colour of their jacket inside a white ring and a dark edge,
 * so a white or a black jacket reads on snow too, and their name on a plate above it. No halo and no pulse: those
 * are the skier's own marker. [alpha] is what is left of it (a ridge in front); a dim friend is fainter still.
 */
fun DrawScope.drawFriend(at: Offset, f: Friend, paints: FriendPaints, density: Float, alpha: Float = 1f) {
    val a = alpha * if (f.dim) Map3dRules.FRIEND_DIM_ALPHA else 1f
    if (f.marked) {
        drawCircle(
            Color(MapColors.AMBER).copy(alpha = a), Map3dRules.FRIEND_MARK_DP * density, at,
            style = Stroke(Map3dRules.FRIEND_MARK_STROKE_DP * density),
        )
    }
    drawCircle(Color(MapColors.BG).copy(alpha = a), Map3dRules.FRIEND_EDGE_DP * density, at)
    drawCircle(Color(MapColors.WHITE).copy(alpha = a), Map3dRules.FRIEND_RING_DP * density, at)
    drawCircle(Color(f.colour).copy(alpha = a), Map3dRules.FRIEND_DOT_DP * density, at)

    val canvas = drawContext.canvas.nativeCanvas
    val padX = Map3dRules.LABEL_PLATE_PAD_X_DP * density
    val padY = Map3dRules.LABEL_PLATE_PAD_Y_DP * density
    val nameH = paints.name.textSize
    val noteH = if (f.note != null) paints.note.textSize + padY else 0f
    val w = maxOf(paints.name.measureText(f.name), f.note?.let { paints.note.measureText(it) } ?: 0f)
    val bottom = at.y - (if (f.marked) Map3dRules.FRIEND_MARK_DP else Map3dRules.FRIEND_EDGE_DP) * density - Map3dRules.LABEL_STEM_DP * density
    val top = bottom - nameH - noteH - 2 * padY
    val half = w / 2 + padX
    val r = (nameH + 2 * padY) / 2
    paints.plate.alpha = (Map3dRules.LABEL_PLATE_ALPHA * a * 255).toInt()
    paints.name.alpha = (a * 255).toInt()
    paints.note.alpha = (a * 255).toInt()
    canvas.drawRoundRect(at.x - half, top, at.x + half, bottom, r, r, paints.plate)
    val nameBase = top + padY + nameH * 0.84f
    canvas.drawText(f.name, at.x, nameBase, paints.name)
    if (f.note != null) canvas.drawText(f.note, at.x, nameBase + padY + paints.note.textSize, paints.note)
}

/** Every friend over the 3D picture, standing on the ground at their point; faint where a ridge hides them. */
internal fun DrawScope.drawFriends(cam: MapCamera, ordered: List<Friend>, paints: FriendPaints, density: Float) {
    val p = DoubleArray(3)
    for (f in ordered) {
        val z = cam.groundHeight(f.e, f.n) + Map3dRules.FRIEND_HEIGHT_M
        if (!cam.project(f.e, f.n, z, p)) continue
        val alpha = if (cam.sees(f.e, f.n, z)) 1f else Map3dRules.FRIEND_HIDDEN_ALPHA
        drawFriend(Offset(p[0].toFloat(), p[1].toFloat()), f, paints, density, alpha)
    }
}
