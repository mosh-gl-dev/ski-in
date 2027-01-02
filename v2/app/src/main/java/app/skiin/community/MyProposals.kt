package app.skiin.community

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.longOrNull
import java.time.Instant
import java.time.ZoneId

/** What became of one of my map proposals, as its tag says it (spec 11, "דבר אל המפה"; spec 08, "התרומות שלי"). */
enum class MyProposalState {
    /** "בבדיקה": nobody decided yet, or the approved change is not on the shared map yet. */
    REVIEW,
    /** "אושר": every change of the proposal is on the shared map. */
    APPROVED,
    /** "נדחה". */
    REJECTED,
    /** "אושר חלקית": some of its changes are on the map and some were rejected. */
    PARTIAL,
}

/**
 * One map proposal I sent with "אשר" in the edit sheet. [id] is the server's (the `proposal` of POST /v1/edit/submit),
 * [say] the words I said, [createdMs] when the server took it, [decidedMs] when it was decided (null in review),
 * [reason] the sentence of the rejected part (empty when there is none).
 */
class MyProposal(
    val id: String,
    val site: String,
    val say: String,
    val createdMs: Long,
    val state: MyProposalState,
    val decidedMs: Long?,
    val reason: String,
)

/** A proposal as the list of "התרומות שלי" writes it: the name of its site (empty for a site the catalogue lost) and its day ("2026-12-27"). */
class MyProposalRow(val proposal: MyProposal, val siteName: String, val day: String)

/** One row of "התרומות שלי": an item I added, or a map proposal. [key] is unique in the list. */
sealed interface MyRow {
    val key: String

    class Item(val row: MyItemRow) : MyRow {
        override val key: String get() = row.item.id
    }

    class Proposal(val row: MyProposalRow) : MyRow {
        override val key: String get() = MyProposalsRules.ROW_ID + row.proposal.id
    }
}

/** The rules of my map proposals that are plain arithmetic and text, apart from Compose and the phone, for the tests. */
object MyProposalsRules {
    /** The server is asked for the list of my proposals at most once in this long, in one run of the app (ms). */
    const val REFRESH_MS = 10 * 60_000L

    /** The prefix of a proposal's key in the list, so it never meets the id of an item. */
    const val ROW_ID = "p:"

    /**
     * Is it time to ask the server again. [lastMs] = when it was last asked in this run of the app (0 = never),
     * [seen] = the proposals that were known then (the ones of the answer and the ones that waited on the phone),
     * [waiting] = the proposals that wait on this phone now. Asked again before the 10 minutes only when the phone
     * sent a proposal since: its state is wanted at once in "התרומות שלי".
     */
    fun due(lastMs: Long, nowMs: Long, seen: Set<String>, waiting: Set<String>): Boolean =
        lastMs <= 0L || nowMs < lastMs || nowMs - lastMs >= REFRESH_MS || !seen.containsAll(waiting)

    /**
     * Is an answer that was asked for [asked] still the phone's: [now] is the phone's account when it came (null when
     * the account was deleted or moved away meanwhile). Only then it is kept and shown.
     */
    fun mine(asked: String, now: String?): Boolean = asked.isNotEmpty() && asked == now

    /** Is the dashed mark of [p] over: the server decided all of it (approved, rejected, or some of each). */
    fun decided(p: MyProposal): Boolean = p.state != MyProposalState.REVIEW

    /**
     * Takes the dashed marks of the decided proposals of [list] off: [drop] is called with the site and the id of
     * each (map/edit/EditPending.decided) and says whether a mark was waiting. Returns how many marks went.
     */
    fun settle(list: List<MyProposal>, drop: (site: String, proposal: String) -> Boolean): Int =
        list.count { decided(it) && drop(it.site, it.id) }

    /** The day of [ms] in [zone], as the day of an item is written ("2026-12-27"). */
    fun day(ms: Long, zone: ZoneId): String = Instant.ofEpochMilli(ms).atZone(zone).toLocalDate().toString()

