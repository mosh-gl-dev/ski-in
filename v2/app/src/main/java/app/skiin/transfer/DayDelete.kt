package app.skiin.transfer

import app.skiin.work.WorkPlan
import android.content.Context
import app.skiin.core.transfer.DeletedDays
import app.skiin.net.Api
import app.skiin.rec.RecState
import app.skiin.ui.HistoryHub
import java.time.LocalDate

/**
 * "מחיקת יום" and "מחיקת חופשה" (spec 10, rule 13; spec 06): the recordings of the days leave the phone at once,
 * the processed days with them, and the backup is told. Blocking (files and preferences): call off the main thread.
 */
object DayDelete {
    enum class Outcome {
        Done,
        /** One of the days is being recorded right now: nothing was deleted. */
        Recording,
        /** A file could not be deleted: the days that could are gone, the others stay as they were. */
        Failed,
    }

    /**
     * Deletes the days [dates]: one day, or every day of a holiday from its first to its last ski day that has a
     * recording (DeleteRules.tripDates), so no recording of a rest day inside it is left behind unseen. A date of
     * a day without a descent is remembered for the backup like the others; it was never in it, and is forgotten by
     * the next sync.
     */
    fun delete(ctx: Context, dates: Collection<LocalDate>): Outcome {
        val app = ctx.applicationContext
        if (dates.isEmpty()) return Outcome.Done
        // The recording appends to today's file: deleted under it, the file would be written again at once and the
        // day would come back. Nothing is deleted then, not even the other days of the holiday, so the question
        // that was confirmed is either done whole or not at all.
        if (DeletedDays.blocked(dates, RecState.status.value.running, LocalDate.now())) return Outcome.Recording
        val days = PhoneDays(app)
        val prefs = TransferPrefs(app)
        // Remembered before the files go, so a backup or a restore that runs right now cannot bring a day back in
        // between. On a phone without an account there is no backup, and nothing is kept.
        val remember = DeletedDays.remembered(Api.account(app) != null)
        if (remember) prefs.addDeleted(dates)
        if (remember) WorkPlan.backup(app)   // the deletion reaches the backup also with the app closed
        val gone = ArrayList<LocalDate>()
        val left = ArrayList<LocalDate>()
        for (date in dates) {
            val ok = try { days.delete(date) } catch (_: Exception) { false }
            if (ok) gone.add(date) else left.add(date)
        }
        // a day that is still on the phone was not deleted: it stays in the backup too
        if (remember && left.isNotEmpty()) prefs.dropDeleted(left)
        prefs.forgetDays(gone)
        // the screens lose the days now; holidays, statistics and records are computed from what is left
        HistoryHub.store(app).drop(gone.toSet())
        if (remember) TransferModel.sendDeleted(app)
        return if (left.isEmpty()) Outcome.Done else Outcome.Failed
    }
}
