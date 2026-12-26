package app.skiin.map3d

import app.skiin.core.sitedoc.SiteDoc

/**
 * Everything that is rebuilt when the site document changes: the run ribbons, the lifts, their riders and the labels.
 * Built off the main thread from the document and the ground; the terrain itself is not part of it, so an
 * edit of the JSON never rebuilds the mountain.
 */
class SceneLines(val doc: SiteDoc, ground: Ground) {
    val ribbons = Ribbons(doc, ground)
    val lifts = Lifts(doc, ground)
    /** What moves on the lifts. Used by the thread that draws, and only by it. */
    val rides = Rides(lifts.lines)
    /** Most important first. */
    val labels: List<MapLabel> = Labels.of(doc, ground).sortedByDescending { it.priority }
}

/** Where the skier is, in site metres (SiteDoc.east / SiteDoc.north of a position). */
class MePosition(
    val e: Double,
    val n: Double,
    /** True when the position is a guess (on a lift with no signal): drawn hollow. */
    val approximate: Boolean = false,
    /**
     * False to draw the marker still although the position is real: spec 10, decision 63, asks for that while
     * only fixes 25 to 50 m accurate arrive. A guessed position never pulses.
     */
    val pulse: Boolean = !approximate,
)
