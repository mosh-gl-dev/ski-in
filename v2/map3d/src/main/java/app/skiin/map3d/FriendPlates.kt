package app.skiin.map3d

/**
 * The shape of a friend's marker on the screen, in pixels: the dot at the friend's point and the name plate
 * above it. [drawFriend] draws with these numbers and [FriendPlates] keeps the names of places out of them, so
 * what is drawn and what is kept free are the same rectangle.
 */
object FriendPlate {
    /** Radius of what is drawn round the friend's point: the amber ring of the marked one, else the dark edge. */
    fun dotRadius(marked: Boolean, density: Float): Float =
        if (marked) (Map3dRules.FRIEND_MARK_DP + Map3dRules.FRIEND_MARK_STROKE_DP / 2) * density else Map3dRules.FRIEND_EDGE_DP * density

    /** The bottom edge of the plate of a friend whose point is at screen height [y]. */
    fun bottom(y: Float, marked: Boolean, density: Float): Float =
        y - (if (marked) Map3dRules.FRIEND_MARK_DP else Map3dRules.FRIEND_EDGE_DP) * density - Map3dRules.LABEL_STEM_DP * density

    /** Height of the text on the plate: the name, and the line under it when there is one ([hasNote]). */
    fun textHeight(hasNote: Boolean, density: Float): Float =
        (Map3dRules.FRIEND_NAME_SP + if (hasNote) Map3dRules.FRIEND_NOTE_SP + Map3dRules.LABEL_PLATE_PAD_Y_DP else 0f) * density

    /** Height of the whole plate round text [textH] pixels high. */
    fun height(textH: Float, density: Float): Float = textH + 2 * Map3dRules.LABEL_PLATE_PAD_Y_DP * density

    /** Half the width of the plate round text [textW] pixels wide. */
    fun half(textW: Float, density: Float): Float = textW / 2 + Map3dRules.LABEL_PLATE_PAD_X_DP * density
}

/**
 * The room the friends' markers take on the screen in one frame, so that no name of a place is written under one
 * (seen on a phone, 2026-12-26: "Dana" stood on "Idalp"). Friends win, they are live people: a place name, a lift
 * name or a run number that would come near a friend's marker is not drawn, as a label that would touch a more
 * important one. Rectangles are left, top, right, bottom in pixels. Plain logic, tested on the PC; a handful of
 * rectangles a frame, no allocation once grown.
 */
class FriendPlates {
    var rects = FloatArray(4 * 8); private set
    var count = 0; private set
    private val p = DoubleArray(3)

    fun clear() {
        count = 0
    }

    /**
     * Adds the marker of a friend whose point is at screen point [x], [y]: the dot and the plate above it, whose
     * text is [textW] by [textH] pixels.
     */
    fun add(x: Float, y: Float, textW: Float, textH: Float, marked: Boolean, density: Float) {
        val dot = FriendPlate.dotRadius(marked, density)
        val half = maxOf(FriendPlate.half(textW, density), dot)
        val bottom = FriendPlate.bottom(y, marked, density)
        if (count * 4 == rects.size) rects = rects.copyOf(rects.size * 2)
        val o = count * 4
        rects[o] = x - half
        rects[o + 1] = bottom - FriendPlate.height(textH, density)
        rects[o + 2] = x + half
        rects[o + 3] = y + dot
        count++
    }

    /**
     * Fills the plates for the view of [cam]: every friend of [friends] standing on the ground at their point, with
     * their text [widths] (pixels, in the order of the list). A friend behind a ridge keeps their room too: they are
     * drawn there, only fainter.
     */
    fun place(cam: MapCamera, friends: List<Friend>, widths: FloatArray, density: Float) {
        clear()
        for (k in friends.indices) {
            val f = friends[k]
            val z = cam.groundHeight(f.e, f.n) + Map3dRules.FRIEND_HEIGHT_M
            if (!cam.project(f.e, f.n, z, p)) continue
            add(p[0].toFloat(), p[1].toFloat(), widths[k], FriendPlate.textHeight(f.note != null, density), f.marked, density)
        }
    }

    /** True when the rectangle comes closer than [gap] pixels to a friend's marker. */
    fun hits(left: Float, top: Float, right: Float, bottom: Float, gap: Float): Boolean {
        for (k in 0 until count) {
            val o = k * 4
            if (left - gap < rects[o + 2] && right + gap > rects[o] && top - gap < rects[o + 3] && bottom + gap > rects[o + 1]) return true
        }
        return false
    }
}
