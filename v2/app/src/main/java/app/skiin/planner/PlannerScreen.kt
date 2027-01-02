package app.skiin.planner

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import app.skiin.R
import app.skiin.community.LoadProblem
import app.skiin.core.planner.Budget
import app.skiin.core.planner.Gear
import app.skiin.core.planner.Level
import app.skiin.core.planner.Lunch
import app.skiin.core.planner.Plan
import app.skiin.core.planner.PlanDay
import app.skiin.core.planner.PlannerRules
import app.skiin.core.planner.Trip
import app.skiin.core.weather.Forecast
import app.skiin.ui.Card
import app.skiin.ui.ChoiceChip
import app.skiin.ui.Ink
import app.skiin.ui.Page
import app.skiin.ui.PrimaryButton
import app.skiin.ui.RowLine
import app.skiin.ui.Tag
import app.skiin.ui.TextLink
import app.skiin.ui.TopBar
import app.skiin.ui.Txt
import app.skiin.weather.WeatherCard
import app.skiin.weather.WeatherDayLine
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.util.Locale

/** What "תכנון טיול" shows. */
class PlannerView(
    val trip: Trip,
    /** "אישגל, אוסטריה", or null before a site is chosen. */
    val where: String?,
    /** The site's name alone, for "עוד אין מידע מגולשים על [שם האתר]". */
    val siteName: String,
    /** The plan of the trip as it was when the user stopped changing it; null while there is none. */
    val plan: Plan?,
    /** "כרטיס 'ציוד'": from the site's items alone ("כשיש אתר"), so it shows before the dates; null while they load. */
    val gear: Gear?,
    /** The 500 ms wait or the build: the day cards show grey. */
    val building: Boolean,
    val budget: Budget?,
    val currency: String?,
    /** Why the community shown is not the server's answer of now; with [noCommunity], there is none at all. */
    val problem: LoadProblem?,
    val noCommunity: Boolean,
    val mapHere: Boolean,
    val forecast: Forecast?,
    val nowMs: Long,
    val saved: Boolean,
    val news: Boolean,
    val hasSaved: Boolean,
)

/** What the screen can ask for. */
class PlannerActions(
    val back: () -> Unit = {},
    val chooseSite: () -> Unit = {},
    val pickFrom: () -> Unit = {},
    val pickTo: () -> Unit = {},
    val skiDays: (Int) -> Unit = {},
    val adults: (Int) -> Unit = {},
    val children: (Int) -> Unit = {},
    val level: (Level) -> Unit = {},
    val save: () -> Unit = {},
    val share: () -> Unit = {},
    val add: () -> Unit = {},
    val addRent: () -> Unit = {},
    val rentList: () -> Unit = {},
    val retry: () -> Unit = {},
    val update: () -> Unit = {},
    val mine: () -> Unit = {},
)

private val dateFmt = DateTimeFormatter.ofPattern("dd.MM.yyyy")
private val weekday = DateTimeFormatter.ofPattern("EEEE", Locale.forLanguageTag("he"))

/**
 * "תכנון טיול" (spec 07): where, when and who, then the day cards, the gear, the estimated budget and the actions.
 * It reads no position and has no speeds.
 */
