package app.skiin.transfer

import android.content.Context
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

    /** For each day, the stamp of its file when it was backed up from this phone (or restored to it). */
    var sent: Map<LocalDate, String>
        get() = map("sent")
        set(v) = putMap("sent", v)

    /** "זמן הקלטה" of each day by the stamp of its file, so a day is read once and not on every backup. */
    var recorded: Map<LocalDate, String>
        get() = map("recorded")
        set(v) = putMap("recorded", v)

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
    }
}
