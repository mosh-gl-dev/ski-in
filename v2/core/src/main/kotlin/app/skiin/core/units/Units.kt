package app.skiin.core.units

import java.util.Locale
import kotlin.math.roundToLong

/**
 * "יחידות" (spec 11, "מסכי המשנה של ההגדרות"): two systems and no mixing. Every computation, threshold and
 * constant of the app stays in metres and kilometres; a system only changes how a number is shown (spec 10, rule 15).
 */
enum class UnitSystem(val key: String) {
    /** "מטרים וקמ״ש": the default. */
    Metric("metric"),
    /** "רגל ומייל לשעה". */
    Imperial("imperial");

    companion object {
        /** The saved key back to a system; anything unknown is the default. */
        fun of(key: String?): UnitSystem = entries.firstOrNull { it.key == key } ?: Metric
    }
}

/** The unit a shown number is in. The app puts it into words (core sees no string files). */
enum class UnitName { Km, M, Mi, Ft, Kmh, Mph }

/** A number ready for the screen ("75,460") and its unit. */
data class Shown(val number: String, val unit: UnitName)

/** The numbers of the conversion. Spec 10, rule 15 unless marked otherwise. */
object UnitRules {
    const val M_PER_FT = 0.3048
    const val M_PER_MI = 1609.344
    const val KM_PER_MI = M_PER_MI / 1000.0

    /** Rule 15: a distance of 0.2 mile and more is shown in miles, with as many decimals as the km figure has. */
    const val MILES_FROM = 0.2

    /** Rule 15: a shorter distance is shown in feet, rounded to 50 feet. */
    const val SHORT_FT_STEP = 50

    /** Rule 15: a height and a total descent are shown in feet, rounded to 10 feet. */
    const val HEIGHT_FT_STEP = 10

    /** Not in the spec: a short distance that is shown in metres on a metric screen is shown with this many decimals of a mile. */
    const val SHORT_MI_DECIMALS = 1

    /**
     * Not in the spec: a total that is always in miles (see [Units.total]) gets digits after the point, up to this
     * many, only while it would otherwise be written as zero ("0.4 מייל" and "0.03 מייל" instead of "0 מייל").
     */
    const val TOTAL_MAX_DECIMALS = 2

    /** Spec 05, "350 מ׳ ממך": a straight-line distance to a friend is in metres below this, and in km from it up. */
    const val AWAY_KM_FROM_M = 1000.0

    /** Spec 05: the metres of such a distance are rounded to this. */
    const val AWAY_STEP_M = 10

    /** Spec 05, "1.2 ק״מ ממך": the decimals of such a distance in km. */
    const val AWAY_KM_DECIMALS = 1

    /** Spec 11, the sample row of "יחידות": "122 ק״מ · 23,000 מ׳". */
    const val SAMPLE_KM = 122.0
    const val SAMPLE_DROP_M = 23_000.0
}

/**
 * The one formatter of distances, heights and speeds (spec 10, rule 15). Numbers are grouped by thousands with a
 * comma and use Latin digits, as the rest of the app does. A value that is no number, or below zero, shows as 0.
 */
object Units {
    /**
     * A distance that a metric screen shows in km with [decimals] digits ("122 ק״מ", "4.3 ק״מ"). Imperial: miles with
     * the same digits from [UnitRules.MILES_FROM] up, feet rounded to [UnitRules.SHORT_FT_STEP] below.
     *
     * Two cases rule 15 does not speak of. Nothing at all is "0" in miles, as metric writes "0 ק״מ": it is no short
     * distance, and in feet it stood beside sibling figures in miles. And a distance that whole miles would write as
     * "0" (0.2 to 0.5 mile) stays in feet ("1,950 רגל"), so that a longer distance is never written smaller than a
     * shorter one. Only here: [meters] and [away] keep "0 רגל" for a friend who stands beside you.
     *
     * A total beside other totals (a holiday, a season, a day, a colour of the grade split) uses [total] instead.
     */
    fun km(m: Double, sys: UnitSystem, decimals: Int = 0): Shown {
        val v = clean(m)
        return when (sys) {
            UnitSystem.Metric -> Shown(fixed(v / 1000.0, decimals), UnitName.Km)
            UnitSystem.Imperial -> when {
                v <= 0.0 -> Shown(fixed(0.0, decimals), UnitName.Mi)
                decimals <= 0 && isZero(fixed(v / UnitRules.M_PER_MI, decimals)) -> feet(v)
                else -> imperialDistance(v, decimals)
            }
        }
    }

