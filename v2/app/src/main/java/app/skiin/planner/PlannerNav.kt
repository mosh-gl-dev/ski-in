package app.skiin.planner

import app.skiin.sitelist.SiteListFrom
import app.skiin.ui.Dest
import app.skiin.ui.ShellState

/** Where the planner leads, in the shell's destinations (spec 07, "תכנון טיול", "כניסה ויציאה"). */
fun plannerExits(state: ShellState) = PlannerExits(
    back = { state.back() },
    chooseSite = { state.go(Dest.SiteList(SiteListFrom.Pick)) },
    rentList = { site -> state.go(Dest.SitePage(site, part = "rent")) },
    add = { site, kind -> state.go(Dest.AddInfo(site, kind?.key)) },
)
