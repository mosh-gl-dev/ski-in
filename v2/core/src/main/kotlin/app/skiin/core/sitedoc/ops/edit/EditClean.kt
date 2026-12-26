package app.skiin.core.sitedoc.ops.edit

import app.skiin.core.sitedoc.ops.DocOps

/** Text hygiene of the AI edit: what the user says on the way out, what the server says on the way in. */
object EditClean {

    /** Every lone surrogate (a broken IME, a cut paste) becomes U+FFFD; valid pairs stay. */
    fun fixSurrogates(s: String): String {
        var bad = false
        var i = 0
        while (i < s.length) {
            val c = s[i]
            if (c.isHighSurrogate() && i + 1 < s.length && s[i + 1].isLowSurrogate()) { i += 2; continue }
            if (c.isSurrogate()) { bad = true; break }
            i++
        }
        if (!bad) return s
        val b = StringBuilder(s.length)
        i = 0
        while (i < s.length) {
            val c = s[i]
            if (c.isHighSurrogate() && i + 1 < s.length && s[i + 1].isLowSurrogate()) { b.append(c).append(s[i + 1]); i += 2; continue }
            b.append(if (c.isSurrogate()) '�' else c)
            i++
        }
        return b.toString()
    }

    /**
     * The words as they are sent and stored: lone surrogates replaced (so batch_schema's text check passes and the
     * wire carries what is stored), then stripped as Python's str.strip() (the harness strips too).
     */
    fun say(text: String): String = DocOps.pyStrip(fixSurrogates(text))

    /**
     * The length the Ski-In server measures (v2/server/skiin/edit.py: `' '.join(say.split())`, Python len): code
     * points after every run of whitespace became one space.
     */
    fun serverLength(say: String): Int {
        // no regex: Android's ICU rejects (?U), and \\s differs from Python's isspace on both platforms
        var n = 0
        var words = 0
        var inWord = false
        var i = 0
        while (i < say.length) {
            val cp = say.codePointAt(i)
            i += Character.charCount(cp)
            if (DocOps.pyIsSpace(cp)) { inWord = false; continue }
            if (!inWord) { if (words > 0) n++; words++; inWord = true }
            n++
        }
        return n
    }

    /**
     * A text field's new value within [max] code points: an over-long insert in the middle is refused (the old value
     * stays), while typing or pasting at the end is cut to fit. Never drops what the user already wrote.
     */
    fun fit(old: String, new: String, max: Int = EditConst.REQ_MAX): String = when {
        new.codePointCount(0, new.length) <= max -> new
        new.startsWith(old) -> cut(new, max)
        else -> old
    }

    /** The first [n] code points (Python s[:n]; String.take counts UTF-16 units and can split a pair). */
    fun cut(s: String, n: Int): String {
        if (s.length <= n) return s
        val cps = s.codePointCount(0, s.length)
        if (cps <= n) return s
        return s.substring(0, s.offsetByCodePoints(0, n))
    }

    /** Bidi embeddings, overrides and isolates: a server text must not reorder the card around it. */
    private fun isBidiControl(cp: Int) = cp in 0x202A..0x202E || cp in 0x2066..0x2069

    /**
     * A server text made safe to show: surrogates fixed, controls and line breaks to spaces, bidi controls dropped,
     * runs of spaces collapsed, at most [max] code points (cut with "…").
     */
    fun display(s: String?, max: Int = EditConst.REPLY_MAX): String {
        if (s.isNullOrEmpty()) return ""
        val t = fixSurrogates(if (s.length > max * 4 + 16) s.substring(0, max * 4 + 16) else s)
        val b = StringBuilder()
        var space = false
        var n = 0
        var i = 0
        var cut = false
        while (i < t.length) {
            val cp = t.codePointAt(i)
            i += Character.charCount(cp)
            if (isBidiControl(cp)) continue
            val ws = Character.isISOControl(cp) || DocOps.pyIsSpace(cp) || cp == 0x2028 || cp == 0x2029
            if (ws) { space = b.isNotEmpty(); continue }
            if (n >= max) { cut = true; break }
            if (space) { b.append(' '); n++; space = false; if (n >= max) { cut = true; break } }
            b.appendCodePoint(cp)
            n++
        }
        if (!cut && t.length < s.length) cut = true            // the long tail was not even looked at
        return if (cut) b.toString().trimEnd() + "…" else b.toString()
    }
}
