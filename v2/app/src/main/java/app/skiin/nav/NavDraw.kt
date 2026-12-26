package app.skiin.nav

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import app.skiin.core.nav.NavRoute
import app.skiin.core.sitedoc.Grade
import app.skiin.map3d.MapRoute
import app.skiin.map3d.RouteLine
import app.skiin.ui.Ink

/** How a navigation route looks on the map: each leg in the colour of its grade or of a lift, the walked ways dashed. */
object NavDraw {
    /** The colour of a ski leg of [grade]; a lift leg has no grade. */
    fun colour(grade: Grade?): Color = when (grade) {
        null -> Ink.Lift
        Grade.GREEN -> Ink.Good
        Grade.BLUE -> Ink.PisteBlue
        Grade.RED -> Ink.PisteRed
        Grade.BLACK -> Ink.PisteBlackCore
        Grade.LINK, Grade.OTHER -> Ink.Dim
    }

    /** [route] as the two map views draw it: the legs in order, each after the way that leads to it. */
    fun of(route: NavRoute): MapRoute {
        val walked = Ink.Text.toArgb()
        val lines = ArrayList<RouteLine>()
        for (leg in route.legs) {
            if (leg.approach.size >= 4) lines.add(RouteLine(leg.approach, walked, dashed = true))
            if (leg.points.size >= 4) lines.add(RouteLine(leg.points, colour(leg.grade).toArgb()))
        }
        if (route.finish.size >= 4) lines.add(RouteLine(route.finish, walked, dashed = true))
        return MapRoute(lines, route.to.e.toDouble(), route.to.n.toDouble())
    }
}
