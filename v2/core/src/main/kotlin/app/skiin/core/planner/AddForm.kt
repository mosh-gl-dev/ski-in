package app.skiin.core.planner

/** A field of the "הוספת מידע" form. [NAME] is "שם המסעדה" for a restaurant and "כותרת קצרה" for the rest. */
enum class AddField { NAME, DETAIL, PRICE, RATING, POINT }

/** Why a field cannot be sent; the screen turns each into its line under the field. */
enum class AddError { NAME_LENGTH, NAME_NO_LETTER, TITLE_LENGTH, DETAIL_LENGTH, ORDER_LENGTH, PRICE_RANGE, RATING_NEEDED, POINT_NEEDED }

/** A place on the mountain the user picked on the map, with the name of what is nearest there. */
data class AddPoint(val lat: Double, val lon: Double, val near: String)

/**
 * What the form holds. Switching the kind keeps everything ("הנקודה שנבחרה והטקסט החופשי נשמרים"); what the new kind
 * has no field for is neither shown nor sent. [price] is the text typed, so a wrong number can be shown as typed.
 */
data class AddDraft(
    val site: String,
    val kind: ItemKind = ItemKind.FOOD,
    val name: String = "",
    /** "מה כדאי להזמין" for a restaurant, "פירוט" for the rest. */
    val detail: String = "",
    val price: String = "",
    /** "בפתיחה אין דירוג מסומן (הצעה)": 0 until one is tapped. */
    val rating: Int = 0,
    val point: AddPoint? = null,
    /** The approved item this one replaces ("לעדכן אותו במקום להוסיף"), or null. */
    val updates: String? = null,
) {
    /** "יציאה עם קלט שלא נשלח": anything typed or picked. */
    val dirty: Boolean get() = name.isNotBlank() || detail.isNotBlank() || price.isNotBlank() || rating > 0 || point != null
}

/** The checks of spec 07, "כללים ובדיקות קלט", in one place for the form and its tests. */
object AddRules {
    /** The fields the kind shows, in the form's order. */
    fun fields(kind: ItemKind): List<AddField> = buildList {
        add(AddField.NAME)
        add(AddField.POINT)
        if (kind.hasPrice) add(AddField.PRICE)
        if (kind == ItemKind.FOOD) add(AddField.RATING)
        add(AddField.DETAIL)
    }

    /** The error of each field that has one, whether or not the user touched it (the screen decides when to show). */
    fun errors(d: AddDraft): Map<AddField, AddError> {
        val out = LinkedHashMap<AddField, AddError>()
        val name = d.name.trim()
        if (d.kind.named) {
            if (name.length !in PlannerRules.NAME_MIN..PlannerRules.NAME_MAX) out[AddField.NAME] = AddError.NAME_LENGTH
            else if (name.none { it.isLetter() }) out[AddField.NAME] = AddError.NAME_NO_LETTER
        } else if (name.length !in PlannerRules.TITLE_MIN..PlannerRules.TITLE_MAX && !(d.kind.titleOptional && name.isEmpty())) {
            out[AddField.NAME] = AddError.TITLE_LENGTH
        }
        val detail = d.detail.trim()
        if (d.kind.named) {
            if (detail.length > PlannerRules.ORDER_MAX) out[AddField.DETAIL] = AddError.ORDER_LENGTH
        } else if ((d.kind.needsDetail || detail.isNotEmpty()) && detail.length !in PlannerRules.DETAIL_MIN..PlannerRules.DETAIL_MAX) {
            out[AddField.DETAIL] = AddError.DETAIL_LENGTH
        }
        if (d.kind.hasPrice && d.price.isNotBlank() && price(d.price) == null) out[AddField.PRICE] = AddError.PRICE_RANGE
        if (d.kind == ItemKind.FOOD && d.rating !in 1..PlannerRules.RATING_MAX) out[AddField.RATING] = AddError.RATING_NEEDED
        if (d.kind.needsPoint && d.point == null) out[AddField.POINT] = AddError.POINT_NEEDED
        return out
    }

    /** "'שלח' ... כבוי עד שכל שדות החובה תקינים". */
    fun canSend(d: AddDraft): Boolean = errors(d).isEmpty()

    /** "מספר שלם בין 1 ל-999", or null. Digits only: no sign, no decimal point, no spaces inside. */
    fun price(text: String): Int? {
        val t = text.trim()
        if (t.isEmpty() || t.length > 3 || !t.all { it in '0'..'9' }) return null
        return t.toInt().takeIf { it in PlannerRules.PRICE_MIN..PlannerRules.PRICE_MAX }
    }

    /**
     * Spec 07, "כפילות": an approved restaurant or shop of the same name within 150 m of [d]'s point, from the copy of
     * the site page the phone has. The server checks again when it can (`POST .../items/check`).
     */
    fun duplicate(d: AddDraft, approved: List<CommunityItem>): CommunityItem? {
        val p = d.point ?: return null
        if (d.kind != ItemKind.FOOD && d.kind != ItemKind.RENT) return null
        val name = foldName(d.name)
        if (name.isEmpty()) return null
        return approved.firstOrNull {
            !it.pending && it.kind == d.kind && it.lat != null && it.lon != null && foldName(it.name) == name &&
                flatDistM(p.lat, p.lon, it.lat, it.lon) <= PlannerRules.DUP_M
        }
    }
}
