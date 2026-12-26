package app.skiin.site

/** Why a question is not shown now; [QuestionPacer.blocked] gives null when nothing but its relevance stands in the way. */
enum class Hold {
    /** "שאלות על מצב מסלול" is off. */
    SWITCH_OFF,
    /** Guidance is running: no question at all, neither notification nor card (spec 11). */
    GUIDANCE,
    /** Answered, closed with X, or already shown: one answer per question, and it does not come back. */
    DONE,
    /** The server stopped taking answers. */
    CLOSED,
    /** Two were shown today (rule 18). */
    QUOTA,
    /** Less than 20 minutes after the last one shown (rule 18). */
    GAP,
    /** Neither standing 60 s nor on a lift: in a descent, it waits (spec 11). */
    MOVING,
}

/**
 * The pacing rules of the questions on this phone (spec 10, rule 18; spec 11, "שאלה מהשרת לגולשים קרובים"): at
 * most 2 shown a day by the site's day, at least 20 minutes apart, never during guidance, only standing or on a
 * lift, one answer per question, and nothing with the switch off. A question held back by the quota is not kept for
 * tomorrow: it simply closes on the server. Pure; [encode] / [decode] keep it in the app's private settings.
 */
class QuestionPacer(
    /** The site day the counts are of, "YYYY-MM-DD". */
    private var day: String = "",
    /** When each question of [day] was shown. */
    private val shownAt: MutableList<Long> = ArrayList(),
    /** Question ids answered, dismissed or shown, with the time they close (to forget them a day later). */
    private val done: MutableMap<String, Long> = LinkedHashMap(),
    /**
     * Question ids answered, with the time they close: "one answer per question". Kept apart from [done], because a
     * question that was shown (a notification) must still take its one answer after the card is gone, for example
     * when Android started the app again only to deliver the tap of an answer button.
     */
    private val answeredIds: MutableMap<String, Long> = LinkedHashMap(),
) {
    fun blocked(q: Question, nowMs: Long, today: String, switchOn: Boolean, guidance: Boolean, still: Boolean): Hold? {
        roll(today)
        return when {
            !switchOn -> Hold.SWITCH_OFF
            guidance -> Hold.GUIDANCE
            q.id in done -> Hold.DONE
            q.closes <= nowMs -> Hold.CLOSED
            shownAt.size >= SiteRules.PER_DAY -> Hold.QUOTA
            shownAt.isNotEmpty() && nowMs - shownAt.last() < SiteRules.GAP_MS -> Hold.GAP
            !still -> Hold.MOVING
            else -> null
        }
    }

    /** [q] was put in front of the skier (a notification or the card): it counts against the day from now. */
    fun shown(q: Question, nowMs: Long, today: String) {
        roll(today)
        shownAt.add(nowMs)
        done[q.id] = q.closes
    }

    /** Answered or closed with X: never shown again. */
    fun finished(id: String, closes: Long) {
        done[id] = closes
    }

    fun isDone(id: String): Boolean = id in done

    /** The one answer of [id] was given: it is never shown again and a second answer is ignored. */
    fun answered(id: String, closes: Long) {
        done[id] = closes
        answeredIds[id] = closes
    }

    fun isAnswered(id: String): Boolean = id in answeredIds

    fun shownToday(today: String): Int {
        roll(today)
        return shownAt.size
    }

    /** Ids of questions that closed more than a day ago are forgotten. */
    fun prune(nowMs: Long) {
        done.entries.removeAll { it.value < nowMs - DAY_MS }
        answeredIds.entries.removeAll { it.value < nowMs - DAY_MS }
    }

    private fun roll(today: String) {
        if (today != day) {
            day = today
            shownAt.clear()
        }
    }

    fun encode(): String = day + "|" + shownAt.joinToString(",") + "|" + ids(done) + "|" + ids(answeredIds)

    private fun ids(m: Map<String, Long>): String = m.entries.joinToString(";") { "${it.key}=${it.value}" }

    companion object {
        private const val DAY_MS = 86_400_000L

        fun decode(text: String?): QuestionPacer {
            if (text.isNullOrEmpty()) return QuestionPacer()
            val parts = text.split('|')
            // 3 parts: written before the answered ids were kept apart
            if (parts.size != 3 && parts.size != 4) return QuestionPacer()
            val shown = parts[1].split(',').mapNotNull { it.toLongOrNull() }.toMutableList()
            return QuestionPacer(parts[0], shown, idsOf(parts[2]), if (parts.size == 4) idsOf(parts[3]) else LinkedHashMap())
        }

        private fun idsOf(text: String): MutableMap<String, Long> {
            val out = LinkedHashMap<String, Long>()
            for (e in text.split(';')) {
                val k = e.substringBefore('=', "")
                val v = e.substringAfter('=', "").toLongOrNull() ?: continue
                if (k.isNotEmpty()) out[k] = v
            }
            return out
        }
    }
}
