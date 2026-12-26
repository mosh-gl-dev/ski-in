package app.skiin.core.globe

/**
 * Every number that changes how "הגלובוס" looks and moves (spec 11, "### הגלובוס"), once, by name.
 * The camera, the motion, the marks and the screen read them from here and never hold a number of their own.
 */
object GlobeRules {
    /** Half the horizontal lens angle at zoom 1, degrees. The first app's globe used the same lens. */
    const val TAN_HALF_DEG = 12.0

    /** At zoom 1 the whole globe is this share of the screen width. */
    const val FIT = 0.9

    /** The middle of the screen never goes nearer a pole than this, degrees: no twist, north stays up. */
    const val MAX_LAT = 72.0

    /**
     * The closest look. The first app stopped at 8 (a small country); the catalogue has every site,
     * so the look goes on until the sites of one valley come apart: at 64 the screen is about 1.6 degrees wide.
     */
    const val MAX_ZOOM = 64.0

    /** A flight to a place (search, a group mark, the opening) takes this long, seconds. */
    const val FLY_S = 0.6

    /** A thrown globe slows down as exp(-t * this), t in seconds. */
    const val FLING_DECAY = 3.2

    /** A finger leaving faster than this (pixels a second) throws the globe; slower just lets go. */
    const val FLING_MIN_PX_S = 300f

    /**
     * A thrown globe stops under this speed, degrees a second at zoom 1. It is divided by the zoom, or a
     * close look (a screen about 1.6 degrees wide at [MAX_ZOOM]) would stop a throw the moment it began.
     */
    const val FLING_STOP_DEG_S = 1.5

    /**
     * Marks closer than this on the screen merge into one group mark with a number, logical pixels.
     * Spec 11: "סמנים מתקבצים כשהמרחק ביניהם על המסך קטן מ-44 פיקסלים לוגיים" (the contract's draft said 40).
     */
    const val CLUSTER_DP = 44f

    /** A tap this near a mark hits it, logical pixels: a touch target of 48, over the spec's 44 minimum. */
    const val TAP_DP = 24f

    /** "פתיחה, בלי שניהם: ממורכז על האלפים": the opening look without a last site. */
    const val ALPS_LAT = 46.5
    const val ALPS_LON = 10.5
    const val ALPS_ZOOM = 7.0

    /** The opening look on the last site shows its whole country with this much room around it. */
    const val COUNTRY_MARGIN = 1.25

    /** A site chosen in "רשימת אתרים" is shown at least this close. */
    const val FOUND_ZOOM = 24.0

    /** A tap on a group mark brings the globe this many times closer, until its sites come apart. */
    const val CLUSTER_ZOOM_STEP = 2.5

    /** The search answers from this many typed characters on. */
    const val SEARCH_MIN = 2

    /** The search shows at most this many rows. */
    const val SEARCH_ROWS = 7
}
