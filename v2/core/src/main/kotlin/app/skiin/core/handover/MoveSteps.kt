package app.skiin.core.handover

/**
 * What the new phone does with a claim it keeps ("העבר לטלפון הזה" that was sent, with the secret it was sent with),
 * after an answer of the server: the account is here, the claim is kept and sent again, or it is over.
 */
enum class ClaimStep { DONE, KEEP, DROP }

object ClaimRules {
    /** The server takes a secret of 16 to 128 printable ASCII characters (v2/server/skiin/handover.py). */
    const val SECRET_BYTES = 32

    /**
     * From the HTTP [status] of `POST /v1/move/claim` (0 when the server did not answer). The claim is dropped only
     * on an answer that says the code is not this phone's to take any more (not found, ended, a body the server
     * refuses). No answer, a blocked network, a busy or broken server: the server may have moved the account
     * already, so the same claim goes again with the same secret.
     */
    fun after(status: Int): ClaimStep = when {
        status in 200..299 -> ClaimStep.DONE
        status == 408 || status == 429 -> ClaimStep.KEEP
        status in 400..499 -> ClaimStep.DROP
        else -> ClaimStep.KEEP
    }

    /** The secret of a claim from random [bytes]: lower-case hex, so it is plain ASCII wherever it is kept. */
    fun secret(bytes: ByteArray): String = bytes.joinToString("") { ((it.toInt() and 0xff) + 0x100).toString(16).substring(1) }

    /** Would the server take this secret. */
    fun secretOk(s: String?): Boolean = s != null && s.length in 16..128 && s.all { it.code in 33..126 }
}

/**
 * What a call does when the server does not know the phone's key (401 no_account): the account moved to another
 * phone, nobody can tell right now, or the account is simply gone and the phone gets a new one.
 */
enum class LostKeyStep { MOVED, NO_ANSWER, NEW_ACCOUNT }

object LostKeyRules {
    /** [moved]: the answer of `GET /v1/move/state` for that key; null when the server did not answer. */
    fun step(moved: Boolean?): LostKeyStep = when (moved) {
        true -> LostKeyStep.MOVED
        null -> LostKeyStep.NO_ANSWER
        false -> LostKeyStep.NEW_ACCOUNT
    }

    /**
     * May a call make an account for this phone by itself. Not while the phone is parked: its account moved to
     * another phone ([parkedFor] is the server that happened on), and only the person starts a new one
     * (spec 11: the old phone "אינו מקליט לחשבון… ואינו מגבה"). A new install is not parked.
     */
    fun mayMake(parkedFor: String?, base: String): Boolean = parkedFor.isNullOrEmpty() || parkedFor != base

    /**
     * Does the phone let go of its group, its backup marks and the automatic backup when a key is known to have
     * moved: only when that key was the phone's own ([removed]) or the phone has no key at all. A phone that holds
     * another, living account meanwhile keeps everything.
     */
    fun leaves(removed: Boolean, hasKey: Boolean): Boolean = removed || !hasKey
}

/** The link of the QR that came before the phone could open "העברה מטלפון ישן" (the first run was not over). */
object MoveLinkRules {
    /** Is a link that came at [arrivedMs] still worth opening at [nowMs]: a code lives 10 minutes. */
    fun fresh(arrivedMs: Long, nowMs: Long): Boolean = arrivedMs > 0 && nowMs - arrivedMs in 0 until MoveCode.VALID_MS
}
