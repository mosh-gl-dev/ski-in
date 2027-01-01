package app.skiin.settings

import android.app.NotificationManager
import app.skiin.R

/**
 * The five switches of "התראות" (spec 10, rule 8: "במסך 'התראות' יש חמישה מתגים בדיוק"; spec 11, "מסכי המשנה של
 * ההגדרות"). Each is on by default, and each has one Android channel with the switch's own name, so the same thing
 * can be turned off in the system settings. A notification with a switch is posted only while its switch is on.
 *
 * [key] is the saved preference (Prefs.note); [channel] the Android channel id, which must never change once
 * shipped (Android keeps a channel the user blocked under its id); [kind] the name the server will get in the list of
 * notification kinds that are on (spec 12, "כתובת התראות"; the names are not in the spec); [importance] that of the
 * channel when it is first made (not in the spec: Android's default for all five, as the channels had before).
 */
enum class NoteSwitch(
    val key: String,
    val channel: String,
    val title: Int,
    val sub: Int?,
    val kind: String,
    val importance: Int = NotificationManager.IMPORTANCE_DEFAULT,
) {
    /** "ההקלטה הסתיימה" and the reminder after a stop by hand. The arrival is not here: it follows "הפעלה אוטומטית". */
    Rec("notes.rec", "rec_state", R.string.note_channel_state, R.string.notes_rec_sub, "rec"),

    /** "הודעה קולית מ[שם]", and "[שם] הצטרף/עזב" once those exist. */
    Group("notes.group", "group", R.string.walkie_note_channel, R.string.notes_group_sub, "group"),

    /** "שאלה מהשרת". The key is the one the main settings screen used before this screen existed. */
    Questions("siteQuestions", "site_questions", R.string.site_note_channel, null, "questions"),

    /** "המפה של [מדינה] ירדה". */
    Maps("notes.maps", "maps", R.string.notes_maps, R.string.notes_maps_sub, "maps"),

    /** "תרומה אושרה או נדחתה" and "מצב ההרשמה לתוכנית השותפים". */
    Partners("notes.partners", "partners", R.string.notes_partners, R.string.notes_partners_sub, "partners");

    companion object {
        /** Rule 8: "דולק כברירת מחדל". */
        const val DEFAULT_ON = true

        /** The kinds the server may send, for the push registration (spec 11: "לשרת: אילו סוגי התראות כבויים"). */
        fun kindsOn(on: (NoteSwitch) -> Boolean): List<String> = entries.filter(on).map { it.kind }

        /**
         * How many switches the server knows as off, for "מה שמור עליי בשרת" (spec 11: "אילו מתגי התראות כבויים").
         * [mark] is what [NoteSync] wrote when the server last took the set: "account|kind,kind". Without a mark
         * of [account] the server was never told, and it keeps no switch as off.
         */
        fun offIn(mark: String?, account: String?): Int {
            if (mark == null || account.isNullOrEmpty() || !mark.startsWith("$account|")) return 0
            val on = mark.substring(account.length + 1).split(",")
            return entries.count { it.kind !in on }
        }
    }
}

/** What a tap on a switch row does. */
enum class NoteTap { Toggle, OpenChannel, Nothing }

/**
 * How one switch row of "התראות" looks (spec 11): without Android's notification permission every switch is grey
 * and shows its saved state; a channel blocked in the system settings shows the switch off with "כבוי בהגדרות
 * המכשיר", and a tap opens that channel's screen instead of changing the switch (Android does not let an app turn a
 * blocked channel back on).
 */
data class NoteRow(val checked: Boolean, val enabled: Boolean, val offInPhone: Boolean, val tap: NoteTap) {
    companion object {
        fun of(saved: Boolean, permission: Boolean, channelBlocked: Boolean): NoteRow = when {
            !permission -> NoteRow(saved, enabled = false, offInPhone = false, tap = NoteTap.Nothing)
            channelBlocked -> NoteRow(false, enabled = true, offInPhone = true, tap = NoteTap.OpenChannel)
            else -> NoteRow(saved, enabled = true, offInPhone = false, tap = NoteTap.Toggle)
        }
    }
}
