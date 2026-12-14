package app.skiin.logic

import android.content.Context
import app.skiin.data.Prefs
import app.skiin.resorts.Resorts
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/**
 * The bridge between the pure location logic and the app: builds the [SamplingPolicy] that the
 * tracking service consults, and publishes what it decided for the screens.
 *
 * The resort index is loaded on a background thread; until it is there (or if it never comes)
 * the policy gets "no index" and stays at full rate.
 */
object LocationLogic {

    /** What the sampling logic currently thinks (for the main screen, the viewer and the notification). */
    data class State(
        val zone: Zone = Zone.INSIDE,
        /** False until a position was classified against the index: show nothing about zones. */
        val known: Boolean = false,
        val resortName: String = "",
        val resortId: String = "",
        val reason: String = SamplingPolicy.REASON_START,
        /** The sampling interval really requested right now, ms. */
        val intervalMs: Long = 1000L,
        /** Whole kilometres to the outline of [resortName] (0 inside), -1 = unknown. */
        val distanceKm: Int = -1,
    ) {
        /** In a known resort (and not merely held at full rate for another reason). */
        val inResort: Boolean get() = known && zone == Zone.INSIDE && reason == SamplingPolicy.REASON_RESORT && resortName.isNotEmpty()
    }

    const val K_FULL_RATE = "logic_full_rate_everywhere"
    private const val K_ZONE = "logic_zone"
    private const val K_RESORT = "logic_resort_name"
    private const val K_RESORT_ID = "logic_resort_id"
    private const val K_KNOWN = "logic_known"
    private const val K_REASON = "logic_reason"

    private val _state = MutableStateFlow(State())
    val state: StateFlow<State> = _state

    /** The switch "sample at full rate everywhere" (default off). */
    fun fullRateEverywhere(context: Context): Boolean = try {
        Prefs(context).getBoolean(K_FULL_RATE, false)
    } catch (_: Throwable) {
        // (the switch cannot be read: any doubt means the full rate)
        true
    }

    fun setFullRateEverywhere(context: Context, on: Boolean) {
        try {
            Prefs(context).putBoolean(K_FULL_RATE, on)
        } catch (_: Throwable) {
        }
    }

    /**
     * A policy wired to the shipped resort index. Cheap, never blocks, never throws; kicks off the
     * background load of the index.
     */
    fun newPolicy(context: Context): SamplingPolicy {
        val app = context.applicationContext
        try {
            Resorts.warm(app)
        } catch (_: Throwable) {
        }
        var classifier: ZoneClassifier? = null
        return SamplingPolicy { lat, lon, previous ->
            var c = classifier
            if (c == null) {
                val idx = Resorts.peekIndex()
                if (idx == null) {
                    Resorts.warm(app) // no-op while loading or after a failure
                    return@SamplingPolicy null
                }
                c = ZoneClassifier(idx)
                classifier = c
            }
            c.classify(lat, lon, previous)
        }
    }

    private const val K_RESORT_AT = "logic_in_resort_at"
    private const val RESORT_NOTE_EVERY_MS = 10 * 60_000L
    @Volatile private var resortNotedAt = 0L

    /** Remembers that the device is in a ski resort now (written at most every ten minutes). */
    private fun noteInResort(context: Context) {
        val now = System.currentTimeMillis()
        if (now - resortNotedAt in 0 until RESORT_NOTE_EVERY_MS) return
        resortNotedAt = now
        try {
            Prefs(context).sp.edit().putLong(K_RESORT_AT, now).apply()
        } catch (_: Throwable) {
        }
    }

    /** When the device was last found inside a ski resort (wall clock, ms), 0 = never. */
    fun lastInResortMs(context: Context): Long {
        if (_state.value.inResort) return System.currentTimeMillis()
        return try {
            Prefs(context).sp.getLong(K_RESORT_AT, 0L)
        } catch (_: Throwable) {
            0L
        }
    }

    /** Called by the tracking service whenever the policy or the requested interval changed. */
    fun publish(context: Context, p: SamplingPolicy, intervalMs: Long) {
        val km = if (p.distanceM == Double.MAX_VALUE || p.distanceM.isNaN()) -1 else Math.round(p.distanceM / 1000.0).toInt()
        val s = State(p.zone, p.known, p.resortName, p.resortId, p.reason, intervalMs, km)
        if (s.inResort) noteInResort(context)
        if (s == _state.value) return
        _state.value = s
        try {
            Prefs(context).sp.edit()
                .putString(K_ZONE, s.zone.name).putBoolean(K_KNOWN, s.known)
                .putString(K_RESORT, s.resortName).putString(K_RESORT_ID, s.resortId).putString(K_REASON, s.reason)
                .apply()
        } catch (_: Throwable) {
        }
    }

    /** The last published state of an earlier process (the service is not running yet): for display only. */
    fun restore(context: Context) {
        if (_state.value.known) return
        try {
            val p = Prefs(context)
            if (!p.getBoolean(K_KNOWN, false)) return
            val zone = try {
                Zone.valueOf(p.getString(K_ZONE, Zone.INSIDE.name))
            } catch (_: Throwable) {
                Zone.INSIDE
            }
            _state.compareAndSet(
                State(),
                State(zone, true, p.getString(K_RESORT, ""), p.getString(K_RESORT_ID, ""), p.getString(K_REASON, ""), p.currentIntervalMs),
            )
        } catch (_: Throwable) {
        }
    }
}
