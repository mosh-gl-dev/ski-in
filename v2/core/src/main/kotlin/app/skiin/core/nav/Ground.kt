package app.skiin.core.nav

import app.skiin.core.sitedoc.Heights

/** Where the ground is: metres above the map's base level at a point of the site frame. Navigation only compares them. */
fun interface Ground {
    fun heightM(e: Float, n: Float): Float
}

/** The site's height grid as the ground navigation asks about. */
fun Heights.asGround(): Ground = Ground { e, n -> at(e.toDouble(), n.toDouble()) }
