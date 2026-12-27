package app.skiin.core.token

import java.time.LocalDate

/** The numbers of the daily token (spec 12, "כללים כלליים"). The server's are in v2/server/skiin/token.py. */
object TokenRules {
    /** Not in the spec: the token is 32 random bytes. */
    const val TOKEN_BYTES = 32
    /** The request header of an anonymous call: `<day>.<token hex>.<signature hex>` (v2/server/README.md). */
    const val HEADER = "X-Day-Token"
    /**
     * Not in the spec: the next token is asked for 20 hours after the last one, so it is there before the server's
     * 24 hours (spec 12: "כל אסימון תקף ל-24 שעות", counted by the server from its first use) run out.
     */
    const val REFRESH_MS = 20 * 3_600_000L
    /** Not in the spec: a token is not used later than this after it came (the server's 24 hours, minus slack). */
    const val USE_MS = 23 * 3_600_000L
    /**
     * Not in the spec: a new token is first used between 2 and 10 minutes after it came, at random, so the server
     * cannot pair the account's token call with the first anonymous call by their times.
     */
    const val FIRST_USE_MIN_MS = 2 * 60_000L
    const val FIRST_USE_MAX_MS = 10 * 60_000L
    /** Not in the spec: the server's key is 2048 bits (v2/server/skiin/token.py, KEY_BITS); a smaller one is refused. */
    const val MIN_KEY_BITS = 2048
    /** Not in the spec: after a failed token call (no signal, the server's limit) the next try waits this long. */
    const val RETRY_MS = 15 * 60_000L
}

/** What an anonymous call spends of a token: spec 12 counts segments (200) and presence beacons (300). */
enum class TokenUse { SEGMENT, PING, ANSWER }

/**
 * The token the phone holds: its UTC [day], the token and the server's signature (hex), when it came, from when it
 * may be used, and which quota the server said is full. Kept in the app's private storage as one line of text.
 */
data class DayToken(
    val day: String,
    val tokenHex: String,
    val sigHex: String,
    val fetchedMs: Long,
    val usableFromMs: Long,
    val segmentsFull: Boolean = false,
    val pingsFull: Boolean = false,
) {
    /** The value of [TokenRules.HEADER]. */
    fun header(): String = "$day.$tokenHex.$sigHex"

    /**
     * Whether this token may go with a call of [use] at [nowMs], on the UTC day [todayUtc]. The server takes a
     * token on its own day and the day after, for 24 hours from its first use.
     */
    fun usable(nowMs: Long, todayUtc: LocalDate, use: TokenUse): Boolean {
        if (nowMs < usableFromMs || nowMs - fetchedMs >= TokenRules.USE_MS) return false
        val d = runCatching { LocalDate.parse(day) }.getOrNull() ?: return false
        if (todayUtc != d && todayUtc != d.plusDays(1)) return false
        return !isFull(use)
    }

    fun isFull(use: TokenUse): Boolean = when (use) {
        TokenUse.SEGMENT -> segmentsFull
        TokenUse.PING -> pingsFull
        TokenUse.ANSWER -> false
    }

    fun refreshDue(nowMs: Long): Boolean = nowMs - fetchedMs >= TokenRules.REFRESH_MS

    /** The server answered `429 quota_full` for [use]: this token carries no more of it. */
    fun full(use: TokenUse): DayToken = when (use) {
        TokenUse.SEGMENT -> copy(segmentsFull = true)
        TokenUse.PING -> copy(pingsFull = true)
        TokenUse.ANSWER -> this
    }

    fun encode(): String = listOf("1", day, tokenHex, sigHex, fetchedMs, usableFromMs, if (segmentsFull) 1 else 0,
        if (pingsFull) 1 else 0).joinToString(" ")

    companion object {
        fun decode(text: String?): DayToken? {
            val p = text?.trim()?.split(' ') ?: return null
            if (p.size != 8 || p[0] != "1") return null
            return runCatching {
                DayToken(p[1], p[2], p[3], p[4].toLong(), p[5].toLong(), p[6] == "1", p[7] == "1")
            }.getOrNull()
        }
    }
}
