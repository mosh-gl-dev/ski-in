package app.skiin.core.avatar

import kotlin.random.Random

/**
 * One choice of one row of "הדמות שלי" (spec 05). [code] is what is saved and sent: it is fixed for ever and never
 * reused, so the order of a row on the screen and the shade of a choice may change without losing anybody's choice
 * (spec 05, "כמפתחות קבועים (לא כקודי צבע)").
 */
interface Choice {
    val code: Int
}

/** A choice that is a colour. [argb] is how it is drawn; the shades are those of the design canvas (Avatar.dc.html). */
interface Shade : Choice {
    val argb: Int
}

// The rows, each in the order of the spec (spec 05, "הדמות מורכבת מ-9 בחירות" and the list of shades).

enum class Who(override val code: Int) : Choice { Man(0), Woman(1) }

/**
 * "גיל" changes proportions only (spec 05, rule "גיל משנה רק פרופורציות"; spec 10, lines 255-256): [body] scales
 * everything under the head, [head] the head.
 */
enum class Age(override val code: Int, val body: Float, val head: Float) : Choice {
    Adult(0, 1f, 1f),
    Teen(1, 0.86f, 1.08f),
    Child(2, 0.70f, 1.20f),
}

enum class Skin(override val code: Int, override val argb: Int) : Shade {
    VeryLight(0, 0xFFF6D7BD.toInt()),
    Light(1, 0xFFE8B58F.toInt()),
    Wheat(2, 0xFFD09A6C.toInt()),
    Tan(3, 0xFFB97F57.toInt()),
    Brown(4, 0xFF8A5A3B.toInt()),
    Dark(5, 0xFF5A3A26.toInt()),
}

enum class Helmet(override val code: Int, override val argb: Int) : Shade {
    White(0, 0xFFEAF0FA.toInt()),
    Black(1, 0xFF1B2233.toInt()),
    Red(2, 0xFFDC2F38.toInt()),
    Blue(3, 0xFF226EDB.toInt()),
    Orange(4, 0xFFFFB84D.toInt()),
    Pink(5, 0xFFF6A6C8.toInt()),
}

/**
 * "משקפת": the clear lens first (spec 05, "תיקון עיצוב נדרש: ... האפשרות השקופה ראשונה בשורה"). It is not on the
 * design canvas; its [argb] is the tint of the glass, and what it shows is [Avatar.lensSeen]. Its code is 5 because
 * codes 0-4 were the five tinted lenses of the canvas before the clear one was added.
 */
enum class Lens(override val code: Int, override val argb: Int, val clear: Boolean = false) : Shade {
    Clear(5, 0xFFEAF0FA.toInt(), clear = true),
    Amber(0, 0xFFFFB84D.toInt()),
    IceBlue(1, 0xFF5CC6FA.toInt()),
    Green(2, 0xFF4ADE80.toInt()),
    Pink(3, 0xFFFF6B9D.toInt()),
    Silver(4, 0xFFC3D2EC.toInt()),
}

/**
 * "מעיל", also the sleeves. Its blue is the piste blue, never the light blue of the skier's own marker (decision 93):
 * a friend's dot on the map is in the colour of their jacket.
 */
enum class Jacket(override val code: Int, override val argb: Int) : Shade {
    Blue(0, 0xFF226EDB.toInt()),
    Red(1, 0xFFDC2F38.toInt()),
    Green(2, 0xFF2E9E6B.toInt()),
    Violet(3, 0xFF8B5CF6.toInt()),
    Orange(4, 0xFFF08A24.toInt()),
    Yellow(5, 0xFFF5D13D.toInt()),
    White(6, 0xFFEAF0FA.toInt()),
    Black(7, 0xFF1B2233.toInt()),
}

enum class Gloves(override val code: Int, override val argb: Int) : Shade {
    Black(0, 0xFF1B2233.toInt()),
    White(1, 0xFFEAF0FA.toInt()),
    Red(2, 0xFFDC2F38.toInt()),
    IceBlue(3, 0xFF5CC6FA.toInt()),
    Yellow(4, 0xFFFFC24A.toInt()),
    Green(5, 0xFF2E9E6B.toInt()),
}

enum class Pants(override val code: Int, override val argb: Int) : Shade {
    Black(0, 0xFF1B2233.toInt()),
    Grey(1, 0xFF5B6B8A.toInt()),
    Navy(2, 0xFF1D3F8A.toInt()),
    Red(3, 0xFFB3262E.toInt()),
    Olive(4, 0xFF5E7A3A.toInt()),
    White(5, 0xFFEAF0FA.toInt()),
}

enum class Skis(override val code: Int, override val argb: Int) : Shade {
    Red(0, 0xFFDC2F38.toInt()),
    IceBlue(1, 0xFF5CC6FA.toInt()),
    Yellow(2, 0xFFF5D13D.toInt()),
    Green(3, 0xFF4ADE80.toInt()),
    White(4, 0xFFEAF0FA.toInt()),
    Violet(5, 0xFF8B5CF6.toInt()),
}

/**
 * The skier figure that stands for a person on the map and in the group: nine choices, exactly one in each row
 * (spec 05, "בכל שורה נבחר תמיד ערך אחד בדיוק"). It holds no name, picture or real age.
 *
 * Two shapes leave the phone: [codes], nine small numbers for the server (`PUT /v1/me` `avatar`), and [encode], one
 * short text for the phone's own settings, the backup and the export. Both read back anything: a value that is not
 * known becomes the default of its row (spec 05, "ערך לא מוכר ... מוחלף בברירת המחדל של אותה שורה"), and values after
 * the ninth are ignored, so a row added later (a snowboard, spec 05 open question) does not break older phones.
 */
