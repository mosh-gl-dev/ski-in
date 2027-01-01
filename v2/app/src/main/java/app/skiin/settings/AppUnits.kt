package app.skiin.settings

import android.content.Context
import android.content.res.Resources
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import app.skiin.Prefs
import app.skiin.R
import app.skiin.core.units.Shown
import app.skiin.core.units.UnitName
import app.skiin.core.units.UnitSystem
import app.skiin.core.units.Units
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/**
 * The unit system the user chose ("יחידות", spec 11), for every screen that shows a distance, a height or a speed.
 * There is no temperature unit: the two systems of the spec are metres with km/h and feet with miles per hour.
 * The numbers themselves come from core's [Units]; this only holds the choice and puts units into words. A screen
 * reads [rememberUnits] and formats with [shown], so a change on the units screen shows everywhere at once.
 */
object AppUnits {
    private val flow = MutableStateFlow<UnitSystem?>(null)

    /** The choice, read from the saved settings on first use. */
    fun system(ctx: Context): UnitSystem = flow.value ?: UnitSystem.of(Prefs(ctx).units).also { flow.value = it }

    fun state(ctx: Context): StateFlow<UnitSystem?> {
        system(ctx)
        return flow
    }

    /** Saves [sys] and tells every screen. */
    fun set(ctx: Context, sys: UnitSystem) {
        Prefs(ctx).units = sys.key
        flow.value = sys
    }

    /** Forgets the cached choice (the settings were wiped with the account). */
    fun reset() {
        flow.value = null
    }
}

/** The unit system now; recomposes when it changes. */
@Composable
fun rememberUnits(): UnitSystem {
    val ctx = LocalContext.current
    val sys by AppUnits.state(ctx).collectAsState()
    return sys ?: UnitSystem.Metric
}

/** The string of a unit's word; for code that puts words together outside a composition. */
fun unitRes(u: UnitName): Int = when (u) {
    UnitName.Km -> R.string.unit_km
    UnitName.M -> R.string.unit_m
    UnitName.Mi -> R.string.unit_mi
    UnitName.Ft -> R.string.unit_ft
    UnitName.Kmh -> R.string.unit_kmh
    UnitName.Mph -> R.string.unit_mph
}

/** The word of a unit, from the string files. */
@Composable
fun unitWord(u: UnitName): String = stringResource(unitRes(u))

/**
 * The chosen system with the words of its units, for a screen that writes many amounts: [word] under or beside a
 * big number, [text] for a number and its unit inside a line.
 */
class UnitText(private val res: Resources, val sys: UnitSystem) {
    val imperial: Boolean get() = sys == UnitSystem.Imperial

    fun word(u: UnitName): String = res.getString(unitRes(u))

    /** "122 ק״מ", the number kept left to right. */
    fun text(s: Shown): String = res.getString(R.string.unit_amount, s.number, word(s.unit))
}

/** [UnitText] of the system now; a new one, and so a recomposition, when the choice changes. */
@Composable
fun rememberUnitText(): UnitText {
    val res = LocalContext.current.resources
    val sys = rememberUnits()
    return remember(res, sys) { UnitText(res, sys) }
}

/** "122 ק״מ", "75,460 רגל": a number and its unit, the number kept left to right. */
@Composable
fun shown(s: Shown): String = stringResource(R.string.unit_amount, s.number, unitWord(s.unit))

/** A promise given in km ("100 ק״מ" on the privacy screen): "62 מייל (100 ק״מ)" in imperial (spec 10, rule 15). */
@Composable
fun promiseKm(km: Int, sys: UnitSystem = rememberUnits()): String {
    val miles = Units.promiseMiles(km.toDouble(), sys)
    return if (miles == null) stringResource(R.string.unit_promise_metric, km) else stringResource(R.string.unit_promise_imperial, miles, km)
}
