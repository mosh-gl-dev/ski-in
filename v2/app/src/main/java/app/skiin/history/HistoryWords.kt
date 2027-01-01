package app.skiin.history

import android.content.res.Resources
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import app.skiin.R
import app.skiin.core.Rules
import app.skiin.core.trips.SkiDay
import app.skiin.core.trips.Trip
import app.skiin.core.units.Shown
import app.skiin.core.units.UnitName
import app.skiin.core.units.UnitSystem
import app.skiin.core.units.Units
import app.skiin.settings.rememberUnits
import app.skiin.settings.unitRes
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.util.Locale

/**
 * How "הגלישות שלי" writes dates, counts and amounts (spec 06 and the rounding rows of the constants table).
 * Every word comes from the string resources; this class only puts them together.
 */
class Words(private val res: Resources, val sys: UnitSystem = UnitSystem.Metric) {
    private val months = res.getStringArray(R.array.hs_months)
    private val weekdays = res.getStringArray(R.array.hs_weekdays)
    private val dayNames = res.getStringArray(R.array.trip_day_names)
    private val dayCounts = res.getStringArray(R.array.trip_days_words)

    private fun one(n: Int, one: Int, many: Int): String = if (n == 1) res.getString(one) else res.getString(many, n)

    fun trips(n: Int) = one(n, R.string.hs_trips_one, R.string.hs_trips_n)
    fun skiDays(n: Int) = one(n, R.string.hs_ski_days_one, R.string.hs_ski_days_n)
    fun runs(n: Int) = one(n, R.string.hs_runs_one, R.string.hs_runs_n)
    fun rides(n: Int) = one(n, R.string.hs_rides_one, R.string.hs_rides_n)
    fun two(a: String, b: String): String = res.getString(R.string.hs_two, a, b)

    /** A whole number with a comma above 999. */
    fun count(n: Long): String = String.format(Locale.US, "%,d", maxOf(n, 0))

    // Every distance, height and speed below is given in metres or km/h and comes back in the units the user chose
    // ("יחידות", spec 11): the number and its unit apart, since many screens write the unit small beside the number.

    /** The distance of a holiday, a season or all time: whole kilometres, or whole miles. */
    fun dist(m: Double): Shown = Units.total(m, sys)

    /** The whole kilometres of a holiday, always metric: for a caller that keeps the number and converts it itself. */
    fun kmCount(m: Double): Long = Math.round(clean(m) / 1000.0)

    /** The distance of a day or of one descent: one digit after the point. */
    fun dist1(m: Double): Shown = Units.km(m, sys, 1)

    /** A total descent or the height of one leg: metres rounded to [Rules.DROP_ROUND_M], or feet. */
    fun drop(m: Double): Shown = Units.height(m, sys, Rules.DROP_ROUND_M)

    /** A height above the sea, to the metre. */
    fun altitude(m: Double): Shown = Units.height(m, sys)

    /** "הירידה המהירה": the average speed of a continuous descent. */
    fun speed(kmh: Int): Shown = Units.speed(kmh.toDouble(), sys)

    /** The word of a unit: "ק״מ", "רגל". */
    fun unit(u: UnitName): String = res.getString(unitRes(u))

    /** A number and its unit in a line: "122 ק״מ", the number kept left to right. */
    fun amount(s: Shown): String = res.getString(R.string.unit_amount, s.number, unit(s.unit))

    /** Hours with one digit after the point. */
    fun hours(ms: Long): String = String.format(Locale.US, "%.1f", maxOf(ms, 0) / 3_600_000.0)

    fun minutes(ms: Long): Int = Math.round(maxOf(ms, 0) / 60_000.0).toInt()

    /** "מתוכם X ק״מ משוערים": a whole number, and one digit after the point under a kilometre. */
    fun estimated(m: Double): Shown = if (m < 1000.0) dayDist(m) else dist(m)