data class Avatar(
    val who: Who = Who.Man,
    val age: Age = Age.Adult,
    val skin: Skin = Skin.Light,
    val helmet: Helmet = Helmet.White,
    val lens: Lens = Lens.Amber,
    val jacket: Jacket = Jacket.Blue,
    val gloves: Gloves = Gloves.Yellow,
    val pants: Pants = Pants.Black,
    val skis: Skis = Skis.Red,
) {
    /**
     * The nine codes in the order of the spec's rows (spec 05, "הדמות מורכבת מ-9 בחירות"): who, age, skin, helmet,
     * lens, jacket, gloves, pants, skis. The server keeps them as they come and reads only the first ("מי אני",
     * v2/server/skiin/community.py), so this order is the contract.
     */
    fun codes(): List<Int> = listOf(who.code, age.code, skin.code, helmet.code, lens.code, jacket.code, gloves.code, pants.code, skis.code)

    /** [codes] as text: a version letter and one character per code ("1" + 9 characters). */
    fun encode(): String = VERSION + codes().joinToString("") { ALPHABET[it].toString() }

    /** The colour the lens shows: a tinted lens its tint, the clear one the skin behind a little glass. */
    fun lensSeen(): Int = if (lens.clear) mix(skin.argb, lens.argb, AvatarRules.CLEAR_LENS_GLASS) else lens.argb

    /** The goggle frame and strap: a deep shade of the lens colour, as on the design canvas. */
    fun frame(): Int = deep(lens.argb)

    /** The smile, readable on every skin (design canvas). */
    fun mouth(): Int = when (skin) {
        Skin.Brown -> AvatarRules.MOUTH_ON_BROWN
        Skin.Dark -> AvatarRules.MOUTH_ON_DARK
        else -> AvatarRules.MOUTH
    }

    /**
     * "הפתע אותי": new colours for the six rows of gear and clothes, never who, age or skin (spec 05), and always a
     * combination other than this one.
     */
    fun surprise(random: Random = Random.Default): Avatar {
        while (true) {
            val a = copy(
                helmet = Helmet.entries.random(random), lens = Lens.entries.random(random), jacket = Jacket.entries.random(random),
                gloves = Gloves.entries.random(random), pants = Pants.entries.random(random), skis = Skis.entries.random(random),
            )
            if (a != this) return a
        }
    }

    companion object {
        /** The figure of a first opening (spec 05, "פעם ראשונה"). */
        val DEFAULT = Avatar()

        /** How many codes [codes] gives; the server takes up to [AvatarRules.CODES_MAX] for rows still to come. */
        const val CODES = 9

        private const val VERSION = '1'
        private const val ALPHABET = "0123456789abcdefghijklmnopqrstuvwxyzABCDEFGHIJKLMNOPQRSTUVWXYZ-_"

        /** Reads [codes] back. Null (a member who never saved one) gives null; any bad value its row's default. */
        fun fromCodes(codes: List<Int>?): Avatar? {
            if (codes == null) return null
            fun at(i: Int) = codes.getOrNull(i)
            return Avatar(
                who = pick(Who.entries, at(0), DEFAULT.who),
                age = pick(Age.entries, at(1), DEFAULT.age),
                skin = pick(Skin.entries, at(2), DEFAULT.skin),
                helmet = pick(Helmet.entries, at(3), DEFAULT.helmet),
                lens = pick(Lens.entries, at(4), DEFAULT.lens),
                jacket = pick(Jacket.entries, at(5), DEFAULT.jacket),
                gloves = pick(Gloves.entries, at(6), DEFAULT.gloves),
                pants = pick(Pants.entries, at(7), DEFAULT.pants),
                skis = pick(Skis.entries, at(8), DEFAULT.skis),
            )
        }

        /** Reads [encode] back; null for an empty text or one of another version. */
        fun decode(text: String?): Avatar? {
            if (text.isNullOrEmpty() || text[0] != VERSION) return null
            return fromCodes(text.drop(1).map { ALPHABET.indexOf(it) })
        }

        /**
         * A figure with the gear and clothes picked from the account id, the same on every phone. Who, age and skin
         * stay the default. Not in the spec, and no longer what a member who never saved a figure is drawn with: that
         * is [DEFAULT] (spec 05). Kept for sample data only.
         */
        fun seeded(id: String): Avatar {
            var h = id.hashCode().toLong() and 0xffffffffL
            fun next(n: Int): Int {
                h = (h * 6364136223846793005L + 1442695040888963407L)
                return ((h ushr 33) % n).toInt()
            }
            return DEFAULT.copy(
                helmet = Helmet.entries[next(Helmet.entries.size)], lens = Lens.entries[next(Lens.entries.size)],
                jacket = Jacket.entries[next(Jacket.entries.size)], gloves = Gloves.entries[next(Gloves.entries.size)],
                pants = Pants.entries[next(Pants.entries.size)], skis = Skis.entries[next(Skis.entries.size)],
            )
        }

        private fun <T : Choice> pick(row: List<T>, code: Int?, default: T): T = row.firstOrNull { it.code == code } ?: default

        /** [a] with [share] of [b] over it, alpha kept opaque. */
        fun mix(a: Int, b: Int, share: Float): Int {
            fun ch(s: Int) = (((a ushr s) and 255) * (1 - share) + ((b ushr s) and 255) * share).toInt().coerceIn(0, 255)
            return (0xFF shl 24) or (ch(16) shl 16) or (ch(8) shl 8) or ch(0)
        }

        private fun deep(c: Int): Int {
            fun ch(s: Int) = (((c ushr s) and 255) * AvatarRules.FRAME_SHADE + AvatarRules.FRAME_LIFT).toInt().coerceIn(0, 255)
            return (0xFF shl 24) or (ch(16) shl 16) or (ch(8) shl 8) or ch(0)
        }
    }
}
