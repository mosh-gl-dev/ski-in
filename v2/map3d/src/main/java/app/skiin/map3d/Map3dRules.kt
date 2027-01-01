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
    const val EDGE_FADE_M = 460f
    /**
     * The fade is not a straight line: noise moves it inwards by up to this share of [EDGE_FADE_M], like a bank of
     * fog, and the corners of the map are rounded with this radius in metres.
     */
    const val EDGE_RAGGED_SHARE = 0.6f
    const val EDGE_ROUND_M = 2600f
    /** Side in texels of the repeating noise the ground is detailed with, and the metres one repeat covers at each of its three scales. */
    const val NOISE_SIDE = 128
    const val NOISE_COARSE_M = 1500f
    const val NOISE_MID_M = 190f
    const val NOISE_FINE_M = 31f
    /** The mid and the fine ground detail fade out between these metres per pixel (near value, far value). */
    const val DETAIL_MID_NEAR_MPP = 2.0f
    const val DETAIL_MID_FAR_MPP = 6.0f
    const val DETAIL_FINE_NEAR_MPP = 0.45f
    const val DETAIL_FINE_FAR_MPP = 1.3f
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
    /**
     * From far away a ribbon floats this many pixels over the ground instead, so that the coarser terrain drawn
     * out there (up to [LOD_ERROR_PX] off) never cuts it.
     */
    const val RIBBON_LIFT_PX = 1.8f
    /** Half width on the ground of a graded run and of a link, in metres. */
    const val RUN_HALF_WIDTH_M = 13f
    const val LINK_HALF_WIDTH_M = 5f
    /** From far away a run never gets thinner than this half width on the screen, in dp. */
    const val RUN_MIN_HALF_DP = 0.85f
    const val LINK_MIN_HALF_DP = 0.5f
    /** The soft edge of a ribbon: this share of its half width, and never under this many pixels. */
    const val RIBBON_EDGE_SHARE = 0.2f
    const val RIBBON_EDGE_PX = 1.3f
    /**
     * Seen from near a run is a wide band: its colour goes this far towards white, so it sits on the snow and does
     * not shout. From far, where it is a thin line, it keeps its full colour. Metres per pixel: near value, far value.
     */
    const val PISTE_LIGHTEN = 0.28f
    const val PISTE_LIGHTEN_NEAR_MPP = 1.2f
    const val PISTE_LIGHTEN_FAR_MPP = 5.0f
    /** How much of the light of the slope a ribbon takes (0: flat colour, 1: lit like the snow). */
    const val RIBBON_SHADE = 0.7f
    /** How strongly a run is painted: graded runs, and the faint classes (ungraded ski routes, links). */
    const val RUN_ALPHA = 0.92f
    const val FAINT_ALPHA = 0.5f
    /** The white hairline of a red run is at most this many pixels wide. */
    const val RED_HAIRLINE_PX = 2.2f
    /** OpenGL polygon offset of the ribbons (factor, units): towards the eye, so the ground under them never wins. */
    const val RIBBON_OFFSET_FACTOR = -2f
    const val RIBBON_OFFSET_UNITS = -6f
    /** Coarser ribbons for far views: every 3rd and every 9th cross-section. */
    const val RIBBON_LOD_STEP = 3
    /** A ribbon level is used while its cross-sections are at least this many pixels apart. */
    const val RIBBON_LOD_MIN_PX = 3f
    /** Lines are pulled this share of their distance towards the eye, so a coarse terrain level never buries them. */
    const val LINE_DEPTH_BIAS = 0.003f
    /** Dash and gap of a closed run, in metres. */
    const val CLOSED_DASH_M = 34f

    // ---- lifts
    /**
     * A lift is drawn after the runs and over them: its cable hangs between pylons that stand on the ground.
     * Per kind: the least height of the cable over the ground, the distance between pylons, the distance between
     * the cable going up and the cable coming down, and how far a span sags as a share of its length.
     */
    const val CHAIR_CLEAR_M = 13f
    const val CHAIR_PYLON_EVERY_M = 130f
    const val CHAIR_GAUGE_M = 6.5f
    const val CHAIR_SAG = 0.018f
    const val GONDOLA_CLEAR_M = 18f
    const val GONDOLA_PYLON_EVERY_M = 170f
    const val GONDOLA_GAUGE_M = 7.5f
    const val GONDOLA_SAG = 0.02f
    const val BIG_CLEAR_M = 24f
    const val BIG_PYLON_EVERY_M = 280f
    const val BIG_GAUGE_M = 10f
    const val BIG_SAG = 0.025f
    const val TRAM_CLEAR_M = 28f
    const val TRAM_PYLON_EVERY_M = 900f
    const val TRAM_GAUGE_M = 12f
    const val TRAM_SAG = 0.035f
    const val ZIP_CLEAR_M = 8f
    const val ZIP_SAG = 0.03f
    /** A drag lift's cable and its small pylons; a carpet lies on the snow and is this wide (half). */
    const val DRAG_HEIGHT_M = 5f
    const val DRAG_PYLON_EVERY_M = 80f
    const val CARPET_HEIGHT_M = 0.5f
    const val CARPET_HALF_WIDTH_M = 1.3f
    /**
     * At a station the cable comes down to this height. Between the station and the first pylon it only has to
     * stay [STATION_SPAN_CLEAR_M] over the ground; a line without pylons (a zip line) has none to climb to, and its
     * least height grows from the station by [STATION_CLIMB] metres per metre.
     */
    const val STATION_CABLE_M = 6f
    const val STATION_SPAN_CLEAR_M = 4.5f
    const val STATION_CLIMB = 0.4f
    /** A cable is sampled every this many metres at most. */
    const val CABLE_STEP_M = 22f
    /** How many times a pylon's top is pulled up to the line between its neighbours' tops. */
    const val CABLE_ROPE_PASSES = 24
    /**
     * That pull never makes a pylon taller than this many times the least height of its kind (a chairlift's
     * 19.5 m, a tram's 42 m). Only a rise of the ground inside a span, or the sag of a very long one, asks for more.
     */
    const val PYLON_MAX_SHARE = 1.5f
    /** How many times pylons are raised until the sagging cable clears the ground everywhere. */
    const val CABLE_RAISE_PASSES = 8
    const val CABLE_HALF_WIDTH_M = 0.22f
    /** Half width of a pylon and of its crossarm, in metres, and the share of that a drag lift's pylon has. */
    const val PYLON_HALF_WIDTH_M = 0.7f
    const val PYLON_ARM_HALF_WIDTH_M = 0.4f
    const val PYLON_LOW_SHARE = 0.5f
    const val CABLE_MIN_HALF_DP = 0.6f
    /** Nearer than [CABLE_NEAR_MPP] metres per pixel a cable keeps only this share of its smallest width; the whole of it from [CABLE_FAR_MPP]. */
    const val CABLE_NEAR_SHARE = 0.5f
    const val CABLE_NEAR_MPP = 0.6f
    const val CABLE_FAR_MPP = 3.0f
    /** The dark rim that keeps a cable readable over snow and over runs, dp on each side. */
    const val CABLE_RIM_DP = 0.45f
    /** A lift station: length along the lift, width and height in metres, and its smallest size on screen in dp. */
    const val STATION_LENGTH_M = 24f
    const val STATION_WIDTH_M = 15f
    const val STATION_HEIGHT_M = 9f
    const val STATION_MIN_DP = 4f
    /** A station reaches this far into the ground, so it never floats on a slope; a drag lift's is this share of the size. */
    const val STATION_SINK_M = 3f
    const val STATION_LOW_SHARE = 0.45f

    // ---- what rides the lifts
    /** Metres between two chairs, cabins, T-bars, people on a carpet; a zip line carries one rider per this many metres. */
    const val CHAIR_GAP_M = 62f
    const val GONDOLA_GAP_M = 95f
    const val BIG_GAP_M = 260f
    const val DRAG_GAP_M = 45f
    const val CARPET_GAP_M = 7f
    const val ZIP_GAP_M = 900f
    /** Speeds in metres per second: a little faster than the real ones, so the mountain looks alive. */
    const val CHAIR_SPEED = 8f
    const val GONDOLA_SPEED = 9f
    const val BIG_SPEED = 11f
    const val TRAM_SPEED = 16f
    const val DRAG_SPEED = 5f
    const val CARPET_SPEED = 1.6f
    const val ZIP_SPEED = 26f
    /** A tram waits this many seconds at each end. */
    const val TRAM_WAIT_S = 7f
    /**
     * Riders are drawn at their real size while the ground is at most [RIDE_REAL_MPP] metres per pixel; farther
     * away they grow with the distance, up to [RIDE_MAX_GROW] times (a drag lift's skier [RIDE_MAX_GROW_LOW]),
     * then shrink, and are gone at [RIDE_HIDE_MPP]. Beyond [RIDE_SIMPLE_MPP] the plain model is drawn.
     */
    const val RIDE_REAL_MPP = 0.32f
    const val RIDE_MAX_GROW = 2.3f
    const val RIDE_MAX_GROW_LOW = 1.5f
    const val RIDE_SIMPLE_MPP = 0.42f
    const val RIDE_HIDE_MPP = 2.6f
    const val RIDE_FADE_SHARE = 0.7f
    /** No more than this many riders are drawn in one frame. */
    const val RIDE_MAX = 2400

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
    /**
     * Ground fog: it starts [FOG_START_SHARE] times the camera's distance away (a little in front of what it looks
     * at) and is whole [FOG_RANGE_M] + [FOG_RANGE_SHARE] distances farther. It grows with the tilt: from
     * [FOG_FLAT] of the colour of the sky looking straight down to [FOG_FLAT] + [FOG_TILT] at the largest tilt.
     */
    const val FOG_START_SHARE = 0.9f
    const val FOG_RANGE_M = 2_500f
    const val FOG_RANGE_SHARE = 4.5f
    const val FOG_FLAT = 0.2f
    const val FOG_TILT = 0.5f

    // ---- light
    /** The sun stands this far to the left of the direction of view and this high over the horizon, degrees. */
    const val SUN_LEFT_DEG = 52.0
    const val SUN_UP_DEG = 33.0

    // ---- labels (the 2D layer over the 3D picture)
    /** Smallest free gap between two labels, dp. */
    const val LABEL_GAP_DP = 6f
    /** Names of villages and peaks show from this many metres per pixel and closer; other places only from here. */
    const val LABEL_MAJOR_MPP = 14.0
    const val LABEL_MINOR_MPP = 3.2
    /** Lift names and run numbers show from this many metres per pixel and closer. */
    const val LABEL_LIFT_MPP = 5.0
    const val LABEL_RUN_MPP = 3.2
    /** A run number or a lift name shows only when its line is at least this long on the screen, dp. */
    const val LABEL_MIN_LINE_DP = 130.0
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
    const val LABEL_DISC_DP = 8f
    /** The dark plate under a name: how solid it is, the room round the text and the gap to the dot, dp. */
    const val LABEL_PLATE_ALPHA = 0.78f
    const val LABEL_PLATE_PAD_X_DP = 7f
    const val LABEL_PLATE_PAD_Y_DP = 3f
    const val LABEL_STEM_DP = 3f

    // ---- the frame-rate line of a development build
    /** Shown again every this many milliseconds, at this share of the height of the map. */
    const val FPS_SHOWN_EVERY_MS = 500L
    const val FPS_SHOWN_AT = 0.3f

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

    // ---- friends of the group ("דמויות חברי הקבוצה עם שם", spec 04), drawn in the 2D layer like the skier
    /** A friend's marker stands this high over the ground, metres. */
    const val FRIEND_HEIGHT_M = 2.0
    /** Radii of a friend's marker, dp: dark edge, white ring, the dot in their jacket's colour. */
    const val FRIEND_EDGE_DP = 8.5f
    const val FRIEND_RING_DP = 7f
    const val FRIEND_DOT_DP = 5.2f
    /** The amber ring round the friend the map was opened on ("הראה במפה", spec 05): radius and stroke, dp. */
    const val FRIEND_MARK_DP = 13f
    const val FRIEND_MARK_STROKE_DP = 2.5f
    /** Text sizes of a friend's name and of the line under it (the age of the point), sp. */
    const val FRIEND_NAME_SP = 12.5f
    const val FRIEND_NOTE_SP = 10.5f
    /** How much is left of a friend whose point is old ("סף עמעום דמות חבר", spec 10), and of one behind a ridge. */
    const val FRIEND_DIM_ALPHA = 0.5f
    const val FRIEND_HIDDEN_ALPHA = 0.45f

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

    // ---- my own map proposals that wait for a decision (spec 11: dashed, with the tag "ממתין לאישור")
    /** Width of the dashed line and of the light edge under it, in dp: thinner than a route, it is a mark and no way. */
    const val PENDING_CORE_DP = 3.5f
    const val PENDING_EDGE_DP = 6f
    /** Dash and gap of the line, in dp. */
    const val PENDING_DASH_DP = 7f
    /** Radius of the dashed ring round a point object, and its shorter dash, in dp. */
    const val PENDING_RING_DP = 12f
    const val PENDING_RING_DASH_DP = 4f
    /** Text size of the tag, and how far over its point the plate stands (clear of the ring), in dp. */
    const val PENDING_TAG_SP = 11.5f
    const val PENDING_TAG_RISE_DP = 16f
}
