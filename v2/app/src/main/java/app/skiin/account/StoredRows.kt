package app.skiin.account

/** The kinds of "מה שמור עליי בשרת", in the order of spec 11 ("מה שמור בשרת לכל חשבון"). */
enum class StoredKind { ALWAYS, NAME, AVATAR, GROUP, DAYS, ITEMS, PROPOSALS, POINTS, LANGUAGE, PUSH, HIDE, WALKIE, NOTES_OFF, TERMS, PLANS }

/** What a row says beside its kind; [COUNT] shows the row's number. */
enum class StoredSay { ALWAYS, YES, NO, ON, OFF, PHONE_ONLY, COUNT }

data class StoredRow(val kind: StoredKind, val say: StoredSay, val count: Int = 0)

/**
 * What the list adds to the counts of `GET /v1/me/stored`, from answers the server already gives and from the phone
 * itself; no call was added for it. A null is a thing nobody could tell now, and its row is left out: the list never
 * guesses what the server holds.
 */
data class StoredMore(
    /** My community items the server holds (`GET /v1/me/items`, or the copy the phone kept of it). */
    val items: Int? = null,
    /** "הסתר אותי" and the walkie-talkie switch as `GET /v1/me` gives them. */
    val hidden: Boolean? = null,
    val walkie: Boolean? = null,
    /** Notification switches the server was told are off (settings/NoteSync.kt). */
    val notesOff: Int = 0,
    /** The terms were accepted on this phone (account/TermsSync.kt tells the server once there is an account). */
    val termsOnPhone: Boolean = false,
    /** Saved trip plans on this phone (planner/PlanSync.kt sends them; without reception they wait). */
    val plansOnPhone: Int = 0,
)

/** The rows of "מה שמור עליי בשרת", apart from Compose and the phone, for the tests. */
object StoredRules {
    private fun has(n: Int) = if (n > 0) StoredSay.YES else StoredSay.NO

    /**
     * Every kind spec 11 names, each with its amount. The terms acceptance and the trip plans are what the server
     * says it holds ([Stored.terms], [Stored.plans]); while it holds none and the phone has some (not sent yet, or a
     * server that does not count them) the row says "בטלפון בלבד", so the list stays true to what the server has.
     * Not listed: the partner's details and the recovery phone number, which nobody can give yet, and the shared
     * pages of plans: spec 11 does not name them in this list (they end with their plan).
     */
    fun rows(s: Stored): List<StoredRow> {
        val m = s.more
        val out = ArrayList<StoredRow>()
        out.add(StoredRow(StoredKind.ALWAYS, StoredSay.ALWAYS))
        out.add(StoredRow(StoredKind.NAME, has(s.name)))
        out.add(StoredRow(StoredKind.AVATAR, has(s.avatar)))
        out.add(StoredRow(StoredKind.GROUP, has(s.group)))
        out.add(StoredRow(StoredKind.DAYS, StoredSay.COUNT, s.backupDays))
        if (m.items != null) out.add(StoredRow(StoredKind.ITEMS, StoredSay.COUNT, m.items))
        out.add(StoredRow(StoredKind.PROPOSALS, StoredSay.COUNT, s.proposals))
        out.add(StoredRow(StoredKind.POINTS, StoredSay.COUNT, s.points))
        // every account has one: the server writes it when the account is made
        out.add(StoredRow(StoredKind.LANGUAGE, StoredSay.YES))
        out.add(StoredRow(StoredKind.PUSH, has(s.push)))
        if (m.hidden != null) out.add(StoredRow(StoredKind.HIDE, if (m.hidden) StoredSay.ON else StoredSay.OFF))
        if (m.walkie != null) out.add(StoredRow(StoredKind.WALKIE, if (m.walkie) StoredSay.ON else StoredSay.OFF))
        out.add(StoredRow(StoredKind.NOTES_OFF, StoredSay.COUNT, m.notesOff))
        out.add(
            StoredRow(StoredKind.TERMS, if ((s.terms ?: 0) > 0) StoredSay.YES else if (m.termsOnPhone) StoredSay.PHONE_ONLY else StoredSay.NO),
        )
        val plans = s.plans ?: 0
        out.add(
            if (plans > 0) StoredRow(StoredKind.PLANS, StoredSay.COUNT, plans)
            else StoredRow(StoredKind.PLANS, if (m.plansOnPhone > 0) StoredSay.PHONE_ONLY else StoredSay.NO),
        )
        return out
    }

    /**
     * How many of my items the server holds. [queued] tells for each item of the list whether it still waits in the
     * phone's send queue: the server never saw those. [known] is false when neither the server nor a kept copy of
     * its list could be read; then the count is unknown (null), not zero.
     */
    /** A count of `GET /v1/me/stored` that a server may not give yet: null when the key is missing. */
    fun count(has: Boolean, value: Int): Int? = if (has) value.coerceAtLeast(0) else null

    fun serverItems(queued: List<Boolean>?, known: Boolean): Int? = if (!known || queued == null) null else queued.count { !it }
}