@Composable
fun PlannerScreen(v: PlannerView, act: PlannerActions) {
    Page(gap = 14.dp) {
        TopBar(stringResource(R.string.plan_title), act.back)
        if (v.hasSaved) TextLink(stringResource(R.string.plan_mine), act.mine)
        Where(v, act)
        When(v.trip, act)
        Who(v.trip, act)
        val t = v.trip
        if (t.site == null) {
            Txt(stringResource(R.string.plan_need_site), 15f, color = Ink.Dim)
            return@Page
        }
        WeatherCard(v.forecast, v.nowMs)
        if (!t.ready) {
            Txt(stringResource(R.string.plan_need_dates), 15f, color = Ink.Dim)
            Gear(v, act)
            TextLink(stringResource(R.string.plan_missing), act.add, color = Ink.Dim)
            return@Page
        }
        when {
            v.problem == LoadProblem.OFFLINE && !v.noCommunity -> Banner(stringResource(R.string.plan_offline))
            v.noCommunity && v.problem != null -> {
                Card(Modifier.fillMaxWidth(), pad = PaddingValues(16.dp), gap = 6.dp) {
                    Txt(stringResource(if (v.problem == LoadProblem.OFFLINE) R.string.plan_offline else R.string.plan_failed), 15f, weight = 700)
                    TextLink(stringResource(R.string.plan_retry), act.retry)
                }
                return@Page
            }
        }
        if (v.news) {
            Card(Modifier.fillMaxWidth(), bg = Ink.PrimarySoft, line = Ink.PrimarySoft, pad = PaddingValues(horizontal = 16.dp, vertical = 8.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Txt(stringResource(R.string.plan_news), 14f, Modifier.weight(1f), color = Ink.PrimaryText, weight = 700)
                    Box(Modifier.heightIn(min = 44.dp).clickable(role = Role.Button, onClick = act.update).padding(horizontal = 8.dp), contentAlignment = Alignment.Center) {
                        Txt(stringResource(R.string.plan_update), 14f, color = Ink.Primary, weight = 800)
                    }
                }
            }
        }
        Txt(stringResource(R.string.plan_yours), 19f, Modifier.semantics { heading() }, weight = 900)
        val plan = v.plan
        if (plan != null) {
            val n = plan.sourceItems
            Txt(
                if (n == 1) stringResource(R.string.plan_source_one, v.siteName) else if (n > 0) stringResource(R.string.plan_source, n, v.siteName) else stringResource(R.string.plan_source_none, v.siteName),
                13f, color = Ink.Dim,
            )
            if (!plan.areas && !v.mapHere) Txt(stringResource(R.string.plan_source_no_map), 13f, color = Ink.Dim, line = 19f)
        }
        val farDays = t.skiDates().any { v.forecast?.day(it) == null }
        if (plan == null || v.building) {
            repeat(t.skiDays) { Skeleton() }
        } else {
            for (d in plan.days) DayCard(d, v.forecast)
            if (v.forecast != null && farDays) Txt(stringResource(R.string.plan_forecast_far), 12.5f, color = Ink.Dim)
        }
        Gear(v, act)
        v.budget?.let { BudgetCard(it, v.currency) }
        PrimaryButton(
            stringResource(if (v.saved) R.string.plan_saved_button else R.string.plan_save), act.save,
            enabled = !v.saved && plan != null, height = 56.dp, textSize = 17f, arrow = false,
        )
        OutlineButton(stringResource(R.string.plan_share), act.share, enabled = plan != null)
        TextLink(stringResource(R.string.plan_missing), act.add, color = Ink.Dim)
    }
}

/** A step's name over its card. */
@Composable
private fun Step(title: String, content: @Composable () -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Txt(title, 13f, Modifier.padding(horizontal = 4.dp).semantics { heading() }, color = Ink.Dim, weight = 700)
        content()
    }
}

/** Step 1, "לאן". */
@Composable
private fun Where(v: PlannerView, act: PlannerActions) = Step(stringResource(R.string.plan_step_where)) {
    Card(Modifier.fillMaxWidth(), pad = PaddingValues(horizontal = 16.dp, vertical = 8.dp)) {
        if (v.where == null) {
            PrimaryButton(stringResource(R.string.plan_choose_site), act.chooseSite, height = 52.dp, textSize = 16f)
        } else Row(verticalAlignment = Alignment.CenterVertically) {
            Txt(v.where, 17f, Modifier.weight(1f), weight = 800)
            Box(Modifier.heightIn(min = 44.dp).clickable(role = Role.Button, onClick = act.chooseSite).padding(horizontal = 8.dp), contentAlignment = Alignment.Center) {
                Txt(stringResource(R.string.plan_change_site), 14f, color = Ink.Primary, weight = 700)
            }
        }
    }
}

/** Step 2, "מתי": the two dates (only by the picker) and the ski days. */
@Composable
private fun When(t: Trip, act: PlannerActions) = Step(stringResource(R.string.plan_step_when)) {
    Card(Modifier.fillMaxWidth(), pad = PaddingValues(16.dp), gap = 10.dp) {
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            DateBox(stringResource(R.string.plan_from), t.from, act.pickFrom, Modifier.weight(1f))
            DateBox(stringResource(R.string.plan_to), t.to, act.pickTo, Modifier.weight(1f))
        }
        RowLine()
        Counter(
            stringResource(R.string.plan_ski_days),
            if (t.rangeDays > 0) stringResource(R.string.plan_of_days, t.rangeDays) else null,
            t.skiDays, minusOn = t.rangeDays > 0 && t.skiDays > 1, plusOn = t.rangeDays > 0 && t.skiDays < t.rangeDays,
        ) { act.skiDays(it) }
    }
}

