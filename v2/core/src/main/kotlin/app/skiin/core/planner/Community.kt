package app.skiin.core.planner

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.intOrNull
import kotlin.math.cos
import kotlin.math.hypot

/**
 * The kinds of what skiers add (spec 07, "הוספת מידע"), as the server names them (v2/server/README.md, "What skiers
 * add to a site"). [PARKING] is the sixth kind spec 07 recommends for "חניה והגעה"; [FIX] is a report in words to the
 * admin and is never shown on the site page. [PHOTO] is one picture (a send of several is several items); on a site
 * page the photos are [CommunityPage.photos], never among [CommunityPage.items].
 */
enum class ItemKind(val key: String) {
    FOOD("food"), RENT("rent"), TIP("tip"), PARKING("parking"), FIX("fix"), PHOTO("photo");

    /** "שם המסעדה" for a restaurant, "כותרת קצרה" for the rest. */
    val named: Boolean get() = this == FOOD

    /** "'איפה על ההר': חובה ב'מסעדה', 'השכרת ציוד' ו'תיקון במפה'. רשות ב'טיפ'" (spec 07, line 327). */
    val needsPoint: Boolean get() = this == FOOD || this == RENT || this == FIX

    /** "'פירוט': חובה ב'טיפ' וב'תיקון במפה' ... רשות ב'השכרת ציוד'"; parking is a tip of its own. */
    val needsDetail: Boolean get() = this == TIP || this == PARKING || this == FIX

    val hasPrice: Boolean get() = this == FOOD || this == RENT

    /** "'כותרת קצרה' ... בסוג 'תמונה' רשות" (spec 07, line 322). */
    val titleOptional: Boolean get() = this == PHOTO

    companion object {
        fun of(key: String?): ItemKind? = entries.firstOrNull { it.key == key }
    }
}

/** One item of a site: approved ([pending] false) or mine and still "בבדיקה". [price] is in the site's currency. */
class CommunityItem(
    val id: String,
    val kind: ItemKind,
    val name: String,
    val detail: String,
    val price: Int?,
    val rating: Int?,
    val lat: Double?,
    val lon: Double?,
    /** The credit: a display name only (spec 07, line 129). Empty for my own pending items. */
    val by: String,
    val female: Boolean,
    val pending: Boolean = false,
)

/**
 * A photo of a site: approved ([pending] false) or mine and still "בבדיקה". [url] is the picture's path on our
 * server ("/v1/photos/<name>.jpg"); a pending one is given to its sender only (the call carries the account).
 */
class SitePhoto(
    val id: String,
    val url: String,
    /** "כותרת קצרה" and "פירוט": both optional for a photo, empty when not given. */
    val title: String,
    val detail: String,
    /** Pixels, 0 when the server did not say. */
    val width: Int,
    val height: Int,
    val by: String,
    val female: Boolean,
    val pending: Boolean = false,
)

/** "מחיר יומי למבוגר ולילד לכל אתר ולכל עונה" (spec 07, line 266; spec 12, "מחירי סקי-פס"). */
class PassPrice(val adult: Int?, val child: Int?, val season: String)

/** What `GET /v1/sites/<site>/items` says of a site: its approved items in the page's order, and its prices. */
class CommunityPage(
    val site: String,
    /** ISO code of the site's money, null when the server does not know it. */
    val currency: String?,
    /** Changes whenever the approved items change ("יש מידע חדש על האתר"). */
    val rev: String,
    /** "+[X] נקודות שותף על מידע חדש שאושר": the server's value (spec 07, line 329). */
    val points: Int,
    val pass: PassPrice?,
    val items: List<CommunityItem>,
    /** The approved photos, the newest first, with my own pending ones before them ([withMine]). */
    val photos: List<SitePhoto> = emptyList(),
) {
    fun of(kind: ItemKind): List<CommunityItem> = items.filter { it.kind == kind }

    /**
     * The page with my own pending items of the site on top of their part ("מוצג רק לי, בראש החלק שלו, עם התווית
     * 'בבדיקה'", spec 07, line 121).
     */
    fun withMine(mine: List<CommunityItem>, minePhotos: List<SitePhoto> = emptyList()): CommunityPage {
        // a photo is never an item of a part: the ones waiting in the send queue have no picture to show yet
        val pending = mine.filter { it.pending && it.kind != ItemKind.PHOTO }
        val pendingPhotos = minePhotos.filter { it.pending }
        if (pending.isEmpty() && pendingPhotos.isEmpty()) return this
        val out = ArrayList<CommunityItem>()
        for (k in ItemKind.entries) {
            out += pending.filter { it.kind == k }
            out += items.filter { it.kind == k }
        }
        return CommunityPage(site, currency, rev, points, pass, out, pendingPhotos + photos)
    }

    companion object {
        fun empty(site: String) = CommunityPage(site, null, "", 0, null, emptyList())
    }
}

