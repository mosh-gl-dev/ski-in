package app.skiin.transfer

import android.content.Context
import app.skiin.core.transfer.DeletedDays
import java.time.LocalDate

/**
 * What the phone remembers of its backup (spec 11, "נתונים ושרת": "סימון לכל יום אם גובה ומתי, זמן הסנכרון
 * האחרון"). Kept apart from the settings because it is bookkeeping, not a choice; never backed up nor restored.
 * Maps are stored as text lines "key=value", one per day.
 */
class TransferPrefs(ctx: Context) {
    private val sp = ctx.applicationContext.getSharedPreferences(FILE, Context.MODE_PRIVATE)

    /** When the last backup or sync finished; 0 before the first. */
    var lastBackupMs: Long
        get() = sp.getLong("lastBackupMs", 0)
        set(v) = sp.edit().putLong("lastBackupMs", v).apply()

    /** How many days the backup held after the last backup or sync. */
    var backedDays: Int
        get() = sp.getInt("backedDays", 0)
        set(v) = sp.edit().putInt("backedDays", v).apply()

    /** When the phone was last seen on Wi-Fi by the backup ("אין Wi-Fi כבר 3 ימים"); 0 before the first look. */
    var lastWifiMs: Long
        get() = sp.getLong("lastWifiMs", 0)
        set(v) = sp.edit().putLong("lastWifiMs", v).apply()

    /** "מחק מהשרת" could not reach the server: it is sent with the next backup. */
    var deleteBackupPending: Boolean
        get() = sp.getBoolean("deleteBackupPending", false)
        set(v) = sp.edit().putBoolean("deleteBackupPending", v).apply()

    /**
     * The id of the account that a move between phones brought to this phone ("העברה מטלפון ישן"); empty when none
     * did. "שחזור מגיבוי" asks to identify the earlier account only while the account on the phone is not this one.
     */
    var movedIn: String
        get() = sp.getString("movedIn", "") ?: ""
        set(v) = sp.edit().putString("movedIn", v).apply()

    /** The ski days of the account [movedIn] are still to come down by themselves (spec 11: "יורדים ברקע"). */
    var restoreDue: Boolean
        get() = sp.getBoolean("restoreDue", false)
        set(v) = sp.edit().putBoolean("restoreDue", v).apply()

    /** How many times the restore that is due ([restoreDue]) failed when it ran by itself; 0 after a new move. */
    var restoreFails: Int
        get() = sp.getInt("restoreFails", 0)
        set(v) = sp.edit().putInt("restoreFails", v).apply()

    /** When it last failed; 0 before the first failure. */
    var restoreFailMs: Long
        get() = sp.getLong("restoreFailMs", 0)
        set(v) = sp.edit().putLong("restoreFailMs", v).apply()

    /** For each day, the stamp of its file when it was backed up from this phone (or restored to it). */
    var sent: Map<LocalDate, String>
        get() = map("sent")
        set(v) = putMap("sent", v)

    /** "זמן הקלטה" of each day by the stamp of its file, so a day is read once and not on every backup. */
    var recorded: Map<LocalDate, String>
        get() = map("recorded")
        set(v) = putMap("recorded", v)

    /**
     * The days the user deleted on this phone that the server was not told of yet (spec 10, rule 13), one date a
     * line. Only the date is kept, and only until the day is out of the backup (DeletedDays in core). Read freely;
     * changed only through [addDeleted] and [dropDeleted], as the screens and the backup change it from two threads.
     */
    val deleted: Set<LocalDate>
        get() = (sp.getString("deleted", "") ?: "").lineSequence().mapNotNull { runCatching { LocalDate.parse(it) }.getOrNull() }.toSet()

    private fun putDeleted(v: Set<LocalDate>) {
        // commit and not apply: a deletion must not be forgotten when the app is closed right after it
        sp.edit().putString("deleted", v.sorted().joinToString("\n")).commit()
    }

    fun addDeleted(dates: Collection<LocalDate>) = synchronized(LOCK) { putDeleted(deleted + dates) }

    /**
     * The server was told of [dates], or they are on the phone after all. A sync passes the dates as they were when
     * it started, never the list as it is now: a day deleted while it ran stays for the next one ([DeletedDays.after]).
     */
    fun dropDeleted(dates: Collection<LocalDate>) = synchronized(LOCK) {
        val now = deleted
        val left = DeletedDays.after(now, dates.toSet())
        if (left != now) putDeleted(left)
    }

    /** The days are gone from the phone: what was kept about their files goes with them. */
    fun forgetDays(dates: Collection<LocalDate>) = synchronized(LOCK) {
        val gone = dates.toSet()
        sent = sent.filterKeys { it !in gone }
        recorded = recorded.filterKeys { it !in gone }
    }

    fun clear() = sp.edit().clear().apply()

    private fun map(key: String): Map<LocalDate, String> =
        (sp.getString(key, "") ?: "").lineSequence().mapNotNull { line ->
            val eq = line.indexOf('=')
            if (eq <= 0) null else runCatching { LocalDate.parse(line.substring(0, eq)) }.getOrNull()?.let { it to line.substring(eq + 1) }
        }.toMap()

    private fun putMap(key: String, m: Map<LocalDate, String>) =
        sp.edit().putString(key, m.entries.sortedBy { it.key }.joinToString("\n") { "${it.key}=${it.value.replace('\n', ' ')}" }).apply()

    private companion object {
        const val FILE = "skiin.transfer"
        /** One for the process: every [TransferPrefs] reads and writes the same file. */
        val LOCK = Any()
    }
}
