package app.skiin.map3d

/**
 * Every number that shapes the 3D map, once, by name. They are numbers of drawing (mesh sizes, widths, camera
 * limits), not of behaviour, and the product spec (10-rules-constants) names none of them: so they stay with
 * the drawing code here, and core `Rules.kt` keeps the numbers the spec and the screens share.
 */
object Map3dRules {
    // ---- the ground
    /** The drawn ground is the 100 m height grid smoothed (Catmull-Rom) onto a grid this fine, in metres. */
    const val FINE_STEP_M = 25
    /** A terrain chunk is this many fine quads wide (64 x 25 m = 1,600 m). At most 255. */
    const val CHUNK_QUADS = 64
    /**
     * Ground shown beyond the lines of the site, in metres; the outer [EDGE_FADE_M] of it dissolves into the sky.
     * Not more: 1,000 m outside the lines of Ischgl the height grid falls into the 1,700 m deep trenches of the
     * planet it was cut from.
     */
    const val GROUND_MARGIN_M = 900
    const val EDGE_FADE_M = 650f
    /**
     * The ground texture holds one texel per fine node and OpenGL ES 3.0 promises textures only up to 2,048 wide:
     * a site wider than this many fine quads is drawn on a fine grid twice as coarse (and so on).
     */
    const val MAX_GROUND_QUADS = 2047
    /** Heights are drawn as they are (the owner rejected toy scale). */
    const val VERTICAL_SCALE = 1.0f

    // ---- level of detail (the Galaxy A16 pays for pixel-sized triangles under MSAA x4)
    /** A coarser chunk level is allowed while its height error stays under this many pixels. */
    const val LOD_ERROR_PX = 1.5f
    /** No terrain triangle is drawn with an edge shorter than about this many pixels. */
    const val LOD_MIN_TRIANGLE_PX = 10f
    /** Ground seen at a flat angle is squeezed on screen; the squeeze counted is never under this share. */
    const val LOD_SQUEEZE_MIN = 0.04f
    /** A skirt hangs this many metres lower than the widest crack it may have to cover. */
    const val SKIRT_SPARE_M = 4f
    /** Samples per pixel asked from EGL; the view falls back to none when the phone refuses. */
    const val MSAA_SAMPLES = 4

    // ---- runs
    /** A run ribbon gets a cross-section every this many metres along its smoothed line. */
    const val RIBBON_STEP_M = 8f
    /** Height of a ribbon over the ground it lies on, in metres. */
    const val RIBBON_LIFT_M = 0.6f
    /** Half width on the ground of a graded run and of a link, in metres. */
    const val RUN_HALF_WIDTH_M = 7f
    const val LINK_HALF_WIDTH_M = 3f
    /** From far away a run never gets thinner than this half width on the screen, in dp. */
    const val RUN_MIN_HALF_DP = 1.6f
    const val LINK_MIN_HALF_DP = 0.7f
    /** Coarser ribbons for far views: every 3rd and every 9th cross-section. */
    const val RIBBON_LOD_STEP = 3
    /** A ribbon level is used while its cross-sections are at least this many pixels apart. */
    const val RIBBON_LOD_MIN_PX = 3f
    /** Lines are pulled this share of their distance towards the eye, so a coarse terrain level never buries them. */
    const val LINE_DEPTH_BIAS = 0.012f
    /** Dash and gap of a closed run, in metres. */
    const val CLOSED_DASH_M = 34f

    // ---- lifts
    /** Height of a lift cable over the ground: cabins and chairs, and drag lifts and carpets. */
    const val CABLE_HEIGHT_M = 11f
    const val CABLE_LOW_HEIGHT_M = 3f
    /** A cable is sampled every this many metres and carries a pylon every [PYLON_EVERY] samples. */
    const val CABLE_STEP_M = 40f
    const val PYLON_EVERY = 4
    const val CABLE_HALF_WIDTH_M = 0.25f
    /** A pylon is this many times as wide as the cable. */
    const val PYLON_WIDTH_SHARE = 1.6f
    /** How many times a cable is pulled up to the chord of its neighbours, so it hangs over hollows like a rope. */
    const val CABLE_RELAX_PASSES = 24
    const val CABLE_MIN_HALF_DP = 0.65f
    /** The dark rim that keeps a cable readable over snow and over runs, dp on each side. */
    const val CABLE_RIM_DP = 0.5f
    /** A lift station: length along the lift, width and height in metres, and its smallest size on screen in dp. */
    const val STATION_LENGTH_M = 22f
    const val STATION_WIDTH_M = 14f
    const val STATION_HEIGHT_M = 9f
    const val STATION_MIN_DP = 4.5f
    /** A station reaches this far into the ground, so it never floats on a slope; a drag lift's is this share of the size. */
    const val STATION_SINK_M = 3f
    const val STATION_LOW_SHARE = 0.45f

