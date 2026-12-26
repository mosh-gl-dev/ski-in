package app.skiin.core.sites

import app.skiin.core.Rules

/** What can happen to the recording. */
sealed interface RecEvent {
    /**
     * A position, from the light check or from the recording itself. It is used here and thrown away.
     * [accuracyM] and [speedMps] are what the phone reported, the speed null when it reported none;
     * [appOpen] is true while the app is on the screen; [usable] is the spec's "מיקום שמיש".
     */
    data class Position(
        val lat: Double,
        val lon: Double,
        val accuracyM: Float,
        val speedMps: Float? = null,
        val appOpen: Boolean = false,
        val usable: Boolean = false,
    ) : RecEvent

    /** A check ran and got no position. */
    data object NoPosition : RecEvent

    /** The app came to the screen, or the arrival notification was tapped. */
    data object Opened : RecEvent

    /** "עצור". */
    data object Stop : RecEvent

    /** "המשך". */
    data object Resume : RecEvent

    /** The reminder of a stop by hand was shown. */
    data object Reminded : RecEvent

    /** Nothing happened; what the phone allows may have changed (start of the phone, a permission, a switch). */
    data object Tick : RecEvent
}

/** What the phone allows right now. */
data class RecCfg(
    /** The precise-location permission is given and the phone's location is on. */
    val canRecord: Boolean = true,
    /** The switch "דגימה מלאה בכל מקום". */
    val fullSampling: Boolean = false,
    /** Recording waits for one opening of the app after an arrival. */
    val needsOpen: Boolean = Rules.REC_START_NEEDS_OPEN,
)

/** What a step did that somebody should hear about, besides the new state. */
sealed interface RecNote {
    /** "הגעה לאתר": once in a stay. */
    data class Arrived(val site: String) : RecNote

    /** The anchor moved to another site inside the same stay. */
    data class AnchorMoved(val site: String) : RecNote

    /** The recording stopped itself outside the range of the anchor [site]. */
    data class Ended(val site: String) : RecNote

    /** The stay ended without a recording running (waiting, or stopped by hand). */
    data class Left(val site: String) : RecNote
}

class RecStep(val mem: RecMem, val notes: List<RecNote>)

/**
 * The state machine of the recording (spec 10, rule 6): far, in range, at a site, a stay with its anchor
 * site, stopped by hand, blocked. Pure: the same memory and event always give the same step, and the clock
 * is handed in. The service runs exactly while the mode is [RecMode.Recording].
 */
class RecMachine(private val catalog: SiteCatalog) {

    fun step(mem: RecMem, event: RecEvent, nowMs: Long, cfg: RecCfg = RecCfg()): RecStep {
        val notes = ArrayList<RecNote>()
        var m = when (event) {
            is RecEvent.Position -> position(mem, event, nowMs, cfg, notes)
            RecEvent.NoPosition -> mem.copy(lastCheckMs = nowMs)
            RecEvent.Opened -> if (mem.mode == RecMode.Waiting) mem.copy(mode = RecMode.Recording) else mem
            RecEvent.Stop ->
                if (mem.mode == RecMode.Recording || mem.mode == RecMode.Blocked) {
                    mem.copy(mode = RecMode.Stopped, stoppedMs = nowMs, reminded = false, outsideSinceMs = 0)
                } else mem
            RecEvent.Resume -> if (mem.mode == RecMode.Stopped) mem.copy(mode = RecMode.Recording, stoppedMs = 0, reminded = false) else mem
            RecEvent.Reminded -> mem.copy(reminded = true)
            RecEvent.Tick -> mem
        }
        // "דגימה מלאה בכל מקום" is not a state: while it is on, the three idle states are "recording"
        if (cfg.fullSampling && (m.mode == RecMode.Sleeping || m.mode == RecMode.Checking || m.mode == RecMode.Waiting)) {
            m = m.copy(mode = RecMode.Recording)
        }
        // switched off outside a stay: nothing may go on recording there; the next position finds the right state
        if (!cfg.fullSampling && m.anchor.isEmpty() && m.mode != RecMode.Sleeping && m.mode != RecMode.Checking) {
            m = m.copy(mode = RecMode.Checking, stoppedMs = 0, reminded = false, outsideSinceMs = 0)
        }
        if (m.mode == RecMode.Recording && !cfg.canRecord) m = m.copy(mode = RecMode.Blocked)
        if (m.mode == RecMode.Blocked && cfg.canRecord) m = m.copy(mode = RecMode.Recording)
        return RecStep(m, notes)
    }

