package app.skiin.map3d.avatar

/** The numbers of the turning figure of "הדמות שלי". None is in the spec unless it says so. */
object AvatarViewRules {
    /** The side the figure is first seen from, degrees (the first view of the design canvas). */
    const val START_YAW_DEG = 35f
    /** The slow turn while nobody touches it, degrees a second. */
    const val AUTO_DEG_PER_S = 12f
    /** A horizontal drag turns the figure this much per dp (spec 05: "גרירה אופקית מסובבת את הדמות"). */
    const val DRAG_DEG_PER_DP = 0.6f
    /** A finger must move this far, dp, before the drag is either a turn (sideways) or the page's scroll. */
    const val DRAG_SLOP_DP = 8f
    /** Antialiasing samples: a small view, so the smooth edges cost little. */
    const val MSAA_SAMPLES = 4
    /** After a drag the slow turn comes back after this long. */
    const val RESUME_AFTER_MS = 2_500L
    /** One frame every this many ms while turning: 30 a second is smooth for a slow turn and half the work of 60-90. */
    const val FRAME_MS = 33L

    /** The camera looks down on the figure from this many degrees above (design canvas). */
    const val ELEVATION_DEG = 17.0
    /**
     * Vertical field of view: narrow, so what spec 05 measures on screenshots holds. At 26 degrees the child's
     * head, lower and nearer the middle of the view, came out 116 % of the adult's instead of 118-122 %.
     */
    const val FOV_DEG = 10.0
    /** Height of the world the view shows, in adult heights, and the height it is centred on. */
    const val VIEW_HEIGHT = 1.3
    const val VIEW_CENTRE_Z = 0.43
    /** At least this much width is kept in view on a narrow screen (the skis seen from the side). */
    const val VIEW_WIDTH = 1.3

    /** Light from the upper right in front, fixed while the figure turns. */
    val LIGHT = floatArrayOf(0.55f, 0.7f, 0.75f)
    /** Shade on the side away from the light, and the light's strength on top of it. */
    const val AMBIENT = 0.58f
    const val DIFFUSE = 0.5f
    /** The darkest point of the shadow on the snow. */
    const val SHADOW_ALPHA = 0.28f
    /** The snow line of the backdrop, as a share of the view height from the bottom. */
    const val SNOW_LINE = 0.36f

    /**
     * Radius, dp, of a friend's small round figure on the map, inside the white ring of the marker
     * (Map3dRules.FRIEND_RING_DP = 7): a little wider than the plain dot (5.2), so the helmet and the goggles read.
     */
    const val FRIEND_FACE_DP = 6.3f

    /**
     * Radius, dp, of the skier's own small round figure on the map. It lies over the marker's dot and inside its
     * white ring, on both views: the 3D marker's dot is 6 and its ring 8.5 (Map3dRules.ME_DOT_DP, ME_RING_DP), the
     * view from above draws 6 and 8. So it must cover 6 and leave white round it under 8.
     */
    const val ME_FACE_DP = 7f
    /** The thin ring in the marker's light blue round the skier's own figure: its radius and its stroke, dp. */
    const val ME_FACE_EDGE_DP = 8.5f
    const val ME_FACE_EDGE_STROKE_DP = 1.5f
}