/** Reads the server's answers about site content. Unknown kinds and broken items are skipped, not fatal. */
object CommunityJson {
    fun page(text: String): CommunityPage {
        val o = Json.parseToJsonElement(text) as JsonObject
        val pass = o["pass"] as? JsonObject
        return CommunityPage(
            site = o.str("site") ?: "",
            currency = o.str("currency"),
            rev = o.str("rev") ?: "",
            points = o.int("points") ?: 0,
            pass = pass?.let { PassPrice(it.int("adult"), it.int("child"), it.str("season") ?: "") },
            items = (o["items"] as? JsonArray).orEmpty().mapNotNull { item(it, pending = false) },
            photos = (o["items"] as? JsonArray).orEmpty().mapNotNull { photo(it, pending = false) },
        )
    }

    /** `GET /v1/me/items`: my photos of [site] still "בבדיקה" (the file of a rejected one is gone). */
    fun minePendingPhotos(text: String, site: String): List<SitePhoto> {
        val o = Json.parseToJsonElement(text) as JsonObject
        return (o["items"] as? JsonArray).orEmpty().mapNotNull { el ->
            val x = el as? JsonObject ?: return@mapNotNull null
            if (x.str("status") != "review" || (x.str("site") ?: site) != site) null else photo(x, pending = true)
        }
    }

    /** A photo item with a picture to show; its path must be one of our photo paths, never an address elsewhere. */
    private fun photo(el: JsonElement, pending: Boolean): SitePhoto? {
        val o = el as? JsonObject ?: return null
        if (ItemKind.of(o.str("kind")) != ItemKind.PHOTO) return null
        val url = o.str("photo")?.takeIf { PHOTO_PATH.matches(it) } ?: return null
        return SitePhoto(
            o.str("id") ?: return null, url, o.str("name") ?: "", o.str("detail") ?: "", o.int("w") ?: 0, o.int("h") ?: 0,
            o.str("by") ?: "", (o["female"] as? JsonPrimitive)?.booleanOrNull ?: false, pending,
        )
    }

    private val PHOTO_PATH = Regex("/v1/photos/[0-9a-f]{32}\\.jpg")

    /** `GET /v1/me/items`: my items of every state; only those "בבדיקה" are kept, marked [CommunityItem.pending]. */
    fun minePending(text: String, site: String): List<CommunityItem> {
        val o = Json.parseToJsonElement(text) as JsonObject
        return (o["items"] as? JsonArray).orEmpty().mapNotNull { el ->
            val x = el as? JsonObject ?: return@mapNotNull null
            if (x.str("status") != "review" || (x.str("site") ?: site) != site) null else item(x, pending = true)
        }
    }

    private fun item(el: JsonElement, pending: Boolean): CommunityItem? {
        val o = el as? JsonObject ?: return null
        val kind = ItemKind.of(o.str("kind")) ?: return null
        if (kind == ItemKind.PHOTO) return null            // a photo is read by [photo], not as an item of a part
        val id = o.str("id") ?: return null
        return CommunityItem(
            id, kind, o.str("name") ?: return null, o.str("detail") ?: "", o.int("price"), o.int("rating"),
            o.dbl("lat"), o.dbl("lon"), o.str("by") ?: "", (o["female"] as? JsonPrimitive)?.booleanOrNull ?: false, pending,
        )
    }

    private fun JsonObject.str(k: String): String? = (this[k] as? JsonPrimitive)?.takeIf { it !is JsonNull && it.isString }?.content
    private fun JsonObject.int(k: String): Int? = (this[k] as? JsonPrimitive)?.takeIf { it !is JsonNull }?.intOrNull
    private fun JsonObject.dbl(k: String): Double? = (this[k] as? JsonPrimitive)?.takeIf { it !is JsonNull }?.doubleOrNull
}

/** Spec 07, "כפילות": names are the same after dropping spaces, capitals and punctuation ("Pardorama" = "pardo-rama"). */
fun foldName(s: String): String = s.lowercase().filter { it.isLetterOrDigit() }

/** Metres between two places, flat: good to a metre within a site. */
fun flatDistM(lat1: Double, lon1: Double, lat2: Double, lon2: Double): Double {
    val k = cos(Math.toRadians((lat1 + lat2) / 2)) * 111_320.0
    return hypot((lon2 - lon1) * k, (lat2 - lat1) * 111_200.0)
}