@Composable
private fun DateBox(label: String, day: LocalDate?, onClick: () -> Unit, modifier: Modifier) {
    Column(
        modifier.clip(RoundedCornerShape(14.dp)).background(Ink.SurfaceHi).clickable(role = Role.Button, onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 10.dp),
        verticalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        Txt(label, 12.5f, color = Ink.Dim)
        Txt(day?.let { stringResource(R.string.plan_date, it.format(dateFmt)) } ?: stringResource(R.string.plan_pick_date), 16f,
            color = if (day == null) Ink.Dim else Ink.Text, weight = 700, maxLines = 1)
    }
}

/** Step 3, "מי": adults, children and the level. */
@Composable
private fun Who(t: Trip, act: PlannerActions) = Step(stringResource(R.string.plan_step_who)) {
    Card(Modifier.fillMaxWidth(), pad = PaddingValues(16.dp), gap = 10.dp) {
        Counter(stringResource(R.string.plan_adults), null, t.adults, t.adults > PlannerRules.ADULTS_MIN, t.adults < PlannerRules.ADULTS_MAX) { act.adults(it) }
        RowLine()
        Counter(stringResource(R.string.plan_children), stringResource(R.string.plan_children_sub), t.children,
            t.children > PlannerRules.CHILDREN_MIN, t.children < PlannerRules.CHILDREN_MAX) { act.children(it) }
        RowLine()
        Txt(stringResource(R.string.plan_level), 15f, weight = 500)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            for (l in Level.entries) ChoiceChip(stringResource(levelName(l)), t.level == l, { act.level(l) }, Modifier.weight(1f))
        }
    }
}

private fun levelName(l: Level) = when (l) {
    Level.BEGINNER -> R.string.plan_level_beginner
    Level.INTERMEDIATE -> R.string.plan_level_intermediate
    Level.ADVANCED -> R.string.plan_level_advanced
}

/** A number with "פחות" and "עוד" round it; a button at its end of the range is off. */
@Composable
private fun Counter(title: String, sub: String?, value: Int, minusOn: Boolean, plusOn: Boolean, set: (Int) -> Unit) {
    Row(Modifier.fillMaxWidth().heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Txt(title, 15f, weight = 500)
            if (sub != null) Txt(sub, 12.5f, color = Ink.Dim)
        }
        StepButton("−", stringResource(R.string.plan_less, title), minusOn) { set(value - 1) }
        Txt(value.toString(), 18f, Modifier.padding(horizontal = 12.dp), weight = 900)
        StepButton("+", stringResource(R.string.plan_more, title), plusOn) { set(value + 1) }
    }
}

@Composable
private fun StepButton(sign: String, label: String, enabled: Boolean, onClick: () -> Unit) {
    Box(
        Modifier.size(44.dp).clip(RoundedCornerShape(22.dp)).background(Ink.SurfaceHi).alpha(if (enabled) 1f else .35f)
            .clickable(enabled = enabled, role = Role.Button, onClick = onClick).semantics { contentDescription = label },
        contentAlignment = Alignment.Center,
    ) { Txt(sign, 22f, weight = 800) }
}

/** A grey card while the plan is built. */
@Composable
private fun Skeleton() {
    Card(Modifier.fillMaxWidth().height(132.dp), bg = Ink.SurfaceHi) {}
}

/** "כרטיס יום": "יום N", the weekday and date, the morning, lunch and the afternoon, and the day's forecast. */
@Composable
private fun DayCard(d: PlanDay, forecast: Forecast?) {
    Card(Modifier.fillMaxWidth(), pad = PaddingValues(16.dp), gap = 8.dp) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Txt(stringResource(R.string.plan_day, d.index), 17f, Modifier.weight(1f), weight = 900)
            Txt(stringResource(R.string.plan_day_date, d.date.format(weekday), d.date.format(dateFmt)), 13f, color = Ink.Dim, maxLines = 1)
        }
        forecast?.day(d.date)?.let { WeatherDayLine(it) }
        Part(stringResource(R.string.plan_morning), d.morning?.let { stringResource(R.string.plan_area, it.name) } ?: stringResource(R.string.plan_area_none))
        Part(stringResource(R.string.plan_lunch), when (val l = d.lunch) {
            is Lunch.At -> stringResource(if (l.item.female) R.string.plan_lunch_by_f else R.string.plan_lunch_by_m, l.item.name, l.item.by)
            Lunch.NoneAtSite -> stringResource(R.string.plan_lunch_none)
            Lunch.NoneHere -> stringResource(R.string.plan_lunch_none_here)
        })
        Part(stringResource(R.string.plan_afternoon), d.afternoon?.let { stringResource(R.string.plan_area, it.name) } ?: stringResource(R.string.plan_area_none))
    }
}

