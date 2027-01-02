package app.skiin.core.planner

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.addJsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject

/**
 * A saved plan as the server keeps it (v2/server/README.md, "The terms, the saved trip plans and the shared plan
 * page"; spec 07: "בשמירה, התוכנית עצמה לגיבוי. בשיתוף, התוכנית עצמה, לדף התוכנית שבקישור"). The server does not read
 * the plan; its page (`GET /p/<link>`) shows these fields and nothing else: site, site_name, country, from, to,
 * days, adults, children, level, cards, gear, budget. `saved` and `rev` are for the phone that gets the plan back.
 * Names only: no position of a place or of the phone is in it.
 */
object PlanWire {
    /** The server's rule for the key of a plan (`PID` in skiin/plans.py). */
    private val ID = Regex("^[A-Za-z0-9_-]{1,64}$")

    /** The longest text the page shows (`TEXT_MAX` in skiin/plans.py): a longer name is cut here, not there. */
    const val TEXT_MAX = 80

    /** The key [trip] is kept under on the server: its [Trip.saveKey] when the server takes it, else null. */
    fun id(trip: Trip): String? = trip.saveKey?.takeIf { ID.matches(it) }

    fun validId(id: String): Boolean = ID.matches(id)

    /**
     * The body of `PUT /v1/me/plans/<id>` for a plan as the screen shows it. [trip] is the trip of now (its people
     * may be newer than the [days] were built with: they change the budget only). A value nobody knows is left out,
     * and the page then says its own "אין מחיר עדיין" or "כל ההר".
     */
    fun body(
        trip: Trip, days: List<PlanDay>, gear: Gear?, budget: Budget?, siteName: String, country: String, currency: String?,
        savedMs: Long, rev: String,
    ): String = buildJsonObject {
        head(trip, savedMs, rev)
        if (siteName.isNotBlank()) put("site_name", siteName.take(TEXT_MAX))
        if (country.isNotBlank()) put("country", country.take(TEXT_MAX))
        putJsonArray("cards") {
            for (d in days) addJsonObject {
                put("date", d.date.toString())
                d.morning?.let { put("morning", it.name.take(TEXT_MAX)) }
                (d.lunch as? Lunch.At)?.let { put("lunch", it.item.name.take(TEXT_MAX)) }
                d.afternoon?.let { put("afternoon", it.name.take(TEXT_MAX)) }
            }
        }
        gear?.shop?.let { shop ->
            putJsonObject("gear") {
                put("shop", shop.name.take(TEXT_MAX))
                shop.price?.let { put("price", it) }
            }
        }
        if (budget != null) putJsonObject("budget") {
            budget.pass?.let { put("pass", it) }
            budget.rent?.let { put("rent", it) }
            budget.food?.let { put("food", it) }
            budget.total?.let { put("total", it) }
            put("partial", budget.partial)
            if (!currency.isNullOrBlank()) put("currency", currency)
        }
    }.toString()

    /** The body of a plan that was saved without its cards (by an earlier version of the app): what the user set. */
    fun bare(p: SavedPlan): String = buildJsonObject { head(p.trip, p.savedMs, p.rev) }.toString()

    private fun kotlinx.serialization.json.JsonObjectBuilder.head(trip: Trip, savedMs: Long, rev: String) {
        put("v", 1)
        trip.site?.let { put("site", it) }
        trip.from?.let { put("from", it.toString()) }
        trip.to?.let { put("to", it.toString()) }
        put("days", trip.skiDays)
        put("adults", trip.adults)
        put("children", trip.children)
        put("level", trip.level.key)
        put("saved", savedMs)
        if (rev.isNotEmpty()) put("rev", rev)
    }

    /**
     * A plan of `GET /v1/me/plans` back as a saved plan: [id] its key on the server, [text] its `plan`, [serverMs]
     * the server's time of the save (used when the plan does not say when the phone saved it). The values pass the
     * same rules as a plan file ([PlanText.read]). Null when it is not a plan of this app or its key is not the one
     * the phone would keep it under: such a plan is left alone on the server and never shown.
     */
    fun read(id: String, text: String, serverMs: Long): SavedPlan? {
        val o = runCatching { Json.parseToJsonElement(text) as? JsonObject }.getOrNull() ?: return null
        fun str(k: String): String? = (o[k] as? JsonPrimitive)?.takeIf { it.isString }?.content?.takeIf { v -> v.none { it == '\n' || it == '\r' } }
        fun num(k: String): Long? = (o[k] as? JsonPrimitive)?.takeIf { !it.isString }?.longOrNull
        val lines = buildString {
            appendLine("skiin-plan/1")
            str("site")?.let { appendLine("site=$it") }
            str("from")?.let { appendLine("from=$it") }
            str("to")?.let { appendLine("to=$it") }
            num("days")?.let { appendLine("days=$it") }
            num("adults")?.let { appendLine("adults=$it") }
            num("children")?.let { appendLine("children=$it") }
            str("level")?.let { appendLine("level=$it") }
            str("rev")?.let { appendLine("rev=$it") }
        }
        val plan = PlanText.read(lines) ?: return null
        if (plan.trip.saveKey != id || !validId(id)) return null
        val saved = num("saved")?.takeIf { it > 0 } ?: serverMs
        return plan.copy(savedMs = saved, body = o.toString())
    }
}