    /** The distance of a whole day: one digit after the point, always in the unit of its tile (miles, never feet). */
    fun dayDist(m: Double): Shown = Units.total(m, sys, 1)

    private fun clean(v: Double) = if (v.isFinite() && v > 0) v else 0.0

    fun month(d: LocalDate): String = months[d.monthValue - 1]
    fun weekday(d: LocalDate): String = weekdays[d.dayOfWeek.value - 1]

    /** "16 בדצמבר 2026". */
    fun date(d: LocalDate): String = res.getString(R.string.hs_date, d.dayOfMonth, month(d), d.year)

    /** "16 בדצמבר", with the year when it is not [today]'s. */
    fun dateShort(d: LocalDate, today: LocalDate): String =
        if (d.year == today.year) res.getString(R.string.hs_date_short, d.dayOfMonth, month(d)) else date(d)

    /** "15–17 בדצמבר 2026"; [plain] writes the hyphen of the statistics caption. */
    fun span(a: LocalDate, b: LocalDate, plain: Boolean = false): String = when {
        a == b -> date(a)
        a.year == b.year && a.month == b.month ->
            res.getString(if (plain) R.string.hs_date_span_short else R.string.hs_date_span, a.dayOfMonth, b.dayOfMonth, month(a), a.year)
        a.year == b.year -> res.getString(R.string.hs_date_span_months, a.dayOfMonth, month(a), b.dayOfMonth, month(b), b.year)
        else -> res.getString(R.string.hs_span, date(a), date(b))
    }

    /** "ינואר 2026", or "דצמבר 2025 – ינואר 2026" for a holiday that crosses a month. */
    fun monthSpan(a: LocalDate, b: LocalDate): String {
        fun my(d: LocalDate) = res.getString(R.string.hs_month_year, month(d), d.year)
        return if (a.year == b.year && a.month == b.month) my(a) else res.getString(R.string.hs_span, my(a), my(b))
    }

    /** "חופשה באישגל". */
    fun tripName(t: Trip): String = res.getString(R.string.hs_name, t.site.nameHe.ifEmpty { t.site.nameEn })

    /** "היום הראשון" to "היום העשירי", then "יום 11". */
    fun dayName(n: Int): String = if (n in 1..minOf(Rules.WORDS_UP_TO, dayNames.size)) dayNames[n - 1] else res.getString(R.string.trip_day_n, n)

    /** "שלושה ימים על ההר". */
    fun daysOnMountain(n: Int): String = if (n in 1..minOf(Rules.WORDS_UP_TO, dayCounts.size)) dayCounts[n - 1] else res.getString(R.string.trip_days_n, n)

    /** The hour of the site's clock, 24 hours. */
    fun clock(ms: Long, zone: ZoneId): String {
        val t = Instant.ofEpochMilli(ms).atZone(zone).toLocalTime()
        return String.format(Locale.US, "%02d:%02d", t.hour, t.minute)
    }

    /** "7 שעות ו-20 דקות". */
    fun duration(ms: Long): String {
        val total = minutes(ms)
        val h = total / 60
        val m = total % 60
        val hours = when (h) {
            0 -> null
            1 -> res.getString(R.string.tl_hour_one)
            2 -> res.getString(R.string.tl_hour_two)
            else -> res.getString(R.string.tl_hours_n, h)
        }
        val mins = if (m == 0 && h > 0) null else one(m, R.string.tl_minute_one, R.string.tl_minutes_n)
        return if (hours != null && mins != null) res.getString(R.string.tl_and, hours, mins) else hours ?: mins ?: ""
    }

    fun zone(day: SkiDay): ZoneId = try { ZoneId.of(day.site.zone) } catch (_: Exception) { ZoneId.systemDefault() }
}

@Composable
fun rememberWords(): Words {
    val res = LocalContext.current.resources
    // a change of "יחידות" makes new words, and every screen that holds them is drawn again
    val sys = rememberUnits()
    return remember(res, sys) { Words(res, sys) }
}