    private fun position(mem: RecMem, p: RecEvent.Position, nowMs: Long, cfg: RecCfg, notes: MutableList<RecNote>): RecMem {
        var m = mem.copy(lastCheckMs = nowMs)
        if (p.accuracyM > Rules.CHECK_RANGE_ACCURACY_M) return m
        // A vague position can tell the range and can never tell a site; nor can one from a plane over the site.
        // While it records, only a usable position tells the site (rule 5); before that a check's position is all there is.
        val known = if (mem.mode == RecMode.Recording) p.usable else p.usable || p.accuracyM <= Rules.CHECK_SITE_ACCURACY_M
        val sharp = known && (p.speedMps ?: 0f) <= Rules.SITE_MAX_SPEED_MPS
        val site = if (sharp) catalog.siteAt(p.lat, p.lon) else null
        if (sharp) {
            m = m.copy(hereSite = site?.id ?: "", hereMs = nowMs)
            if (site != null) m = m.copy(lastSite = site.id, lastSiteMs = nowMs)
        }
        val inAnchorRange = catalog.site(m.anchor)?.inRange(p.lat, p.lon) ?: false
        fun idle() = if (catalog.inRange(p.lat, p.lon) != null) RecMode.Checking else RecMode.Sleeping

        when (m.mode) {
            RecMode.Sleeping, RecMode.Checking ->
                if (site != null) {
                    notes.add(RecNote.Arrived(site.id))
                    m = m.copy(mode = if (cfg.needsOpen && !p.appOpen) RecMode.Waiting else RecMode.Recording, anchor = site.id, outsideSinceMs = 0)
                } else m = m.copy(mode = idle(), anchor = "")

            RecMode.Waiting -> {
                if (site != null && site.id != m.anchor) {
                    notes.add(RecNote.AnchorMoved(site.id))
                    m = m.copy(anchor = site.id)
                } else if (site == null && !inAnchorRange) {
                    notes.add(RecNote.Left(m.anchor))
                    m = m.copy(mode = idle(), anchor = "")
                }
                if (m.mode == RecMode.Waiting && p.appOpen) m = m.copy(mode = RecMode.Recording)
            }

            RecMode.Recording, RecMode.Blocked ->
                if (site != null) {
                    if (site.id != m.anchor) {
                        notes.add(if (m.anchor.isEmpty()) RecNote.Arrived(site.id) else RecNote.AnchorMoved(site.id))
                    }
                    m = m.copy(anchor = site.id, outsideSinceMs = 0)
                } else if (m.anchor.isEmpty() || inAnchorRange) {
                    m = m.copy(outsideSinceMs = 0)
                } else {
                    val since = if (m.outsideSinceMs == 0L) nowMs else m.outsideSinceMs
                    m = if (!cfg.fullSampling && nowMs - since >= Rules.SELF_STOP_AFTER_MS) {
                        notes.add(RecNote.Ended(m.anchor))
                        m.copy(mode = idle(), anchor = "", outsideSinceMs = 0)
                    } else m.copy(outsideSinceMs = since)
                }

            RecMode.Stopped ->
                if (site != null && site.id != m.anchor) {
                    notes.add(RecNote.AnchorMoved(site.id))
                    m = m.copy(anchor = site.id)
                } else if (site == null && m.anchor.isNotEmpty() && !inAnchorRange) {
                    // the stay is over, and the stop by hand ends with it
                    notes.add(RecNote.Left(m.anchor))
                    m = m.copy(mode = idle(), anchor = "", stoppedMs = 0, reminded = false)
                }
        }
        return m
    }

    companion object {
        /** How long until the next light check, from the state. */
        fun checkEveryMs(mode: RecMode): Long = if (mode == RecMode.Sleeping) Rules.CHECK_FAR_MS else Rules.CHECK_IN_RANGE_MS

        /**
         * Should opening the app run a check of its own. Far from the sites only when the last one is older than
         * [Rules.OPEN_CHECK_AFTER_MS], so that an open app reads no position there; nearer, when it is older than
         * [Rules.OPEN_CHECK_GAP_MS]. Never while recording: the recording knows where it is.
         */
        fun checkOnOpen(mem: RecMem, nowMs: Long): Boolean = when (mem.mode) {
            RecMode.Recording, RecMode.Blocked -> false
            RecMode.Sleeping -> nowMs - mem.lastCheckMs >= Rules.OPEN_CHECK_AFTER_MS
            else -> nowMs - mem.lastCheckMs >= Rules.OPEN_CHECK_GAP_MS
        }
    }
}