/** What bringing the server's plans to the phone ends with. */
class Merged(
    /** The shelf after it, newest first, at most [PlannerRules.SAVED_MAX]. */
    val shelf: List<SavedPlan>,
    /** Keys of plans of the shelf the server does not have, or has an older save of: they are sent. */
    val put: List<String>,
    /** Keys of plans the server has and the shelf has no room for: they are deleted there. */
    val delete: List<String>,
)

/**
 * The plans of the account come to a phone (a new phone, after a move; spec 07: "בשמירה, התוכנית עצמה לגיבוי").
 * Not in the spec, the rule chosen: one plan a key ("תוכנית אחת לכל צירוף של אתר ו'מתאריך'"), and of two saves of
 * the same key the later one stays, so a plan saved on this phone after the server's copy is never overwritten.
 * When both together are more than 10, the 10 saved last stay.
 */
object PlanMerge {
    /** [deleting]: keys whose deletion still waits to be sent; the server's copy of those is not brought back. */
    fun merge(local: List<SavedPlan>, server: List<SavedPlan>, deleting: Set<String> = emptySet()): Merged {
        val srv = LinkedHashMap<String, SavedPlan>()
        for (s in server) {
            val k = s.trip.saveKey ?: continue
            if (k in deleting) continue
            val old = srv[k]
            if (old == null || s.savedMs > old.savedMs) srv[k] = s
        }
        val all = LinkedHashMap<String, SavedPlan>()
        for (l in local) l.trip.saveKey?.let { k -> all.getOrPut(k) { l } }
        for ((k, s) in srv) {
            val l = all[k]
            // the same save on both: the server's copy has the cards a file of an earlier version lacks
            if (l == null || s.savedMs > l.savedMs || (s.savedMs == l.savedMs && l.body.isEmpty())) all[k] = s
        }
        val shelf = all.values.sortedByDescending { it.savedMs }.take(PlannerRules.SAVED_MAX)
        val keep = shelf.mapNotNull { it.trip.saveKey }.toSet()
        val put = shelf.filter { p ->
            val k = p.trip.saveKey!!
            PlanWire.validId(k) && (srv[k]?.let { p.savedMs > it.savedMs } ?: true)
        }.map { it.trip.saveKey!! }
        return Merged(shelf, put, srv.keys.filter { it !in keep })
    }
}

enum class OpKind(val key: String) { PUT("put"), DELETE("del") }

/** One thing the server is still to be told about a plan: [seq] tells a later op of the same plan from this one. */
data class PlanOp(val kind: OpKind, val id: String, val seq: Long)

/** What a failed call means for the op and for the rest of the queue. */
enum class OpStep {
    /** No answer, a server failure, a full hour, a phone without its key: the queue waits as it is. */
    STOP,

    /** The server will never take this one (a body it refuses): the op goes, the rest goes on. */
    DROP,

    /** "אפשר לשמור עד 10 תוכניות": the server holds plans the phone does not know; they are looked at first. */
    FULL,
}

/**
 * The phone's small queue of plans to send ("השמירה מסתנכרנת כשהקליטה חוזרת", spec 07). One op a plan: a later save
 * or deletion of the same plan takes the place of what waited for it. The file is a line an op: `put <id> <seq>`.
 */
object PlanOps {
    fun add(queue: List<PlanOp>, kind: OpKind, id: String): List<PlanOp> {
        if (!PlanWire.validId(id)) return queue
        return queue.filter { it.id != id } + PlanOp(kind, id, (queue.maxOfOrNull { it.seq } ?: 0L) + 1)
    }

    /** [op] went through: it leaves, unless the plan was saved or deleted again meanwhile (another [PlanOp.seq]). */
    fun done(queue: List<PlanOp>, op: PlanOp): List<PlanOp> = queue.filter { it != op }

