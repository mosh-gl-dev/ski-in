package app.skiin.site

import app.skiin.core.sitedoc.ops.DocJson

/** The state of one run or lift that is not open (spec 12, "מצב מסלולים ורכבלים"). */
data class RefStatus(
    /** "closed_today" (ends at the site's midnight) or "closed" (no end). */
    val state: String,
    /** Epoch ms, or null when it has no end. */
    val until: Long?,
    /** "rules" or "admin". */
    val by: String,
)

/** One answer button of a question: the key that goes to the server and the Hebrew text it shows. */
data class Answer(val key: String, val he: String)

/**
 * The condition the phone checks from its own recent positions before it shows a question (spec 12, "מתי השרת
 * שואל, ואת מי"; rule 18). The names are the server's.
 */
data class Condition(
    val windowMin: Int = 30,
    /** The skier must have skied the run (or the way) itself. */
    val ranOn: Boolean = false,
    val nearM: Double = SiteRules.NEAR_M,
    val entryM: Double = SiteRules.ENTRY_M,
    /** Refs of the lifts whose top station is near the run's entry: riding one makes a closure question relevant. */
    val liftLeads: List<String> = emptyList(),
    /** What gives weight 2: "ran_on", "entry_50" or "station_50". */
    val weight2: String = "ran_on",
    /** What gives weight 1: "near_300", "lift_leads" or null (no weight 1). */
    val weight1: String? = null,
)

/** A question of the server, as the site channel sends it. Its [text] is the server's, word for word. */
data class Question(
    val id: String,
    /** "closed", "new_run" or "color". */
    val kind: String,
    /** "piste:<doc id>", "lift:<doc id>", or "off" for a new run. */
    val ref: String,
    /** A new run: the way, latitude and longitude. */
    val line: List<DoubleArray>,
    val text: String,
    val answers: List<Answer>,
    /** When the server stops taking answers, epoch ms. */
    val closes: Long,
    val condition: Condition,
)

/** What `GET /v1/site/<site>/state` and every "state" event of the site channel hold. */
data class SiteState(
    val site: String,
    /** The map version the server has published. */
    val version: Int,
    /** Only the runs and lifts that are not open. */
    val status: Map<String, RefStatus>,
    val questions: List<Question>,
    /** The server's clock when it was sent. */
    val t: Long,
    /**
     * The lifts' closing times of the day (README "Lift closing times", decision 129): "HH:MM" on the site's clock by
     * lift ref, and "*" for every lift without one. Empty when the server knows none for the site.
     */
    val hours: Map<String, String> = emptyMap(),
) {
    companion object {
        /** Reads the JSON of the contract; throws IllegalArgumentException when it is not that. */
        fun parse(text: String): SiteState = of(DocJson.parseObj(text))

        @Suppress("UNCHECKED_CAST")
        fun of(j: Map<String, Any?>): SiteState {
            val site = j["site"] as? String ?: throw IllegalArgumentException("no site")
            val status = LinkedHashMap<String, RefStatus>()
            (j["status"] as? Map<String, Any?>)?.forEach { (ref, v) ->
                val m = v as? Map<String, Any?> ?: return@forEach
                val state = m["state"] as? String ?: return@forEach
                if (state == "open") return@forEach
                status[ref] = RefStatus(state, (m["until"] as? Number)?.toLong(), m["by"] as? String ?: "rules")
            }
            val questions = ((j["questions"] as? List<*>) ?: emptyList<Any?>()).mapNotNull { q -> question(q as? Map<String, Any?>) }
            // a value that is not a string is left out here; one that is no time, by ClosingHours.parse
            val hours = LinkedHashMap<String, String>()
            (j["hours"] as? Map<String, Any?>)?.forEach { (ref, v) -> if (v is String) hours[ref] = v }
            return SiteState(site, (j["version"] as? Number)?.toInt() ?: 0, status, questions, (j["t"] as? Number)?.toLong() ?: 0L, hours)
        }

        @Suppress("UNCHECKED_CAST")
        private fun question(q: Map<String, Any?>?): Question? {
            if (q == null) return null
            val id = q["id"] as? String ?: return null
            val kind = q["kind"] as? String ?: return null
            val text = q["text_he"] as? String ?: return null
            val answers = ((q["answers"] as? List<*>) ?: emptyList<Any?>()).mapNotNull { a ->
                val m = a as? Map<String, Any?> ?: return@mapNotNull null
                Answer(m["key"] as? String ?: return@mapNotNull null, m["he"] as? String ?: return@mapNotNull null)
            }
            if (answers.isEmpty()) return null
            val line = ((q["line"] as? List<*>) ?: emptyList<Any?>()).mapNotNull { p ->
                val l = p as? List<*> ?: return@mapNotNull null
                if (l.size < 2) return@mapNotNull null
                doubleArrayOf((l[0] as? Number ?: return@mapNotNull null).toDouble(), (l[1] as? Number ?: return@mapNotNull null).toDouble())
            }
            val c = q["condition"] as? Map<String, Any?> ?: emptyMap()
            val cond = Condition(
                windowMin = (c["window_min"] as? Number)?.toInt() ?: (SiteRules.WINDOW_MS / 60_000L).toInt(),
                ranOn = c["ran_on"] == true,
                nearM = (c["near_m"] as? Number)?.toDouble() ?: SiteRules.NEAR_M,
                entryM = (c["entry_m"] as? Number)?.toDouble() ?: SiteRules.ENTRY_M,
                liftLeads = ((c["lift_leads"] as? List<*>) ?: emptyList<Any?>()).filterIsInstance<String>(),
                weight2 = c["weight2"] as? String ?: "ran_on",
                weight1 = c["weight1"] as? String,
            )
            return Question(id, kind, q["ref"] as? String ?: "off", line, text, answers, (q["closes"] as? Number)?.toLong() ?: 0L, cond)
        }
    }
}
