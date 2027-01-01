package app.skiin.community

import app.skiin.core.planner.ItemKind
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.intOrNull
import java.time.LocalDate
import kotlin.math.max
import kotlin.math.min

/** The state of one of my items, as its tag says it (spec 08, "התרומות שלי"). */
enum class MyItemState {
    /** "ממתין לשליחה": still in the phone's send queue, the server never saw it. */
    QUEUED,
    /** "בבדיקה". */
    REVIEW,
    /** "אושר". */
    APPROVED,
    /** "נדחה". */
    REJECTED,
}

/**
 * One row of "התרומות שלי": what I sent and what became of it. [id] is the server's, or "q:<cid>" for an item of the
 * queue. [date] is the site's day of the sending ("2026-12-27"), empty when it is not known. [points] are the
 * approved ones (0 in every other state), [expect] what an item in review will bring, [reason] the admin's sentence
 * for a rejected item (empty when there is none).
 */
class MyItem(
    val id: String,
    val site: String,
    val kind: ItemKind,
    val name: String,
    val date: String,
    val state: MyItemState,
    val points: Int,
    val expect: Int,
    val reason: String,
)

/** The rules of "התרומות שלי" that are plain arithmetic and text, apart from Compose and the phone, for the tests. */
object MyItemsRules {
    /** "שורות בעמוד של 'התרומות שלי'": 20 (spec 10, the constants table; spec 08: "20 שורות בעמוד"). */
    const val PAGE_ROWS = 20

    /** "טעינה ראשונה בלי עותק שמור: שלדים עד 5 שניות" (spec 08), ms. */
    const val FIRST_WAIT_MS = 5_000L

    /** The prefix of the id of an item that is still in the phone's queue. */
    const val QUEUE_ID = "q:"

    /** "סך הנקודות כולל רק תוכן שהשרת אישר." */
    fun total(items: List<MyItem>): Int = items.filter { it.state == MyItemState.APPROVED }.sumOf { max(it.points, 0) }

    /** How many rows show after [pages] pages were asked for: 20 a page, never more than there are. */
    fun shown(total: Int, pages: Int): Int = min(max(total, 0), max(pages, 1) * PAGE_ROWS)

    /** Is there another page to load when the end of the list is reached ("טעינת המשך בגלילה"). */
    fun more(total: Int, pages: Int): Boolean = shown(total, pages) < total

    /**
     * May the sender take the item back: only while nobody decided on it (spec 07, the recommendation: "פריט ניתן
     * למחיקה כל עוד הוא בבדיקה"), and an item that never left the phone.
     */
    fun canWithdraw(it: MyItem): Boolean = it.state == MyItemState.REVIEW || it.state == MyItemState.QUEUED

    /**
     * The list as shown, "מהחדשה לישנה": what waits in the queue was made after everything the server has, so it
     * comes first (the newest of them on top); the server's items come in its order (newest first).
     */
    fun list(server: List<MyItem>, queued: List<MyItem>): List<MyItem> = queued + server

    /** The list after [id] was taken back, until the server's new answer comes. */
    fun without(items: List<MyItem>, id: String): List<MyItem> = items.filter { it.id != id }

    /** "2026-12-27" as the row writes it, "27.12.2026"; empty for anything that is not a day. */
    fun dateText(day: String): String {
        val d = runCatching { LocalDate.parse(day) }.getOrNull() ?: return ""
        return "%02d.%02d.%04d".format(java.util.Locale.US, d.dayOfMonth, d.monthValue, d.year)
    }

    /**
     * The number at the end of a row: the approved points; the expected ones of an item in review (shown dim);
     * "0" for a rejected one; nothing (null) for an item that still waits to be sent ("בלי נקודות").
     */
    fun pointsShown(it: MyItem): Int? = when (it.state) {
        MyItemState.APPROVED -> max(it.points, 0)
        MyItemState.REVIEW -> max(it.expect, 0)
        MyItemState.REJECTED -> 0
        MyItemState.QUEUED -> null
    }
}

/** Reads `GET /v1/me/items` (v2/server/skiin/community.py, `mine`). Unknown kinds and states are skipped. */
object MyItemsJson {
    fun items(text: String): List<MyItem> {
        val o = Json.parseToJsonElement(text) as? JsonObject ?: return emptyList()
        return (o["items"] as? JsonArray).orEmpty().mapNotNull { el ->
            val x = el as? JsonObject ?: return@mapNotNull null
            val state = when (x.str("status")) {
                "review" -> MyItemState.REVIEW
                "approved" -> MyItemState.APPROVED
                "rejected" -> MyItemState.REJECTED
                else -> return@mapNotNull null
            }
            MyItem(
                id = x.str("id") ?: return@mapNotNull null,
                site = x.str("site") ?: "",
                kind = ItemKind.of(x.str("kind")) ?: return@mapNotNull null,
                name = x.str("name") ?: "",
                date = x.str("date") ?: "",
                state = state,
                points = x.int("points") ?: 0,
                expect = x.int("expect") ?: 0,
                // the reason belongs to a rejected item only, whatever an answer carries
                reason = if (state == MyItemState.REJECTED) x.str("reason") ?: "" else "",
            )
        }
    }

    private fun JsonObject.str(k: String): String? = (this[k] as? JsonPrimitive)?.takeIf { it !is JsonNull && it.isString }?.content
    private fun JsonObject.int(k: String): Int? = (this[k] as? JsonPrimitive)?.takeIf { it !is JsonNull }?.intOrNull
}