    /** The order of sending: the deletions first, so the server has room for the plans that follow. */
    fun order(queue: List<PlanOp>): List<PlanOp> =
        queue.filter { it.kind == OpKind.DELETE }.sortedBy { it.seq } + queue.filter { it.kind == OpKind.PUT }.sortedBy { it.seq }

    fun deleting(queue: List<PlanOp>): Set<String> = queue.filter { it.kind == OpKind.DELETE }.map { it.id }.toSet()

    fun text(queue: List<PlanOp>): String = queue.joinToString("") { "${it.kind.key} ${it.id} ${it.seq}\n" }

    fun parse(text: String): List<PlanOp> = text.lineSequence().mapNotNull { line ->
        val p = line.trim().split(' ')
        val kind = OpKind.entries.firstOrNull { it.key == p.getOrNull(0) }
        val seq = p.getOrNull(2)?.toLongOrNull()
        if (p.size != 3 || kind == null || seq == null || !PlanWire.validId(p[1])) null else PlanOp(kind, p[1], seq)
    }.toList()

    /** After a refusal of [status] and [code] (0 is no answer). */
    fun after(status: Int, code: String): OpStep = when {
        status == 409 && code == "plans_full" -> OpStep.FULL
        status == 400 || status == 413 || status == 404 -> OpStep.DROP
        else -> OpStep.STOP
    }
}

/** Who starts a pass of the plan sync. */
enum class PassBy {
    /** The user's tap on "שמור תוכנית" or "שתף את התוכנית": saving is an act of the account and may make it. */
    TAP,

    /** The start of the app, the opening of the planner, a change of the account: no tap, but the open app. */
    SCREEN,

    /** The background job: it never makes an account (decision 162). */
    JOB,
}

/** What a pass of the plan sync does. */
enum class PassStep {
    /** No call: the phone may not talk to the server for the plans now. */
    NOTHING,

    /** The queue is sent as it is (its first call makes the account when the phone has none), then the pull if due. */
    SEND,

    /**
     * The queue was written under another account, or under none, than the one the phone has now: the plans of
     * the account come first ([PlanMerge]) and only what the merge asks for is sent; the old ops are dropped.
     */
    ADOPT,
}

/**
 * When the plan sync talks to the server and in which order. Not in the spec, the rules chosen:
 *  - a save that could not go while the phone had no account is sent later by the open app, and makes the account
 *    then: the consent was the tap on "שמור תוכנית" ([consent]; "השמירה מסתנכרנת כשהקליטה חוזרת", spec 07);
 *  - ops written for one account are never sent to another: a move to this phone merges first.
 */
object PlanPass {
    /**
     * [account]: the phone's account now, null when it has none. [owner]: the account the queue was written under,
     * null when the phone had none then. [waiting]: the queue is not empty. [consent]: an op of the queue came from
     * the user's own save and was not sent yet. [stopped]: "מחק הכול" runs.
     */
    fun step(
        by: PassBy, account: String?, owner: String?, waiting: Boolean, consent: Boolean,
        onboardDone: Boolean, parked: Boolean, stopped: Boolean,
    ): PassStep = when {
        stopped || parked -> PassStep.NOTHING
        account == null -> when {
            !waiting -> PassStep.NOTHING
            by == PassBy.TAP -> PassStep.SEND
            // a queue that belonged to an account that left the phone does not make a new account by itself
            by == PassBy.SCREEN && consent && owner == null && onboardDone -> PassStep.SEND
            else -> PassStep.NOTHING
        }
        by != PassBy.TAP && !onboardDone -> PassStep.NOTHING
        waiting && owner != account -> PassStep.ADOPT
        else -> PassStep.SEND
    }

    /**
     * May the next call of a pass go. [start]: the account the pass works for, null while its first call is still to
     * make one; [now]: the phone's account at this moment. A pass never goes on for another account than its own:
     * after "מחק הכול" or a move, what is left belongs to a later pass, which looks at the queue anew.
     */
    fun goesOn(start: String?, now: String?, stopped: Boolean): Boolean = !stopped && start == now

    /**
     * Does the queue job run again later (with its growing wait). The plans and the added items are two queues of
     * one job: a plan that is left is tried again also when the items only wait for a display name, which stops
     * the job for them ([itemsRetry] false).
     */
    fun jobRetries(plansLeft: Boolean, itemsRetry: Boolean): Boolean = plansLeft || itemsRetry

    /** Is the mark "the plans of this account were brought" still good: never after the account left the phone. */
    fun markHolds(mark: String?, account: String?): Boolean = account != null && mark == account
}
