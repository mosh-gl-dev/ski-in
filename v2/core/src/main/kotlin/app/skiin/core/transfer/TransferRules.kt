package app.skiin.core.transfer

/** The numbers of export, import, backup and restore (spec 11, "ייצוא, ייבוא, גיבוי ושחזור"; spec 10, constants). */
object TransferRules {
    /** "הפרש זמן הקלטה שמחליף יום קיים בייבוא, בשחזור ובסנכרון": 60 seconds at least. */
    const val REPLACE_LONGER_MS = 60_000L

    /** "גיבוי אוטומטי": once in 24 hours, on Wi-Fi only. */
    const val BACKUP_EVERY_MS = 24 * 3_600_000L

    /** Spec 03 and 11: "אין Wi-Fi כבר 3 ימים ויש ימים שלא גובו" turns the backup line into a warning. */
    const val NO_WIFI_WARN_MS = 3 * 24 * 3_600_000L

    /** "סף הצגת גודל לפני גיבוי או סנכרון בסלולר": 5 MB. */
    const val CELL_ASK_BYTES = 5L * 1024 * 1024

    /** Spec 11: "ייצוא בתהליך ... מעל 100 ימים מוצג גם מספר הימים שנותרו". */
    const val EXPORT_LEFT_FROM_DAYS = 100

    /**
     * Spec 10, rule 6: a gap is more than 10 seconds between two records. Recording time ("זמן הקלטה", what decides
     * which copy of a day is kept) is the sum of the steps between records that are no gap.
     */
    const val RECORDED_STEP_MAX_MS = 10_000L

    /** Spec 11: "בסיומת skiin, ושמו כולל את תאריך היצירה, למשל SkiIn-2026-12-25.skiin". */
    const val FILE_PREFIX = "SkiIn-"
    const val FILE_EXT = "skiin"

    /** Not in the spec: the version of the export format written by this app (see [SkiinFile]). */
    const val FORMAT_VERSION = 1

    /** Not in the spec: a day's backup goes up in parts no bigger than this, under the server's body limit (1.1 MB). */
    const val BACKUP_PART_BYTES = 900 * 1024

    /** Not in the spec: a day file bigger than this (packed) is not backed up; a day at 1 Hz is about 1 MB packed. */
    const val BACKUP_DAY_MAX_BYTES = 48L * 1024 * 1024

    /**
     * Not in the spec: how long the table of contents of a file picked or opened for import is waited for. The file
     * is served by another app, and one that never answers must not hold every other flow ([BoundedRead]).
     */
    const val OPEN_FILE_TIMEOUT_MS = 20_000L
}

/** What the backup check at the opening of the app does next. */
enum class BackupStep { Nothing, DeleteOnServer, Backup }

/** The order of the backup check: what is asked before what. Plain values in, so a test can hold the order. */
object BackupCheck {
    /**
     * A "מחק מהשרת" that did not reach the server goes first, on any network and whether the switch is on or off:
     * it is a small request, and it is there exactly because the user turned the backup off. Only then do the
     * switch, Wi-Fi and the 24 hours decide on a backup. Nothing goes before the first run is done (the privacy
     * screen is confirmed there) or while another flow runs.
     */
    fun next(
        onboardDone: Boolean, autoBackup: Boolean, wifi: Boolean, running: Boolean, deletePending: Boolean, sinceBackupMs: Long,
    ): BackupStep = when {
        !onboardDone || running -> BackupStep.Nothing
        deletePending -> BackupStep.DeleteOnServer
        !autoBackup || !wifi -> BackupStep.Nothing
        sinceBackupMs < TransferRules.BACKUP_EVERY_MS -> BackupStep.Nothing
        else -> BackupStep.Backup
    }
}
