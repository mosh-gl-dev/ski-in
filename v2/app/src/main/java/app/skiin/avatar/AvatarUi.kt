package app.skiin.avatar

/** The numbers of the screen "הדמות שלי". None is in the spec unless it says so. */
object AvatarUi {
    /** "התצוגה התלת-ממדית נטענת: ... לכל היותר שנייה אחת" (spec 05): after this the flat figure stands in. */
    const val READY_MAX_MS = 1_000L
    /** "כל עיגול צבע הוא יעד מגע של 44 פיקסלים לוגיים" (spec 05). */
    const val SWATCH_TOUCH_DP = 44
    /** The coloured circle inside the touch area, and the ring round the chosen one. */
    const val SWATCH_DP = 32
    const val SWATCH_RING_DP = 41
    const val SWATCH_RING_STROKE_DP = 2.5f
    /** How much of the glass tint the clear lens's circle shows, so it reads as glass over the row. */
    const val CLEAR_SWATCH_ALPHA = 0.22f
    /** Height of the turning figure: the figure about a third of a phone's height, the rows start under it. */
    const val PREVIEW_DP = 300
    /** The flat figure is drawn again every this many degrees of a drag: a whole sort of the mesh each time. */
    const val FLAT_STEP_DEG = 4f
}
