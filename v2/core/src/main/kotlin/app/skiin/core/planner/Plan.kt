package app.skiin.core.planner

import app.skiin.core.sitedoc.Grade
import app.skiin.core.sitedoc.SiteDoc
import java.time.LocalDate
import kotlin.math.hypot
import kotlin.math.roundToInt

/**
 * An area of the site for the plan: a lift and the runs that start or end near it ("האזורים נבחרים ממפת האתר",
 * spec 07, line 224). [e]/[n] is its middle in the doc's metres; [grades] the colours of its runs.
 */
class Area(val id: String, val name: String, val e: Double, val n: Double, val grades: Map<Grade, Int>) {
    /** The share of easy runs: the first day starts in the easiest area that fits the level. */
    val ease: Double get() {
        val all = grades.filterKeys { it != Grade.LINK && it != Grade.OTHER }.values.sum()
        return if (all == 0) 0.0 else ((grades[Grade.GREEN] ?: 0) + (grades[Grade.BLUE] ?: 0)).toDouble() / all
    }

    /** The hardest colour the level skis here ("מסומנים כמסלולים כחולים" for a beginner), or null when none fits. */
    fun gradeFor(level: Level): Grade? = listOf(Grade.BLACK, Grade.RED, Grade.BLUE, Grade.GREEN)
        .firstOrNull { (grades[it] ?: 0) > 0 && level.allows(it) }?.let { if (it == Grade.GREEN) Grade.BLUE else it }
}

/** Builds the areas of a site doc: one per named, open lift with at least one graded run near it. */
object Areas {
    fun of(doc: SiteDoc): List<Area> {
        val runEnds = doc.runs.filter { it.open }.map { r ->
            r to r.lines.flatMap { l -> if (l.size == 0) emptyList() else listOf(l.xy[0] to l.xy[1], l.xy[l.xy.size - 2] to l.xy[l.xy.size - 1]) }
        }
        val out = ArrayList<Area>()
        for (lift in doc.lifts) {
            if (!lift.open) continue
            val name = lift.he?.takeIf { it.isNotBlank() } ?: lift.name?.takeIf { it.isNotBlank() } ?: lift.ref?.takeIf { it.isNotBlank() } ?: continue
            val ends = lift.lines.filter { it.size >= 2 }.flatMap { l -> listOf(l.xy[0] to l.xy[1], l.xy[l.xy.size - 2] to l.xy[l.xy.size - 1]) }
            if (ends.isEmpty()) continue
            val grades = HashMap<Grade, Int>()
            for ((run, re) in runEnds) {
                val near = re.any { (x, y) -> ends.any { (a, b) -> hypot((x - a).toDouble(), (y - b).toDouble()) <= PlannerRules.AREA_RUN_M } }
                if (near) grades[run.grade] = (grades[run.grade] ?: 0) + 1
            }
            if (grades.keys.none { it != Grade.LINK && it != Grade.OTHER }) continue
            out += Area(lift.id, name, ends.map { it.first }.average(), ends.map { it.second }.average(), grades)
        }
        return out
    }
}

/** The lunch line of a day: a restaurant, or why there is none. */
sealed interface Lunch {
    class At(val item: CommunityItem) : Lunch
    /** "עוד אין המלצה מגולשים": the site has no approved restaurant at all. */
    data object NoneAtSite : Lunch
    /** "עוד אין המלצה מגולשים בצד הזה": none near this day's areas. */
    data object NoneHere : Lunch
}

/** One "כרטיס יום": the day's date, where to ski in the morning and the afternoon, and lunch. */
class PlanDay(val index: Int, val date: LocalDate, val morning: Area?, val afternoon: Area?, val lunch: Lunch)

/** "כרטיס 'ציוד'": the cheapest approved shop with a price a day, and whether the site has any shop at all. */
class Gear(val shop: CommunityItem?, val anyShop: Boolean)

/** The plan of a [Trip]: day cards, the gear card, and what the budget is computed from. */
class Plan(val trip: Trip, val days: List<PlanDay>, val gear: Gear, val community: CommunityPage, val areas: Boolean) {
    /** "שורת המקור": how many approved items of the site the plan was built from; 0 for "עוד אין מידע מגולשים". */
    val sourceItems: Int get() = community.items.count { !it.pending && it.kind != ItemKind.FIX }

    /** The restaurants of the plan, each once, for "ממוצע 'מחיר טיפוסי' של המסעדות שבתוכנית" (spec 07, line 228). */
    val restaurants: List<CommunityItem> get() = days.mapNotNull { (it.lunch as? Lunch.At)?.item }.distinctBy { it.id }
}

/**
 * Builds a plan on the phone from the approved items and, when the site's map is on the phone, its areas (decision:
 * not in the server; spec 07 recommends the server, but the phone has everything the rules use and so a plan is
 * built without reception too).
 */
object PlanBuilder {
    /** Lat/lon to a doc's east/north metres. */
    fun interface Place {
        fun at(lat: Double, lon: Double): Pair<Double, Double>
    }

