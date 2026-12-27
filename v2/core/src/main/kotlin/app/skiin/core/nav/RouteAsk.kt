package app.skiin.core.nav

/**
 * A whole new route that guidance wants and has not planned yet ([NavGuide.nextAsk]): the skier left the route, a new
 * try while the question "אין דרך מכאן ליעד ברמה שבחרת" is up, or the friend it leads to moved. Everything the planning
 * needs, so it can run on another thread ([NavGuide.planRoute]) and come back to the thread of guidance
 * ([NavGuide.replanned]), like a [ClosureAsk].
 */
class RouteAsk internal constructor(
    /** The route it was asked for: an answer for a route that has been replaced meanwhile is dropped. */
    val route: NavRoute,
    val from: NavEnd,
    val to: NavEnd,
    val level: Level,
    val kind: OptionKind,
    val tMs: Long,
    /** What the new route is told with ("יצאת מהמסלול", "היעד זז", "המסלול השתנה"). */
    val why: GuideNotice,
    /**
     * Asked because the friend the route leads to moved: when there is no way to them at all, the old route stays and
     * is tried again after the gap, instead of the question coming up.
     */
    internal val friendMove: Boolean = false,
)
