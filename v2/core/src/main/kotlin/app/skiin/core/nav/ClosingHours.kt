package app.skiin.core.nav

import java.time.Instant
import java.time.LocalTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.DateTimeParseException

/**
 * When the lifts of a site stop taking people today (spec 04: "רכבל ... נסגר ב-[שעה]", "ההגעה אליו הפכה למאוחרת
 * מהסגירה"; decision 113). The site state brings them as `"hours": {"*": "16:30", "lift:<doc id>": "16:00"}`: a time of
 * day on the site's clock ([zone]) per lift ref (decision 94, the short spelling `lift:<id without "lift:">` too), and
 * [ANY] for every lift without one of its own. Runs have no closing hour here: a run is closed or open (its state).
 *
 * The planner turns them into epoch ms of the day of the planning ([NavPlanner] `hours`), so a lift reached after it
 * closes is left out of every plan and every new route, one reached shortly before is warned of, and a lift ahead
 * during guidance that would be reached too late replaces the route (spec 04). A closing hour is on the site's date of
 * the moment asked; one already past means the lift is closed for the rest of the day. Immutable, any thread.
 */
class ClosingHours(val zone: ZoneId, byRef: Map<String, LocalTime>) {
    private val byRef = HashMap(byRef)

    val isEmpty: Boolean get() = byRef.isEmpty()

    /** The time of day [liftId] (a doc id, `lift:a1`) stops taking people: its own, else the site's [ANY]; null when none is known. */
    fun timeOf(liftId: String): LocalTime? =
        byRef[REF + liftId] ?: byRef[REF + liftId.removePrefix(REF)] ?: byRef[ANY]

    /** When [liftId] stops taking people on the site's day of [nowMs], epoch ms; null when no hour is known for it. */
    fun closesAtMs(liftId: String, nowMs: Long): Long? {
        val t = timeOf(liftId) ?: return null
        val day = Instant.ofEpochMilli(nowMs).atZone(zone).toLocalDate()
        return day.atTime(t).atZone(zone).toInstant().toEpochMilli()
    }

    companion object {
        /** The key for every lift without an hour of its own. */
        const val ANY = "*"
        private const val REF = "lift:"

        /**
         * The `"hours"` object of the site state, as strings "HH:MM" by ref. A value that is not a time and a key that is
         * neither [ANY] nor a lift ref are skipped (the server may add run hours one day; nothing here reads them).
         */
        fun parse(raw: Map<String, String>, zone: ZoneId): ClosingHours {
            val out = HashMap<String, LocalTime>()
            for ((ref, v) in raw) {
                if (ref != ANY && !ref.startsWith(REF)) continue
                out[ref] = time(v.trim()) ?: continue
            }
            return ClosingHours(zone, out)
        }

        private val HM = DateTimeFormatter.ofPattern("H:mm")

        /** "16:30" or "9:00"; also the ISO form with seconds. Null for anything else. */
        private fun time(s: String): LocalTime? =
            try { LocalTime.parse(s, HM) } catch (_: DateTimeParseException) {
                try { LocalTime.parse(s) } catch (_: DateTimeParseException) { null }
            }
    }
}
