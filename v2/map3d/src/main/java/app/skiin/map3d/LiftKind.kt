package app.skiin.map3d

/**
 * The kinds of lift a site document knows (`lift_kind`), and how each is built: the least height of its cable
 * over the ground in metres, the distance between its pylons (0: none), the distance between the cable going up
 * and the one coming down (0: a single line), the sag of a span as a share of its length, and whether it runs
 * low along the ground (a drag lift, a carpet) instead of hanging between pylons.
 */
enum class LiftKind(val clearM: Float, val pylonEveryM: Float, val gaugeM: Float, val sag: Float, val low: Boolean) {
    CHAIR(Map3dRules.CHAIR_CLEAR_M, Map3dRules.CHAIR_PYLON_EVERY_M, Map3dRules.CHAIR_GAUGE_M, Map3dRules.CHAIR_SAG, false),
    BUBBLE(Map3dRules.CHAIR_CLEAR_M, Map3dRules.CHAIR_PYLON_EVERY_M, Map3dRules.CHAIR_GAUGE_M, Map3dRules.CHAIR_SAG, false),
    GONDOLA(Map3dRules.GONDOLA_CLEAR_M, Map3dRules.GONDOLA_PYLON_EVERY_M, Map3dRules.GONDOLA_GAUGE_M, Map3dRules.GONDOLA_SAG, false),
    BIG(Map3dRules.BIG_CLEAR_M, Map3dRules.BIG_PYLON_EVERY_M, Map3dRules.BIG_GAUGE_M, Map3dRules.BIG_SAG, false),
    TRAM(Map3dRules.TRAM_CLEAR_M, Map3dRules.TRAM_PYLON_EVERY_M, Map3dRules.TRAM_GAUGE_M, Map3dRules.TRAM_SAG, false),
    DOUBLE(Map3dRules.TRAM_CLEAR_M, Map3dRules.TRAM_PYLON_EVERY_M, Map3dRules.TRAM_GAUGE_M, Map3dRules.TRAM_SAG, false),
    DRAG(Map3dRules.DRAG_HEIGHT_M, Map3dRules.DRAG_PYLON_EVERY_M, 0f, 0f, true),
    CARPET(Map3dRules.CARPET_HEIGHT_M, 0f, 0f, 0f, true),
    ZIP(Map3dRules.ZIP_CLEAR_M, 0f, 0f, Map3dRules.ZIP_SAG, false);

    companion object {
        /** The kind a document names; an unknown name is a chairlift, as in the parser. */
        fun of(name: String): LiftKind = entries.firstOrNull { it.name.equals(name, ignoreCase = true) } ?: CHAIR
    }
}
