package app.skiin.community

import app.skiin.core.planner.AddDraft

/** What the queue does with an item the server did not take. */
enum class QueueStep {
    /** No signal or a server failure: stop, everything waits for a later try. */
    STOP,
    /** A full day (429): this one waits, the next is tried. */
    KEEP,
    /** The account has no display name yet: it waits, and a screen asks for the name. */
    KEEP_FOR_NAME,
    /** A refusal that would come again (a bad field, a point outside the site): dropped, and the user is told. */
    REFUSED,
}

/**
 * The rules of sending an item that need no phone: the text as the server counts it, and what a failed try of the
 * queue means. Pure, so the tests can hold them against the server's (`community.py`, `_clean` and `_text`).
 */
object ItemRules {
    // as Python's str.split() sees a space: Kotlin's isWhitespace, and the "next line" control it leaves out
    private fun space(c: Char): Boolean = c.isWhitespace() || c == '\u0085'

    /** One line: runs of spaces become one space, none at the ends (the server's `_clean`). */
    fun clean(s: String): String {
        val out = StringBuilder()
        var gap = false
        for (c in s) {
            if (space(c)) {
                gap = true
            } else {
                if (gap && out.isNotEmpty()) out.append(' ')
                gap = false
                out.append(c)
            }
        }
        return out.toString()
    }

    /** Free text: every line cleaned, at most one empty line in a row, none at the ends (the server's `_text`). */
    fun text(s: String): String {
        val out = ArrayList<String>()
        var blank = 0
        for (line in s.replace("\r", "").split('\n')) {
            val x = clean(line)
            blank = if (x.isEmpty()) blank + 1 else 0
            if (blank <= 1) out.add(x)
        }
        return out.joinToString("\n").trim()
    }

    /**
     * [d] with its texts as the server will count them. The form checks this one, so a text it lets through is not
     * refused later for its length: a refusal of a queued item comes when the form is long closed.
     */
    fun normal(d: AddDraft): AddDraft = d.copy(name = clean(d.name), detail = text(d.detail))

    /** What a failed try of a queued item means, by the HTTP status (0: not reached) and the server's code. */
    fun afterFail(status: Int, code: String): QueueStep = when {
        status == 0 || status >= 500 -> QueueStep.STOP
        code == "no_name" -> QueueStep.KEEP_FOR_NAME
        status == 429 -> QueueStep.KEEP
        else -> QueueStep.REFUSED
    }
}
