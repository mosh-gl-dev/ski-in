package app.skiin.core.transfer

import java.time.LocalDate

/**
 * A ski day or a holiday the user deleted on the phone (spec 10, rule 13; spec 11, "ייצוא, ייבוא, גיבוי ושחזור"):
 * "נעלמים מהגיבוי בסנכרון הבא ואינם חוזרים בשחזור ... יום שנמחק יכול לחזור רק בייבוא של קובץ ישן שכולל אותו".
 *
 * The phone remembers the dates it deleted only until the server was told: once a day is out of the backup there is
 * nothing left that a restore could bring back, so the date is forgotten. Plain values in, so tests hold the rules.
 */
object DeletedDays {
    /**
     * May [dates] be deleted now. The recording appends to the file of the phone's calendar day ([today]) for as
     * long as it runs, so that day is not deleted under it: the file would be written again a moment later and the
     * day would come back. Not in the spec; the screen says to stop the recording first.
     */
    fun blocked(dates: Collection<LocalDate>, recording: Boolean, today: LocalDate): Boolean = recording && today in dates

    /**
     * Is the date remembered at all. Only a phone with an account can have a backup; on a phone that never had one
     * nothing can bring the day back, so nothing about it is kept.
     */
    fun remembered(hasAccount: Boolean): Boolean = hasAccount

    /** The days of the backup a restore may offer and bring down: never one that was deleted here. */
    fun offered(server: List<ExportDay>, deleted: Set<LocalDate>): List<ExportDay> = server.filter { it.date !in deleted }

    /**
     * Is the server told of the deletions right away, apart from the daily backup (spec 06: "חוץ ממחיקה, המסך אינו
     * שולח דבר לשרת"). Whether the backup switch is on does not matter: the day was deleted, and a copy of it must
     * not stay behind because the backup was turned off later. Without an account there is no backup to delete from,
     * and no account is made for it.
     */
    fun sendsNow(onboardDone: Boolean, hasAccount: Boolean, waiting: Boolean): Boolean = onboardDone && hasAccount && waiting

    /**
     * What is still remembered after a sync that worked with [handled], the deleted dates as they were when it
     * started: each of them is out of the backup now (removed, or never there). A day deleted while the sync ran
     * was not in [handled] and stays for the next one.
     */
    fun after(deleted: Set<LocalDate>, handled: Set<LocalDate>): Set<LocalDate> = deleted - handled
}