    /**
     * The sentence under a proposal: the reason of a rejected one and of the rejected part of a partly approved
     * one; nothing (empty) in every other state.
     */
    fun reasonShown(p: MyProposal): String =
        if (p.state == MyProposalState.REJECTED || p.state == MyProposalState.PARTIAL) p.reason.trim() else ""

    /**
     * The one list of "התרומות שלי", "מהחדשה לישנה": [items] in their order (what waits to be sent first, then the
     * server's, newest first) with [proposals] (newest first) put in by their day. On the same day a proposal comes
     * before an item; an item without a day stays where the server put it.
     */
    fun merge(items: List<MyItemRow>, proposals: List<MyProposalRow>): List<MyRow> {
        val out = ArrayList<MyRow>(items.size + proposals.size)
        var p = 0
        var last = "9999-99-99"
        for (row in items) {
            if (row.item.state != MyItemState.QUEUED) {
                val d = row.item.date.ifEmpty { last }
                last = d
                while (p < proposals.size && proposals[p].day >= d) out.add(MyRow.Proposal(proposals[p++]))
            }
            out.add(MyRow.Item(row))
        }
        while (p < proposals.size) out.add(MyRow.Proposal(proposals[p++]))
        return out
    }
}

/**
 * The copy of the server's answer that the phone keeps (`community/mine.proposals`): a first line with the time the
 * answer came and the account it belongs to ("<ms> <account>"), then the server's body. The account is there so that
 * another account on the same phone (after a move, or a new one) is never shown this one's proposals.
 */
object MyProposalsCopy {
    fun write(atMs: Long, account: String, body: String): String = "$atMs $account\n$body"

    /**
     * The time and the body of the copy [text] when it is [account]'s; null for another account's copy, for a copy
     * without an account in its first line (nobody knows whose it is) and for anything else.
     */
    fun read(text: String, account: String): Pair<Long, String>? {
        val nl = text.indexOf('\n')
        if (nl < 0 || account.isEmpty()) return null
        val head = text.substring(0, nl).trimEnd('\r')
        val sp = head.indexOf(' ')
        if (sp <= 0) return null
        val at = head.substring(0, sp).toLongOrNull() ?: return null
        if (head.substring(sp + 1) != account) return null
        return at to text.substring(nl + 1)
    }
}

/** Reads `GET /v1/me/proposals` (v2/server/skiin/mapqueue.py, `my_proposals`). Unknown states are skipped. */
object MyProposalsJson {
    /** An id becomes part of a file name on the phone (the waiting marks of a site): nothing but these is taken. */
    private val ID = Regex("[0-9A-Za-z_-]{1,64}")

    fun proposals(text: String): List<MyProposal> {
        val o = runCatching { Json.parseToJsonElement(text) }.getOrNull() as? JsonObject ?: return emptyList()
        return (o["proposals"] as? JsonArray).orEmpty().mapNotNull { el ->
            val x = el as? JsonObject ?: return@mapNotNull null
            val state = when (x.str("status")) {
                "review" -> MyProposalState.REVIEW
                "approved" -> MyProposalState.APPROVED
                "rejected" -> MyProposalState.REJECTED
                "partial" -> MyProposalState.PARTIAL
                else -> return@mapNotNull null
            }
            val id = x.str("id")?.takeIf { ID.matches(it) } ?: return@mapNotNull null
            val site = x.str("site")?.takeIf { ID.matches(it) } ?: return@mapNotNull null
            MyProposal(
                id = id,
                site = site,
                say = x.str("say")?.trim() ?: "",
                createdMs = x.long("created") ?: 0L, state = state,
                // a time and a reason belong to a decision only, whatever an answer carries
                decidedMs = if (state == MyProposalState.REVIEW) null else x.long("decided"),
                reason = if (state == MyProposalState.REJECTED || state == MyProposalState.PARTIAL) x.str("reason") ?: "" else "",
            )
        }
    }

    private fun JsonObject.str(k: String): String? = (this[k] as? JsonPrimitive)?.takeIf { it !is JsonNull && it.isString }?.content
    private fun JsonObject.long(k: String): Long? = (this[k] as? JsonPrimitive)?.takeIf { it !is JsonNull && !it.isString }?.longOrNull
}