    /** Builds with [doc]'s areas, placing the restaurants in the same doc's frame; without a doc, no areas. */
    fun build(trip: Trip, community: CommunityPage, doc: SiteDoc?): Plan =
        if (doc == null) build(trip, community, emptyList(), null)
        else build(trip, community, Areas.of(doc)) { lat, lon -> doc.east(lon) to doc.north(lat) }

    fun build(trip: Trip, community: CommunityPage, areas: List<Area>, place: Place?): Plan {
        val fit = areas.filter { it.gradeFor(trip.level) != null }
            .sortedWith(compareByDescending<Area> { it.ease }.thenBy { it.name })
            .take(PlannerRules.AREAS_MAX)
        val foods = community.items.filter { it.kind == ItemKind.FOOD && !it.pending }
            .sortedWith(compareByDescending<CommunityItem> { it.rating ?: 0 })      // the server's order breaks ties
        val used = HashSet<String>()
        val days = trip.skiDates().mapIndexed { i, date ->
            val morning = fit.getOrNull((2 * i) % fit.size.coerceAtLeast(1))
            val afternoon = fit.getOrNull((2 * i + 1) % fit.size.coerceAtLeast(1))
            PlanDay(i + 1, date, morning, afternoon, lunch(foods, listOfNotNull(morning, afternoon), used, place.takeIf { fit.isNotEmpty() }))
        }
        return Plan(trip, days, gear(community), community, fit.isNotEmpty())
    }

    /**
     * "כרטיס 'ציוד'" (spec 07, line 227): "החנות עם המחיר ליום הנמוך ביותר מבין המאושרות ... חנות בלי מחיר לא
     * נבחרת". It needs the site only ("כשיש אתר"), not the dates, so the card shows before the plan does.
     */
    fun gear(community: CommunityPage): Gear {
        val shops = community.items.filter { it.kind == ItemKind.RENT && !it.pending }
        return Gear(shops.filter { it.price != null }.minByOrNull { it.price!! }, shops.isNotEmpty())
    }

    /**
     * "מסעדת הצהריים היא המסעדה המאושרת בדירוג הגבוה ביותר באזור של אותו יום. מסעדה לא חוזרת פעמיים עד שכל
     * המסעדות שובצו" (spec 07, line 225). Without areas (no map on the phone) every restaurant is "in the area".
     */
    private fun lunch(foods: List<CommunityItem>, day: List<Area>, used: HashSet<String>, place: Place?): Lunch {
        if (foods.isEmpty()) return Lunch.NoneAtSite
        val near = if (place == null) foods else foods.filter { f ->
            val lat = f.lat
            val lon = f.lon
            if (lat == null || lon == null) false
            else place.at(lat, lon).let { (e, n) -> day.any { a -> hypot(e - a.e, n - a.n) <= PlannerRules.AREA_FOOD_M } }
        }
        if (near.isEmpty()) return Lunch.NoneHere
        if (foods.all { it.id in used }) used.clear()
        val pick = near.firstOrNull { it.id !in used } ?: near.first()
        used += pick.id
        return Lunch.At(pick)
    }
}

/** A row of "תקציב משוער": its sum in the site's currency, or null for "אין מחיר עדיין". */
class Budget(val pass: Int?, val rent: Int?, val food: Int?) {
    private val known = listOfNotNull(pass, rent, food)

    /** "'סך הכול' מציג את סכום השורות הידועות ... אם אין אף מחיר, 'סך הכול' ריק". */
    val total: Int? get() = if (known.isEmpty()) null else known.sum()

    /** "עם התווית 'חלקי'". */
    val partial: Boolean get() = known.isNotEmpty() && known.size < 3

    companion object {
        /**
         * Spec 07, line 228: "סקי-פס = מחיר יומי למבוגר כפול מבוגרים כפול ימי גלישה, ועוד מחיר יומי לילד כפול ילדים
         * כפול ימי גלישה. השכרה = מחיר ליום של החנות הזולה כפול מספר האנשים כפול ימי גלישה. אוכל = ממוצע 'מחיר
         * טיפוסי' של המסעדות שבתוכנית כפול מספר האנשים כפול ימי גלישה." A price that is needed and missing makes the
         * row unknown: "האפליקציה לא משלימה מחיר חסר בניחוש".
         */
        fun of(plan: Plan, trip: Trip): Budget {
            val days = trip.skiDays
            val p = plan.community.pass
            val pass = if (p?.adult == null || (trip.children > 0 && p.child == null)) null
            else p.adult * trip.adults * days + (p.child ?: 0) * trip.children * days
            val rent = plan.gear.shop?.price?.let { it * trip.people * days }
            val prices = plan.restaurants.mapNotNull { it.price }
            // the average is rounded first ("מעוגלים למספר שלם"), so twice the people is exactly twice the sum
            val food = if (prices.isEmpty()) null else prices.average().roundToInt() * trip.people * days
            return Budget(pass, rent, food)
        }
    }
}