    // ---- camera
    /** Vertical field of view, degrees. */
    const val FOV_DEG = 35.0
    /** Nearest distance from the eye to the ground point it looks at, in metres. */
    const val MIN_DISTANCE_M = 250.0
    /** The farthest view holds the whole site with this much room around it. */
    const val FIT_ROOM = 1.12
    /** Tilt from straight down, degrees: when the whole site is in view, and at the closest zoom. */
    const val TILT_FAR_DEG = 34.0
    const val TILT_NEAR_DEG = 68.0
    /**
     * Two fingers sliding up or down together tilt the map (spec 04, "שתי אצבעות מסובבות ומטות") between these
     * two, degrees from straight down; a slide as long as the screen is high tilts by [TILT_PER_SCREEN_DEG].
     */
    const val TILT_MIN_DEG = 0.0
    const val TILT_MAX_DEG = 75.0
    const val TILT_PER_SCREEN_DEG = 90.0
    /** Two fingers are read as a tilt or as a pinch once one of them has moved this far, dp. */
    const val TILT_SLOP_DP = 10f
    /** Two fingers closer together than this are one finger for zoom and turn, dp. */
    const val PINCH_MIN_SPAN_DP = 9f
    /** The eye stays at least this high over the ground, in metres, and this share of its distance. */
    const val EYE_CLEAR_M = 30.0
    const val EYE_CLEAR_SHARE = 0.05
    /** Near plane as a share of the distance, and its floor in metres. */
    const val NEAR_SHARE = 0.04
    const val NEAR_MIN_M = 6.0
    /** While the map is moved the point the camera turns about follows the ground by this share per move. */
    const val TARGET_HEIGHT_EASE = 0.25
    /** Tilt the ground took away comes back by at most this much per move, and is taken in steps of this size, degrees. */
    const val TILT_RECOVER_DEG = 2.0
    const val TILT_STEP_DEG = 1.0
    /** Haze: how much of the far ground takes the colour of the sky, and over how many metres it builds up. */
    const val HAZE_MAX = 0.42f
    const val HAZE_RANGE_M = 16_000f
    /** The haze starts this many times the camera's distance away: a little behind what it looks at. */
    const val HAZE_START_SHARE = 1.2f

    // ---- light
    /** The sun stands this far to the left of the direction of view and this high over the horizon, degrees. */
    const val SUN_LEFT_DEG = 55.0
    const val SUN_UP_DEG = 38.0

    // ---- labels (the 2D layer over the 3D picture)
    /** Smallest free gap between two labels, dp. */
    const val LABEL_GAP_DP = 6f
    /** Names of villages and peaks show from this many metres per pixel and closer; other places only from here. */
    const val LABEL_MAJOR_MPP = 14.0
    const val LABEL_MINOR_MPP = 3.2
    /** Lift names and run numbers show from this many metres per pixel and closer. */
    const val LABEL_LIFT_MPP = 7.0
    const val LABEL_RUN_MPP = 5.5
    /** A label is "behind the mountain" when the ground rises this many metres over its line of sight. */
    const val LABEL_HIDE_M = 12.0
    /** A label stands this high over the ground (a lift's over the roof of its station), metres. */
    const val LABEL_PLACE_OVER_M = 4.0
    const val LABEL_RUN_OVER_M = 3.0
    /** Which label wins when two want the same room: higher first. */
    const val LABEL_RANK_VILLAGE = 90
    const val LABEL_RANK_PEAK = 80
    const val LABEL_RANK_LIFT = 60
    const val LABEL_RANK_RUN = 50
    const val LABEL_RANK_FOOD = 30
    const val LABEL_RANK_PLACE = 20
    /** Text sizes of the labels, sp: villages and peaks, other places, lifts, run numbers. */
    const val LABEL_MAJOR_SP = 14f
    const val LABEL_MINOR_SP = 12f
    const val LABEL_LIFT_SP = 11.5f
    const val LABEL_RUN_SP = 11f
    /** Radius of the dot of a place and smallest radius of the disc of a run number, dp. */
    const val LABEL_DOT_DP = 3f
    const val LABEL_DISC_DP = 9f

    // ---- the skier ("המיקום שלך", spec 04)
    /** The marker of the skier stands this high over the ground, metres. */
    const val ME_HEIGHT_M = 2.0
    /** Radii of the marker, dp: halo, white ring, dot; the hollow ring of a guessed position and its stroke. */
    const val ME_HALO_DP = 17f
    const val ME_RING_DP = 8.5f
    const val ME_DOT_DP = 6f
    const val ME_HOLLOW_DP = 7.5f
    const val ME_HOLLOW_STROKE_DP = 2.5f
    /** The pulse ("סמן עם פעימה"): a ring that grows to this radius, dp, and fades, once every this many milliseconds. */
    const val ME_PULSE_DP = 30f
    const val ME_PULSE_MS = 1800
    /** How much of the marker is left when a ridge stands between it and the eye. */
    const val ME_HIDDEN_ALPHA = 0.45f

    // ---- the navigation route (drawn in the 2D layer over the picture)
    /** A route gets a point at least every this many metres, so it follows the ground. */
    const val ROUTE_STEP_M = 20f
    /** Height of the route line over the ground, in metres: above the run ribbon it runs along. */
    const val ROUTE_HEIGHT_M = 2.0
    /** Width of the route line and of the light edge round it, in dp. */
    const val ROUTE_CORE_DP = 4.5f
    const val ROUTE_EDGE_DP = 8f
    /** How strongly a part of the route behind a ridge is drawn. */
    const val ROUTE_HIDDEN_ALPHA = 0.35f
    /** Dash and gap of a walked stretch, in dp. */
    const val ROUTE_DASH_DP = 7f
    /** The camera looks at a route from this many times its widest side. */
    const val ROUTE_VIEW_FACTOR = 1.8
    /** Radius of the ring that marks the destination, in dp. */
    const val ROUTE_END_DP = 9f
}