    /**
     * A total that stands in a tile or a row beside other totals (a holiday, a season, a day, the colours of the
     * grade split): it keeps the unit of its tile, so imperial is always miles and never feet. Metric is [km] exactly.
     *
     * Rule 15 puts a distance under 0.2 mile in feet; a total is not such a "short distance" but a sum whose tile and
     * whose siblings are in miles ("הכי הרבה מיילים ביום"), so it stays in miles. Nothing is "0". A total that
     * [decimals] digits would write as zero gets one more digit at a time, up to [UnitRules.TOTAL_MAX_DECIMALS]
     * ("0.4", "0.03"), so a real distance is not shown as none; below that (about 8 m) it is written as zero.
     */
    fun total(m: Double, sys: UnitSystem, decimals: Int = 0): Shown {
        val v = clean(m)
        if (sys == UnitSystem.Metric) return Shown(fixed(v / 1000.0, decimals), UnitName.Km)
        val mi = v / UnitRules.M_PER_MI
        var d = maxOf(decimals, 0)
        while (d < UnitRules.TOTAL_MAX_DECIMALS && isZero(fixed(mi, d))) d++
        // still nothing at the finest digits: the plain zero of the asked digits, not "0.00"
        return Shown(if (isZero(fixed(mi, d))) fixed(0.0, decimals) else fixed(mi, d), UnitName.Mi)
    }

    /**
     * A distance that a metric screen shows in metres ("350 מ׳ ממך", "בעוד 300 מ׳"), rounded to [stepM]. Imperial:
     * feet rounded to [UnitRules.SHORT_FT_STEP] below [UnitRules.MILES_FROM] miles, miles above it.
     */
    fun meters(m: Double, sys: UnitSystem, stepM: Int = 1): Shown {
        val v = clean(m)
        return when (sys) {
            UnitSystem.Metric -> Shown(grouped(step(v, stepM)), UnitName.M)
            UnitSystem.Imperial -> imperialDistance(v, UnitRules.SHORT_MI_DECIMALS)
        }
    }

    /**
     * A straight-line distance to a friend ("350 מ׳ ממך", "1.2 ק״מ ממך", spec 05): metric in metres rounded to
     * [UnitRules.AWAY_STEP_M] below [UnitRules.AWAY_KM_FROM_M] and in km above it. Imperial by rule 15: feet rounded
     * to 50 below 0.2 mile ("800 רגל ממך"), miles with the decimals of the km figure above it.
     */
    fun away(m: Double, sys: UnitSystem): Shown {
        val v = clean(m)
        return when (sys) {
            UnitSystem.Metric ->
                if (v < UnitRules.AWAY_KM_FROM_M) Shown(grouped(step(v, UnitRules.AWAY_STEP_M)), UnitName.M)
                else Shown(fixed(v / 1000.0, UnitRules.AWAY_KM_DECIMALS), UnitName.Km)
            UnitSystem.Imperial -> imperialDistance(v, UnitRules.AWAY_KM_DECIMALS)
        }
    }

    /** A height or a total descent ("23,000 מ׳"), metric rounded to [stepM]; imperial in feet rounded to 10. */
    fun height(m: Double, sys: UnitSystem, stepM: Int = 1): Shown {
        val v = clean(m)
        return when (sys) {
            UnitSystem.Metric -> Shown(grouped(step(v, stepM)), UnitName.M)
            UnitSystem.Imperial -> Shown(grouped(step(v / UnitRules.M_PER_FT, UnitRules.HEIGHT_FT_STEP)), UnitName.Ft)
        }
    }

    /** "הירידה המהירה", the only speed there is (an average of a continuous descent): a whole number. */
    fun speed(kmh: Double, sys: UnitSystem): Shown {
        val v = clean(kmh)
        return when (sys) {
            UnitSystem.Metric -> Shown(grouped(v.roundToLong()), UnitName.Kmh)
            UnitSystem.Imperial -> Shown(grouped((v / UnitRules.KM_PER_MI).roundToLong()), UnitName.Mph)
        }
    }

    /**
     * A promise given in km ("100 ק״מ" on the privacy screen): rule 15 shows it as "62 מייל (100 ק״מ)" in imperial.
     * The whole miles, for the app to put before the km figure; null in metric, where the km figure stands alone.
     */
    fun promiseMiles(km: Double, sys: UnitSystem): String? =
        if (sys == UnitSystem.Metric) null else grouped((clean(km) / UnitRules.KM_PER_MI).roundToLong())

    private fun imperialDistance(m: Double, decimals: Int): Shown {
        val mi = m / UnitRules.M_PER_MI
        return if (mi >= UnitRules.MILES_FROM) Shown(fixed(mi, decimals), UnitName.Mi) else feet(m)
    }

    /** Rule 15's short distance: feet rounded to [UnitRules.SHORT_FT_STEP]. */
    private fun feet(m: Double) = Shown(grouped(step(m / UnitRules.M_PER_FT, UnitRules.SHORT_FT_STEP)), UnitName.Ft)

    /** Whether a formatted number is written as zero ("0", "0.0", "0.00"). */
    private fun isZero(number: String) = number.all { it == '0' || it == '.' }

    private fun clean(v: Double) = if (v.isFinite() && v > 0) v else 0.0

    private fun step(v: Double, by: Int): Long = if (by <= 1) v.roundToLong() else (v / by).roundToLong() * by

    private fun grouped(v: Long): String = String.format(Locale.US, "%,d", v)

    private fun fixed(v: Double, decimals: Int): String =
        if (decimals <= 0) grouped(v.roundToLong()) else String.format(Locale.US, "%,.${decimals}f", v)
}
