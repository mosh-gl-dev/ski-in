package app.skiin.nav

import android.os.SystemClock
import app.skiin.core.Rules
import app.skiin.core.nav.GuideFix
import app.skiin.core.nav.NavRoute
import app.skiin.core.nav.RouteSim
import app.skiin.core.rec.Fix
import app.skiin.core.sitedoc.SiteDoc
import app.skiin.rec.RecState
import app.skiin.rec.RecStatus
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.mapNotNull

/**
 * Where guidance gets its positions and its clock from. Guidance knows nothing else about the phone, so the
 * recording, the simulation and a test feed it the same way.
 */
interface GuideFeed {
    /** The time guidance lives in: arrival times and "said 60 seconds ago" are counted in it. */
    fun nowMs(): Long

    /** Every new position, in the order it arrived. */
    val fixes: Flow<GuideFix>

    /** Guidance planned a new route. Only a made-up skier needs to know. */
    fun follow(route: NavRoute) {}
}

/**
 * The live position: the last fix of the recording, as often as the recording gets one, in the metres of the site map.
 * [uptimeNs] is the clock the phone stamps a fix with (nanoseconds since it was switched on).
 */
class RecFeed(
    private val doc: SiteDoc,
    status: Flow<RecStatus> = RecState.status,
    private val uptimeNs: () -> Long = { SystemClock.elapsedRealtimeNanos() },
) : GuideFeed {
    override fun nowMs(): Long = System.currentTimeMillis()

    // a fix left over from a recording that has stopped says nothing about where the skier is now
    override val fixes: Flow<GuideFix> =
        status.filter { it.running }.mapNotNull { it.lastFix }.distinctUntilChanged().map { of(it, doc, nowMs(), uptimeNs()) }

    companion object {
        /**
         * A recorded fix as guidance takes it. Only a fresh satellite fix can be usable: any other gets an
         * accuracy that is never good enough, and still moves the marker. A fix is old when it was taken more
         * than [Rules.NAV_FIX_MAX_AGE_MS] before [uptimeNs] (the last one the recording holds when guidance
         * starts may be minutes old): it must not move the route on, start a prompt or count as arriving.
         */
        fun of(fix: Fix, doc: SiteDoc, nowMs: Long, uptimeNs: Long = fix.elapsedNs): GuideFix {
            val old = uptimeNs - fix.elapsedNs > Rules.NAV_FIX_MAX_AGE_MS * 1_000_000L
            val accuracy = if (fix.provider == "gps" && !old) fix.hAcc ?: Float.MAX_VALUE else Float.MAX_VALUE
            return GuideFix(nowMs, doc.east(fix.lon).toFloat(), doc.north(fix.lat).toFloat(), accuracy)
        }
    }
}

/**
 * The simulation of More > "פיתוח": a made-up skier ([RouteSim]) whose every second takes a twentieth of a real
 * one. While [slow] says so (a notice is on the screen, a question is open) and once the trip is over, they
 * live at the real pace, so what the screen shows for 30 or 10 seconds can be read.
 */
class SimFeed(private val sim: RouteSim, startMs: Long, private val slow: () -> Boolean) : GuideFeed {
    private var t = startMs

    override fun nowMs(): Long = t

    override val fixes: Flow<GuideFix> = flow {
        val p = FloatArray(2)
        while (true) {
            delay(if (sim.done || slow()) SECOND_MS else SECOND_MS / Rules.NAV_SIM_SPEEDUP)
            t += SECOND_MS
            sim.step(p)
            emit(GuideFix(t, p[0], p[1], Rules.NAV_SIM_ACCURACY_M))
        }
    }

    override fun follow(route: NavRoute) = sim.follow(route)

    private companion object {
        const val SECOND_MS = 1000L
    }
}