@Composable
private fun Part(name: String, text: String) {
    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        Txt(name, 13.5f, Modifier.weight(.38f), color = Ink.Dim, weight = 700)
        Txt(text, 14.5f, Modifier.weight(1f), line = 20f)
    }
}

/** "כרטיס 'ציוד'": the cheapest approved shop with a price a day, or the empty line and "הוסף". */
@Composable
private fun Gear(v: PlannerView, act: PlannerActions) {
    val gear = v.gear ?: return
    val shop = gear.shop
    Card(Modifier.fillMaxWidth(), pad = PaddingValues(16.dp), gap = 6.dp) {
        Txt(stringResource(R.string.plan_gear), 17f, Modifier.semantics { heading() }, weight = 900)
        if (shop != null) {
            Txt(shop.name, 15f, weight = 700)
            Txt(stringResource(R.string.plan_gear_cheapest), 13f, color = Ink.Dim)
            shop.price?.let { Txt(stringResource(R.string.plan_gear_day, money(it, v.currency)), 14f, weight = 700) }
        } else if (!gear.anyShop) {
            // shops without a price are not chosen, but they are in the list "לרשימה" opens
            Txt(stringResource(R.string.plan_gear_none), 13.5f, color = Ink.Dim)
        }
        if (gear.anyShop) TextLink(stringResource(R.string.plan_gear_list), act.rentList)
        else TextLink(stringResource(R.string.plan_gear_add), act.addRent)
    }
}

/** "כרטיס 'תקציב משוער'": three rows, the total and "הערכה בלבד" always with them. */
@Composable
private fun BudgetCard(b: Budget, currency: String?) {
    Card(Modifier.fillMaxWidth(), pad = PaddingValues(16.dp), gap = 8.dp) {
        Txt(stringResource(R.string.plan_budget), 17f, Modifier.semantics { heading() }, weight = 900)
        BudgetRow(stringResource(R.string.plan_budget_pass), b.pass, currency)
        BudgetRow(stringResource(R.string.plan_budget_rent), b.rent, currency)
        BudgetRow(stringResource(R.string.plan_budget_food), b.food, currency)
        RowLine()
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Txt(stringResource(R.string.plan_budget_total), 15f, Modifier.weight(1f), weight = 800)
            if (b.partial) Tag(stringResource(R.string.plan_budget_partial), Ink.AmberSoft, Ink.Amber)
            b.total?.let { Txt(money(it, currency), 16f, weight = 900) }
        }
        Txt(stringResource(R.string.plan_budget_note), 12.5f, color = Ink.Dim, line = 18f)
    }
}

@Composable
private fun BudgetRow(name: String, sum: Int?, currency: String?) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Txt(name, 14.5f, Modifier.weight(1f))
        Txt(sum?.let { money(it, currency) } ?: stringResource(R.string.plan_budget_no_price), 14.5f,
            color = if (sum == null) Ink.Dim else Ink.Text, weight = if (sum == null) 400 else 700)
    }
}

/** A sum in the site's money, thousands grouped, the currency's code after it ("1,240 EUR"); the number alone when unknown. */
@Composable
internal fun money(n: Int, currency: String?): String {
    val num = java.text.NumberFormat.getIntegerInstance(Locale.US).format(n)
    return if (currency == null) stringResource(R.string.plan_money_bare, num) else stringResource(R.string.plan_money, num, currency)
}

@Composable
private fun Banner(text: String) {
    Card(Modifier.fillMaxWidth(), bg = Ink.AmberSoft, line = Ink.AmberSoft, pad = PaddingValues(horizontal = 16.dp, vertical = 10.dp)) {
        Txt(text, 14f, color = Ink.Amber, weight = 700)
    }
}

/** A wide outlined button, second to the blue one (as on the site page). */
@Composable
private fun OutlineButton(text: String, onClick: () -> Unit, enabled: Boolean) {
    val shape = RoundedCornerShape(20.dp)
    Box(
        Modifier.fillMaxWidth().height(52.dp).clip(shape).border(1.dp, Ink.LineHi, shape).background(Ink.Surface).alpha(if (enabled) 1f else .45f)
            .clickable(enabled = enabled, role = Role.Button, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) { Txt(text, 16f, weight = 800) }
}
